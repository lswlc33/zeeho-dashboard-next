# 网络请求与日志审计（2026-11-30）

本记录覆盖 COUI 原生工程的生产 Kotlin/Java 源码。32 个原有 HTTP 执行点已完成源码接线检查；这表示静态覆盖，不表示对 32 个端点做过真实请求验收。验证仅使用合成身份和离线连接替身；本批改动未暂存、提交或发布。

## 固件检查调用链

[CouiFirmwareCheckPage.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiFirmwareCheckPage.kt) 的按钮显式递增请求，初次进入仍不自动检查。页面记录 clicked、started、skipped、cancelled、discarded、unknown、failed、available、current 固定阶段；实际请求仍为 ota_check_version。

调用链为 Firmware 页面 → [CouiRepository.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRepository.kt) 的 call/callCaptured/request → [CouiApi.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiApi.kt) → HttpURLConnection。原来 CouiApi 没有接入 AppLog，页面各分支也未写日志，因此检查按钮执行后网络筛选没有可见记录。

本次通过 [CouiNetworkLog.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiNetworkLog.kt) 接入同一账本；[CouiModels.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiModels.kt) 的可选观察接口不改变 CouiTransport.execute 契约。Repository 在请求创建时捕获账号，成功验证或当前页面接受响应时记录 adopted，身份切换、页面过期及取消时记录 discarded；后者保留已收到的 HTTP 和业务事实。

## 32 个原有 HTTP 执行点

路径均相对于 app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/。行号以接线时源码为参考，后续编辑可能移动。

| 生产文件 | 原有执行点 | 观察方式 |
| --- | ---: | --- |
| [ApiClient.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ApiClient.java) | 4：339、500、571、657 | startMetadataRequest，共用开始/HTTP/业务/失败路径；POST 首次输出前记录 I/O 尝试 |
| [CouiApi.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiApi.kt) | 1：127 | 可选 CouiRequestObservation；截止时间、取消、队列拒绝、流失败、业务结果 |
| [CouiAmapRegeo.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAmapRegeo.kt) | 2：311、350 | NetworkHttp 固定别名，禁止坐标、key、签名或完整 URL |
| [CouiAudioMarketPage.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAudioMarketPage.kt) | 2：450、512 | NetworkHttp，市场列表及隐藏项 |
| [CouiAudioUpload.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAudioUpload.kt) | 1：90 | NetworkHttp，不记录 multipart 内容 |
| [CouiHomePage.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHomePage.kt) | 1：1211 | NetworkHttp，车型图像 |
| [CouiMapTileSource.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMapTileSource.kt) | 1：28 | NetworkHttp，不记录瓦片 XYZ 或坐标 |
| [CouiPhoneLoginPage.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiPhoneLoginPage.kt) | 1：474 | NetworkHttp，不记录验证码 URL 或内容 |
| [CouiVehicleRepo.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehicleRepo.kt) | 2：84、138 | NetworkHttp，目录和图像探测 |
| [CouiWallpaperMarket.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperMarket.kt) | 2：452、509 | NetworkHttp，列表和图片 |
| [CouiWallpaperPage.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperPage.kt) | 1：876 | NetworkHttp，发布前原图 |
| [CouiWallpaperPublish.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperPublish.kt) | 1：325 | NetworkHttp 请求，加既有发布阶段诊断；后者不是第二个 HTTP 请求 |
| [CouiWallpaperUpload.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperUpload.kt) | 1：177 | NetworkHttp，不记录 multipart 内容 |
| [InductiveKeyCloud.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/InductiveKeyCloud.java) | 1：155 | 保留原有 cloud_request/cloud_response 安全摘要，不能转储 encryptInfo |
| [InductiveUserSession.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/InductiveUserSession.java) | 1：444 | NetworkHttp，能力检查 |
| [MarketRoute.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/MarketRoute.java) | 2：281、438 | 自定义 TLS/网络绑定保留原连接，手工挂接 metadata 生命周期 |
| [Notices.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/Notices.java) | 1：329 | 已有 scoped metadata 观察优先，否则 NetworkHttp；二选一 |
| [RemoteSources.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/RemoteSources.java) | 1：566 | 已有 scoped metadata 观察优先，否则 NetworkHttp；镜像只用固定别名 |
| [UpdateChecker.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/UpdateChecker.java) | 1：775 | 已有 scoped metadata 观察优先，否则 NetworkHttp；下载字节不写正文 |
| [WallpaperActivity.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WallpaperActivity.java) | 1：448 | 自定义 TLS 连接手工挂接 metadata 生命周期 |
| [WallpaperTransferJobs.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WallpaperTransferJobs.java) | 1：681 | 保留既有阶段、传输、取消安全摘要 |
| [WebCache.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WebCache.java) | 1：1760 | scoped metadata 或 NetworkHttp 二选一 |
| [WebRequestBridge.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WebRequestBridge.java) | 1：372 | NetworkHttp 原生桥请求；不以 Web JS 日志假定原生覆盖 |
| [WidgetCar.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WidgetCar.java) | 1：253 | scoped metadata 或 NetworkHttp 二选一 |

