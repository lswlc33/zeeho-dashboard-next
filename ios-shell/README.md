# COUI iOS 宿主

本目录是新 COUI 共享 UI 的独立 SwiftUI 宿主，不沿用旧 iOS/WebView 工程、公开镜像或发布流程。Android 仍由 [webnext](../app-shell/webnext/build.gradle.kts) 提供入口；新共享模块是 [composeApp](../app-shell/composeApp/build.gradle.kts)。首次安装不得注入账号、演示数据或自动发起业务请求。

## 工程与边界

- 打开 [ZeehoCouiApp.xcodeproj](ZeehoCouiApp.xcodeproj/project.pbxproj)，选择共享 scheme [ZeehoCouiApp](ZeehoCouiApp.xcodeproj/xcshareddata/xcschemes/ZeehoCouiApp.xcscheme)。
- Bundle ID：`io.github.lswlc33.zeehocoui.ios`；iOS 15.0+，arm64 真机与 arm64 模拟器。当前未配置 Intel/x86_64 模拟器。
- [ComposeView.swift](ZeehoCouiApp/ComposeView.swift) 将原生 `IosSystemSurfaces` delegate 传给 Kotlin `MainViewController`。COUI 页面和业务仍由共享 Kotlin 实现；Swift 负责 WidgetKit、ActivityKit、App Group 与系统扩展接口。
- scheme 同时构建宿主、`ZeehoCouiWidgets.appex` 和静态 `ZeehoSystemShared.framework`。桌面组件最低 iOS 15.4，实时活动最低 iOS 16.1，交互式 AppIntent 按钮最低 iOS 17；低系统按源码 availability 分支降级。
- Kotlin 2.4.20、Compose Multiplatform 1.11.1、COUI 2.3.0、AGP 9.3.1；Android 使用新 `com.android.kotlin.multiplatform.library` 插件的 `kotlin { android { ... } }` DSL，不使用旧 `androidTarget()`。
- `commonMain` 通过本地 composite 将 `io.github.lswlc33:zeeho-native-shared-kmp` 替换为 [native-shared KMP 根](../native-shared/build.gradle.kts)。Apple 使用源码构建的 klib，不依赖 JVM jar。
- Android 与本机 JVM 编译/业务测试 target 均保持 17。COUI 2.3.0 导航的 reified helper 含 JVM 21 内联字节码，已在共享 UI 的 `CouiNavigationCompat` 中使用同版本非内联注册原语和可保存 back stack；该适配与弹层 registry 一样依赖固定库内部契约，升级 COUI 时必须复核。iOS target 只在 macOS 注册；其他主机调用 framework 任务会明确报错，不生成替代产物。

## Mac 构建

需要完整 Xcode（不仅是 Command Line Tools）、已安装的 iOS SDK、可用的 JDK（建议 21）和 Android SDK。当前 Gradle 同时配置保留的 Android 入口，因此应按项目惯例配置 Android SDK；不要提交本机路径。首次构建还需下载 Gradle/Kotlin/Compose/COUI 依赖。

在仓库根执行：

```bash
# Debug arm64 模拟器；默认仅编译，不安装、不签名
bash ios-shell/scripts/build-ios.sh

# Release arm64 模拟器
bash ios-shell/scripts/build-ios.sh --configuration Release --sdk iphonesimulator

# Debug arm64 真机架构；产物未签名，不能直接安装到设备
bash ios-shell/scripts/build-ios.sh --configuration Debug --sdk iphoneos

# 可指定实际模拟器 destination 和构建目录
bash ios-shell/scripts/build-ios.sh --destination 'platform=iOS Simulator,id=<SIMULATOR-UDID>' --derived-data /path/to/derived-data
```

