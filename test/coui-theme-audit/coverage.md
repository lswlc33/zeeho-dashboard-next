# COUI 页面颜色审计（task-6）

基线 b45f1b2 / 0.3.0；独立theme工作树。扫描 123 个 Coui Kotlin 文件，其中 65 个包含 @Composable（包含基础组件/包装器，并不等同页面数）；同时全目录静态脚本扫描所有 Kotlin。只改task授权scope，未commit/push、未升级版本、未发布、未加依赖。

## 设计与真实API结论

- COUI 2.1.0 固定上游coui17 550c1c51a18ca97eec7b706cdafb2a8fb6da4ff0。Colors没有primaryContainer/onPrimaryContainer；containerTheme是不透明主色，containerThemeHalftone才是15% light/30% dark的官方浅容器。普通文字使用labelPrimary/Secondary，不能把onPrimary白字放到浅容器。
- COUIThemeColor.fromColor(seed)把seed直接复制给primary/containerTheme/primaryText，不做HCT色阶。因此原预设主题并不拥有Monet生成的深浅层次。现改官方ThemeController的MonetLight/Dark/System分支并提供keyColor=accentColor。该分支在库内remember(seed,dark,spec,style)生成默认TonalSpot，不逐帧读系统/重建。
- 系统Monet仍走原CouiSystemPalette进程缓存；前台revision失效机制未改。官方MonetMapping把secondaryContainer、surface、card、labelPrimary映射为MD3动态tonal角色，同时primary派生官方halftone。未另造一套颜色变量/色值。
- error/onError是可用的实际API；errorTextBg在dark是不透明error，不能当成始终浅色的errorContainer配labelPrimary。已提醒external-card；本scope警告使用中性容器+error文字。

## 已改与交接

1. CouiSocialSignin/SocialSheet：删固定绿/蓝/金及重复映射；calendar/legend共享官方浅容器，已签/礼物/补签/未签/未知使用✓/☆/+/−/?符号与已有双语状态标签，不依赖色相。未知数值不再白字。
2. CouiTheme：预设从纯seed覆盖改为官方Monet TonalSpot生成明暗色阶；主题色样仍忠实显示seed。
3. CouiDashboard服务胶囊：金底/棕字改halftone/labelPrimary；后台正常浅容器、警告error，中性文案。CouiTasksPage普通签到绿改中性主文字。CouiCapturePage错误固定红改error，步骤/badge手调透明色改官方层。
4. Home只读精确建议已发external-card：基线819–824电量/条；1092–1098状态胶囊；1237–1238胎压；1265/1272徽标。owner确认normal/charging为containerThemeHalftone+labelPrimary，Warn为container8+error，已通过独立Home联检。需按owner最终diff集成，本树Home保持基线，不可全文件覆盖owner。
5. map-fix获markers/底图建议；ride-ux、message-ux、update-flow分别收到本范围无固定色及继续semantic的结论；vehicle-access收到真实车灯色样例外和Dashboard双owner只按hunk合并要求。

## 不能安全归一及待验证

- 地图瓦片/静态图/离屏bitmap底色和marker属于map-fix独立scope。底图的道路、水域、建筑是实际地图图像内容；单改Compose背景会造成切换/拖动接缝，应由map owner统一。markers可改primary/secondary+图标形状，已建议。
- 车辆LIGHT_PALETTE_HEX对应真实灯光命令颜色，改主题会让色样与车辆灯色不一致，保留。主题preset seed/18dp色样同属实际选择内容；主题主色现在经TonalSpot生成，不再直接用seed做页面填色。
- 壁纸/照片/3D/验证码WebView、系统栏透明背景、照片文字渐变遮罩和壁纸离屏黑底属于内容渲染，不能机械替成页面surface。
- CouiCharts多序列同色alpha已有0.62/0.42/0.85，虽无固定饱和色，也不是离散官方tonal色阶；改动牵涉系列可分辨与对比策略，不在本scope，不宣称已归一或已真机验收。
- 未进行设备截图、真实系统light/dark/壁纸切换、TalkBack或真实车辆验收。构建/静态契约只证明源码/API集成，不能替代可读性/布局实机验证。建议设备矩阵：light/dark/system × Monet/蓝/黄/红；检查card、label、signin五态、步骤badge与警告红；切后台改壁纸后回前台确认仅一次刷新。

## 逐文件coverage

