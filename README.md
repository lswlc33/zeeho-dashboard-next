# 几何面板

面向 ZEEHO / 极核车主的第三方原生客户端，基于 Kotlin、Compose Multiplatform 与 [COUI](https://github.com/suqi8/coui) 构建。

- **Android**：包名 `io.github.lswlc33.zeehocoui`，支持 Android 8.0+（`minSdk 26` / `targetSdk 35` / `compileSdk 37`），可与旧版面板并装。
- **iOS**：包名 `io.github.lswlc33.zeehocoui.ios`，支持 iOS 15.0+（arm64），复用 Compose Multiplatform 共享界面并接入原生小组件、灵动岛与 CarPlay 仪表投屏；CI 产出未签名 IPA，需自签安装。

## 主要功能

- **车辆概览**：实时车况、3D 车模与独立车身改色页；车辆地址与地图默认隐藏，可在应用内随时开关。
- **骑行与电池**：行程统计、充电与胎压记录；Android 支持基于历史记录估算电池健康/容量，查看周期历史与 OCV。
- **车辆与车机工具**：车辆设置、自定义驾驶模式、音效、壁纸、NFC、车辆分享、仪表投屏与孪生仪表（功率圆环、全屏 Boost、自动重连与融合测速；具体入口按车型与固件支持显示）。
- **蓝牙外设（Android）**：只读连接第三方电量计 / BMS（ANT、彦阳 B 协议、嘉佰达、极空 JK02/JK04、蓝宝、陆行），查看电压、电流、功率、单体压差与温度。
- **iOS 系统扩展**：桌面小组件（iOS 15.4+）、锁屏实时活动 / 灵动岛（iOS 16.1+）、仪表 CarPlay 投屏（iOS 16+）。
- **账号与后台同步**：多账号管理、消息与任务；后台同步、通知及 Android root 保活增强均为可选，按需开启。

## 安装与使用

- **获取安装包**：Android 可通过正式分发渠道或本仓库 GitHub Releases 获取；iOS 可从本仓库 GitHub Releases 下载 unsigned IPA 后自签安装。应用内「我的」页面支持检查更新。
- **首次使用**：安装后为空状态，按引导添加或导入账号即可。

## 隐私与权限

- 不预置账号或演示数据，也不在安装后自动开启后台监控。
- 位置地址与地图默认隐藏，由应用内统一开关控制。
- 通知、定位、蓝牙、媒体、悬浮窗、VPN 及 root 等能力仅在对应功能触发时按需申请。

## 仓库结构与构建

```text
.
├── app-shell/       # Android 应用（webnext）与 KMP 共享界面（composeApp）
├── ios-shell/       # iOS SwiftUI 宿主、小组件与 CarPlay 模块
├── native-shared/   # Kotlin Multiplatform 共享协议与算法
├── docs/            # 构建、架构与维护文档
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

私有配置（高德 Key、签名库）与 GitHub Actions 工作流说明见 [构建与配置](docs/构建与配置.md)，其余文档见 [docs/README.md](docs/README.md)、[Android 工程](app-shell/README.md) 与 [iOS 工程](ios-shell/README.md)。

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
| [COUI](https://github.com/suqi8/coui) | 原生界面控件、图标、模糊与导航 | 2.1.0 | 运行时 |
| [AndroidX](https://github.com/androidx/androidx) | Activity Compose / Navigation 3 | 1.13.0 / 1.1.4 | 运行时 |
| [Kotlinx Coroutines](https://github.com/Kotlin/kotlinx.coroutines) | 协程并发 | 1.11.0 | 运行时 / 测试时 |
| [Kotlinx Serialization](https://github.com/Kotlin/kotlinx.serialization) | JSON 编解码 | 1.12.0 | 运行时 |
| [Ktor](https://github.com/ktorio/ktor) | HTTP 客户端（OkHttp / Darwin） | 3.6.1 | 运行时 / 测试时 |
| [model-viewer](https://github.com/google/model-viewer/tree/v4.0.0) | 首页 3D 车模渲染 | 4.0.0 | 运行时（Web 资源） |
| [Draco](https://github.com/google/draco/tree/1.5.6) | 3D 几何解码器 | 1.5.6 | 运行时（Web 资源） |
| [Basis Universal](https://github.com/BinomialLLC/basis_universal/tree/ba1c3e4) | KTX2 纹理转码器 | 2021-04-15-ba1c3e4 | 运行时（Web 资源） |
| [meshoptimizer](https://github.com/zeux/meshoptimizer/tree/v0.18) | 可选 Meshopt 几何解码器 | 0.18.1 | 运行时（Web 资源） |

内置 3D Web 资源的来源与 SHA-256 清单见 [vehicle-viewer-assets.json](app-shell/webnext/src/main/assets/third-party-notices/vehicle-viewer-assets.json)，维护说明见 [首页 3D 运行时](docs/架构与维护/首页3D运行时.md)。

## 协议移植与致谢

以下项目以源码适配或协议参考方式集成，非独立 Gradle 依赖：

- **Android 仪表投屏 / CarLife**：CarWithin（`856a1a5`）、CarNine（`f97b930`）、KCP（移植自 Ninebot Pro `0cf3a6e`）
- **iOS CarPlay 仪表投屏**：ZYNPG_JH、TDSCarKit、OpenXPlay、BigInt（基线 `c3f6ea8c`）
- **蓝牙外设 / BMS 只读协议**：麻衣 BMS（`maibms` / `ant_bms_open`，MIT，许可文本见 [maibms-MIT.txt](app-shell/webnext/src/main/assets/third-party-notices/maibms-MIT.txt)）