[构建脚本](scripts/build-ios.sh) 执行共享 scheme 的 `xcodebuild ... build`，默认 `--signing unsigned`，显式关闭 code signing；不 archive、不 export、不 upload、不发布。需要签名时，可在 Xcode 或被 Git 忽略的 `Configuration/Local.xcconfig` 配置自己的 Team，然后显式传入 `--signing configured`。Host 与 Widget 均须获得相同 App Group 和 Keychain access group 授权；脚本不自动申请权限、不注入证书或凭据。

[产物检查](scripts/verify-products.py) 只检查真实 Xcode 输出：arm64 Mach-O、嵌入的 Widget 与 Broadcast Upload `.appex`、Widget 的非空 `Metadata.appintents/extract.actionsdata`、Broadcast Upload 扩展点与 `SampleHandler`、静态 Swift 模块、最低系统版本和签名配置。配置签名模式还检查实际签名与共享组 entitlement；不生成替代二进制或伪造 metadata。

缺 macOS、完整 Xcode、SDK、JDK、Gradle wrapper 或产物时均非零失败。Windows/Linux 只能执行静态检查或 JVM 共享业务测试，不得把它们描述为已构建 iOS 应用。

## Framework 与 Compose 资源

[Xcode 构建阶段](ZeehoCouiApp.xcodeproj/project.pbxproj) 在 Swift 编译前调用 [embed-framework.sh](scripts/embed-framework.sh)，保留 Xcode 原始环境并执行：

```text
:composeApp:embedAndSignAppleFrameworkForXcode
```

Kotlin 根据 `CONFIGURATION` / `SDK_NAME` / `ARCHS` 选择 Debug/Release 与 device/simulator，产物是静态 `ZeehoCoui.framework`。实际查找目录由 [Base.xcconfig](Configuration/Base.xcconfig) 配置为：

```text
app-shell/composeApp/build/xcode-frameworks/<CONFIGURATION>/<SDK_NAME>/ZeehoCoui.framework
```

该路径按已安装 Kotlin Gradle plugin 2.4.20 的 `AppleXcodeTasksKt` / `XcodeEnvironment` 核对，不使用 `EFFECTIVE_PLATFORM_NAME` 代替 SDK_NAME。静态 framework 只链接，不添加动态 framework 的 Embed Frameworks 阶段。

Compose Gradle plugin 1.11.1 的 `IosResourcesKt` 自动将 iOS 资源同步挂到上述任务，复制到 `$BUILT_PRODUCTS_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH/compose-resources`。不得关闭 Compose 的 iOS resource sync，不另建重复复制脚本。构建阶段及外层脚本都会检查资源目录，资源缺失不会当作成功。

## 当前接入范围

