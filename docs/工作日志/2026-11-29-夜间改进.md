# 夜间改进记录 · 2026-11-29

## 工作范围

- 用户授权在独立工作树中自主改进项目，持续至北京时间次日早晨；本轮按当前持续目标于 2026-11-29 09:00 交接。
- 不修改旧 dashboard，不提交、不推送、不发布、不递增版本，不使用真实账号或触发车辆操作。
- 初始工作树大量文件显示修改；`git diff --stat --ignore-space-at-eol` 为空，确认当时没有忽略行尾空白后可见的内容差异。保留初始换行状态，不做全局格式化或清理。
- 仅将可复现且能说明影响的问题列为修复项；离线替身和合成数据验证不代表实车、真实账号或厂商系统验收。

## 进度

### 02:37 · 基线和并行审查

- 已阅读项目 AGENTS.md、README、仓库固定版本 COUI 技能；按现有依赖与结构工作，不升级依赖。
- 启动三条只读审查：异步账号/车辆身份隔离、导入导出文件边界、native-shared 算法与协议。
- Node.js v24.21.0 可用；JDK 未加入 shell PATH，已有测试可通过项目约定的 JDK 绝对路径执行。

### 02:43 · 确定性回归与修复

- 已确认账号/车辆切走再切回的迟到投影窗口；由身份审查代理在限定文件范围内补充确定性复现并修复。
- 音频市场连接清理与下架名单读取已修复：下载成功、拒绝、超限、转码及异常路径统一断开连接；下架名单仅接受 HTTP 200，禁跳转且限制 512 KiB，失败继续隐藏目录。新增离线 HTTP 回归在旧代码上命中目标缺陷，修复后 43 项检查通过。
- README 移除过期的源码版本数字，保留以应用内更新清单判断可下载版本的说明；未改版本源或发布状态。
- Android Debug 基线输出 `BUILD SUCCESSFUL`（5 分 25 秒，41 tasks）；外层任务被常驻 Gradle daemon 挂住。确认无活动 WrapperMain 后停止该任务，待整合改动以 `--no-daemon` 重新验证，不将终止状态冒充正常退出。

### 02:53 · 身份隔离与文件读取边界

- 账号/车辆/属主凭据 ABA 修复已复核：Repository 在当前 frame 的 mutex 内捕获 state 与 NativeStore Session，IO 内不再获取新 Session。保留 StatusFeed 原有锁内提交校验。真实旧 Feed 在相同合成时序下失败，修复后 5 个投影场景与现有账号/鉴权/限速回归通过。
- 地图地址 JSON 改为 512 KiB 硬上限，拒绝超大 Content-Length、未知长度超限流与跳转；流和连接仍完整清理。旧实现确定性失败，修复后缓存/地图几何/队列及响应边界全部通过；同时修复既有测试入口在 CRLF 检出中提取过多源码的问题。
- 正在补充两条独立复现与最小修复：消息列表迟到后越过切号发通知；本地录音在限额检查前全量读入。没有扩展录音 UI 或更改录音时长策略。

### 03:03 · 通知竞态与共享库边界

- 消息拉取保留在身份锁外；通知提交、去重记账和已提醒水位在同一账号身份锁内校验 token/epoch。仅换车仍可处理当前账号消息。原版 19 场景中 13 失败，修复后主代理独立重跑 19 通过。
- 共享 BatteryHistory 在 revision 达到 Long.MAX_VALUE 时于任何裁剪/追加/清空前拒绝，保留原状态与可恢复快照；对有限大数改用避免中间溢出的积分与舍入，超出整数范围的峰值保留未知。新增 5 项边界回归在原版中 4 失败，修复后完整 JVM 测试 16 通过。该 facade 不属于当前 Android 的磁盘账本，不夸大为现行安卓电池算法变化。
- 录音读取生产源已冻结：开流前拒绝非普通文件和超限长度，开流后复用既有 takeBoundedBytes 硬上限，保留格式/时长校验与调用方文件。专用回归正在收尾。
- 已启动整合 Debug、Release（含 R8）离线构建，使用 --no-daemon；构建成功与正常退出均须最终核实。

### 03:07 · 录音读取独立回归

