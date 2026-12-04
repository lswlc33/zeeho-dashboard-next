# iOS 系统能力接线审计

审计日期：2026-12-04。范围为 Shared、Widgets、宿主 SystemSurfacesBridge 与 common surfaces 的实际调用链，并补查相关 entitlement、Keychain 和后台能力。本轮排障将主 App 活动清单改回 bundle 默认 Keychain 组，以避免签名 profile 未授予自定义 private 组时触发 -34018；旧 private/widgets 显式组只作为迁移来源。采样白名单、ActivityKit 结果记录、Widget 命令集和 CarPlay 握手的既有修正也一并核对。当前工作区变更尚未提交、推送或发布。

结论：目前是“前台宿主发布快照和 Live Activity + Widget 经单独授权独立拉取 + 命令邮箱回前台确认”的实现，不能解释为后台持续监控。当前已完成 ActivityKit 结果记录、主 App 默认 Keychain 组读取与旧显式组迁移、Widget 直报测量/充电三态解析、可执行命令集收紧和 CarPlay 握手失败闭环；旧 custom private 组不再是活动清单的签名要求。仍有限制：Kotlin 没有异步 ActivityKit 状态查询，Widget 刷新不会直接维护既有 Live Activity，服务端车辆测量时间尚未核实，默认组与旧数据迁移仍需 Mac、签名设备和真实车辆验收。

## 审计边界与已运行检查

- 已读仓库与文档入口、构建指南、相关源码和调用者；核对 Xcode target membership、配置、entitlement、privacy manifest 与静态契约。
- `node test/coui-ios-source-contract.mjs` 成功，退出码 0：291 个 Xcode objects、shared scheme、plist/privacy、bridge、210 个双语 key、Home 首次预览路由及副作用门禁、source imports、direct composite routes 与 fail-closed Mac scripts。

## iOS 首屏与诊断入口

[ZeehoCouiApp.kt](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ZeehoCouiApp.kt) 的 `rememberAppBackStack()` 以 `AppRoute.Home` 创建初始栈，iOS [MainViewController.kt](../../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt) 只为宿主传入 `iosDiagnosticsEnabled = true`。因此 iOS 启动进入共享 COUI Home，诊断页不会成为默认入口。账号尚未加载时 Home 只显示加载/错误重试状态；当 `accountsLoaded && accounts.isEmpty()` 时，Home 显示与 Android FirstRun 布局对齐的 UI-only 只读车辆预览，并保留添加账号与 Settings 入口。预览固定值只存在于当前 UI，不写入 AppState 或 Keychain，不发车辆网络请求、不触发刷新、不允许控制，也不展示位置、历史或真实车辆选择器。添加账号进入 Accounts，真实账号仍可从车辆选择、车辆设置和 Profile 进入既有 Accounts、AddToken、Vehicles、Settings 等页面；真实账号但没有真实车辆时仍显示空状态，不创建持久化或网络上的演示车辆。

Home 顶栏保留设置按钮；仅 iOS 在同一顶栏增加 Info 按钮，进入 `AppRoute.IosDiagnostics`。诊断页是只读页面，只展示账号/车辆是否加载和 `safeStorageDiagnostic`、`safeRefreshDiagnostic` 的白名单摘要，不展示 Token、VIN、原始响应或异常文本。Android/其他调用方使用默认 `false`，不会显示该入口。以上是源码路由保证，仍需 Mac、签名安装和 iPhone 验收实际页面与钥匙串行为。
- 这只是 Linux 静态检查。没有 Xcode/Swift/Kotlin Native 编译、签名后的 entitlement 检查、安装包 metadata 检查、真实 Apple 账号、iPhone、车辆或服务端验证。文中“已接线”只表示读到真实代码路径，不等于平台/厂商验收通过。
- 不把注释中的 BackgroundRunner、30 天续期、App Group 动态推导当作已实现能力：本次未找到对应调度/续期调用，当前 App Group 是固定常量。

## 已存在的真实调用链

