# 几何面板

几何面板是面向 ZEEHO / 极核车主的 Android 客户端，采用 Kotlin、Jetpack Compose 和 COUI 构建。它把车辆状态、骑行与充电记录、电池信息和常用车机工具放在一个原生应用中；部分操作依赖车辆型号、账号权限、网络和车机连接状态。

Android 应用使用独立包名 `io.github.lswlc33.zeehocoui`，可与旧版面板并行安装。当前分发平台为 Android；仓库另提供基于同一 COUI 2.1.0 的 iOS 源码与独立 Xcode 宿主，尚未在 Apple 环境完成编译、安装或实车验证，不表示已有 iOS 发布包。iOS 源码包含 COUI 账号/车辆页面、桌面小组件和锁屏/灵动岛接线；小组件数据共享与独立刷新授权均由用户显式开启。构建方法与当前功能边界见 [iOS 构建说明](ios-shell/README.md)。本项目不提供网页客户端。

**项目阶段：Beta（0.x，持续迭代）**。源码版本不等于线上发布版本，最新可下载版本以应用内更新清单为准。当前版本不是稳定版承诺，功能覆盖、兼容性与车辆支持仍在迭代。

## Android 功能

- **车辆概览**：查看已关联车辆的状态、位置和常用信息；地址与地图默认隐藏，可在应用内显式开启。
- **行程与用车记录**：浏览骑行统计、单次行程、充电记录与胎压历史。
- **电池信息**：查看电池健康估算、容量、周期历史、OCV 和充电详情。估算依赖有效记录，样本不足时可能不显示结果，不应替代专业检测。
- **车辆与车机工具**：按车型和车辆能力使用车辆设置、音效、壁纸、NFC、分享、投屏及相关工具；并非所有车辆或固件都支持全部功能。
- **蓝牙外设**：在「车辆设置 → 智能外设 → 连接外部设备」发现并确认电量计或 BMS 家族，连接后查看电压、电流、功率、单体压差、温度和充放状态；爱车页停车卡下方同步显示六项数据。记住一个设备后，在应用前台启动或重新进入前台时自动尝试重连；后台会释放连接，不承诺后台持续采集。当前只读适配 ANT、彦阳 B 协议、嘉佰达、极空 JK02/JK04、蓝宝、陆行，型号间可回传字段不同；不支持或未知字段显示「—」。其他家族仅提供识别提示，识别不等于协议验证，真实外设兼容性仍需联调。
- **账号与任务**：管理显式添加的账号、查看消息和可用任务，并管理壁纸、车辆模型等内容。
- **后台同步**：由用户主动开启，可按需设置通知、系统后台权限；root 增强需要用户发起授权，不是应用运行的前提。

功能入口会随版本和车辆能力变化。真实车辆写入、NFC 配对、投屏、后台保活等行为受 Android 版本、厂商系统、车辆及网络条件影响；模拟器或离线测试不代表实车验证。

## 安装与开始

请从项目维护者提供的官方 Android 分发渠道获取安装包，并在安装前核对应用名称、版本和发布说明。安装后，按应用内提示添加或导入自己的账号，再选择车辆。首次启动不会自动登录、填入测试账号或展示演示车辆。

迁移采用用户主动选择的本地文件。在旧 App 的「迁移到几何面板」检查数据并导出完整 ZIP，再在新版「备份与迁移」选择文件、核对分类数量并确认导入；也兼容仅含账号的旧 JSON 备份。完整文件包含账号与车辆资料、设置、电量和充电历史、骑行、自定义图像与车模及保留日志。旧 App 自行解密可恢复的历史和钥匙资料，新版重新加密钥匙；无法完整读取时停止导出并保留源数据。系统权限、小组件实例、蓝牙绑定和本机钥匙身份需要重新设置；旧版车图、车模及专有资料若缺少属主证明，只会私有留档，不会自动启用；后台上传不会自动恢复。文件含敏感资料且未设密码，请只保存在自己的手机，核对完成后删除。

## 隐私与权限

账号凭据由用户显式添加或导入。应用不会在首次安装时替用户填入账号或启动监控。位置地址和地图默认隐藏，并由同一个应用内开关控制；未开启显示时，相关地图与地址不应展示。

通知、定位、媒体、悬浮窗、VPN、root 等能力只在相应功能需要时由 Android 或管理器请求。请在授权前确认功能用途；拒绝可选权限可能使对应功能不可用。后台悬浮窗只能降低进程被回收的概率，不保证准时采样，也不能绕过系统后台配额。

## 更新与支持

应用内「我的」页面提供版本检查和更新。安装包会校验清单中提供的包名、版本及可用的大小或 SHA-256 信息；发布状态以当前线上更新清单为准。不要将源码版本号或本地构建包视为已发布版本。

遇到问题时，请通过获取安装包的项目维护者渠道提交：应用版本、Android/系统版本、车辆型号、复现步骤和相关脱敏日志。请勿发送账号密码、完整 token、VIN、精确位置或未经脱敏的抓取内容。

## 开源依赖

下表列出 Gradle 中直接声明的主要开源构建工具、应用/共享模块依赖，以及随 APK 内置的浏览器运行时。传递依赖、测试专用依赖和 Android SDK 未逐项展开。分发时须保留相应许可证、NOTICE 和版权声明；完整证据另随安装包提供。

