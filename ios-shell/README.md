# COUI iOS 宿主

本目录是新 COUI 共享 UI 的独立 SwiftUI 宿主，不沿用旧 iOS/WebView 工程、公开镜像或发布流程。Android 仍由 [webnext](../app-shell/webnext/build.gradle.kts) 提供入口；新共享模块是 [composeApp](../app-shell/composeApp/build.gradle.kts)。首次安装不得注入账号、演示数据或自动发起业务请求。

## 工程与边界

- 打开 [ZeehoCouiApp.xcodeproj](ZeehoCouiApp.xcodeproj/project.pbxproj)，选择共享 scheme [ZeehoCouiApp](ZeehoCouiApp.xcodeproj/xcshareddata/xcschemes/ZeehoCouiApp.xcscheme)。
- Bundle ID：`io.github.lswlc33.zeehocoui.ios`；iOS 15.0+，arm64 真机与 arm64 模拟器。当前未配置 Intel/x86_64 模拟器。
- 初始本地宿主版本为 `0.9.0 (36)`，仅对齐当前源码快照，不表示已发布；未修改 Android 版本源。
- [ComposeView.swift](ZeehoCouiApp/ComposeView.swift) 将原生 `IosSystemSurfaces` delegate 传给 Kotlin `MainViewController`。COUI 页面和业务仍由共享 Kotlin 实现；Swift 负责 WidgetKit、ActivityKit、App Group 与系统扩展接口。
- scheme 同时构建宿主、`ZeehoCouiWidgets.appex` 和静态 `ZeehoSystemShared.framework`。桌面组件最低 iOS 15.4，实时活动最低 iOS 16.1，交互式 AppIntent 按钮最低 iOS 17；低系统按源码 availability 分支降级。
- Kotlin 2.4.20、Compose Multiplatform 1.11.1、COUI 2.1.0、AGP 9.3.1；Android 使用新 `com.android.kotlin.multiplatform.library` 插件的 `kotlin { android { ... } }` DSL，不使用旧 `androidTarget()`。
- `commonMain` 通过本地 composite 将 `io.github.lswlc33:zeeho-native-shared-kmp` 替换为 [native-shared KMP 根](../native-shared/build.gradle.kts)。Apple 使用源码构建的 klib，不依赖 JVM jar。
- Android 与本机 JVM 编译/业务测试 target 均保持 17。COUI 2.1.0 导航的 reified helper 含 JVM 21 内联字节码，已在共享 UI 的 `CouiNavigationCompat` 中使用同版本非内联注册原语和可保存 back stack；该适配与弹层 registry 一样依赖固定库内部契约，升级 COUI 时必须复核。iOS target 只在 macOS 注册；其他主机调用 framework 任务会明确报错，不生成替代产物。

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

[产物检查](scripts/verify-products.py) 只检查真实 Xcode 输出：arm64 Mach-O、嵌入的 `.appex`、扩展自己的非空 `Metadata.appintents/extract.actionsdata`、静态 Swift 模块、最低系统版本和签名配置。配置签名模式还检查实际签名与共享组 entitlement；不生成替代二进制或伪造 metadata。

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

- 已接入 COUI 账号、车辆、车况、设置与本地采样页面，使用中英资源；首次仅读取本地快照，不自动登录或联网。
- 支持显式 Token 验证、旧版纯账号 JSON 的预检/确认/原子导入及需确认的明文账号导出。系统文件选择器以 1 MiB 为上限，通过安全作用域与 NSFileCoordinator 读取外部文件；取消不视为成功。
- 账号、车辆属主和 VIN 分别校验。异步结果按账号与车辆独立 epoch 丢弃；本地历史按账号/属主/VIN 隔离。位置默认隐藏，仅显式开启后显示服务端已有地址；没有地图渲染或逆地理请求。
- 部分云控仅开放已核对协议的鸣笛、座桶和警报声音；先生成短期一次性票据，再由用户确认发送并回读车况。云端受理不代表实车执行，发送后的取消/异常保留结果未知。
- 账号快照采用 Keychain 小型密钥/代际清单与受保护 AES-CBC/HMAC-SHA256 文件。先落盘并同步，再切换 Keychain 清单；失败不能发布空账号或覆盖旧代，解锁后可重试读取。
- iOS 16+ 的「设置 → 仪表设置 → CarPlay」接入极核仪表的连接、投屏设置与触控，颜色取自 COUI。iOS 15 保留原设置页。自动连接仪表热点与读取 Wi-Fi 信息取决于设备的签名权限；原生编译、签名及实车仍待验。随宿主打包的许可见 [CarPlay 第三方声明](CarPlay/THIRD_PARTY_NOTICES.txt)。
- 尚未接入手机号/短信、完整 ZIP/旧历史迁移、容量 Ah 反解、周期/OCV/充电会话重建、BLE 靠近解锁、GPS 骑行、通用 Wi-Fi/TCP 镜像和锁车/解锁挑战。这些在界面中明确说明，不返回模拟成功或猜测数值。Android root、悬浮窗、开机广播、精确闹钟和 APK 更新不作为 iOS 功能。

## 小组件与实时活动

在 COUI「设置 → 小组件与实时活动」中显式开启。首次安装的数据共享、独立后台刷新凭据和实时活动均关闭。