| Compose文件 | 结果/可操作建议 |
| --- | --- |
| [CouiAccentDropdown.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAccentDropdown.kt) | seed色样是用户选择的实际颜色内容，保留。 |
| [CouiAccountsPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAccountsPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiAddAccountPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAddAccountPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiAppSettings.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAppSettings.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiAudioMarketPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAudioMarketPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiBackgroundProtection.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiBackgroundProtection.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiBatteryPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiBatteryPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiBatteryStore.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiBatteryStore.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiBigMapPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiBigMapPage.kt) | map-fix拥有；markers建议改semantic；地图底色须和瓦片/静态图素材一致，不可孤立染色。 |
| [CouiBlur.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiBlur.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiCastActivity.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiCastActivity.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiChargeCards.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiChargeCards.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiCharts.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiCharts.kt) | 已有primary + 0.62/0.42/0.85 alpha多序列，divider/labelSecondary坐标；无固定彩虹色。数列重叠/透明度不是官方独立色阶，仍需真机暗色及低对比主题人工验证。 |
| [CouiCommonTopBar.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiCommonTopBar.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiDetails.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDetails.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiDialogs.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDialogs.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiExternalDeviceSession.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiExternalDeviceSession.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiExternalDevicesPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiExternalDevicesPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiFonts.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiFonts.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiGaugePage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiGaugePage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiHistoryPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHistoryPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiHomePage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHomePage.kt) | 只读建议发external-card；电量/胎压/徽标及状态标签由owner修复。照片渐变黑色为内容遮罩例外。 |
| [CouiInstrumentFirmwareInfo.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiInstrumentFirmwareInfo.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiMapTiles.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMapTiles.kt) | 只读；地图离屏bitmap底色是渲染内容例外。 |
| [CouiMarketChallenge.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMarketChallenge.kt) | 验证码WebView透明底是内容合成，保留。 |
| [CouiMediaPages.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMediaPages.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiMessageRead.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMessageRead.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiMigrationPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMigrationPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiNearbyVehicle.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiNearbyVehicle.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiNfcPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiNfcPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiOverlayLifetime.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiOverlayLifetime.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiPhoneLoginPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiPhoneLoginPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiProfileBackgroundCard.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiProfileBackgroundCard.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiRangeCard.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRangeCard.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiRideDetailPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRideDetailPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiRideTrackMap.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRideTrackMap.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiRideTrackPlayer.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRideTrackPlayer.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiSettings.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSettings.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiStartupUpdateTip.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiStartupUpdateTip.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiSystemDialogs.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSystemDialogs.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiSystemPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSystemPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiSystemPalette.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSystemPalette.kt) | 只读确认：platformDynamicColors明暗缓存及revision短路、前台invalidate保持原逻辑。 |
| [CouiTrailingValue.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiTrailingValue.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiUpdateCard.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiUpdateCard.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiUtilityPages.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiUtilityPages.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiVehicleModelPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehicleModelPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiVehicleModelPageStage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehicleModelPageStage.kt) | WebView透明底是3D内容合成，保留。 |
| [CouiVehiclePropertiesCard.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehiclePropertiesCard.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiVehicleSettingsPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/ui/CouiVehicleSettingsPage.kt) | LIGHT_PALETTE_HEX是车辆灯光实际指令色样，保留；由vehicle-access拥有。 |
| [CouiVehicleSharePage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehicleSharePage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiWallpaperExperimental.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperExperimental.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiWallpaperMarket.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperMarket.kt) | 离屏壁纸bitmap黑底是导出图像内容，保留。 |
| [CouiWallpaperPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiWallpaperPreview.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperPreview.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiWallpaperSession.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperSession.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiWallpaperTransfer.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperTransfer.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiWelcome.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWelcome.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiWidgetSettingsPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWidgetSettingsPage.kt) | 未发现固定饱和UI色；已有COUI默认组件/semantic角色，继续随根层明暗色板。 |
| [CouiSocialSignin.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSocialSignin.kt) | 已修复：与图例共享官方浅容器/文字角色；符号及双语语义标签覆盖五态与未知数字。 |
| [CouiSocialSheet.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSocialSheet.kt) | 已修复：删除重复硬编码日历palette；积分收支都是普通数据，统一labelPrimary，以+/−符号区分，不把正常扣减误作error。 |
| [CouiTheme.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiTheme.kt) | 已修复：预设使用官方Monet keyColor/TonalSpot生成层级；固定hex仅保留seed输入。 |
| [CouiDashboard.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt) | 已修复：服务卡浅主题容器、中性内容；后台chip官方halftone/container8，警告error。只修改两个函数区段。 |
| [CouiTasksPage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiTasksPage.kt) | 已修复：普通签到success绿改labelPrimary。 |
| [CouiCapturePage.kt](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiCapturePage.kt) | 已修复：错误error；步骤/成功badge官方halftone和中性文字。 |

## 验证记录

- :webnext:compileDebugKotlin（JAVA_HOME=E:/Java/jdk-21.0.12.1+1, ANDROID_HOME/ANDROID_SDK_ROOT=E:/Android/Sdk）：最终代码含普通积分收支语义复核全部通过，BUILD SUCCESSFUL in 12s。首轮因未配置SDK位置失败，补环境后通过，未写local.properties。
- node test/coui-theme-audit/theme-contract.mjs --home-root ../external：PASS，完整扫描126个Kotlin/65个Compose文件；包含独立Home normal/charging、徽标与semantic角色守卫。
- git diff --check：PASS。
