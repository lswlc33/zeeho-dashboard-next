# 统一投送工作区与三类投送链路重写实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将车辆设置中的旧投屏/车联入口替换为手机镜像、手机互联、投屏导航三个统一投送工作区，并以同一个投送状态机连接 Android 与 iOS 的真实宿主能力。

**Architecture:** commonMain 提供 `ProjectionMode`、`ProjectionContent`、`ProjectionSnapshot`、日志格式、状态机、共享页面和设置页；页面只调用 `ProjectionHostPort`。Android 与 iOS 的宿主从已有低层能力重新封装为同一接口，分别负责 MediaProjection/CarLife/CarWith/EasyConn 和 ReplayKit/CarPlay/CarLife/MapKit；旧页面路由从车辆设置目录移除。

**Tech Stack:** Kotlin Multiplatform, Compose Multiplatform, COUI 2.3.0, Android MediaProjection/VirtualDisplay/MediaCodec/Wi-Fi Direct, iOS ReplayKit/CarPlay/MapKit, Compose resources, Node.js contract tests.

**Spec:** `docs/superpowers/specs/2026-12-26-unified-projection-redesign-design.md`

## Global Constraints

- 共享 UI 必须放在 `app-shell/composeApp/src/commonMain`，使用现有 COUI 2.3.0。
- Android `minSdk=26`、`targetSdk=35`、`compileSdk=37`、JVM target 17，不增加未经核对的依赖。
- 页面必须使用 `CouiPage` / `CouiPageScaffold`；浮动底栏必须有 `FloatingNavigationBarScrim`，Overlay 必须位于 Scaffold overlay 宿主中。
- 所有用户文案使用 Compose Multiplatform 双语资源；颜色使用 `COUITheme` token。
- Android 与 iOS 平台差异只能来自 `AppHostCapabilities` 和 `ProjectionHostPort`，不能在页面维护隐式白名单。
- 日志只写本地时间加脱敏事件，禁止写入 VIN、Wi-Fi 密码、原始二维码、位置坐标和视频内容。
- 写操作、车机操作和系统授权遵循现有确认、身份归属、取消和迟到结果丢弃契约。
- 真实车机、真实账号、真实 CarPlay/CarLife 和真实地图服务未验证前，不得把模拟宿主或静态构建写成实车验收。

## Review Focus

- **账号/车辆切换期间的迟到结果：** 旧会话的连接或首帧不得污染新身份；由 `ProjectionOrchestrator` 会话代次测试覆盖。
- **权限未授权和系统拒绝：** 一键投放必须停在 `AwaitingPermission` 或 `Failed`，不能显示已投送；由 Android/iOS 宿主契约覆盖。
- **CarLife/CarWith/CarPlay 源未出画：** 启动本机工具只代表受理，必须等待真实源状态；由车联状态测试覆盖。
- **日志敏感字段与空日志：** 复制内容始终有时间格式，脱敏和空态可用；由日志纯逻辑测试覆盖。
- **小预览误触与横屏恢复：** 预览卡片不响应内部地图控件，进入查看器后才交互，退出恢复竖屏；由页面源码契约和查看器状态测试覆盖。

---

### Task 1: 建立共享投送领域模型与状态机

**Files:**
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/projection/ProjectionModels.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/projection/ProjectionLog.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/projection/ProjectionOrchestrator.kt`
- Create: `app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/projection/ProjectionOrchestratorTest.kt`
- Create: `test/coui-projection-domain-contract.mjs`

**Interfaces:**
- Produces `ProjectionMode { Mirror, CarLink, Navigation }`, `ProjectionStep`, `ProjectionPhase`, `ProjectionSettings`, `ProjectionContent`, `ProjectionRequest`, `ProjectionLogEntry`, `ProjectionSnapshot`.
- Produces `ProjectionOrchestrator.start(request)`, `ProjectionOrchestrator.stop()`, `ProjectionOrchestrator.runDynamicTest(request)`, `ProjectionOrchestrator.copyableLogs()`.
- `ProjectionLogEntry.format()` returns `yyyy-MM-dd HH:mm:ss.SSS 事件` and redacts sensitive values before storage.

- [ ] **Step 1: Write tests for mode step order, one click behavior, stale session rejection, stop idempotency, log format and redaction.**
- [ ] **Step 2: Run `node test/coui-projection-domain-contract.mjs` and the focused common test; confirm failure before implementation.**
- [ ] **Step 3: Implement immutable models and a serial session token in `ProjectionOrchestrator`; map Mirror to permission → vehicle output, CarLink to local source → vehicle output, Navigation to navigation content → vehicle output.**
- [ ] **Step 4: Ensure all success transitions require host callbacks (`sourceReady`, `connected`, `firstFrame` or `mapReady`); system request acceptance alone cannot enter `Streaming`.**
- [ ] **Step 5: Run the focused tests and Node contract; expected PASS.**

### Task 2: Add the unified platform boundary and host adapters

**Files:**
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/ProjectionHostPort.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ZeehoCouiApp.kt`
- Modify: `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMainActivity.kt`
- Modify: `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt`
- Modify: `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosMediaHostPort.kt`
- Modify: `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosCarPlayBridge.kt`
- Create: `app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/platform/ProjectionHostPortContractTest.kt`