新的 [NetworkHttp.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/NetworkHttp.java) 是共用物理连接点，不另算原有第 33 个业务执行点。生产目录未发现 OkHttp/Retrofit 的执行栈；User-Agent 字符串不能视为对应网络库。

## 状态、身份、隐私和重复控制

[AppLog.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AppLog.java) 的新接口仅接受固定 endpoint 别名、方法、HTTP 数值、数值业务码和有限原因。它不接收请求 URL、路径参数、query、header、body、响应正文、服务端 message 或异常 message。账号字段使用当前日志会话与账号 ID 的哈希别名；不会把后续登录身份写到旧异步请求上。敏感接口不因本次覆盖而重新放开正文。

queued/executing 与 io_started 分开；io_started 仅表示开始阻塞 I/O，不能声称服务端已收到。HTTP 状态、业务结果、Repository 是否采用结果分别存储。收到 HTTP 后流失败保留状态；响应格式错误/截断保持 business=unknown；写接口的显式 data=false 不能记录为业务成功。取消、超时、队列拒绝各有终态，竞争回调不覆盖已完成终态。

一条逻辑请求以同一 ID 更新；迟到结果仅改变 disposition，不抹去已知 HTTP/业务事实。资源连接的完整生命周期由 NetworkHttp 观察；已有 scoped observer 与 wrapper 互斥。发布流程或路由阶段事件用于说明过程，不计作额外请求。不新增重试，不改变请求体、身份检查、确认、缓存或取消语义。

## 平台组件与非 HTTP 边界

MediaPlayer、Turnstile 和模型 WebView 的底层请求由 Android/WebView 管理，不能通过 HttpURLConnection 逐包审计。平台层使用 networkPlatform(scope,alias,stage) 记录会话状态；这些平台组件的 alias 仅 audio_market_preview、audio_preview、market_challenge、model_webview，stage 仅 start/ready/error/stop；类型为 network event，无 HTTP status、业务成功或 URL。音频市场、单曲预览、验证 WebView 及模型 WebView 已接入固定阶段事件；替换播放器和销毁后的迟到回调不写新阶段。

合入 184d338 后，AE5I 手机 OTA 的 TCP 10950 通道另用固定别名 meter_phone_ota 记录 start/ready/install_requested/error/cancelled/outcome_unknown/stop 会话事件。install_requested/cancelled/outcome_unknown 仅对该别名开放，其他平台组件的白名单不变。页面在原 guard 通过后冻结属主日志范围；不记版本原文、包名/路径/MD5、IP/MAC/SSID、VIN、协议正文或异常消息，也不逐包/逐百分比记日志。started 在 START 发送前即置位，只能表示可能已有副作用；后续异常或取消记 outcome_unknown，正常返回的 install_requested 也不等于安装成功。未改变 Wire、身份检查、取消、协议或升级行为。

投屏、仪表传输、车辆 P2P、VPN 抓包、root 监督等 Socket 通道维持各自协议/会话摘要；抓到的其他应用流量不应变成本应用网络请求日志。日志不能承诺还原服务端接收、真实车辆结果或系统组件内部每一请求。

## 查看与保留

