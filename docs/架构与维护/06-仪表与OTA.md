# 仪表与 OTA

本文说明仪表显示能力的版本门控、孪生仪表（功率圆环 / Boost / 测速）的数据来源，以及 Wi-Fi 和蓝牙 OTA 的使用条件。Wi-Fi 可用于所有自有车型，传完后自动请求刷写。标记为第三方 WS 的自有车辆还可查看蓝牙选项。蓝牙端口仅传输 AE5i SW15 整包。手机端确认一次，收包校验通过后自动请求刷写。

## 仪表显示能力与版本门控

| 能力 | 引入版本 | 判据 | 动作码 |
| --- | --- | --- | --- |
| 速度卡 | `WS.2.00` | `supportsCards` = `atLeast(v, 2, 0)` | `C`（张数）、`O`（不透明度） |
| 离线音效 | `WS.2.02` | `supportsAudio` = `atLeast(v, 2, 2)` | `audio/read`、`audio/<1–5>` |
| 自定义键 | `WS.2.03` | `supportsKey` = `atLeast(v, 2, 3)` | `ZHKEY1` + 动作码 0–3 |
| 解速/限速表显 | `WS.2.04` | `supportsSpeedGesture` = `atLeast(v, 2, 4)` | `ZHKEY1` + 动作码 4/5/6 |
| 旧版表显 | `WS.1.99` | `LEGACY_VERSION` 单独放行 | `ZHSPD1` 回执 |

- `MeterDisplayWire.parseVersion` 只接受完整 `WS.<数字>.<数字>`，其它一律返回 `null` 且**不抛异常**；`atLeast` 解析失败返回 `false`（无法识别即不支持）。
- 必须按数字比较：`WS.2.05` 及以后都继承 2.04 能力，等值匹配会让新固件丢掉自定义键与解速入口。次版本不要求补零（`WS.2.4` 等价 `WS.2.04`），主版本优先。
- 不接受 `null`、空串、`2.33`、`WS.2`、`WS.2.`、小写 `ws.2.33`、带空白或整段回执（`AE5I WS.2.33`）。
- 回执按**行**读（读到换行结束，有 `MAX_REPLY_LENGTH` 上限，读完仍要求连接结束），版本号用正则从回执里提取，不用固定下标截取——否则 `WS.2.100` 会被截断。原车按键回执不绑版本。

代码分层：

| 位置 | 职责 |
| --- | --- |
| `webnext/.../MeterDisplayWire.java` | 版本解析与能力判据唯一来源；表显/速度卡/自定义键/原车按键/音效/电池回执 |
| `webnext/.../AndroidDeviceHostPort.kt` | 主机侧读写，直接用 `supportsCards`/`supportsKey`，不重复判版本 |
| `webnext/.../CouiAe5iMeterControls.kt` | AE5i 仪表控制页：能力入口、动作码选项、音效 |
| `composeApp/.../ui/AndroidDeviceMeterControls.kt` | 共享页等价实现 `meterVersionAtLeast(v, major, minor)`，规则必须与 Java 侧一致 |
| `composeApp/.../ui/VehicleSettingsPage.kt` | 写 `142` 前按 `atLeast(version, 2, 4)` 决定是否先切回原车按键 |

新增版本相关能力：先登记引入版本，再改 `atLeast` 阈值，同步共享页等价实现与 `test/MeterDisplayWireContract.java`。

## 孪生仪表

功率圆环、全屏 Boost 与融合测速属于"孪生仪表"数据层，入口按车型与固件能力显示：

| 位置 | 职责 |
| --- | --- |
| `composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugePages.kt` | 共享仪表页与设置页 |
| `composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugePages.kt` + `composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/DeviceHostPort.kt` | 仪表会话、生命周期与连接能力 |
| `composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugePages.kt` + `AndroidDeviceGaugeBoost.kt` + `AndroidDeviceGaugeFormula.kt` | 仪表展示策略、Boost 与圆环公式 |
| `composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugePages.kt` | GPS 测速与 IMU 融合页面接线 |

原则：观测缺失保持未知（不补 0），功率由同帧有效电压与电流派生，重启/切账号后重新建立证据；具体门控以 `CouiGaugePolicy`/机型判据为准，不从"页面能打开"推导实车可用。

孪生仪表页面默认阻止系统自动息屏：仅在该页处于前台且应用活跃时生效，离开页面、退到后台或会话关闭时恢复进入前保存的屏幕策略。Android 使用当前 Compose View 的 `keepScreenOn`；iOS 使用 `UIApplication.idleTimerDisabled`；两端均不申请唤醒锁。

## 固件检查与订阅