**Interfaces:**
- `ProjectionHostPort` exposes `capabilities`, `snapshot: StateFlow<ProjectionSnapshot>`, `settings()`, `saveSettings()`, `requestScreenCapturePermission()`, `start(request)`, `stop()`, `runDynamicTest(request)`, `availableCarLinkProtocols()`, `copyLogs()`, `enterLandscapeViewer()`, `exitLandscapeViewer()`, and Compose slots `Preview()` / `LandscapeViewer()`.
- `LocalProjectionHostPort` defaults to `NoProjectionHostPort`.
- `MediaProjectionHostAdapter(media: MediaHostPort, carPlay: IosCarPlayBridge)` translates existing low-level events into the new model while the platform transport is being rewritten; pages do not call `cast`, `carLife` or `IosCarPlayBridge` directly.

- [ ] **Step 1: Add interface and no-op implementation with explicit unsupported states.**
- [ ] **Step 2: Add adapter logic for Mirror, CarLink and Navigation, including status polling, stop cleanup, source readiness and first-frame state.**
- [ ] **Step 3: Inject the adapter in Android `CouiMainActivity` and iOS `MainViewController` using the existing media host and iOS bridge; provide it through `LocalProjectionHostPort`.**
- [ ] **Step 4: Move old page-specific calls behind the adapter and mark the old `MediaHostPort.cast()` / `carLife()` page-facing usage deprecated.**
- [ ] **Step 5: Run common host contract tests and compile the common source set.**

### Task 3: Implement Android unified transport and connection settings

**Files:**
- Create: `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/projection/AndroidProjectionTransport.kt`
- Create: `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/projection/AndroidProjectionSettingsStore.kt`
- Modify: `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidMediaHostPort.kt`
- Modify: `app-shell/webnext/src/main/AndroidManifest.xml`
- Create: `test/coui-android-projection-transport-contract.mjs`

**Interfaces:**
- `AndroidProjectionTransport` owns one session for `ProjectionRequest`, delegates discovery/control/media to the new generic session, and reports `ProjectionPhase` events.
- It must support `FullScreenMirror` through MediaProjection, `LocalCarLink` through the installed CarLife/CarWith host, and `NavigationMap` through the same video output session.
- `AndroidProjectionSettingsStore` persists settings by account and VIN without exposing password values to logs.

- [ ] **Step 1: Write the contract for target dimensions, protocol selection, P2P/manual connection distinction, first-frame timeout and idempotent stop.**
- [ ] **Step 2: Extract the reusable connection/encoder lifecycle from the old host into `AndroidProjectionTransport`; keep 10920/10921/10922 and 10930 behavior in the new owner.**
- [ ] **Step 3: Connect MediaProjection permission callbacks and system revocation to `AwaitingPermission` / `Failed` / `Stopping`.**
- [ ] **Step 4: Connect CarLife/CarWith source and output to the same transport session; use actual installed package detection for protocol choices.**
- [ ] **Step 5: Add target model and automatic/manual Wi-Fi settings persistence and dynamic test output.**
- [ ] **Step 6: Run the Android source contract and `node test/coui-carlife-projection-runtime.mjs`; document that Wi-Fi Direct and real vehicle output remain unverified.**

### Task 4: Implement iOS unified ReplayKit, CarPlay/CarLife and MapKit host

