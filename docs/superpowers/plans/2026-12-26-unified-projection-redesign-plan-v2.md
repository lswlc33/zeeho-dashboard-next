# 统一投送工作区 · 第二轮修正计划（2026-12-26）

> 第一轮（`72441a1c`）交付了统一外壳，但真机使用后暴露三类问题。本文件是第二轮的**唯一执行依据**，第一轮计划文件 `2026-12-26-unified-projection-redesign-plan.md` 中与本文件冲突的内容以本文件为准。

## 0. 用户反馈与根因

| 反馈 | 根因（已定位到源码） |
| --- | --- |
| 三个页面的预览都是导航 | `ProjectionWorkspacePage` 在没有真实帧时对所有模式一律回落到 `ProjectionMapPreview`（导航占位）；横屏查看器又无条件叠一层导航占位。 |
| 投放设置页没有使用 COUI 组件，按钮不可点 | 设置页用裸 `BasicComponent` + 手写 padding，没有 `Card` / `CardListGroup` / `SwitchPreference` / `OverlayDropdownPreference`；大量行 `onClick = {}`。 |
| 没有参照上游做投屏协议与车机类型选择 | 底层 `InstrumentModel`（7 个极核车型）、`LocalCarLifeHost`（5 个车联宿主 + 已安装探测）、`TestPattern`、`CastP2pLink.isTargetWifiConnected` 都已存在，但统一适配器 `MediaProjectionHostAdapter` 没有暴露它们。 |
| 一键投放无效 | `cast("start")` 需要 `home["wifiAddress"]`（二维码文本）才能得到 `CastProfile`；适配器的 `castHome()` 只塞了 `model/width/height`，`castProfile()` 恒为 null → 直接返回 false。车联从未调用 `scan/connect`，`connected` 恒为 false → `output` 恒被拒。 |

## 1. 上游 CarWithin 对照结论（`E:/AI_Program/_references/CarWithin`，commit `dfe7cb8`）

- **车机分类**：上游是"手选输出模式"，12 种（极核 6.2 / SE+ / AE2、九号 4.3/5/7、台铃 4.3、春风 5/6.2、CarLife、AirPlay、浏览器），无自动识别。**本仓库 `InstrumentModel` 已覆盖 7 个极核车型且更全（多出 AE5i / AE4i / AE6 / AE3），直接采用本仓库的表**。
- **Wi-Fi**：上游无"一键 P2P"，也无"当前是否车机 Wi-Fi"判定，凭据全靠用户手填。**本仓库 `CastP2pLink` 已有真正的 Wi-Fi Direct 一键连接与 `isTargetWifiConnected` 判定，比上游完整**。
- **CarLife**：上游手机作 CarLife 发送方（7 个 TCP 端口 + UDP 7999/8999 发现），角色与本仓库 `LocalCarLifeHost` + `CarLifeLink` 一致。
- **动态图测试**：上游 App 内没有；本仓库 `TestPattern` 已有（彩条 + 帧计数 + 动画块）。
- **许可证**：上游 AGPL-3.0。本轮**不复制任何上游源码**，只对照行为；所有实现都基于本仓库已有代码。

**结论：参照上游 = 把底层已有的车机分类、协议宿主、Wi-Fi 判定、动态图测试正确暴露到 UI，而不是重写协议。**

## 2. 可复用的既有能力（不重写）

- 导航链路：`ProjectionNavigationPage` 的搜索/选点/路径规划/天气/路况、`HistoryHostPort.ProjectionMap3D / searchProjectionPlaces / planProjectionRoute / setProjectionFullscreen`，Android 用 MapLibre（`ProjectionMapLibreView`），iOS 用 MapKit（`IosProjectionMapHost`）。
- 投送帧：`ProjectionService.startNavigation`（MapLibre 快照 + 离线兜底，10fps，走 CarLife 仪表路由）。
- 车辆 Wi-Fi：`vehicle_home.wifiAddress`（二维码文本）→ `CastProfile`（ssid / password / modelId / p2pMac）。
- `AndroidMediaHostPort.cast("connect"|"check"|"start"|"status"|"stop"|"wifi-settings")`、`carLife("scan"|"connect"|"source"|"output"|"test"|"model"|"host"|"navigation-connect"|"navigation-start"|"navigation-stop")`。

## 2.1 Android 链路调研确认的缺口（必须修）