| 项目 | 用途 | 声明版本 | 范围 | 许可证 |
|---|---|---:|---|---|
| [Gradle](https://github.com/gradle/gradle) | 构建自动化与依赖解析 | 9.6.1 | 构建时 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| [Android Gradle Plugin](https://developer.android.com/build) | Android 打包、资源处理与构建任务 | 9.3.1 | 构建时 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| [COUI](https://github.com/suqi8/coui) | 原生界面、偏好控件、图标、模糊效果及共享导航 | 2.1.0 | 运行时 | [Apache-2.0](https://github.com/suqi8/coui/blob/550c1c51a18ca97eec7b706cdafb2a8fb6da4ff0/LICENSE) |
| [Kotlin](https://github.com/JetBrains/kotlin) | Kotlin 编译器与序列化插件 | 2.4.20 | 构建时 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) | Compose UI 构建插件与资源库 | 1.11.1 | 构建时 / 运行时 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| [AndroidX](https://github.com/androidx/androidx) | Activity Compose 与 Navigation 3 | 1.13.0 / 1.1.4 | 运行时 | [Apache-2.0](https://github.com/androidx/androidx/blob/androidx-main/LICENSE.txt) |
| CarWithin / CarNine / KCP | 安卓 CarLife 会话、极核仪表传输和触控 | CarWithin `856a1a5`，CarNine `f97b930`，KCP 随 Ninebot Pro `0cf3a6e` 移植 | Android 运行时 | [AGPL-3.0-only、Apache-2.0、MIT](app-shell/webnext/src/main/assets/licenses/carlife/THIRD_PARTY_NOTICES.md) |
| ZYNPG_JH / TDSCarKit / OpenXPlay / BigInt | iOS CarPlay 会话、极核仪表输出与协议依赖 | 取自旧面板 CarPlay 同步基线 `c3f6ea8c` | iOS 运行时 | [AGPL-3.0-only、GPL-3.0-or-later、MIT](ios-shell/CarPlay/THIRD_PARTY_NOTICES.txt) |
| [Kotlinx Coroutines](https://github.com/Kotlin/kotlinx.coroutines) | 异步任务与并发；coroutines-test 仅合成测试 | 1.11.0 | 运行时 / 测试时 | [Apache-2.0](https://github.com/Kotlin/kotlinx.coroutines/blob/master/LICENSE.txt) |
| [Kotlinx Serialization](https://github.com/Kotlin/kotlinx.serialization) | 共享数据的 JSON 编解码 | 1.12.0 | 运行时 | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| [Ktor](https://github.com/ktorio/ktor) | 共享 HTTP、JVM OkHttp 与 iOS Darwin 引擎；Mock 仅测试 | 3.6.1 | 运行时 / 测试时 | [Apache-2.0](https://github.com/ktorio/ktor/blob/3.6.1/LICENSE) |
| [model-viewer](https://github.com/google/model-viewer/tree/v4.0.0) | 首页车辆 3D 完整 UMD，含上游打包依赖 | 4.0.0 | 运行时（APK 浏览器资源） | Apache-2.0；内嵌依赖另含 MIT、BSD-3-Clause |
| [Draco](https://github.com/google/draco/tree/1.5.6) | 几何解码器（JS fallback / WASM） | 1.5.6 | 运行时（按模型需要加载） | Apache-2.0（完整上游声明随包保留） |
| [Basis Universal](https://github.com/BinomialLLC/basis_universal/tree/ba1c3e4) | KTX2 纹理转码器（JS / WASM） | 2021-04-15-ba1c3e4 | 运行时（按模型需要加载） | Apache-2.0 |
| [meshoptimizer](https://github.com/zeux/meshoptimizer/tree/v0.18) | 可选 Meshopt 几何解码器（classic script） | 0.18.1 | 运行时（宿主显式配置） | MIT |

外设家族识别及部分只读协议移植自麻衣 BMS（maibms / ant_bms_open，Copyright © 2026 lswlc33），采用 MIT 许可证；属于适配源码，不是新增 Gradle 依赖。完整许可随 APK 的 `assets/third-party-notices/maibms-MIT.txt` 分发。

`native-shared` 是本项目维护的共享业务模块，不是第三方库。发布安装包时还应检查最终 APK 的完整依赖及许可证声明；上表不是传递依赖的完整 SBOM。

APK 的 `assets/third-party-notices/` 附带按实际 `releaseRuntimeClasspath` 核对的运行时依赖清单、许可证、NOTICE 和版权材料；独立的 [浏览器资源清单](app-shell/webnext/src/main/assets/third-party-notices/vehicle-viewer-assets.json) 记录本地 3D 运行时、内嵌依赖、原文来源和 SHA-256，不计入 Maven 组件数量。宿主静态属性、固定资源路径和版本取证见 [3D 运行时维护说明](docs/架构与维护/首页3D运行时.md)。维护者可用 [Gradle 导出脚本](tools/coui-third-party-notices.init.gradle) 导出当前依赖，再执行 `node tools/coui-third-party-notices.mjs check --runtime <导出文件> --apk <安装包>` 核对清单与实际包内容；`node tools/vehicle-viewer-assets.mjs` 可离线检查浏览器资源哈希、格式及解码器初始化。变更依赖后需重新取证和复核，不能沿用旧清单。

## 项目与许可

本项目源自旧 Web 面板的独立 Android 原生迁移工程，并复用部分 Java 业务能力；iOS 使用新增的 Compose Multiplatform 共享界面与原生平台接口，不加载旧 Web 面板。新安装默认空账号待登录。普通构建不包含演示数据与测试入口；迁移验证材料只由显式启用的隔离测试构建加载。

当前仓库没有发布本项目源码的开源许可证。上游依赖采用开源许可证，不代表本项目源码也已获准自由使用或再分发。
