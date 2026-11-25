# 投屏 · 原生发送端（Wi-Fi Direct + MediaProjection）

手机整屏投到具备投屏能力的极核车机，原生实现已接入壳，不依赖第三方投屏 App。**2026-10-30 核对基线**为壳 1.5.79(95)、compileSdk 37 / minSdk 26 / targetSdk 35 / Java 17；构建与签名命令统一见 [壳 README](../../../../../../../../../README.md)。协议依据见 [dashboard/docs/CAST.md](../../../../../../../../../../docs/CAST.md)，这里区分实现契约和未完成的实机验收。

> 当前正常入口是 `public/js/app/cast.js` 的内置「车机投屏」页，不再跳旧 `vehicle-info.html`。共享二维码/帧/档位逻辑在 `public/js/cast.js`。没有 `window.ZeehoCast` 的浏览器仅解析二维码/看本地诊断，不能组网或录屏。

## 1. 文件与生命周期

| 文件 | 职责 |
| --- | --- |
| `CastErrors.java` | 与共享 JS 对齐的错误码/文案；未知码有回退 |
| `CastProfile.java` | 二维码/profile 校验、打码、JSON 往返 |
| `CastWire.java` | 控制/媒体/数据帧及采集配置编解码 |
| `CastControlChannel.java` | 10922 客户端信息签名、SN 校验、start-signal |
| `CastMediaChannel.java` | 10921 命令 16/48/64/96/112 与 17/49/65/97/113 应答 |
| `CastFramePuller.java` | 10920 收命令 114，回最新 H.264 Annex-B 帧或空帧 |
| `CastP2pLink.java` | Wi-Fi Direct 组网、GO 来源校验、10930 探测、三路监听 |
| `CastEncoder.java` | MediaProjection → VirtualDisplay → AVC Surface 编码 |
| `CastTiers.java` | 六档、采集规划、AVC level、降档/学习纯逻辑 |
| `CastService.java` | mediaProjection 前台服务、会话、事件、诊断及释放 |
| `ZeehoCastBridge.java` | 七个 `@JavascriptInterface` 方法及事件出口 |
| `ZeehoCastShell.java` | 安装桥、权限、结果转发、解除监听的壳入口 |

依赖入口是 `ZeehoCastShell → ZeehoCastBridge → CastService → P2P/通道/编码器`，Wire/Tiers/Profile/Errors 为共享逻辑层。`MainActivity` 保留桥字段；创建和 renderer 重建后重新 install，销毁时 release。**release 只解绑事件，不停止服务**，投屏须走 stop/通知动作/系统结束。

录屏结果 `forwardActivityResult` 和权限结果 `forwardPermissionResult` 在主 Activity 的其他 requestCode 早退前处理；R8 保留桥方法及服务，不能只验证 debug 可用。Manifest 声明 Wi-Fi、附近 Wi-Fi 设备、MediaProjection 前台服务、扫码摄像头等权限；感应 BLE 权限是另一条链路。

当前 MainActivity 在创建 WebView、挂桥后即调 `requestPermissions`，不是等用户点投屏：API 33+ 请求缺失的 `NEARBY_WIFI_DEVICES` / `POST_NOTIFICATIONS`，API≤32 请求缺失的 `ACCESS_FINE_LOCATION`。摄像头只扫码时请求，MediaProjection 另需系统录屏授权；录屏权限不是可绕过的后台授权。

## 2. `window.ZeehoCast` 契约

七个 JS 方法都返回 JSON **字符串**，异常转换为错误结果，不把 Java 异常抛到页面。不是通用 URL、文件、Intent 或感应钥匙桥。

| 方法 | 入参/结果语义 |
| --- | --- |
| `available()` | `ok/available/version/apiLevel/reason/environmentError`；available 主要表示 Wi-Fi Direct 硬件能力，不等于权限全齐或车机已连接。`environmentError`（1.7.6/138 起）是完整环境预检：null=就绪，否则为 CastErrors 码（缺权限/Wi-Fi 关/热点开着/不支持），页面打开时即可展示真实原因 |
| `getStatus()` | 会话 phase、reason、档位及统计快照；`wifiConnected` 仅表示有可尝试的已连 Wi-Fi，不代表车机协议就绪。`environmentError`（1.7.6/138 起）随状态实时刷新，会话进行中恒为 null（不打断进行中的会话）；旧壳不回该字段，页面按缺省处理保持原值 |
| `getDiagnostics(String limit)` | 最近 N 条原生事件，JSON 字符串返回；页面通常传 50 |
| `pair(String profileJson)` | 原生重校验 profile JSON 或二维码文本，私有保存，返回打码 profile |
| `start(String optionsJson)` | `captureSource="screen"`，`frameFormat="traditional"` 或 `"extended"`，可选六档 tier/profile；没有 profile 时可验证已连 Wi-Fi，无需二维码；已有会话或无录屏授权会拒绝 |
| `stop()` | 幂等要求停止会话；返回 accepted/phase 不等于底层资源已同步完成释放 |
| `requestProjection()` | 拉系统录屏授权，requestCode `0x5C01`；结果由壳回传给服务 |