日志页默认不过滤账号、类别、会话；network 包含新 category=network 和旧 kind=request。可搜索“检查固件更新”、ota_check_version、firmware_check 或固定资源别名。账号筛选同时兼容旧账号 ID 和按日志会话生成的哈希别名。日志页按现有刷新/下拉刷新加载快照，不是实时推送。

搜索跨保留分页扫描且按 ID 去重；账本仍有 3 天、6000 条、4 MiB、单行上限以及有限写入队列。地图/图片等高频请求可能加快淘汰；不能将当前保留窗口称为永久完整网络历史。队列丢弃与清理统计应与日志一起解释。

## 本地验证

已实际执行：

- node test/coui-network-log-contract.mjs：通过。真实生产 AppLog/NetworkHttp/CouiApi 配合离线假连接；58 条 Java 生命周期/隐私断言；Kotlin 覆盖成功、格式错误、HTTP 后流失败、截止超时、主动取消、执行队列拒绝、data=false、请求/响应隐私和无新增重试。源码护栏检查所有 direct open 均属于已审阅所有者，生产无 legacy AppLog.startRequest 调用。
- node test/coui-network-log-contract.mjs --java-only：TCP OTA 日志增量通过 139 条 Java 生命周期/隐私断言；覆盖固定阶段、未知结果警告、属主哈希、应用范围回退、非法元数据拒绝及无伪造 HTTP 字段。本次 TCP 日志增量未另跑 Android 构建或真实 TCP/仪表升级。
- node test/coui-notify-log-detail-contract.mjs：通过，25 条断言；兼容原有安全正文的读取/导出契约。
- node test/coui-notification-identity-contract.mjs：19 个离线场景通过；仅补充测试 Log.w 双参数重载以适配生产安全日志，保留通知去重、身份切换、代次和提交锁断言。

- node test/coui-network-adoption-contract.mjs：70 条断言通过；真实 Repository 与日志适配器配合离线传输，覆盖属主账号、个人账号、预检零请求、迟到响应、取消和业务失败，以及聚合部分返回后的取消/超时/异常、名称解析/待锁取消、落盘失败和提交瞬间取消。结果只在成功持久化、发布之后采用；未提交结果在 finally 中丢弃，HTTP 与业务事实不被抹去。
- node test/coui-java-http-logging-contract.mjs：95 条检查通过；自定义 TLS、Android 网络绑定和已有观察器保留，不重复包装。
- node test/coui-kotlin-http-logging-contract.mjs：129 条检查通过；资源请求和音频市场阶段均使用固定别名。
- node test/coui-logcat-privacy-contract.mjs：529 条源码断言、31 条实际生产 CaptureProxy/CaptureLog 离线断言及平台阶段并发回归通过；原始 URL、敏感异常和抓包正文不镜像进 Logcat。
- node test/coui-media-preview-log-contract.mjs：实际生产播放器类的离线生命周期回归通过，覆盖替换、迟到回调、错误与停止去重。
- node test/coui-log-search-contract.mjs：66 条断言通过；跨页全文搜索、取消及嵌套字段脱敏。
- node test/coui-auth-performance-contract.mjs：17 个场景、61 条断言及请求稳定性回归通过；node test/coui-call-confirmation-contract.mjs：17 个场景通过。
- node test/coui-cast-parity-regression.mjs：指定现有 Android SDK 后通过实际 SDK 签名编译和离线协议、队列、权限及生命周期回归。
- node test/coui-detail-presentation-contract.mjs 与 node test/coui-update-dialog-flow.mjs：通过；已将旧静态断言对齐已有生产参数和空 VIN 显示，未为测试修改业务行为。

构建及边界：

- 最终源码执行 :webnext:assembleDebug :webnext:assembleRelease --offline --no-daemon 通过，BUILD SUCCESSFUL in 5m 5s，92 项任务中 18 项执行、74 项复用。本次仅验证编译与 R8，不将构建包视为发布产物。
- 未执行 Android instrumentation、真机、真实账号/厂商或车辆验收。离线编译与假 URL handler 不代表线上或实车成功。

以上为实现阶段验证，未增加依赖。版本升级、正式签名与线上产物另按发布流程核验。
