# 几何面板

面向 ZEEHO / 极核车主的第三方原生客户端，基于 Kotlin、Compose Multiplatform 与 [COUI](https://github.com/suqi8/coui) 构建。

- **Android**：包名 `io.github.lswlc33.zeehocoui`，支持 Android 8.0+（`minSdk 26` / `targetSdk 35` / `compileSdk 37`），可与旧版面板并装。
- **iOS**：包名 `io.github.lswlc33.zeehocoui.ios`，支持 iOS 15.0+（arm64），复用 Compose Multiplatform 共享界面并接入原生小组件与灵动岛；CI 产出未签名 IPA，需自签安装。

## 主要功能

- **车辆概览**：实时车况、3D 车模与独立车身改色页；首页「停车位置」默认隐藏地址和地图预览，可点眼睛按钮切换。
- **车辆管理**：自有/共享车辆列表（带分隔线的设置项）与车辆详情；用车架号、实名与身份证号绑定新车辆，并按官方的单次解绑请求解除绑定（解绑前二次确认，成功后清理本机该车设置缓存、本地历史与选中状态）。绑定冲突只提示联系车主或官方客服，不提供线上解绑申请。
- **骑行与电池**：行程统计、充电与胎压记录；Android 支持基于历史记录估算电池健康/容量，查看周期历史与 OCV。
- **车辆与车机工具**：车辆设置、自定义驾驶模式、音效、壁纸、NFC、车辆分享、仪表投屏与孪生仪表（功率圆环、全屏 Boost、自动重连与融合测速；具体入口按车型与固件支持显示）。
- **蓝牙外设（Android）**：只读连接第三方电量计 / BMS（ANT、彦阳 B 协议、嘉佰达、极空 JK02/JK04、蓝宝、陆行），查看电压、电流、功率、单体压差与温度。
- **iOS 系统扩展**：桌面小组件（iOS 15.4+）与锁屏实时活动 / 灵动岛（iOS 16.1+）。
- **账号与后台同步**：多账号管理、消息与任务；后台同步、通知及 Android root 保活增强均为可选，按需开启。

## 安装与使用

- **获取安装包**：Android 可通过正式分发渠道或本仓库 GitHub Releases 获取；iOS 可从本仓库 GitHub Releases 下载 unsigned IPA 后自签安装。应用内「我的」页面支持检查更新：iOS 测试通道读本仓库 GitHub Releases，正式版读产物仓库 `app/version2.json`。
- **首次使用**：安装后为空状态，按引导添加或导入账号即可。
- **自定义爱车页**　选车后长按卡片或页面空白处，拖动手柄排序，点减号移除，也可添加车机互联与投屏卡片、电池、骑行和胎压快捷按钮。布局保存在本机，所有车辆共用。
- **选择固件版本**　点爱车页左上角车名，按当前车辆选择官方（默认）或第三方 WS。Android 上的 WS 模式提供全屏投屏选项和把件按键设置入口。此选择不会安装固件。
- **应用中心**　自有和共享车辆（含租车）选择 WS 后，可从「车辆设置 → 仪表设置 → 应用中心」进入。停车挂 P 挡，连接支持 HaruKaze 的仪表热点，用匹配的认证密钥读取、安装或卸载应用。固件刷写仍限自有车辆。

## 投屏设置

普通投屏、CarLife 和 CarPlay 页面右上角提供设置入口，可选择帧率与画质，设置会保存在本机。默认优先请求 60 FPS，启动或编码失败时重试 30 FPS。

Android 手机互联、投屏导航（目的地导航和驾车巡航）及动态测试图在开始向仪表投送后，可关闭手机屏幕。续传本身不需要 Shizuku，也不会点亮手机。导航投送使用前台服务持续接收 GPS，可在投屏页或通知中停止。手机镜像仍受系统录屏和锁屏限制。第三方车联应用能否持续出画，还取决于手机系统和应用本身。

Android 10 及以上的「手机互联」提供实验性的「高德车机版·特权」投屏源。需已安装高德地图车机版，在「授权方式」中任选 Shizuku（建议 13.1 以上，需已启动）或 Root。预览和投送根据仪表有效区域等比显示；高德虚拟屏长边最多 1024 像素。点「启动预览」打开高德车机版，可在手机上点按和拖动地图。看到画面后点「投送到车机」，发送当前预览。底部「一键投送」会等高德画面就绪再连接仪表；已有预览时直接复用，投送失败后若预览仍在，可直接重试。Android 13 及以上且系统允许独立副屏时，可尝试在手机锁屏后继续投送高德，无需关闭手机锁屏或切换到 Root。此功能使用独立虚拟屏与现有仪表链路，不是 Apple CarPlay；车机版能否在副屏正常运行、适配横屏或锁屏后继续显示，取决于高德版本与手机系统，需在设备上实测。

Android 普通投屏默认使用原版尺寸，可在设置中切换全屏。CarLife 默认优先全屏，仪表拒绝或握手失败时回退原版。AE5i 高清目标码率为 6.29 Mbps，实际输出受仪表协商与手机编码能力限制。全屏与新增返回键转发需配套仪表固件支持。

iOS CarPlay 提供本机接收预览、帧率与画质设置，60 FPS 会话失败或启动超时后重试 30 FPS，仪表 TCP 输出与车把按键链路尚未接入。MFi 身份文件随宿主 target 直接打包进应用，启动时自动读取，用户无需导入，构建时也不下载。以上改动已进行离线回归，真机与实车效果待验证。

## 隐私与权限

- 不预置账号或演示数据，也不在安装后自动开启后台监控。
- 眼睛按钮只控制首页「停车位置」卡片。点击或长按卡片都能打开全屏地图，返回后保留首页的显示偏好。骑行轨迹、投屏导航和消息图片不受此开关影响。
- 通知、定位、蓝牙、媒体、悬浮窗、VPN 及 root 等能力仅在对应功能触发时按需申请。

## 仓库结构与构建

```text
.
├── app-shell/       # Android 应用（webnext）与 KMP 共享界面（composeApp）
├── ios-shell/       # iOS SwiftUI 宿主、小组件与系统扩展
├── native-shared/   # Kotlin Multiplatform 共享协议与算法
├── docs/            # 构建配置与验证 / 架构与维护 / 官方APP实现
└── tools/           # 构建、校验与发布脚本
```

本地构建需要 **JDK 21**、**Android SDK 37**；构建 iOS 另需 **macOS + Xcode 26.2**。

```bash
# Android Debug（生成 .test 并存测试包） / Release
bash app-shell/gradlew -p app-shell :webnext:assembleDebug
bash app-shell/gradlew -p app-shell :webnext:assembleRelease

# iOS Release unsigned IPA（仅 macOS）
bash tools/ci-build-ios.sh
```

私有配置（高德 Key、签名库）与 GitHub Actions 工作流见 [构建配置与验证](docs/构建配置与验证/README.md)，实现说明见 [架构与维护](docs/架构与维护/README.md)，官方协议见 [官方APP实现](docs/官方APP实现/README.md)；文档总入口是 [docs/README.md](docs/README.md)，平台工程见 [Android 工程](app-shell/README.md) 与 [iOS 工程](ios-shell/README.md)。

## 反馈问题

提交问题请附上：**应用版本、系统版本、车辆型号、复现步骤**与脱敏日志，注意不要包含密码、token、VIN 或精确位置。

## 开源依赖

下表列出直接声明的主要构建工具、运行时库及 APK 内置 3D Web 资源（完整 Android 运行时依赖与许可证见 [THIRD-PARTY-NOTICES.txt](app-shell/webnext/src/main/assets/third-party-notices/THIRD-PARTY-NOTICES.txt)）：

| 项目 | 用途 | 版本 | 范围 |
|---|---|---:|---|
| [Gradle](https://github.com/gradle/gradle) | 构建与依赖解析 | 9.6.1 | 构建时 |
| [Android Gradle Plugin](https://developer.android.com/build) | Android 打包与资源处理 | 9.3.1 | 构建时 |
| [Kotlin](https://github.com/JetBrains/kotlin) | 编译器与序列化插件 | 2.4.20 | 构建时 |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) | 跨平台 Compose UI 与资源 | 1.11.1 | 构建时 / 运行时 |
| [COUI](https://github.com/suqi8/coui) | 原生界面控件、图标、模糊与导航 | 2.3.0 | 运行时 |
| [AndroidX](https://github.com/androidx/androidx) | Activity Compose / Navigation 3 | 1.13.0 / 1.1.4 | 运行时 |
| [Kotlinx Coroutines](https://github.com/Kotlin/kotlinx.coroutines) | 协程并发 | 1.11.0 | 运行时 / 测试时 |
| [Kotlinx Serialization](https://github.com/Kotlin/kotlinx.serialization) | JSON 编解码 | 1.12.0 | 运行时 |
| [Ktor](https://github.com/ktorio/ktor) | HTTP 客户端（OkHttp / Darwin） | 3.6.1 | 运行时 / 测试时 |
| [Shizuku API / Provider](https://github.com/RikkaApps/Shizuku-API) | `dev.rikka.shizuku:api`、`dev.rikka.shizuku:provider`，高德特权投屏可选授权与用户服务，MIT | 13.1.5 | Android 运行时 |
| [libsu Service](https://github.com/topjohnwu/libsu) | `com.github.topjohnwu.libsu:service`，高德特权投屏可选 Root 服务，Apache-2.0 | 6.0.0 | Android 运行时 |
| [Okio](https://github.com/lysine-dev/okio) | HKP 解压和二进制读写，Apache-2.0 | 3.18.2 | 运行时 |
| [Bouncy Castle](https://github.com/bcgit/bc-java) | Android 仪表应用认证，Bouncy Castle Licence（MIT） | bcprov-jdk18on 1.87 | 运行时 |
| [model-viewer](https://github.com/google/model-viewer/tree/v4.0.0) | 首页 3D 车模渲染 | 4.0.0 | 运行时（Web 资源） |
| [Draco](https://github.com/google/draco/tree/1.5.6) | 3D 几何解码器 | 1.5.6 | 运行时（Web 资源） |
| [Basis Universal](https://github.com/BinomialLLC/basis_universal/tree/ba1c3e4) | KTX2 纹理转码器 | 2021-04-15-ba1c3e4 | 运行时（Web 资源） |
| [meshoptimizer](https://github.com/zeux/meshoptimizer/tree/v0.18) | 可选 Meshopt 几何解码器 | 0.18.1 | 运行时（Web 资源） |

内置 3D Web 资源的来源与 SHA-256 清单见 [vehicle-viewer-assets.json](app-shell/webnext/src/main/assets/third-party-notices/vehicle-viewer-assets.json)，维护说明见 [首页 3D 与小组件](docs/架构与维护/13-首页3D与小组件.md)。

## 协议移植与致谢

以下项目以源码适配或协议参考方式集成，非独立 Gradle 依赖：

- **Android 仪表投屏 / CarLife**：CarWithin（`856a1a5`）、CarNine（`f97b930`）、KCP（移植自 Ninebot Pro `0cf3a6e`）
- **iOS CarPlay 仪表投屏**：ZYNPG_JH、TDSCarKit、OpenXPlay、BigInt（基线 `c3f6ea8c`）
- **蓝牙外设 / BMS 只读协议**：麻衣 BMS（`maibms` / `ant_bms_open`，MIT，许可文本见 [maibms-MIT.txt](app-shell/webnext/src/main/assets/third-party-notices/maibms-MIT.txt)）