- 主代理独立重跑录音读取契约，7 组 PASS。对 8 MiB 合成文件，原版在真实 IO 线程的限定测量区间分配 8,388,640 字节，修复后该区间为 0；不将其表述为整个协程零开销。
- 覆盖 200000 字节准确边界、200001/未知/谎报长度、无穷流最多读取 200001 字节、异常时关闭与 suppressed 错误、既有魔数和时长校验、metadata 释放与传入文件保留。
- 长录音与被拒绝后的缓存文件仍可能占用磁盘，本轮不删除调用方文件；真实 MediaRecorder/metadata 设备行为尚未验证。

### 03:11 · 整合构建与兼容性复核

- 第一轮 Debug/Release 整合构建正常退出 0：5 分 5 秒、92 tasks，含 R8 和 release lint。Release 为 unsigned 测试产物，不是发布包，未提升版本。
- 复核发现本轮数值防溢出的换序会改变普通半分舍入，例如 4740 W × 300000 ms 从 0.40 变为 0.39 kWh。新增第 6 项边界测试真实复现后，改为有限结果保留旧计算顺序，仅中间溢出时采用安全公式；完整 JVM 测试现为 17 项通过。已启动包含此修正的双版本重建。
- 只读 root 协议审查与现有离线契约通过：98 断言及重启变体，未发现可证明的新握手问题；这不是实机 root 授权/保活验收。旧保活 zip 仅在 debug，正式检查明确排除该材料，未将其移入正式 source set。
- 源码材料检查通过：扫描 812 个源码文本、888 个候选文件。

### 03:15 首轮整合完成

- 包含舍入兼容修正的第二轮 Debug/Release 重建正常退出 0：3 分 16 秒、92 tasks。Release 材料扫描通过，包名/名称与非调试标志符合检查，未包含隔离探针和受限材料。版本保持 0.7.0（28），unsigned APK 仅用于本地编译/R8 检查。
- 运行时整合回归再次通过 23 场景、65 检查。共享数学修正已由独立只读审查复核，未发现明确反例；实际通过证据仍以主代理的 17 项 JVM 结果为准。
- 下一轮仅处理有证据的小范围问题：地图图片读取/像素解码边界，以及地图/行程会话隔离与存储失败审查。图片修复已委派，尚未完成，不计入以上已通过构建。

### 03:22 · 账号存储失败恢复

- 新增真实 Storage.load 与 Repository.initialize 场景：损坏 JSON、未知文件版本，以及首次安装没有账号文件的对照。旧实现确定性把既有账号池写成空列表并注销原生会话。
- 修复仅移除异常分支的空状态投影，保留原文件、既有账号池与原生会话；错误提示和禁止导出空备份的保护继续生效。主代理独立重跑 16 生产场景、164 断言通过。
- 此后仍需包含该修复及待完成地图改动的 Android 重建；不将 03:15 的 APK 当作最新源码产物。

### 03:30 · 地图与行程代次隔离

- 两个页面的既有身份列表仅补入 accountEpoch、vehicleEpoch，保留属主/当前账号凭据与显示授权判断。原版在真实 MutableStateFlow 合流时漏掉 A→B→A，新测试 20 断言失败；修复与去除 epoch 的敏感性对照均已核实。
- 主代理审阅最终冻结测试并独立重跑通过：18 组 helper/真实 StateFlow 时序和字段检查；Compose remember/effect 的影响仅依据源码接线推导，未做设备 UI 验收。实施代理另跑既有 map-login-ui 与 ride-detail 契约通过。
- 账号迁移 29 项契约独立通过。共享库 README 同步纠正“最多 12 场”的过时说明，按实际源码写明 31 天保留与每场曲线 600 点；不改变账本保留算法。

### 03:37 · 地图图片读取与解码边界

- 图片请求禁止重定向，编码体最多 4 MiB；未知或虚报长度只额外探测 1 字节，先检查精确预期尺寸再分配像素。普通瓦片 256、双密度静态瓦片 512；静态请求继续按合法尺寸 clamp 后 scale=2，最大边长 2048。
- 主代理审阅最终源码、runner 与全部新测试后独立运行通过：原有 6 组地图/缓存/地址 JSON 检查，以及 41 项图片边界。覆盖超大 header、chunked/虚报长度、超大像素、最终尺寸不符回收、配置/读取/关闭异常、取消和暗色拷贝归属。
- 原版 37 项中有 25 项失败；合成十亿边长没有实际分配巨型位图。上述证据仅验证生产控制流和合成 codec 边界，不是 Android 编解码器或真实地图服务验收。最终 Android 重建仍待其余源码修复冻结。

