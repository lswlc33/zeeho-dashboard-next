# 统一投送引擎 · 第三轮（移除旧链路，以 CarWithin 为唯一引擎）

> 2026-12-26。本文件是第三轮的**唯一执行依据**，覆盖前两轮计划中冲突的内容。

## 0. 用户指令（本轮）

> 移除项目原本的所有投屏链路实现，从上游 CarWithin 和 CarMode 中搬新的投屏实现，并抽象成通用实现，供三个功能分别使用：手机镜像投屏、导航投屏、车联投屏。

## 1. 事实核对（必须如实）

| 项 | 结论 | 证据 |
| --- | --- | --- |
| CarWithin 上游形态 | 本机参考仓库 `xmz28/CarWithin`（commit `dfe7cb8`）是**纯 iOS/Swift** 项目，无 Android 代码 | `Sources/TDSCarKitCore`、`App/*.swift` |
| CarWithin Android 引擎 | **已在仓库内**：`app-shell/webnext/src/main/java/com/example/carwithin/`（约 5300 行），来自 CarWithin Android 分支 `android-v1.1.3`（PR #232/#258）与 `xmz28/ninebot_pro`。含 `MirrorSession`、`TailingConnection`（PXC 协议）、`P2pController`、`CarLifeLink`（CarLife 4.x，源自 CarNine，Apache-2.0）、`InstrumentOutput`、`StreamProfile`、`GpuEncoderSurface` | `LocalCarLifeHost.kt:9`、`vendor/carlife/CarLifeLink.java:1` |
| CarMode 源码 | **本机不存在**（全盘常见位置均无），CarWithin 文档亦未引用。无法搬运 | 全盘 `find` 零命中 |
| 旧投屏链路 | `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/` 中的整屏镜像引擎：`CastService`、`CastEncoder`、`CastFramePuller`、`CastControlChannel`、`CastMediaChannel`、`CastWire`、`CastTiers`、`ZeehoCastBridge`、`ZeehoCastShell`。与 CarWithin 的 `MirrorSession`+`TailingConnection` 是**同一 PXC 协议的另一套实现** | `cast/README.md`；`TailingConnection.java:55-73` |
| `cast/` 中被非投屏功能复用的基础设施 | `CastProfile`（配对凭证）、`CastP2pLink`（Wi-Fi Direct + SSID 判定）、`CastStatusSocket`（10930 连接器）、`EasyConnDiscovery`（NSD 发现）、`CastErrors`。被 `WallpaperActivity`、`WallpaperTransferJobs`、`VehicleP2pConnection`、`TailingConnection` 使用 | grep 审计 |

## 2. 方案

### 2.1 删除旧投屏引擎
- 删除：`CastService`、`CastEncoder`、`CastFramePuller`、`CastControlChannel`、`CastMediaChannel`、`CastWire`、`CastTiers`、`ZeehoCastBridge`、`ZeehoCastShell`、`cast/README.md`。
- 移除 Manifest 中 `CastService` 声明与 WebView JS 桥安装（`MainActivity`）。
- 旧 `MediaHostPort.cast()` / `UnifiedProjectionTarget.Screen` 语义消失，整屏镜像改走 CarWithin 引擎。

### 2.2 解耦并迁移中性基础设施
- `CastProfile`、`CastP2pLink`、`CastStatusSocket`、`EasyConnDiscovery`、`CastErrors` 迁入 `io.github.lswlc33.zeehowebnext.vehiclelink`（中性命名，不再叫 cast），所有引用点改 import。行为不变。
- 不再有任何"投屏"代码在 `cast` 包里；`cast` 包整体消失。

### 2.3 CarWithin 引擎通用化（唯一的投送引擎）
三种内容都归结为 **`MirrorSession.FrameSource`**（一个 `draw(canvas)` 帧源），交给同一个 `InstrumentOutput` → `MirrorSession` → `TailingConnection` 输出会话：

| 内容 | 帧源 | 现状 |
| --- | --- | --- |
| 手机镜像 | MediaProjection → ImageReader → `VideoPreview`（`ProjectionService.startLocalScreenCapture`） | 已存在 |
| 手机互联 | 本机车联 App（CarLife/CarWith/OPPO Car+/vivo Jovi）→ `CarLifeLink` → `SurfaceAvcDecoder` → `VideoPreview` | 已存在 |
| 投屏导航 | `ProjectionNavigationRenderer`（MapLibre 快照 + HUD，离线兜底）→ `VideoPreview` | 已存在 |

通用入口：`ProjectionService.project(content: ProjectionContent)`：
- `content = Screen(resultCode, resultData)` / `CarLink(host)` / `Navigation(args)`
- 内部统一：`ensureInstrumentRoute()` → 启动对应帧源 → `startOutput(false)`。
- 动态图测试 = `startOutput(testPattern = true)`（`TestPattern`）。

### 2.4 车机分类与车联协议（参照上游）
- 车机分类表直接用引擎里的 `InstrumentModel`（7 个极核车型，比上游 iOS 的 4 档更全），经 `carLife("model")` 生效。
- 车联协议宿主用引擎里的 `LocalCarLifeHost`（小米 CarWith / OPPO Car+ / vivo Jovi / 百度 CarLife+ / 荣耀），经 `carLife("host")` 生效，UI 只列已安装的。

### 2.5 iOS 边界（如实）
- iOS 仓库已有 `IosMediaHostPort`：ReplayKit 录屏 + CarPlay 配件会话；**没有** CarLife 解码器、没有导航帧生产者。上游 CarWithin iOS 是"接收 CarPlay 再转发"的角色，与本仓库 iOS 现有 CarPlay 桥方向不同。
- 本轮 iOS：手机互联走既有 CarPlay 桥；手机镜像走 ReplayKit（既有）；投屏导航**明确不可用**（与 `coui-ios-unified-projection-contract` 现有断言一致），不假报。
- 从 CarWithin iOS 搬 `TailingConnection.swift`/`ZeehoOutput.swift` 到 iOS 属于后续独立工作（需 macOS/Xcode 验证，本机无法构建 iOS）。

## 3. 执行顺序（每步保持可编译）

- [ ] S1 `cast` 中性基础设施迁入 `vehiclelink` 包，改所有 import。
- [ ] S2 `ProjectionService` 增加通用 `project(content)`，整屏镜像不再依赖 `CastService`。
- [ ] S3 `AndroidMediaHostPort`：删除 `cast()` 与旧 action，新增 `project(action, content)`；快照合并为单一 `projection` 状态。
- [ ] S4 共享层：`MediaHostPort.unifiedProjection` 改为 `project(identity, content, action, args)`；`MediaProjectionHostAdapter` 对接。
- [ ] S5 删除旧投屏引擎 9 个文件、Manifest 声明、`MainActivity` 桥、`AppLog` 清理调用。
- [ ] S6 页面：三种模式各自的预览与步骤；投放设置页纯 COUI；导航地图走 `HistoryHostPort.ProjectionMap3D`。
- [ ] S7 契约测试、Kotlin 测试、debug/release 构建、文档。