| # | 缺口 | 修法 |
| --- | --- | --- |
| G1 | `cast("start")` 需要 `home.wifiAddress`，适配器未传 → 镜像必失败 | 适配器从 `vehicle_home` 取 `wifiAddress` 放入 `home` |
| G2 | `saveCastSettings()` 白名单只留 `displayMode/fps/quality`，车型/连接方式/协议被静默丢弃 | 车型走 `carLife("model")`，协议走 `carLife("host")`；连接方式/记住连接存入 `coui_ui` 新 key |
| G3 | `cast` 快照无 `firstFrame / permissionGranted`，适配器靠推断 | `buildCastSnapshot()` 从 `stats.sentFrames>0` 产出 `firstFrame`，从 `projectionReady` 产出 `permissionGranted` |
| G4 | `cast("status")` 不调 `environmentError()`，Wi-Fi 关/热点开被笼统报"未连车机" | 快照增加 `environmentError`、`wifiEnabled`，适配器透出 |
| G5 | Android 未注入 `mapHost` → 导航预览空 Box | 实现 `AndroidProjectionMapHost`（`AndroidView` 包装 `ProjectionMapLibreView`），`CouiMainActivity` 注入 |
| G6 | 镜像无实时预览帧 | `CastService` 的 `VirtualDisplay` 并联 `ImageReader` 太重；本轮镜像预览用"录屏状态 + 目标尺寸 + 等待态"的明确占位，**不再画导航**；真实帧留待后续 |
| G7 | **`ProjectionMapLibreView` / `ProjectionNavigationRenderer` 未受 `zeeho.map-visibility.v1` 门控**（违反 AGENTS.md） | 共享层在 `state.mapVisible == false` 时不渲染地图、不发搜索/规划/逆地理请求；导航帧投放参数不带坐标 |

## 3. 任务清单

### T1 领域层
- [ ] `ProjectionSettings` 增加 `instrumentModel`、`carLinkHost`、`autoConnect`、`rememberConnection`。
- [ ] 新增 `ProjectionInstrument`（车机分类：id / 显示名 / 宽 / 高 / fps）、`ProjectionLinkHost`（协议宿主：id / 显示名 / 是否已安装）、`ProjectionWifiState`（Wi-Fi 开关、是否已连车机、凭证是否可用、环境错误码）。
- [ ] `ProjectionHostPort` 增加 `catalog()`、`connectVehicle(request)`、`checkWifi()`、`openWifiSettings()`；`ProjectionDriver` 对应扩展。

### T2 宿主层（`MediaProjectionHostAdapter` + `AndroidMediaHostPort`）
- [ ] `settings()` 从 `carLife` 快照读 `model` / `hostMode`，`saveSettings()` 调 `carLife("model")` / `carLife("host")`。
- [ ] `connectVehicle()`：Android 走 `cast("connect")`（P2P）或 `cast("check")`（手动校验），`home` 携带真实 `wifiAddress`。
- [ ] 镜像：先连接车机 → 请求录屏 → `cast("start")`。
- [ ] 车联：`carLife("scan")` → 等待 peers → `carLife("connect")` → `carLife("source")` → `carLife("output")`。
- [ ] 导航：`unifiedProjection(Navigation, "connect")` → `"start"`（args 来自导航状态）。
- [ ] 动态图：`carLife("test")`，需要先连接。
- [ ] 暴露 `catalog()`：车型表、协议宿主（含已安装）、Wi-Fi 状态。

### T3 页面
- [ ] 三种模式各自的预览：镜像 = 录屏实时帧（无帧时显示等待态，不画导航）；车联 = 本机车联源画面；导航 = 真实地图。
- [ ] 横屏查看器：仅导航模式进入横屏全屏 HUD（复用现有 HUD 部件）。
- [ ] 镜像页：两步指引（获取投屏权限 / 开始投屏）+ 一键投放。
- [ ] 车联页：协议分段/下拉（仅已安装宿主）+ 两步（启动本机车联 / 开始投屏）+ 一键投放。
- [ ] 导航页：分段按钮（目的地导航 / 驾车巡航）、搜索选点、路径规划、地图预览、日志、底栏。
- [ ] 投放设置页：纯 COUI 偏好组（`PreferenceCategory` + `Card` + `CardListGroup` + `OverlayDropdownPreference` / `SwitchPreference` / `SliderPreference` / `ArrowPreference`），**无卡片外的手写行、无 `onClick = {}`**；车机连接（车型、Wi-Fi 名称/密码、自动 P2P/手动、记住、动态图测试）+ 手机镜像 + 手机互联 + 投屏导航；iOS 不显示 P2P。

### T4 验证
- [ ] 更新 `coui-projection-navigation-contract`、`coui-ios-unified-projection-contract`、`coui-cast-carwithin-contract`、`coui-carlife-projection-runtime`、`coui-media-preview-log-contract`（当前在 main 上失败，属上一轮回归）。
- [ ] 新增 `coui-projection-settings-contract`：设置页必须使用 COUI 偏好组件、不得有空 `onClick`。
- [ ] 新增断言：三种模式预览互不回落。
- [ ] `:composeApp:jvmTest` 投送相关测试、`:webnext:assembleDebug :webnext:assembleRelease`。