**不要传 `frameFormat:"h264"`**：H.264 是编码，traditional/extended 才是数据帧封装。tier 可选 `performance`、`bitrate-safe`、`compatibility`、`balanced`、`resolution-safe`、`decoder-safe`；省略/未知 tier 由服务选择已学习/默认档位。profile 省略可回落上次私有配置。

`notifyPermissions()` / `forgetProfile()` **没有 `@JavascriptInterface`，不是页面可调用方法**。当前不能因为 Java 有 forgetProfile 就宣称网页提供原生忘记凭据桥。

事件用 `window.__zeehoCastEvent(JSON字符串)`，由共享 JS `installCastEventSink` 接管；字符串用 JSONObject.quote 转义。当前页面不是“绝不轮询”：首次安装拉状态，在投屏/适配/组网/握手且投屏弹层打开时，每 **2 秒** refresh 统计，关层停止该定时器；服务生命周期不依赖弹层仍在。

### 数据与授权边界

- pair 的 profile 包含重连所需 Wi-Fi 凭据，原生 `zeeho_cast` prefs 为应用私有**明文**；不使用感应 Keystore Vault。打码输出不等于存储加密，也不等于全部异常路径绝不含敏感信息。
- 三路 socket 仅接受 GO 地址来源，10930 探测选匹配 P2P 的网络，不把移动网络/家用 Wi-Fi 路由误用；这不是对所有车机通信的密码学认证证明。
- 摄像头 WebView 回调只接受视频，夹音频/其他资源整体拒绝；挂起请求在取消/销毁/renderer 重建结算。当前来源比较是 scheme+host，**未比较 port**，不要写成完整同源防护。拒绝后有系统相册/粘贴路径；相册选择不需要新增存储权限。
- 录屏可能包含账号页、通知等私人内容；正式反馈只提供复查后的诊断/错误阶段，**不提供二维码原文、Wi-Fi 口令、完整地址、账号库或含凭据的截图**。页面复制诊断也须人工复查，不把打码描述成绝对保证。

## 3. 帧、超时与降档的关键语义

1. 命令 17 的 9 字节为 `int32 codec(2) + uint16 width + uint16 height + uint8 extendedAck`。codec 与 AVC levelId 不是一个字段。
2. 数据 length 是 length 字段**之后的全部字节**，extended 有帧时包含 4 字节 index；无新帧固定 4 字节零，不附 index。10920 请求是标准媒体帧的命令 114，不是裸请求；媒体应答保留 serial。
3. 10920 只服务最新连接，新连接释放旧连接；避免旧拉帧线程继续回写新会话。
4. socket 读超时为 10922 不设、10921 15 秒、10920 开始前 15 秒/开始后 2 秒。**读超时不等于立即断链**：FramePuller 的 timeout 用于检查/继续等待，MediaChannel 超时后按超过 60 秒无帧判静默。组网总期限为 30 秒，不能写“所有阶段 20 秒后失败”。
5. 自动降档：未主动停止、有下一档、未超最多 5 次，且本次推流 **<15 秒断开并确实发过帧**。稳定运行较久后的断开或还没出帧的失败不应宣称必然降档。
6. 学习：本次 ≥15 秒且 ≥150 帧才记下次首选档，不改变当前会话。源码部分旧注释曾写 60 秒，实际以 CastTiers 条件为准。
7. AVC 宽高向下 16 对齐，最小 16；保底档还限分辨率/宏块数，可能轻微改变比例。不得用 UI 中的期望宽高代替实际采集规划。

## 4. 排错与实机验收

| 现象 | 先核对 |
| --- | --- |
| 页面只读 | 是否有 ZeehoCast、版本能力；renderer 重建是否重挂；release keep 是否保名 |
| 没录屏框/授权后仍 required | requestProjection 是否成功、ActivityResult 是否在其他 requestCode 早退前转发 |
| permission denied / 组网失败 | API 分档权限、Wi-Fi/热点、车机二维码及 groupFormed，不以 available=true 代替授权 |
| 握手卡住 | 10930 P2P 网络、GO 来源、10922 客户端签名/SN/start-signal；不要先改 socket 读超时 |
| 黑屏/花屏 | 命令17 codec、实际宽高/AVC profile、数据 length/index、首 IDR 的 SPS/PPS |
| 状态/帧数停住 | 投屏弹层定时器与事件各自是否还在，服务是否停止；统计刷新不证明车机真的在播 |
| 停止后通知/连接残留 | stop → service teardown、socket、VirtualDisplay/编码器/Projection 释放；Activity release 不负责停服务 |