### 03:40 · 壁纸发布图片边界

- 仅替换既有 wallPublishImages 内部实现：HTTP 200、禁止重定向、24 MiB 编码上限、先验证 32M 像素 Long 乘积，再解码；直接在合法目标画布上居中 cover 绘制，避免极端长宽比产生巨型缩放中间图。
- 保留目标尺寸、JPEG 92、4 MiB 输出门槛和双图失败即拒绝。连接、输入流、源图与目标图在成功/失败路径释放。
- 主代理已审阅最终函数与完整离线 fixture，并独立运行 47 项通过。实施代理另跑既有 wallpaper parity（31/69/411/7/8）与 publish-cancellation（90）通过；实际 Android codec、真实服务和设备尚未验证。

### 03:41 · 独立工作树任务测试入口

- 实测即使 ANDROID_HOME 已指向有效 SDK，旧 runner 仍无条件读取被忽略的 local.properties 并以 ENOENT 退出。只修改 SDK 配置的惰性读取与缺失诊断，保留原行尾。
- 修复后显式 SDK 环境运行通过：任务页、真实 TaskService 完成 Android 37 / Compose / COUI 2.1.0 定向编译，26 项生产执行链断言通过；未创建或复制本机配置文件。该正常回归不等于新增队列 ABA 问题已修复。

### 03:57 · 前台任务队列与后台选择

- 前台签到、领奖、一键执行在等待全局互斥前捕获账号身份与代次；单项执行在排队、读取及发布日限额门前复核原身份。原版 11 组错误归属执行可到达合成接口；仅换车辆的两个对照保持有效。
- 任务页记忆状态、确认弹窗、运行 Job、effects 和现有异步结果判断补入 accountEpoch。以原生产判断表达式和真实 StateFlow 确定性复现仅观察 A1/A2 仍接纳旧结果，修复后与执行链合计 54 条断言通过；页面代码完成定向 Android/Compose/COUI 编译，未作设备 UI 验收。
- 后台初始账号选择复用一次池读取的参与者与退出标志，读取失败、坏结构和明确 noSign 不再回退执行；保留缺失池、合法空池及未列出的旧会话兼容路径。主代理独立运行完整生产选择/Control/Runner 的 44 场景通过，业务 API 为计数替身。
- 已选中的旧兼容 Control 在中途关闭参与或池损坏后的再校验仍在限定范围内补证，尚不计入完成；等待该生产代码冻结后进行最新 Android 双版本构建与材料检查。

## 验证证据