**Files:**
- Create: `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosProjectionHostPort.kt`
- Create: `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosProjectionMapHost.kt`
- Modify: `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosMediaHostPort.kt`
- Modify: `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt`
- Modify: `ios-shell/ZeehoCouiApp/ScreenCastBridge.swift`
- Modify: `ios-shell/ZeehoCouiApp/CarPlayBridge.swift`
- Modify: `ios-shell/ZeehoCouiApp/CarPlay/CarPlaySessionController.swift`
- Modify: `ios-shell/BroadcastUpload/SampleHandler.swift`
- Create: `ios-shell/Tests/unified-projection-contract.mjs`

**Interfaces:**
- iOS exposes the same `ProjectionHostPort` phases and never reports `Streaming` from a Boolean start acceptance alone.
- The iOS implementation uses ReplayKit for Mirror, the existing virtual CarPlay/CarLife session for CarLink, and MapKit for Navigation.
- Wi-Fi Direct/P2P is not exposed on iOS; only actual Wi-Fi/CarPlay/CarLife capabilities appear in the settings UI.

- [ ] **Step 1: Write source contracts for ReplayKit authorization, broadcast mailbox lifecycle, CarPlay source readiness, MapKit dark/light mode and no-P2P capability.**
- [ ] **Step 2: Move the existing iOS sender and CarPlay bridge entry points behind `IosProjectionHostPort`.**
- [ ] **Step 3: Add MapKit-backed preview/viewer host with explicit start/stop lifecycle and theme updates.**
- [ ] **Step 4: Add landscape viewer orientation hooks with safe no-op fallback when the host cannot rotate; restore orientation on exit.**
- [ ] **Step 5: Run iOS contract scripts and compile available Kotlin/Swift targets; record macOS/device limitations honestly.**

### Task 5: Build the shared projection workspace pages

**Files:**
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionWorkspacePage.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionHeroCard.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionPreview.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionLandscapeViewer.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionLogCard.kt`
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationContent.kt`
- Create: `app-shell/composeApp/src/commonMain/composeResources/values/strings_projection.xml`
- Create: `app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_projection.xml`
- Create: `test/coui-projection-page-wiring.mjs`

**Interfaces:**
- `ProjectionWorkspacePage(mode: ProjectionMode, state: AppState, onBack: () -> Unit, onOpenSettings: () -> Unit, modifier: Modifier = Modifier)` is the only shared page entry for the three modes.
- `ProjectionPreview` is read-only and invokes `onOpenViewer` only when the whole preview card is tapped.
- `ProjectionLogCard` renders at least 20 recent entries, always formats time + event, and calls `ProjectionHostPort.copyLogs()` for copy.
- `ProjectionLandscapeViewer` owns the interactive map controls and calls `enterLandscapeViewer()` / `exitLandscapeViewer()` in `DisposableEffect`.

- [ ] **Step 1: Add page wiring contract asserting titles 手机镜像/手机互联/投屏导航, Hero, horizontal preview, log copy and two bottom actions.**
- [ ] **Step 2: Implement the common `CouiPageScaffold` layout, Hero status/steps and fixed bottom floating toolbar with `FloatingNavigationBarScrim`.**
- [ ] **Step 3: Implement Mirror permission and start steps plus one-click orchestration.**
- [ ] **Step 4: Implement CarLink protocol selector, local source step, output step and one-click orchestration.**
- [ ] **Step 5: Implement Navigation destination/cruise segment switch, destination search/selection state, route preview, cruise preview and one-click orchestration.**
- [ ] **Step 6: Implement read-only horizontal map preview and full-screen interactive viewer; ensure viewer exit restores normal orientation.**
- [ ] **Step 7: Implement the timestamped, copyable log area and all bilingual strings.**
- [ ] **Step 8: Run page wiring contract and common compilation.**

### Task 6: Replace routes, vehicle settings entries and write the standalone settings page