实机验收尚未由本次文档核对执行。先停车并保留可控停止出口，任一步失败先记录阶段/错误再处理，不用真实个人资料当录屏测试画面：

1. 车机进入投屏页；手机确认支持 Wi-Fi Direct，打开内置投屏页。无桥的浏览器仍明确只读。
2. 分别允许/拒绝附近设备（或旧系统位置）权限，检查提示及再次进入后的状态。
3. 用摄像头、相册选图、粘贴三条路径解析**自己的**二维码；拒绝摄像头不能让按钮永久等待。不要导出或分享原始二维码。
4. 申请录屏并分别取消/允许；未授权不得开始，允许后应能进组网/握手/推流；验证授权空闲后资源会回收。
5. 车机显示安全的测试画面且连续变化，手机统计帧数增加；记录实际画面、延迟和 fps，不用固定“<1秒”当未经测量的承诺。
6. performance、compatibility、decoder-safe 等不同档位各试一次，观察实际采集大小/比例/可读性。
7. 分别关车机投屏页、断 P2P、主动停止；有错误或收尾出口，不无限卡住。只有满足 <15 秒且出帧的早断条件才期待自动降档。
8. 重连上次车机、再次扫码、renderer/Activity 重建后打开页面；不得旧会话重复接受帧，不得仅关弹层就误判已停投屏。
9. 点停止及通知停止，确认通知、编码器、录屏、连接结束；锁屏/系统撤销录屏时，若系统终止 Projection，应正确反映 projection_stopped，不承诺所有 ROM 锁屏行为一致。
10. 在 API≤32 与 API≥33 的实际设备分别复测权限分支、MediaProjection 和前台服务；离线 SDK 编译不能替代这些。
11. 反馈前复查诊断中的口令、MAC/SN/地址/私人画面已去除；只分享故障阶段、错误码、版本及脱敏事件。

## 5. 离线测试与构建边界

在 dashboard 使用现存测试，不创建 Android 测试任务：

```bash
export JAVA_HOME='E:/Java/jdk-21.0.12.1+1'
export ANDROID_HOME='E:/Android/Sdk'
NATIVE_REQUIRE_EXECUTION=1 node E:/AI_Program/zeeho-unlocker/dashboard/test/cast-native-smoke.mjs
node E:/AI_Program/zeeho-unlocker/dashboard/test/cast-media-smoke.mjs
```

`cast-native-smoke.mjs` 两层：

- **源码契约**：桥方法/生命周期、Manifest、keep、协议常量及 JS 词表。当前 89 项，不代表 Android 行为已执行。
- **生产纯逻辑编译执行**：完整 CastProfile/Wire/Tiers/Errors，用 SDK 签名编译，实际执行二维码/profile、帧往返、采集规划/降档/学习等 Case；当前 92 项。不在 PC 调用 Build/Android 服务或加载 android.jar 运行桩。

依赖发现优先 `NATIVE_ANDROID_JAR/ANDROID_JAR`、`ANDROID_HOME/ANDROID_SDK_ROOT` 的最新已存在平台；JDK 支持 `NATIVE_JAVAC/NATIVE_JAVA`、JAVA_HOME、PATH 和存在的本机提示路径。JSON 优先 `NATIVE_ORG_JSON_JAR` 或已有 Gradle org.json jar；无真实实现则可用既有 native-review-support 的 Gson-backed helper **桩源代码**，输出明确标注，不能称其为 Android org.json 实现。Gson 可指定 `NATIVE_GSON_JAR`。测试不下载依赖。

缺依赖默认明确 SKIP/零行为执行；`NATIVE_REQUIRE_EXECUTION=1` 时失败。检查输出实际 Case 执行数与 JSON 依赖类型，不只看进程 exit 0。`native-contract-smoke` 另递归覆盖 cast 子包的 SDK Java 签名，release 构建/lint/验签见壳 README。

2026-10-30 本机上述 89 + 92 项通过，使用 Gson-backed JSON helper 桩；debug/release 构建、完整 lint 和验签通过。**CastService/P2pLink/Encoder 的 Wi-Fi Direct、MediaProjection、MediaCodec、后台/锁屏和真车接收没有在本次实机验证**，这些只能由上一节验收。