进入或返回「固件更新」不自动检查。首次显示「尚未检查」，底部悬浮栏的「检查更新」同步官方清单和所有启用的订阅。检查结果直接体现在列表和空状态中，不弹出消息。返回页面时只复用本次会话中同一账号与车辆的官方数据，订阅清单按车型和地址缓存。官方仪表信息的当前版本只用于更新比对。固件中心和刷写页不显示当前仪表版本，保留固件包和目标版本。官方 Tab 合并仪表任务、官方内容包和原厂存档。优先按 SHA-256 去重，缺少摘要时按当前车型、规范化版本、文件名和精确字节数匹配。相同包优先使用有效的官方地址，并保留存档镜像。版本相同而摘要不同的包分别展示。原厂存档在官方接口失败时仍可展示。

内置原厂存档按当前车辆的 `vehicleType` 精确匹配，忽略空格和大小写。AE3 系列的 T507 存档为 `SW.1.03.91`，AE4 Max MY25 为 `SW.1.00.65`，AE5 系列为 `SW.1.01.15`。没有匹配存档的车型仍可查询官方接口和选择本地文件。清单标记 `localOnly: true` 的包只供下载和校验，与官方结果合并后也保留此限制。

内置[原厂清单](https://cdn.jsdelivr.net/gh/wintsa123/zeeho-firmware@gh-pages/docs/subscriptions/stock.json)和 [WS 清单](https://cdn.jsdelivr.net/gh/wintsa123/zeeho-firmware@gh-pages/docs/subscriptions/ws.json)由 jsDelivr 分发，固件文件仍走 Cloudflare。旧版 Pages 清单地址在读取和保存时自动转换，保留标签、停用和退订状态。更新清单后请刷新 jsDelivr 缓存，核对版本和 SHA-256。

齿轮进入订阅源管理。初次使用时默认启用 WS 固件订阅，删除后可通过原 URL 手动加回。点击「编辑订阅」可以修改原来的 HTTPS 地址和标签名称，保留位置和启用状态。保存后立即写入本机，启用的订阅更换地址时重新加载清单。名称留空时自动使用清单名称，首次加载前显示域名。加载失败时可返回固件更新页点「检查更新」重试。清单地址使用 HTTPS，最多保存 8 个源。清单上限 256 KiB、100 条，包上限 512 MiB。请求不携带账号或车辆标识，固件的重定向逐跳验证 HTTPS。清单示例使用合成值。

~~~json
{
  "name": "示例来源",
  "packages": [
    {
      "models": ["AE5", "AE5I", "AE5IPRO"],
      "version": "SW.1.01.15",
      "name": "dash.bin",
      "size": 128,
      "url": "https://example.org/dash.bin",
      "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
      "notes": "更新说明",
      "testStatus": "测试状态"
    }
  ]
}
~~~

固件按数字版本排序。当前版本已知、且前缀相同才标记新版本、当前版本或历史版本。下载可取消，切换 Tab 继续下载。订阅包同时核对长度和 SHA-256。官方包缺少 SHA-256 时按精确长度校验，Android 交接后还执行原有包结构校验。校验后的 App 私有文件进入刷写页，需连接仪表后手动确认。自有车辆可通过底部悬浮栏的「本地固件刷写」选择文件。下载和刷写共用横向进度条，传输开始后自动定位到页首。仅在已知进度时显示一个百分比，等待仪表响应时只显示阶段。

## OTA 使用范围

- 手机 OTA 与离线整包推送面向全部自有车辆。车型缺失也可操作，共享车辆与演示车辆不可刷写。手机 OTA 发送当前车辆的实际车型字段。
- 根据包内容区分格式。GEMINI 整包校验通过后可以推送，T507 原厂包仅供本地校验。请自行核对仪表与固件是否匹配。
- 固件下载来源和仪表显示、按键等专属控制仍按相应车型提供。

## 第三方 WS 固件与蓝牙传输

在首页左上角将当前车辆设为「第三方 · WS」后，打开固件刷写页可切换 Wi-Fi 和蓝牙。每次进入默认选 Wi-Fi。模式按首页的 VIN 摘要保存，切换账号或车辆会关闭上一次的连接并清除选择。普通 iOS 应用没有通用 RFCOMM 能力，蓝牙页会说明限制。兼容性由仪表握手和实际固件布局共同判断，云端车型名称不参与判断。

Android 在用户点「读取已配对设备」后按需申请蓝牙连接权限，仅列出已配对且非纯 BLE 的设备。名单中的名称与地址尾号用于人工核对，操作引用仅在本次会话有效。选择仪表、选择固件并在手机上确认传输后自动刷写，系统才建立安全 RFCOMM 连接。已配对列表只用来选择设备。Next 依赖系统安全 RFCOMM 连接，发送和安装前不再查询配对状态。WS.2.90 起仪表也不再查询配对列表，仍要求同一连接完成传输和安装请求。应用不自动扫描、配对或改用 Wi-Fi。发送期间页面保持亮屏，退出、退后台、切换账号或车辆时取消本机传输。

### AE5i WS.2.89 经典蓝牙 OTA 接口 v1

车机开机时注册蓝牙串口服务 SPP，手机通过 SDP 发现 UUID `00001101-0000-1000-8000-00805f9b34fb` 对应的通道。此服务不占用 TCP 端口，无需连接 Wi-Fi 或进入 OTA Update。首次安装 WS.2.89 仍需原有通道。请在停车挂 P 挡、零速、电量至少 20% 时操作。

`MeterBluetoothOtaWire.java` 每次连接发送一个包。控制行使用 ASCII，以单个 LF 字节 0x0A 结束，每行含 LF 最长 128 字节。分片边界不代表消息边界。所有长度与偏移以字节计。

1. Android 复核 `MeterPackVerify` 和固定布局。外层文件可为 BIN 或项目支持的单包 ZIP。只发内层完整的 128094208 字节 GEMINI BIN。包头偏移 64 长度 64 为 `SW.1.01.15` 并补零，偏移 1024 为 `Gemini_ISP_image`，偏移 126422016 的版本和机型须为 `SW.1.01.15` 与 `AE5I`。
2. 连接限时 15 秒。手机发送 `WSOTA1\n`，10 秒内等待 `WSOTA1 READY AE5I WS.2.89 128094208\n`。机型与长度需匹配，已装版本按数字比较至少为 WS.2.89。收到其他内容时不发包体。
3. 手机分次写入最多 4096 字节，不附文件名、额外长度、换行或结束符。每写满 262144 字节，若未到文件末尾则刷新输出并等待 `WSOTA1 ACK <十进制累计字节数>\n`。必须与已发总量严格一致。车机等待数据超时为 20 秒，手机每块写入和每次应答各限 30 秒。
4. 488 次 ACK 后，末块 167936 字节只等 `WSOTA1 RECEIVED <64 位小写 SHA-256>\n`。手机核对发送的整包摘要，任何不一致立即停止。传输摘要仅证明字节一致，发送前务必确认固件来源和目标仪表。
5. 再次核对账号、车辆属主、前台会话、WS 设置、已确认的文件和目标设备。通过后立即在同一连接发一次 `WSOTA1 INSTALL <相同摘要>\n`，最多等待 60 秒。只有 `WSOTA1 INSTALLING <相同摘要>\n` 表示仪表已接受请求并即将调用原厂刷写函数。全程无需操作仪表按键，安装结果以重启后版本为准。
6. 发送安装指令前收到 `WSOTA1 ERROR <原因码>\n`、超时、断开、错序或摘要不一致均不触发安装。开始写入指令后若缺少正确回执，提示结果未知，保持供电并核实仪表和重启后版本。无断点续传、自动重传或自动重发安装指令。

## Wi-Fi OTA 刷写行为

- 固定「传完触发刷写」（`flash=true`）：`MeterPushSettings` 偏好、"仅推包/传完刷写"开关已删除。`ota_settings` 路由用于订阅源管理。
- 仍保留一次不可逆确认（`cmota_confirm_flash`）：点按钮先确认再传输，这是唯一人工确认，不要因为"默认刷写"而删。
- `body done` 只表示手机写完包体。连接建立后由后台读取线程持续接收仪表回包（`MeterPackPusher.Receiver`）。大小帧（大小恰好 3 位时补换行）和文件名各写出后等待 1 秒，正文按 256 KiB 分块写出。随后进行动态排空落盘：至少等待 3 秒，且连续 2 秒未再收到仪表回包（任意字节，含 ASCII ACK 和 `82 86 96`）才允许发送 `OTA`；排空期间断线、读取异常，或持续回包超过 25 秒均中止，不发送 `OTA`。排空完成后复核会话与路由，在原连接发送 `OTA`。首次写出并刷新后记录 `→ OTA`，仅上报一次 100% 传输进度。
- Android 离线整包每次发送指令后观察 2 秒。仅在原连接持续静默、会话和路由仍有效时补发指令，最多补发两次。日志以 `→ OTA; attempt=2` 和 `→ OTA; attempt=3` 记录。收到任意数据、读写异常、断线、取消或会话失效均停止补发。不会重连或重传固件，手机 OTA 与 iOS 维持原协议。
- 此通道没有已核实的安装确认帧。仪表可能已经开始刷写但没有回包，收到数据也可能是错误响应。请保持供电、查看仪表提示并在重启后核对版本，勿因应用未收到确认就重新推送。
- Android 共享页运行日志有相对毫秒数，自动显示最新一行，"复制日志"可复制最近 200 条；应用日志里搜「仪表固件推送」或 `source:meter-pack-push`，按运行号区分。只记录阶段、连接方式、耗时、字节数与有限错误类型，不保存响应原文、固件内容或 Wi-Fi 名称。
- `trigger write begin` = 准备写指令，`→ OTA` = 本地写出并刷新；停在 `stage=trigger` 时无法确定仪表是否接收，勿直接重推。停在 `stage=drain` 表示排空阶段断线、读异常或持续回包超过 25 秒而中止，未发送 `OTA`。排空日志形如 `drain complete; acks=…; received=…; waitedMs=…`。`observation ended; received=0` 表示三次请求后仍未收到响应。

## Wi-Fi OTA 整包与连接

- Android 的 GEMINI 整包接受 80–143 MiB。分区表须有 19 项。升级脚本按实际分区偏移和长度逐块核对读取范围、校验长度及 MD5，每个非空分区须完整覆盖。FLASH_DRIVER 和 GD32_APP 分别整段读取，由分区表校验摘要。AE4 Max MY25 原包有 71 个分块校验点，AE5 原包有 74 个，校验点数量随分块方式变化。
- Android 在选包和推送前都会校验。分块存在缺口、重复、越界或摘要不符时禁止推送。订阅包还须通过下载长度和 SHA-256 校验。iOS 对订阅存档执行下载校验，并遵循仅供本地校验标记。
- 手机 OTA 走 `MeterOtaWire`（TCP 10950）；离线整包走 `MeterPackPusher.java`。Android 侧连接：系统 WLAN 已连接就不必再扫 Wi-Fi Direct；OTA 页可把未通过互联网验证的非标准热点列为候选，优先同子网唯一 DHCP/网关，两者都缺时只给子网第一个主机地址；地址冲突、VPN 或路由有歧义不尝试连接，不按 `CF` 字样放行、不扫网段与端口。
- 唯一已识别的仪表热点优先于未验证的候选网络。已识别热点的离线整包刷写不要求 10950 版本回执。网络、手机和仪表地址不变时，系统临时隐藏热点名称不会中断传输。
- 只有用户确认热点归属后才能单独点「核对仪表连接」读取版本，界面只提示仪表是否响应；非标准热点必须先读到有效手机 OTA 版本回执，刷写后还要在同一路由复核版本。切网络、退后台或切换账号/车辆后重读。版本回执不证明硬件型号或固件兼容。

## 文案口径

Wi-Fi 危险功能横幅只写**方法与注意事项**：进入仪表升级模式（先按住 DOWN，再按住 SET/Enter 约 10 秒，直到屏幕显示 OTA Update；反序进入 BT960）、连接方式、电量/充电/Ready 条件、不可逆、包来源。不再出现限定机型平台、具体固件版本、离线升级端口号与"仅支持 xxx 平台"一类表述。「开始刷写」默认使用离线整包，原厂包还可选择「手机 OTA（原厂包）」。

## 边界与坑

- 本页结论只到源码与离线契约：合成回执不等于真实仪表固件行为，`WS.2.33` 的默认按键与提示音未做实物验收，AE4 实车 OTA 未验证。
- 刷写中锁屏或切后台会取消并释放；切换账号、车辆或网络会使原确认失效。
- 不要在共享页与 Android 页各写一套版本比较；两处规则必须一致。
- 把"发出 OTA 指令"写成"刷写成功"是最常见的错误描述。

## 验证方式

```bash
node test/coui-meter-display-wire-contract.mjs     # javac/java 直接编译生产 MeterDisplayWire
node test/coui-meter-version-kotlin-parity.mjs     # 共享页 meterVersionAtLeast 真值表
node test/coui-meter-ota-policy-contract.mjs        # Wi-Fi 路由、第三方 WS 切换与双语文案
node test/coui-meter-pack-profile-contract.mjs      # 尺寸区间与 WSOTA1 合成整包、回执及中断
node test/coui-meter-pack-pusher-contract.mjs       # 假连接核对补发、断线、路由失效与进度上报
node test/coui-detail-presentation-contract.mjs     # OTA 页接线、路由、包校验
node test/coui-gauge-contract.mjs                   # 仪表会话与页面
```

Linux 上跑这些需要 `JAVA_HOME`（JDK 21）、`GRADLE_USER_HOME`（含 Gson/Kotlin 缓存）、`NATIVE_ANDROID_JAR`（`android-37.0/android.jar`）与 `LANG=C.UTF-8`。