| 能力 | 路径与行为 | 实际边界 |
| --- | --- | --- |
| 宿主快照 | [SystemSurfacesController.kt:59](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt#L59) 收集 repository state → `publish` → 平台 bridge → [SystemSurfacesBridge.swift:56](../../ios-shell/ZeehoCouiApp/SystemSurfacesBridge.swift#L56) 验证 envelope、owner、授权、写 snapshot/settings、reload Widget | 账号/车辆 epoch、完整 owner 与凭据复核存在；页面状态变化也会触发同步，但不产生新的车况测量 |
| Live Activity | [SystemSurfacesBridge.swift:122](../../ios-shell/ZeehoCouiApp/SystemSurfacesBridge.swift#L122) 选择 charging/vehicle → 异步队列 → [CouiLiveActivities:204](../../ios-shell/ZeehoCouiApp/SystemSurfacesBridge.swift#L204) 更新/结束/请求 | 新建要求前台、用户允许、真实新鲜输入；`pushType:nil`；无远程推送路径 |
| Widget 独立取数 | [WidgetDataSource.swift:49](../../ios-shell/Shared/WidgetDataSource.swift#L49) 读取 active owner + 单独批准的 credential → [WidgetVehicleClient.swift](../../ios-shell/Shared/WidgetVehicleClient.swift) → commitRefresh → delivery proof → 时间线 | 5 分钟缓存优先；失败可用 30 分钟缓存/宿主末次值；每次交付需复核授权，不代表周期一定被调度 |
| Widget 交互 | [WidgetCommands.swift:23](../../ios-shell/Widgets/WidgetCommands.swift#L23) AppIntent → [WidgetCommandMailbox.swift:41](../../ios-shell/Shared/WidgetCommandMailbox.swift#L41) 写一次性命令 → bridge `pollAction` → [SystemSurfacesController.kt:237](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt#L237) → `prepareControl` | 邮箱不执行网络写；宿主再次确认才允许发送 |
| 最终确认与车辆请求 | [ZeehoCouiApp.kt:113](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ZeehoCouiApp.kt#L113) 确认弹窗 → [AppRepository.kt:304](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppRepository.kt#L304) 一次性 ticket、epoch、过期/route 检查 → 发送 → readback | `ACKNOWLEDGED` 是接口受理层级；`OUTCOME_UNKNOWN` 仍是未知，不能显示“车辆已完成” |
| 快捷指令发现 | [CarPlayShortcuts.swift:31](../../ios-shell/CarPlay/App/CarPlayShortcuts.swift#L31) 提供启动/停止 CarPlay phrases | 未找到车辆刷新、鸣笛、开座桶的 AppShortcutsProvider；不是“整个工程没有快捷指令” |

common snapshot 目前只产生 vehicle 数据：[SystemSurfacesController.kt:224](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt#L224)。Shared/Live Activity 支持 ride/gauge 的模型和展示，不等于 common 已接通这些生产者；不能拿 UI 存在当作实时骑行/仪表能力完成。

## 必须先修的缺口

### 已修复：主 App 默认 Keychain 组与旧组迁移

主 App 的活动清单查询 [KeychainAppStore.kt:233](../../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/KeychainAppStore.kt#L233) 不再设置 `kSecAttrAccessGroup`，因此使用 bundle 自带的默认 Keychain 组，不要求 profile 额外授予自定义 private 组。App entitlement 仍保留 Widget 使用的显式共享组；主 App 的 `ZeehoLegacyPrivateKeychainAccessGroup` 只保存旧版本组的可选迁移信息，旧 `ZeehoPrivateKeychainAccessGroup` 活动键已移除。这个源码配置仍不能替代签名产物核验。

[KeychainAppStore.kt:156](../../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/KeychainAppStore.kt#L156) 先读默认组，再尝试旧 private/widgets 组；迁移时写入默认组、逐字节读回验证，验证成功后才删除源条目。若旧 private 组因当前 profile 不可读而返回 -34018，会跳过该过时来源继续检查 Widget 组；`SecItemAdd` 失败时不会清理并发写入者的条目。缺失或损坏清单仍 fail closed，不当作空首装。仍需在已签名设备上核验默认组归属、旧版本迁移和 Widget 扩展不可读主 App 清单；不要删除 Widget credential 使用的共享组。

官方依据：[Sharing access to keychain items among a collection of apps](https://developer.apple.com/documentation/security/sharing-access-to-keychain-items-among-a-collection-of-apps.md)。

### 已修复部分：Widget 直报测量与充电状态保持未知

[WidgetVehicleClient.swift:410](../../ios-shell/Shared/WidgetVehicleClient.swift#L410) 只接受直接 voltage/bmsVoltage、current、power，范围分别是 0...200、-500...500、-30_000...30_000；删除了 P/V、V×I 与充电进度反算。[WidgetVehicleClient.swift:416](../../ios-shell/Shared/WidgetVehicleClient.swift#L416) 对 charging 仅接受明确的 1/true 或 0/false，未知或缺失保持 nil。

[WidgetVehicleClient.swift:135](../../ios-shell/Shared/WidgetVehicleClient.swift#L135) 和 [WidgetVehicleClient.swift:157](../../ios-shell/Shared/WidgetVehicleClient.swift#L157) 仍以请求波次到达时间填 sampledAt/statsUpdatedAt，因为尚未核实服务端 refreshTime/measuredAt；这些时间只能作为抓取波次时间，不能在文档或 UI 中声称车辆刚刚测量。WidgetDataSource 仍不能用统计或账号响应时间刷新车辆 freshness；若未来拿到可信服务端测量时间，需按字段扩展 schema 并分别验证。

[SurfaceSnapshotSanitizer.kt](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SurfaceSnapshotSanitizer.kt) 已有字段白名单、分开的核心/统计时间及未知处理；独立 Swift 解析应遵守同一契约，避免两条取数链给出相反状态。

### 已修复部分：ActivityKit 结果按状态记录，排队不等于成功

[SystemSurfacesBridge.swift:190](../../ios-shell/ZeehoCouiApp/SystemSurfacesBridge.swift#L190) 仍异步启动 actor，但 [SystemSurfacesBridge.swift:218](../../ios-shell/ZeehoCouiApp/SystemSurfacesBridge.swift#L218) 的私有状态记录区分 queued、unavailable、disabled、requires_foreground、source_stale、request_failed、started、updated、ended；Activity.request 的 catch 会记录 request_failed，不再吞掉错误。宿主同步返回的 snapshot_written_activity_queued 只表示已排队，不表示 ActivityKit 已接受。

由于 IosSystemSurfacesDelegate 仍是同步 synchronize(payload: String): String，Kotlin 当前没有异步 ActivityKit 状态查询；私有状态记录也不等于真机系统接受。仍需 Mac、签名设备核验系统禁用、不在前台、过期、拒绝、多活动、并发代次和 4 KB 内容限制。

### P1：Widget 刷新不会维护现有 Live Activity

[WidgetCommands.swift:90](../../ios-shell/Widgets/WidgetCommands.swift#L90) 的刷新 intent 只 `WidgetDataSource.load(force:true)`、reload timeline、返回空 result；失败原因未反馈。[WidgetDataSource.swift:95](../../ios-shell/Shared/WidgetDataSource.swift#L95) commitRefresh 写共享数据后，没有 ActivityKit 更新/结束调用。唯一活动同步器是宿主 private actor。因此宿主挂起后，Widget 即使真实获得新的 charging=false，也不能通过现有代码结束原充电活动；同理不会把新 SOC 推给它。

最小修复顺序：先保证前台刷新/回来时对活动做真实 reconcile，再将“更新/结束已有活动”的窄服务下沉 Shared，在平台允许且进程确实获得执行时间时调用并回传结果。不要把普通 Widget intent 改名就假定获得无限执行；如采用 LiveActivityIntent，核对系统版本、两个 target 的 source membership、执行进程及测试证据。无可信充电态或过期时标记未知/过期；不能把“没取到数据”当成“已停止充电”。自动新建仍先限制为用户在前台明确启动。APNs 是另一个需要服务端、签名能力和用户设置的项目，当前没有接线。

### 已修复：Widget 命令集与 common 能力对齐

[WidgetCommands.swift:23](../../ios-shell/Widgets/WidgetCommands.swift#L23) 与 [WidgetCommandMailbox.swift:38](../../ios-shell/Shared/WidgetCommandMailbox.swift#L38) 现在只接受 horn/seat/loud，与 common [SystemSurfacesController.kt:253](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt#L253) 的能力一致；unlock/lock 已移除，邮箱消费仍不执行网络写，宿主再次确认才允许发送。按钮保持 `openAppWhenRun=true`；Xcode source membership、签名产物和真机执行仍未验证。

保留 opaque owner、一次性邮箱、用户前台确认；邮箱 TTL 为 60 秒，common 再校验 120 秒上限与 30 秒 ticket。未因静态合同通过而宣称动作已经到达车辆。车辆 AppShortcutsProvider 仍是后续发现性工作，执行进程和 source membership 仍需 Xcode/设备验证。

官方依据：[Adding interactivity to widgets and Live Activities](https://developer.apple.com/documentation/widgetkit/adding-interactivity-to-widgets-and-live-activities.md)。

## ActivityKit、后台与充电语义的硬边界

Apple 官方 [Displaying live data with Live Activities](https://developer.apple.com/documentation/activitykit/displaying-live-data-with-live-activities.md) 说明 Live Activity 使用独立沙箱，不能自己联网或接收定位更新。宿主在真实获得执行机会时可更新/结束；远端可用 ActivityKit push；系统显示活动本身不让 app 常驻。普通前台请求和较新 API 的 LiveActivityIntent/推送启动条件不同，不能混称“后台自动启动已支持”。通常活动活跃最多 8 小时、锁屏可再留最多 4 小时；充电跨夜必须能如实显示系统已结束/需要重新启动。`staleDate` 标过期，不等于结束，也不触发后台拉取。

[SystemActivityPolicy.swift:111](../../ios-shell/Shared/SystemActivityPolicy.swift#L111) 的起始时间是第一次观察到 charging=true 的时间；`confirmedChargeElapsed` 使用最新确认点减这个时间，不会持续走表。它不是真实插电时间，更不能证明两个零散点之间一直在充电。建议改为“首次观察于/最新确认于”；没有真实 session ID、连续性或服务端会话时，不显示完整“已充时长”。同文件 `isIdle` 虽定义 30 分钟空闲阈值，未发现实际调度/结束调用，不能作为自动结束保证。iOS 16.1 没有当前 16.2 路径的 staleDate，展示失鲜还需单独验证；相对更新时间可增长不代表状态内容会按阈值自动重绘。

官方 [Keeping a widget up to date](https://developer.apple.com/documentation/widgetkit/keeping-a-widget-up-to-date.md) 说明 Widget 不是持续运行的进程；常用 Widget 的典型日预算约 40–70 次、刷新间隔可能 15–60 分钟且动态调整。`.after` 是调度请求，不是 5 分钟定时器。交互触发或合法音频/导航豁免不能转化为充电常驻联网承诺。

官方 [Handling location updates in the background](https://developer.apple.com/documentation/corelocation/handling-location-updates-in-the-background.md) 将后台定位用于真实及时定位功能，例如导航、运动记录；需相应授权/会话和后台模式。充电展示没有真实定位需求，不得谎称导航，不得申请后台定位来保活。当前 [Info.plist:23](../../ios-shell/ZeehoCouiApp/Info.plist#L23) 的 WhenInUse 理由是 Wi-Fi/天气；其后台模式仅 bluetooth-central/audio，没有 location。BLE 后台模式也不是通用定时轮询或 Wi-Fi 常驻许可。

另有必须单独整改的既有实现：[BackgroundKeepAlive.swift:212](../../ios-shell/CarPlay/App/BackgroundKeepAlive.swift#L212) 用 `AVAudioPlayer` 播放自造静音 WAV、无限循环且音量为 0，[ReceiverViewController.swift:18](../../ios-shell/CarPlay/App/ReceiverViewController.swift#L18) 持有并在若干连接/恢复路径调用。它不能作为充电保活方案；真实音频播放与静音保活应分开审核和移除后者依赖。本轮没有修改该代码，也不能因它已存在就视为平台批准。宿主说明文档关于“没有后台模式”的描述已落后于实际 plist。Apple [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/#software-requirements) 2.5.4 要求后台服务用于其真实目的，5.1.5 要求定位与功能直接相关并取得同意。

## Shortcuts 发现性与 metadata

- 工程已有 CarPlay 启停 intent/provider；车辆 intent 的 `title`/`description` 和按钮存在，不足以证明用户能在系统 Shortcuts/Siri 中稳定发现车辆操作。应新增面向“刷新车况/准备鸣笛/准备开座桶”的最小车辆 provider，动作仍只打开 App 准备确认，不偷偷发送车辆指令。
- [project.pbxproj](../../ios-shell/ZeehoCouiApp.xcodeproj/project.pbxproj) 已有 extension `ENABLE_APP_INTENTS_METADATA_GENERATION=YES`，以及 AppIntents/ActivityKit 弱链接；不能误报成完全没启用 metadata。还没有构建产物证明 `Metadata.appintents` 提取成功，也未验证宿主 metadata 包含车辆 intent。
- 应在 Mac 构建日志核对 metadata processor、app/extension 产物与 source membership；在 iOS 16/17+ 分别检查可用性、中文/英文标题/短语、Shortcuts 搜索、安装升级后的发现和带 owner 的执行。Widget Button(intent:) 路径要求 iOS 17；旧系统仅保留真实可用的打开 App 路径。
- 官方 [AppShortcutsProvider](https://developer.apple.com/documentation/appintents/appshortcutsprovider.md) 定义预配置的 App Shortcuts；不要为了生成 phrase 导出账号、VIN、token 或凭据为 intent 参数。现有 opaque owner 设计应保留。

## App Group、撤权和隐私核对

[AppGroup.swift:6](../../ios-shell/Shared/AppGroup.swift#L6)、[App.entitlements:7](../../ios-shell/Entitlements/App.entitlements#L7)、[Widgets.entitlements:5](../../ios-shell/Entitlements/Widgets.entitlements#L5) 指向固定 `group.io.github.lswlc33.zeehocoui.ios`。无容器时明确失败，不伪造宿主私有目录为共享成功。Apple [Configuring app groups](https://developer.apple.com/documentation/xcode/configuring-app-groups.md) 要求真实注册及 provisioning 对应；源码字符串相同不证明签名后两 target 能共享。改签/不同开发者账号须在真实签名条件确认，不能声称任意重签可用。

当前值得保留的边界：

- [WidgetCredential.swift](../../ios-shell/Shared/WidgetCredential.swift) 使用 AES-GCM 共享密文 + Keychain 的 device-only、非同步密钥；只有显式同意独立刷新才写凭据。请求前后检查完整 owner、完整 credential 与 delivery proof；同账号同车换 token/撤权也不能复用旧结果。
- [SystemSnapshotStore.swift:532](../../ios-shell/Shared/SystemSnapshotStore.swift#L532) 共享快照启用 first-unlock 文件保护、排除备份，固定 App Group、有限文件数/长度、锁与符号链接防护；clear 先撤销 active owner 再尽力清理，避免旧身份继续展示。
- 快照字段白名单不含完整 token、原始云 JSON、地址/经纬度；intent archive 使用匿名 owner。匿名 hash 仍可关联，车名/VIN 后缀/SOC 仍是个人关联数据，锁屏展示需用户明确选择。撤权后系统已显示的 Widget/活动是否实际消失仍需真机验证。

剩余隐私工作：命令邮箱和背景诊断写入应使用与快照一致的文件保护/排除备份策略；清除失败需可见且不假称彻底删除；完整删除/切账号/换车/同车换 token/设备首次解锁前后都要验证。两个 privacy manifest 已声明 linked UserID、无追踪及 UserDefaults required reasons，但本次不能证明涵盖 CarPlay 所有引入 API，更不能用 manifest 存在代替真实数据收集清单。

## iOS 零散采样：Widget 指标允许与禁用清单

界面/槽位顺序可与 Android 一致，数据能力不可用 Android 连续监控补齐。当前 [WidgetStatField.swift:60](../../ios-shell/Shared/WidgetStatField.swift#L60) 和 [SystemSurfacesController.kt:262](../../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt#L262) 暴露 19 项；其中 `fullAt`、`charged` 在 [WidgetStyle.swift:186](../../ios-shell/Widgets/WidgetStyle.swift#L186) 没有真实生产字段，只显示破折号，应从 iOS 可选项隐藏/禁用并兼容旧配置，不编数填空。

| 指标或口径 | iOS 处理 | 理由/显示条件 |
| --- | --- | --- |
| SOC、仪表续航、电压、电流、功率、胎压、胎温、充电态 | 只接受设备或服务端直接回报；未知仍未知 | 独立测量时间和来源、过期标识；不能把 HTTP 刚成功当车辆刚上报。禁止 P/V、V×I、充电进度和能量积分等本地衍生 |
| 总里程、今日里程、上次里程、上次骑行时长 | 仅允许厂商直接提供且语义验证过的云端汇总 | 标明云端统计与统计更新时间；缺失不从稀疏点拼凑，不拿统计时间给车况续鲜 |
| 积分、未读 | 允许真实账号汇总 | 账号归属核对；不是车辆实时采样，也不能刷新车辆 freshness |
| 充满时刻 `fullAt`、已充时长 `charged` | 当前禁用/隐藏 | 没有真实生产字段；不能从首次看到充电态或两个零散点推完整会话 |
| 充电进度、剩余充电时长 | 无厂商字段语义证明则禁用/未知 | SOC 不是会话进度；`chargedMinutes/expectFullTimeDescribe` 不能仅凭命名认定有效 |
| 充入 Ah/Wh/kWh、放电量、能耗、累计电流/功率积分 | 禁用本地衍生 | iOS 不连续采样，缺口不可当持续值/线性插值补齐 |
| 实测容量、可用容量、容量衰减、本地 SOH、循环数、按 SOC 差外推容量 | 禁用本地衍生 | 无连续完整会话与有效边界；SOC、服务端 SOH、标称容量都不能冒充本地实测 |
| 本地今日/单次骑行距离、时长、平均速度、最高速度、停车时长 | 无完整真实记录则禁用衍生 | 稀疏云端点不能重建连续骑行；直接云汇总按上项规则单独展示 |
| 双电合计/平均/加权容量 | 缺一块则合计未知 | 不能用上一批/另一车/单块 SOC 或标称容量补齐；目前 common `dualDisplay=false` 不是双电能力证明 |

`today/last/duration` 并非一概永久禁用：直接、真实、语义明确的服务端汇总可展示；禁止的是把 iOS 零散测量伪装成 Android 本地连续统计。Live Activity 的相对“上次更新”可以随时间增长，充电时长/能量/容量不可随时间自行增长。

## 下一批最小实施顺序与验收

1. **本轮源码修正已完成，等待平台验收**：主 App 默认 Keychain 组读取、旧 private/widgets 来源迁移、Swift 充电未知枚举和直报白名单已落地；仍需验收旧数据迁移失败不丢账号、-34018 不再阻断首屏、撤权/同车换 token/晚到请求、签名后扩展不可读主 App 清单和过期云样本的显示语义。
2. **补齐跨层 ActivityKit 查询并验收**：私有状态记录已区分排队、失败、启动、更新和结束；仍需把真实结果以安全方式呈现给 Kotlin，验证前台 refresh、charging=false、未知/过期、切车/账号/关闭能力、多活动、并发代次、4 KB 内容限额与 iOS 16.1/16.2 差异。
3. **验证命令与快捷指令接线**：动作集已只保留真实实现并与 common 对齐；仍需核验 host/extension source membership、全页可见确认、车辆 AppShortcutsProvider、真实 metadata 构建和中英文 Shortcuts 发现。验收重复/过期/错 owner 不发送，确认后最多一次，发送后超时显示未知。
4. **再评估系统允许的后台更新**：只在真实执行机会更新/结束已有活动；若要远端 APNs，另行定义服务端与授权方案。Widget cadence 和自动启动均不承诺常驻；禁止新加虚假定位/静音音频。同步清理既有静音保活依赖，真实 CarPlay 音频功能另验。
5. **Mac + iPhone 验收后才称完成**：运行仓库既有 iOS 构建脚本；检查真实签名 app groups/keychain groups、app 与 extension metadata；真机覆盖首次启动/锁屏首次解锁前后/系统拒绝活动/Widget 手动刷新/弱网/账号切换/车辆切换/真实插拔充电。真实车辆写入只走用户确认路径。没有账号/设备证据的项目继续标“未验证”。

本文官方来源均读取具体页面正文（Apple DocC 的 `.md` URL；审核指南为 HTML 正文），而非只根据搜索摘要或 JavaScript 空壳。官方文档描述平台能力；本文未把它当作当前项目已完成该能力的证据。