**Files:**
- Create: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionSettingsPage.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/navigation/CouiRoute.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/navigation/CouiRouteMetadata.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SharedAndroidRoutes.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleSettingsCatalog.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleSettingsText.kt`
- Modify: `app-shell/composeApp/src/commonMain/composeResources/values/strings_vehicle_settings.xml`
- Modify: `app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_vehicle_settings.xml`
- Create: `test/coui-projection-settings-contract.mjs`

**Interfaces:**
- New routes: `projection_mirror`, `projection_car_link`, `projection_navigation`, `projection_settings`.
- Vehicle settings catalog entries are `手机镜像`, `手机互联`, `投屏导航`, grouped in the Meter group and pointing to the new routes; old `action-cast` / `action-carlife` entries are removed from the production catalog.
- `ProjectionSettingsPage` contains only COUI preference groups and rows; it has no Hero, Card preview or floating toolbar.

- [ ] **Step 1: Add route and capability contract tests for all platforms and unsupported hosts.**
- [ ] **Step 2: Replace catalog entries and route dispatch; retain no product UI entry for old pages.**
- [ ] **Step 3: Implement connection settings, target dimensions, Wi-Fi readout, Android auto/manual P2P, iOS platform-specific rows and dynamic test.**
- [ ] **Step 4: Implement Mirror, CarLink and Navigation setting groups backed by `ProjectionHostPort.settings()`.**
- [ ] **Step 5: Run route, catalog and settings contracts.**

### Task 7: Remove old page entry points and audit references

**Files:**
- Delete: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaProjection.kt`
- Delete: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/CarPlayEntryPage.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaPages.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleLinkPage.kt`
- Modify: `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleLinkShell.kt`
- Modify: `app-shell/composeApp/src/commonMain/composeResources/values/strings_media_parity.xml`
- Modify: `app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_media_parity.xml`
- Modify: `test/coui-media-route-regression.mjs`
- Modify: `test/coui-cast-page-wiring.mjs`
- Modify: `test/coui-ios-carwithin-contract.mjs`

**Interfaces:**
- No production route dispatches to `AndroidMediaCastPage`, `AndroidMediaCarLifePage` or `CarPlayEntryPage`.
- Low-level transport files may remain only if the new Android/iOS host uses them; they must no longer expose old page-only entry points or old page titles.

- [ ] **Step 1: Run `rg` across source, resources, Manifest, PBX, docs and tests to classify every old reference as page entry, low-level transport, documentation or test.**
- [ ] **Step 2: Remove old page files and old page dispatch after new pages compile.**
- [ ] **Step 3: Rename or hide old page-only bridge methods that are no longer used; do not delete low-level protocol code still owned by the new transport.**
- [ ] **Step 4: Update route and source contracts to require new routes/titles and reject old UI entry points.**
- [ ] **Step 5: Run the full projection-related static audit and inspect `git diff` for unrelated changes.**

### Task 8: Build, regression verification and final review

**Files:**
- Modify only files exposed by failed verification, plus `docs/架构与维护/11-投屏与导航.md` and `docs/官方APP实现/09-投屏与导航.md` when behavior descriptions need synchronization.

- [ ] **Step 1: Run focused Node contracts: `node test/coui-projection-domain-contract.mjs`, `node test/coui-projection-page-wiring.mjs`, `node test/coui-projection-settings-contract.mjs`, `node test/coui-android-projection-transport-contract.mjs`, `node ios-shell/Tests/unified-projection-contract.mjs`, and existing relevant cast/CarLife/iOS contracts.**
- [ ] **Step 2: Run shared Kotlin tests for the projection package and route/capability tests.**
- [ ] **Step 3: In `app-shell/`, set `JAVA_HOME=E:\Java\jdk-21.0.12.1+1` and run `./gradlew.bat :webnext:assembleDebug :webnext:assembleRelease --console=plain`.**
- [ ] **Step 4: Fix compile, resource, route and contract failures without reintroducing old page entry points.**
- [ ] **Step 5: Run `git diff --check`, review the complete diff, verify no credentials or real vehicle data entered files, and record real-device/vehicle tests not executed.**
- [ ] **Step 6: Report changed files, passed commands, build output and explicit unverified boundaries.**

## Self-review coverage

- Shared model/state machine covers all three modes, both steps, one-click sequencing, stale identity and cancellation.
- Shared UI covers Hero, horizontal preview, full-screen landscape viewer, navigation segment mode, logs with copy and floating toolbar.
- Settings page covers vehicle classification, Wi-Fi/P2P/manual differences, dynamic test and per-mode options.
- Android task covers MediaProjection, P2P, 10930/10922/10921/10920, CarLife/CarWith and target dimensions.
- iOS task covers ReplayKit, CarPlay/CarLife, MapKit, no-P2P capability and orientation lifecycle.
- Removal task audits old pages and preserves only low-level code used by the new generic transport.
- Verification task covers source contracts, common tests, Android build, privacy and unverified hardware boundaries.