- 主界面使用「爱车 / 车辆设置 / 我的」三个 COUI 悬浮导航入口，切换标签及打开子页后返回会保留标签和列表位置；账号管理位于「我的」。已接入账号、车辆、车况、设置与本地采样页面，使用中英资源；首次仅读取本地快照，不自动登录或联网。首页主体卡片、我的页、生产车辆设置目录/Resolver/编辑器和电池历史渲染使用 commonMain 公共实现，Android 原宿主也消费这些实现；主题偏好和类型化路由共用。共享根界面使用与 Android 相同的三页 HorizontalPager、悬浮导航材质和公共工具栏；首页车辆预览素材、胎压与快捷控制、充电/位置/骑行卡片，以及我的页完整卡片和统计弹层一并迁移。功能目录保留 Android 二级页入口和各页控件；平台差异通过共享能力元数据与原生 Port 表达，不能把缺少适配的功能统一改成不可用提示。3D、地图、硬件连接、后台服务及更新安装等保留平台适配，页面共用不代表全部硬件和分析能力已接入。iOS 原生整屏投屏已接入独立 ReplayKit Broadcast Upload 扩展、CastWire 多端口 sender 基础、动态 App Group 状态邮箱、ScreenCastBridge 和共享 Compose picker；车机认证材料、签名 IPA、ReplayKit 授权与真实车机链路仍需在 macOS/Xcode 和设备上验收，不能把静态接线或 CI 编译写成实车完成。
- [AppIcon](ZeehoCouiApp/Assets.xcassets/AppIcon.appiconset/Contents.json) 使用生产 Android 图标素材生成，覆盖 iPhone、iPad 与 1024px 营销图标。iOS 会裁去 Android adaptive foreground 的透明留白，再将标识宽度放大至画布的 68% 并居中（高约 38%，保留圆角遮罩安全边距）；不改 Android 素材。主应用 Resources 和 Debug/Release 均指定该目录；[图标工具](../tools/ios-app-icons.py) 默认只检查，`--self-test` 检查六类负例，`--generate` 使用 Pillow 重新生成。Mac 构建脚本在 Xcode 构建前执行检查。
- 支持显式 Token 验证、旧版纯账号 JSON 的预检/确认/原子导入及需确认的明文账号导出。系统文件选择器以 1 MiB 为上限，通过安全作用域与 NSFileCoordinator 读取外部文件；取消不视为成功。
- 账号、车辆属主和 VIN 分别校验。异步结果按账号与车辆独立 epoch 丢弃；本地历史按账号/属主/VIN 隔离。位置默认隐藏，仅显式开启后显示服务端已有地址；当前 iOS 使用 MapKit 渲染地图、CoreLocation 获取本机位置，并支持车辆/本机“两个都看”模式、导航应用交接，均受隐私开关门控；没有隐私授权或没有真实数据时不渲染地址/坐标。
- 首页快捷云控保留已核对协议的鸣笛、座桶和警报声音，使用短期一次性票据和用户确认。车辆设置页消费同一完整生产目录，按当前车型、能力、共享权限和读取证据决定可用性，不维护 iOS 白名单；写入前确认、重新读取、逐步发送和回读沿用公共 Service，仓库另行核对属主凭据与短期回执。云端受理不代表实车执行，发送后的取消/异常保留结果未知。
- 账号快照采用 Keychain 小型密钥/代际清单与受保护 AES-CBC/HMAC-SHA256 文件。先落盘并同步，再切换 Keychain 清单；失败不能发布空账号或覆盖旧代，解锁后可重试读取。
- 当前 iOS target 已打包 CarPlay 原生接收链：[CarPlay native chain](ZeehoCouiApp/CarPlay/README.md) 的 iAP2 虚拟配件、SameDeviceProbe、RTSP/Pair-Verify/CarPlayMediaSession 与 [CarPlaySessionController.swift](ZeehoCouiApp/CarPlay/CarPlaySessionController.swift)，并由 [CarPlayBridge.swift](ZeehoCouiApp/CarPlayBridge.swift) 适配共享宿主；[Xcode 工程文件](ZeehoCouiApp.xcodeproj/project.pbxproj)中的 Swift/C/ObjC 源码和 [第三方许可证目录](ZeehoCouiApp/CarPlay/Licenses/)必须与其同步维护。start 返回成功只表示启动受理，实车连接、鉴权和媒体输出仍需按 CarPlay 契约及真机验证。
- 尚未接入手机号/短信、完整 ZIP/旧历史迁移、BLE 靠近解锁、GPS 骑行、通用 Wi-Fi/TCP 镜像和锁车/解锁挑战。iOS 已接入本地电池采样、BatteryHistory 报告、健康/容量与 OCV 分析、SharedChargeLog 充电段派生，以及对应共享页面；后台和前台只记录真实观测，样本不足时保持未知。代码路径已接入不等于已有真实账号/车辆数据，也不等于完成真机验收。Android root、悬浮窗、开机广播、精确闹钟和 APK 更新不作为 iOS 功能。

## 小组件与实时活动

WidgetKit 刷新调度与独立网络刷新均由宿主自动同步开启：当账号/车辆状态、当前车辆和 App Group 均可用时，宿主自动启用小组件并发布当前 owner 绑定的加密刷新凭据；没有独立刷新开关或额外确认步骤。首次安装尚无有效账号/车辆状态时不会发起该同步。

