# Android 构建

本文说明 Android 侧的变体、命令、产物与包隔离。结论：**日常用 `:webnext:assembleDebug`（真实账号测试包），分发给用户用 `:webnext:assembleRelease`（需正式签名配置）；`:webnext:assembleShip` 是带完整 R8 的 Debug 签名包**。

## 调用方式

在仓库根执行（Windows 用 `app-shell\\gradlew.bat -p app-shell`，参数相同）：

```bash
bash app-shell/gradlew -p app-shell :webnext:assembleDebug
bash app-shell/gradlew -p app-shell :webnext:assembleRelease
bash app-shell/gradlew -p app-shell :webnext:assembleShip
```

共享模块的测试与编译：

```bash
cd app-shell
./gradlew :composeApp:compileKotlinJvm :composeApp:jvmTest :native-shared:jvmTest \
          :webnext:compileDebugKotlin :webnext:testDebugUnitTest --no-daemon --console=plain
```

CI 用 `--console=plain --no-configuration-cache --no-build-cache -x :webnext:lintVitalRelease`：不写配置缓存与构建缓存，是为了不把注入的凭据留在缓存目录，并跳过与发布无关的 lint 生命期任务。

## 变体与身份

| 变体 | applicationId | 显示名 | 签名 | 用途 |
| --- | --- | --- | --- | --- |
| `debug` | `io.github.lswlc33.zeehocoui.test` | 几何面板 KMP Test | Debug | 真实账号/实车验证；与标准包并存 |
| `ship` | `io.github.lswlc33.zeehocoui` | 几何面板 | Debug | 需要 R8 体积/行为核对时的覆盖安装包 |
| `release` | `io.github.lswlc33.zeehocoui` | 几何面板 | 正式（有配置时） | 分发与发布；无配置时仅验证编译与 R8 |

- 版本号单源：`app-shell/gradle.properties` 的 `webnext.versionCode` / `webnext.versionName`。改版本必须走[发布流程](05-发布流程.md)，不要在构建命令里临时改。
- Debug 的 `.test` 后缀是身份隔离，不是"打开演示数据"的开关：`app-shell/webnext/build.gradle.kts` 里 `androidComponents.finalizeDsl` 把 debug 源集根指向 `src/isolated-debug-disabled`，标准构建不接入演示账号、探针 Activity 或验收源集。
- `ship` 与 `release` 都开 `isMinifyEnabled` + `isShrinkResources`（`proguard-android-optimize.txt`）。`ship` 用 Debug 签名只是为了能直接覆盖安装到已装同身份设备，**不能当作正式分发包**。
- `UPDATE_CHANNEL`、`CI_RUN_ID`、`CI_RUN_ATTEMPT`、`CI_COMMIT` 由 `build.gradle.kts` 注入：同时满足 `GITHUB_ACTIONS=true` 与 `RELEASE_CHANNEL=prerelease` 才写 `ci`，其余一律 `repository`。本地构建不会变成 CI 更新渠道。
- `AMAP_*` 与签名都不随 `applicationIdSuffix` 自动改写，配置方式见[01 环境与私有配置](01-环境与私有配置.md)。

包隔离的连带影响：

- 清单里的更新 provider 用 `${applicationId}.update`，运行代码按当前包名生成并校验同一 authority，测试包与标准包不冲突。
- 类命名空间仍是 `io.github.lswlc33.zeehowebnext`，服务、接收器与 Activity 类名不随安装包名改写。
- 快捷方式 `targetPackage` 与小组件、快捷设置磁贴按各自包隔离：测试包的桌面实例要单独建立，授权也要单独给。
- 更新检查按当前 applicationId 校验清单与 APK 包名，所以正式包不会成为 `.test` 包的原位更新。
- 旧 root 保活支持包的名单只覆盖历史包名，不能把该模块状态当成测试包 root 增强的验收。

## 产物路径

| 变体 | 路径 |
| --- | --- |
| debug | `app-shell/webnext/build/outputs/apk/debug/webnext-debug.apk` |
| release | `app-shell/webnext/build/outputs/apk/release/webnext-release.apk` |
| ship | `app-shell/webnext/build/outputs/apk/ship/` |

产物大小、耗时与签名指纹不写进文档：它们随依赖与机器变化，核对时以当次构建为准。

## 校验

```bash
# 签名（CI 同款命令）
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify app-shell/webnext/build/outputs/apk/release/webnext-release.apk
# 包名 / 版本 / 是否混入隔离材料
node tools/release-inspect.mjs
node tools/release-inspect.mjs <apk>
```

`release-inspect.mjs` 不带参数时检查源码材料，带 APK 路径时额外检查包名、标志与隔离材料。没有正式签名配置时，Release 只用于验证编译与 R8，**不是可发布安装包**——这一点只能靠 `apksigner verify` 与实际证书核对，不能只看任务名。

## 边界与坑

- 改共享代码后只编 `:webnext` 不够：`composeApp` 的 JVM 与 `native-shared` 的单测是独立门，见[04 验证](04-验证.md)。
- 资源侧有两处刻意的裁剪：`ignoreAssetsPattern` 从 APK 剔除审计原始附件与冗余解码器（`poms`、`texts`、`inventory.json`、`draco_decoder.js`、`basis_transcoder.*`），仓库源文件保持完整；语言只保留 `zh`、`b+zh+Hant`、`en`。
- 安装包只打包 `arm64-v8a`（32 位与 x86 模拟器不再支持），并把 `.so` 改为压缩存放（`jniLibs.useLegacyPackaging = true`，安装时解压）：MapLibre 原生库按 ABI 各占约 10–13 MB，裁剪后正式包约 10 MB，低于产物仓库 Cloudflare 静态资源 25 MiB 的单文件上限，安卓新版因此保留 Cloudflare 下载线路。
- `debug` 源集被重定向，任何放在 `app-shell/webnext/src/debug/` 的验证代码都不会进包；探针/验收包请用既有隔离 init 脚本与独立身份，不要改标准变体。
- 构建成功不等于真机可装：签名、包名、目标设备架构与系统版本都要另核。