- 保留小、中、大三种桌面布局、更新时间、车辆名称、浅色/深色和六个自定义统计槽；中号自定义布局使用前两项。19 个既有可选指标保持原协议 ID；缺少的观测值显示未知，不补造骑行或充电数据。
- 共享快照使用独立 `group.io.github.lswlc33.zeehocoui.ios`，不访问旧应用共享组。账号/车辆 scope 变化时清除旧共享状态与待确认操作；应用不会把地址、地图坐标或完整服务端响应写进小组件快照。
- 独立刷新需要额外确认，凭据通过 AES-GCM 加密文件和不同步的本机 Keychain 密钥共享；普通快照同步不附带 Token。关闭授权或移除身份后撤销访问；重启会复核相同身份并保留展示配置，但会撤销旧刷新凭据，需要重新确认才能再次独立联网。WidgetKit 调度由 iOS 决定，不能保证固定间隔刷新。
- 小组件车控通过限定共享邮箱回到 COUI，由当前账号与车辆重新验证后弹出确认；只有确认后才调用已有云控流程。锁车/解锁挑战尚未接入，不能因点击小组件就返回执行成功。
- 迁移了锁屏/灵动岛展示与车况、充电活动的原生更新链路。活动启动仍取决于系统权限、前台状态和有效观测值；“快照已写入 / 活动更新排队”不代表 ActivityKit 已接受启动。骑行、仪表活动的数据模型与布局保留，但 GPS/BLE 数据源尚未接入，不会生成虚假实时活动。

## 隐私与能力

[Info.plist](ZeehoCouiApp/Info.plist) 未加入 ATS 全局豁免、后台模式、定位/BLE/摄像头权限或自动授权流程。[PrivacyInfo.xcprivacy](ZeehoCouiApp/PrivacyInfo.xcprivacy) 声明无跟踪；仅按当前显式 token 导入/验证请求声明 UserID / AppFunctionality，不声明尚未实现的手机号登录或 PhoneNumber 收集类型。

平台使用 Keychain、受保护文件、Foundation 文件流、Unix 墙钟与安全随机数。小组件迁移引入了宿主与 App Group 的 UserDefaults：Host 隐私清单声明 `CA92.1` 与 `1C8F.1`，Widget 声明共享组用途 `1C8F.1`。后续依赖或实现变化仍须重新审计 required-reason API；清单存在不等于已完成 Apple 审核。

隐私清单不替代 App Store Connect 的隐私披露、服务端行为审计或加密出口合规评估。未进行 App Store 提交或厂商/实车验收。

## 本轮验证记录（2026-11-30）

- `:composeApp:assemble :composeApp:jvmTest --no-daemon`：通过共享 Android AAR / JVM 编译与 **70 项测试**（数据与实际 Ktor Mock 44、位置隐私 3、小组件生命周期/授权/采样 20、统计槽位 3），JUnit XML 为 0 failures / 0 errors / 0 skipped。
- `native-shared jvmTest`：**27 项通过**，其中新增挑战解密合成测试 10 项；Apple CCCrypt 改为按真实输出长度取值，不重复去 PKCS7 填充。
- 原 Android `:webnext:assembleDebug :webnext:assembleRelease`：通过。Release 未作为正式签名发布包移交。
- Android 迁移契约 **35 项**、电池算法回归 **29 项**：通过。没有真实账号、车辆或硬件测试。
- iOS 源码契约：103 个 Xcode 对象及 151 对双语资源检查通过。原生迁移契约另有 **205 项离线断言**，覆盖设置完整回读、共享组隔离、凭据原子撤销、同账号重新授权代际及最终时间线交付；其中并发交错为合成模型，未执行 Swift/Keychain/WidgetKit。
- Xcode 对象引用/共享 scheme、Bash 语法与非 Mac 明确失败路径：通过；属于静态检查，不能替代 Apple 编译。
- Apple 关键 interop 名称另按本机已有 Kotlin/Native 2.1.0 Apple klib metadata 核对；这不等于本项目 Kotlin 2.4.20 的编译证据。

**仍未验证：**Swift 编译、Kotlin/Native Apple 编译链接、设备/模拟器 Debug/Release、最终 app 资源加载、签名/安装、Keychain/文件选择器实际行为，以及真实账号/车辆。没有生成或宣称可用的 iOS 安装包。

## 检查

Windows 可用 Node 内置库运行 [iOS 源码契约](../test/coui-ios-source-contract.mjs)，并用 Bash 做语法与失败路径检查；这些不等于 Xcode 编译：

```bash
node test/coui-ios-source-contract.mjs
node ios-shell/Tests/native-port-contract.mjs
bash -n ios-shell/scripts/build-ios.sh ios-shell/scripts/embed-framework.sh
bash ios-shell/scripts/build-ios.sh --help
# 非 Mac 必须报 macOS/Xcode 错误并返回非零
bash ios-shell/scripts/build-ios.sh
```

在 Mac 上补充：

```bash
plutil -lint ios-shell/ZeehoCouiApp/Info.plist ios-shell/ZeehoCouiApp/PrivacyInfo.xcprivacy ios-shell/ZeehoCouiApp.xcodeproj/project.pbxproj
xcodebuild -list -project ios-shell/ZeehoCouiApp.xcodeproj
bash ios-shell/scripts/build-ios.sh --configuration Debug --sdk iphonesimulator
bash ios-shell/scripts/build-ios.sh --configuration Release --sdk iphoneos
```

Debug/Release 真机运行、模拟器启动、Kotlin/Native link、最终 .app 资源加载仍必须在有 Xcode 的 Mac 上验证；当前 Windows 静态检查不能替代这些结果。