- 「应用设置」下的「组件工作室」只管理小组件与刷新状态。「通知管理」包含实时活动、仪表、灵动岛、充电收据与后台定位更新。锁屏小组件和实时活动共用同一项读数隐私设置。
- 「编辑组件」下拉分为「全局默认」和「已添加」。工作室打开及重新获得焦点时通过 WidgetKit 读取已添加的桌面尺寸，同尺寸的实例共用设置。车名、有效的相对更新时间及统计格固定显示，不再读取旧显隐选项。小号固定 1 格，不显示车图，iOS 17 起可另放一个明确选择且已授权的车控按钮。中号 2 格、大号 2 行 3 列，分别设置「显示车图」和「显示车控按钮」，两者互不影响，也不占用统计格。中大号仅通过统计格展示续航；关闭车图后电量和充电状态横排，电量条通栏。充电组未配置时继承日常组；未知数据不补零。旧的充满时间和已充时长仍可识别，但不再提供新选项。
- 工作室的外观选择按查看者、车主与车辆隔离保存在宿主，离线也可改；只向已匹配的共享归属发布。小组件的「已申请重载」「该尺寸已生成」均不是桌面已经更新的承诺。锁屏配置不可确认时隐藏读数；已有实时活动独立重投影，不重新计时。
- 纯外观操作可在统一日志中按 `widget edit` 与匿名操作号核对 `local` 和 `requested` 两个耗时（从最后一次有效编辑起，含队列等待）；未出现的阶段不能算作成功。
- 共享快照使用独立 `group.io.github.lswlc33.zeehocoui.ios`，不访问旧应用共享组。账号/车辆 scope 变化时清除旧共享状态与待确认操作；应用不会把地址、地图坐标或完整服务端响应写进小组件快照。
- WidgetKit 按系统策略安排刷新，不能保证固定间隔。宿主自动同步后，扩展只在当前 owner 与已发布的受保护凭据仍匹配时发起网络刷新；普通快照同步不附带 Token。清除共享状态或 owner 变化会撤销旧凭据。同一授权材料无需每次重写；本地车况仍新鲜时优先使用，固定电量、续航和已选统计缺项按需补取。宿主分批收到胎压、里程等展示数据时会再次申请刷新；内容不变、仅采样时间推进的普通同步按五分钟合并。
- 后台定位需用户选择并授予「始终」权限。仅充电模式等待期间，系统可择机执行充电检测（最早约 15 分钟，不保证唤醒）。检测到充电后目标采样间隔为 60 秒，常开模式下未充电时为 90 秒。明确停充或连续 15 分钟无法确认充电时，仅充电模式回到等待。
- 定位回调不保存坐标。后台采样只读车况和电池，不写入需要解锁的主账号快照；最近后台采样时间来自有效观测，不代表组件已经重绘或实时活动已展示。
- iOS 17 起桌面可交互；车控仅允许普通鸣笛、大声鸣笛、坐垫，已有待确认时拒绝替换。邮箱有效 60 秒，应用核对当前车辆和路由后再签发 30 秒单次确认票。点击组件不会直接发送车控。
- 迁移了锁屏/灵动岛展示与车况、充电活动的原生更新链路。同车车况与充电可在已有活动内切换。新活动启动仍取决于系统权限、前台状态和有效观测值；“快照已写入 / 活动更新排队”不代表 ActivityKit 已接受启动。骑行、仪表活动的数据模型与布局保留，但 GPS/BLE 数据源尚未接入，不会生成虚假实时活动。

## 隐私与能力

[Info.plist](ZeehoCouiApp/Info.plist) 未加入 ATS 全局豁免或摄像头权限；声明 bluetooth-central、audio、location、fetch 后台模式，支持显式启用的后台定位、择机充电检测及 CarPlay 音频会话。这些声明不代表应用可任意常驻或自动获得系统授权。[PrivacyInfo.xcprivacy](ZeehoCouiApp/PrivacyInfo.xcprivacy) 声明无跟踪；仅按当前显式 token 导入/验证请求声明 UserID / AppFunctionality，不声明尚未实现的手机号登录或 PhoneNumber 收集类型。