| 时间 | 命令 | 实际结果 | 边界 |
|---|---|---|---|
| 02:36 | `node tools/test-coui-battery-algorithms.mjs` | 29 项通过，0 失败 | 纯内存合成电池采样 |
| 02:36 | `node test/run-coui-runtime-regressions.mjs` | 23 场景、65 检查通过 | 生产 Java；Android 与外部 I/O 替身 |
| 02:45 | `node test/coui-audio-market-http-contract.mjs` | 43 检查通过；旧实现失败复现 | 生产网络辅助代码；合成 HTTPS 与编解码边界 |
| 02:48 | `node test/coui-native-feed-identity-contract.mjs` | 5 投影场景、2 条 Repository wiring 断言通过；旧实现 ABA 失败 | 真实 Feed；合成会话、受控单 IO worker |
| 02:48 | `node test/coui-account-name-contract.mjs` | 14 场景、142 断言通过 | 生产 Repository，离线边界替身 |
| 02:48 | `node test/coui-auth-performance-contract.mjs` | 17 场景、61 断言；另 7 请求稳定性检查通过 | 生产 Repository/API，合成请求 |
| 02:48 | `node test/coui-home-speed-limit-contract.mjs` | 24 场景、271 断言；另 6 源码契约通过 | 离线确认/身份/车辆操作替身 |
| 02:52 | `node test/coui-map-cache-contract.mjs` | 地图几何、惯性、队列、源路由、缓存、HTTP 上限通过 | 实际地图读取源码；合成 HTTPS、图片、身份 |
| 03:00 | `node test/coui-notification-identity-contract.mjs` | 19 场景通过，0 失败；原版 13 失败 | 完整生产 MessageNotifier/StatusFeed；合成通知、账号与网络边界 |
| 03:00 | native-shared `./gradlew jvmTest --offline --no-daemon --console=plain` | 16 测试通过，0 失败；新增边界原版 4/5 失败 | 真实共享源码 JVM 构建；合成采样、无 Android/车辆/Apple SDK |
| 03:06 | `node test/coui-media-transfer-reader-contract.mjs` | 7 组通过，0 失败；原版有确定性内存分配失败 | 完整生产 reader/magic，JVM 与 Android metadata 替身；合成临时文件 |
| 03:08 | app-shell `./gradlew :webnext:assembleDebug :webnext:assembleRelease --offline --no-daemon --console=plain` | 第一轮成功，exit 0，5m05s；后续舍入重建见 03:15 记录 | unsigned Release；不代表签名发布/设备验收 |
| 03:11 | native-shared `./gradlew jvmTest --offline --no-daemon --console=plain` | 新增普通舍入反例先失败；修正后完整 17 测试通过 | 真实 JVM 源码；保留普通数值计算顺序 |
| 03:10 | `node test/coui-root-supervisor-contract.mjs`（只读审查代理） | 98 断言及重启变体通过，无 proven issue | 生产协议/daemon/listener 与 shell quoting；Android/命令边界替身 |
| 03:11 | `node tools/release-inspect.mjs` | 812 文本、888 候选文件检查通过 | 只读源码材料检查，不联网/签名/发布 |
| 03:15 | app-shell 双版本 `assembleDebug assembleRelease --offline --no-daemon` | 第二轮成功，exit 0，3m16s，92 tasks | 包含普通舍入兼容修正；unsigned Release |
| 03:15 | `node tools/release-inspect.mjs` 检查第二轮 unsigned Release | 包名/名称、组件、材料、非调试标志检查通过；4,464,214 B、278 项 | 本地 APK 静态检查；不是签名发布或真实设备验收 |
| 03:15 | `node test/run-coui-runtime-regressions.mjs` | 整合后 23 场景、65 检查再次通过 | 生产 Java；Android 与外部 I/O 替身 |
| 03:22 | `node test/coui-account-name-contract.mjs` | 16 场景、164 断言通过；旧实现损坏 JSON 初始化实测清空账号池 | 真实账号存储与 Repository；合成临时文件，含错误版本/首装对照 |
| 03:25 | `node test/coui-migration-contract.mjs` | 29 契约通过 | 生产迁移/事务与临时合成文件；无真实旧包/root/账号 |
| 03:30 | `node test/coui-map-session-identity-contract.mjs` | 最终冻结版 18 组通过；原版及去 epoch 对照各 20 断言失败 | 实际 helper、真实 CouiModels/StateFlow；UI 行为只作接线推导 |
| 03:37 | `node test/coui-map-cache-contract.mjs` | 冻结版独立复测：原有 6 组及图片 41 项通过，0 失败 | 生产请求/reader；HTTPS、Options、Bitmap 合成替身，无实际像素/网络 |
| 03:40 | `node test/coui-wallpaper-image-bounds-contract.mjs` | 冻结版 47 项独立复测通过，0 失败；原版真实函数有资源/大图失败 | 实际函数、canvas policy 与有界 reader；合成 HTTPS/Graphics，无实际像素/网络 |
| 03:41 | `ANDROID_HOME=... node test/coui-tasks-polish-contract.mjs` | 无 local.properties 条件下定向编译及 26 项断言通过；旧 runner 确定性 ENOENT | 真实 TaskService/Single/UI 编译，合成业务与 Android 边界；非设备 UI 验收 |
| 03:55 | `node test/coui-account-pool-selection-contract.mjs` | 冻结版 44 场景独立通过，0 失败；原版 40 场景中 20 失败 | 生产 AccountPool/Job.controls/完整 Runner；合成 Android、存储与 API 计数 |
| 03:56 | `ANDROID_HOME=... node test/coui-tasks-polish-contract.mjs` | 14 组身份时序全部通过，合计 54 执行链断言；含原版 UI 合流失败复现 | 真实生产执行器与页面表达式、真实 StateFlow；UI 仅编译和接线验证 |

## 2026-11-29 上午独立复核与最终验证