平台使用 Keychain、受保护文件、Foundation 文件流、Unix 墙钟与安全随机数。小组件迁移引入了宿主与 App Group 的 UserDefaults：Host 隐私清单声明 `CA92.1` 与 `1C8F.1`，Widget 声明共享组用途 `1C8F.1`。后续依赖或实现变化仍须重新审计 required-reason API；清单存在不等于已完成 Apple 审核。

隐私清单不替代 App Store Connect 的隐私披露、服务端行为审计或加密出口合规评估。未进行 App Store 提交或厂商/实车验收。

## CI 与验证

[构建配置与验证](../docs/构建配置与验证/README.md) 统一说明私有环境与四个工作流。[iOS 自动预发布](../.github/workflows/build-ios.yml) 在相关源码推送到 `main` 时构建，[iOS 手动发布](../.github/workflows/release-ios.yml) 由 Actions 的 Run workflow 启动。两者复用一次 macOS Release arm64 构建，分别上传本仓库 prerelease 或普通 Release；都不使用 Apple 证书、不上传 App Store、不更改旧正式分发通道。unsigned IPA 需要有效证书、描述文件和正确的共享组授权重签，不能直接安装。

本地打包入口：

```bash
bash tools/ci-build-ios.sh
```

非 Apple 主机可执行以下源码检查：

```bash
node test/coui-ios-source-contract.mjs
node ios-shell/Tests/native-port-contract.mjs
bash -n ios-shell/scripts/build-ios.sh ios-shell/scripts/embed-framework.sh tools/ci-build-ios.sh
```

Apple 原生存储回归位于 [NativeStorageInteropTest](../app-shell/composeApp/src/iosTest/kotlin/io/github/lswlc33/zeehocoui/platform/NativeStorageInteropTest.kt)，在 Apple Silicon Mac 和已安装的 arm64 iOS 模拟器执行：

```bash
cd app-shell
./gradlew :composeApp:iosSimulatorArm64Test --console=plain
```

测试检查 Keychain 查询字典的真实 CFBoolean 类型、独立合成 service/account 下的新增→读取→更新→读取，以及受保护目录和文件读写。测试会清理自己的 Keychain 条目，不查询正式账号快照；实际文件 protection/backup 属性仍需真机核验。模拟器不覆盖真机锁屏、重签后的 Keychain 权限或旧账号数据；安装验证时应保留原应用数据，不通过删除快照绕过错误。存储失败界面只显示固定阶段与数字 OSStatus，不展示文件路径、账号、凭据或原始异常文本。

独立小组件验证：运行 `bash ios-shell/scripts/verify-widget-tests.sh --self-test` 检查工程生成、用例清单和拒绝漏测逻辑。要运行 XCTest，请在 Apple Silicon Mac、Xcode 26.2 上以已安装 iOS 17+ 的 iPhone 模拟器 UDID 替代 `--self-test`。脚本在构建目录生成隔离工程和结果包，先执行预期失败探针，再核对必测方法与 V01–V40 的实际 SwiftUI 附件。按小号（V01–V08）、中号（V09–V24）、大号（V25–V40）排列，每组依次遍历车图（小号仅关）、车控、深色、充电四项，均先关后开。对照 `:composeApp:jvmTest` 生成的 `composeApp/build/reports/widget-switch-previews`，复查名称、字段顺序、主题和空白。两者都不代替签名机上的 WidgetKit、VoiceOver、实况与授权验收。

这些源码检查只检查源码、资源引用与合成并发模型，不能证明 Kotlin/Native 或 Swift 编译成功。在 Mac 上实际运行构建脚本，才能验证 framework 链接、Mach-O、扩展 metadata 与 Compose 资源；签名、安装、Keychain、WidgetKit 和真实账号/车辆仍需分别验证。