本轮按用户要求评价并验证整个未提交工作树，不再按夜间时间窗口继续扩展功能。三个独立只读审查分别覆盖身份/通知/后台任务、图片/音频资源和前台任务协程；主代理复核证据、实施限定修复并独立运行回归。

### 复核中追加修复的三个问题

1. **任务页把昵称更新误判为旧会话**：记住的账号对象与当前对象做完整相等比较，正常补全 name / confirmedName 也会使后续动作和 busy 清理失效。先用真实生产账号模型复现，再改为同凭据身份比较并保留 accountEpoch / demo 检查。补充两例身份判断和六例 IO 结果发布对照，最终任务契约 **109 项断言通过**。原先简化的三字段账号替身未覆盖此问题，已改为提取真实模型与身份策略。
2. **正常私有账号可能覆盖损坏账号池**：启动同步把坏 JSON 当作缺失文档，可能重建默认参与记录，绕过后台的损坏状态拒绝策略。现在使用单次 PanelStore.readState，只有明确缺失才按空文档处理；不可读、错误版本或错误结构在任何账号池/原生会话写入前失败，并保留可见同步错误。十种坏状态及缺失、合法空池、明确 noSign、字符串版本等兼容对照通过，账号仓库最终 **18 场景 / 294 断言**。正常私有快照允许已有的规范化保存，验证的是账号数据保留而非无关字节相等。
3. **解码图片在取消交接时未及时回收**：旧实现可能在生成 Bitmap 后、交付调用方前取消，留下等待 GC 的像素内存。先得到真实生产加载链的取消反例（初轮 46 通过 / 10 失败），再补齐 resume 取消回收和两层 IO 交接的所有权 finally。最终图片契约 **63 通过 / 0 失败**，含新增 22 例；正常交付后的缓存图片不会因随后取消被回收。结论仅覆盖加载函数交接，不覆盖调用方取得图片后的任意后续批处理。

### 最终相关回归

09:47–09:52 并行的两条验证通道合计 **19 个脚本全部 exit 0**；追加修复后对受影响脚本再次独立执行，以下采用最新结果。各脚本内“场景”“断言”“检查”口径不同，不相加为统一测试总数。

| 范围 | 最新结果 | 验证层级 |
| --- | --- | --- |
| 前台任务执行、结果发布、页面取消 | 109 断言通过 | 两个页面/实际 Service 编译，真实协程及生产函数体提取；无 Compose Snackbar 运行时 |
| 账号池选择、退出参与与后续发送前检查 | 62 例通过 | 实际 AccountPool、Job.controls、完整 Runner；合成存储/Android/API |
| 账号初始化、损坏池保护与档案存储 | 18 场景 / 294 断言通过 | 实际 Repository/Storage；合成临时私有文件 |
| 登录验证及请求稳定性 | 17 场景 / 61 断言，另 7 项 HTTP/刷新稳定性通过 | 实际 Repository/HTTP；合成时序与连接 |
| 爱车控制身份和确认 | 24 场景 / 271 断言通过 | 实际生产仓库；无实车请求 |
| Feed 与通知身份 | Feed 5 场景及接线、通知 19 例通过 | 实际生产代码；合成 Android/I/O |
| 运行时与迁移 | 23 场景 / 65 检查、迁移 29 契约通过 | 实际 Java/事务；无旧包/root/真实账号 |
| 地图请求、队列、缓存、图片取消 | 原有 6 组及图片 63 例通过 | 实际 Kotlin、真实协程；HTTPS/Bitmap 元数据替身 |
| 地图/行程会话、登录 UI 接线 | 18 组会话测试及既有登录/行程契约通过 | 真实模型/StateFlow；UI 只作源码接线验证 |
| 壁纸输入与既有功能 | 图片边界 47；native 31；Kotlin 69；几何 411；UI 7；诊断接线 8；取消 90，均通过 | 实际函数/几何/协程；合成 HTTPS/Graphics |
| 音频市场与本地录音 | HTTP 43 检查、本地 reader 7 组通过 | 实际 reader/inspectFile；合成连接和临时文件 |
| 电池算法与共享模块 | 电池算法 29 项；共享 JVM 17 测试，均通过 | 合成算法输入；共享库强制 rerun-tasks，5/5 任务执行 |

共享 JVM 的 17 测试包括边界 6、核心 6、JVM 5，0 跳过/失败/错误；使用离线 --no-daemon --rerun-tasks 从源码执行，避免把 UP-TO-DATE 当作新执行。保留普通功率的旧舍入顺序，并覆盖 Long.MAX_VALUE 版本保护及极大有限功率。

### 构建、材料与评价

- 10:08 最终 Debug / Release / R8 构建正常 exit 0：BUILD SUCCESSFUL in 7m 5s，92 tasks（22 executed / 70 up-to-date），包含本节三处追加修复。Release APK 随后检查 exit 0：包名 io.github.lswlc33.zeehocoui，版本 0.7.0 / 28，4,464,214 B、278 项，组件、非调试标志与禁止材料检查通过；03:15 旧产物不作为本轮最终验收。
- 最终产物 SHA-256：Release `71f6e0e76f3fc115e8dbbbb0292d275d9ae6d14fe46ad129f5e44d0f9a5b90a8`；Debug `3c81fdd68a314bde229be8f1f51b536931f3662c5bad4741bd4f67eb62d4d37f`（26,035,782 B）。均由最终构建后的文件元数据工具实际计算。
- 冻结源码材料扫描通过：820 文本、896 候选文件；content diff 的 CRLF 兼容 whitespace 检查通过。版本仍为 0.7.0 / 28，未更改依赖或签名配置。
- 评价：这些修改对账号切换、用户退出参与、损坏存储及图片/音频资源边界有明确价值，多数关键问题具有旧实现失败、修正后通过的证据；但修改跨模块、测试替身较多，不能据此宣称无回归或可直接发布。后续可按身份隔离、资源边界、共享算法拆分审查和提交；本轮未提交。
- 保留事项：任务页三处 CoroutineScope.launch(Job) 仍有弃用警告。当前父任务/页面释放取消已动态验证，但未来协程库升级前应迁移；本轮不以隐藏警告方式处理。
- 未验证：Android 原生图片解码/滤镜、设备 Compose 交互、真实服务图片兼容性、真实账号、root/旧包、厂商后台与实车。本轮 Release 为 unsigned 验证产物，仅证明编译/R8，不代表签名发布。损坏账号池采取保留并报错，不自动清空或重建。

## 2026-11-29 主线集成

- 用户在完成评价与最终验证后授权合入本地主线；未授权推送、发布或升版本。
- 修复提交：`c2248df4c5aec12fddfdade77b7f010dc6ba0f1e`，47 文件，3,537 行新增 / 215 行删除。暂存时按原提交的行尾保存，未将工作区原有的整文件行尾差异带入提交。
- 集成基线：`main` 的 `5ce1dc73ff382683eb6231bb74f724205a7723f8`，保留此前新增的下拉刷新及更新流程改动。独立分支 `integrate-coui-overnight-20261129-2cbe` 自动合并，无冲突；先验证完整集成源码，再更新本地主线。
- 集成回归 20 / 20 脚本正常 exit 0，包含原 19 个相关脚本和主线新增的更新流程脚本。任务页 109 断言、账号池 62 例、账号仓库 18 场景 / 294 断言、地图图片 63 例等均通过；更新流程附加检查 14 场景 / 55 检查通过。共享模块源码与此前强制执行通过的 17 项 JVM 测试一致，集成未改动该模块。
- 集成 Debug / Release / R8 / lint 构建正常 exit 0：BUILD SUCCESSFUL in 7m 14s，92 tasks（37 executed / 55 up-to-date）。此前 10:08 产物由本次包含主线最新改动的产物替代。
- 集成 Release APK 检查 exit 0：包名 io.github.lswlc33.zeehocoui，版本 0.7.0 / 28，4,479,914 B、278 项；组件、非调试标志与禁止材料检查通过。Release 为 unsigned 验证产物，未签名发布。
- 集成产物 SHA-256：Release `57a45b62e1c8bef857d37386338408e04f1b3700b9a67a98de8e1c35d425a4ab`；Debug `2e207f018e4a8c8d25db1db2d8ca378b252289d6ab65c917b8a275550757ea1a`（26,041,579 B）。
- 集成源码材料扫描 exit 0：822 文本、899 候选文件。保留已记录的 API 弃用警告与真实设备 / 账号 / root / 实车未验范围；版本、依赖和签名配置未改变。交付采用本地合并提交并快进更新 main，保留双方历史，不推送或发布。
