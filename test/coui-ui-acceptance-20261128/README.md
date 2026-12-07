# 2026-11-28 全页隔离 UI 验收工具

本目录仅通过显式 init script 接入 Debug/androidTest，直接显示当前生产全页。普通构建不含本 Activity、Application 或合成注入材料。**准备工具不等于截图已验收**；Gradle、安装、运行与人工检查由 lead 串行执行。

## 安全边界

- 目标包固定为 io.github.lswlc33.zeehocoui.uiaccept20261128，测试包为同名加 .test；Application、Activity、runner 检查包名，runner 另拒绝非模拟器。
- 独立 Application 不启动 CouiApp 的账号加载/后台服务。账号、token、VIN、轨迹、图片、电池记录全为明确标记的合成输入，只写隔离包私有目录。
- Debug 清单删除 INTERNET 权限；fake transport 只接受列明的 GET fixture，无真实账号、网络 fallthrough 或车辆写操作；意外请求失败并进入报告。
- 地图通过既有 zeeho.map-visibility.v1 JSON 对象明确选择隐藏或展示，不改变正式包隐私设置。仅给隔离包定位/mock app-op；专用模拟器开启定位，GPS test provider 注入合成 lon=12.003/lat=8.002，finally 移除 test provider。我的位置验距车直线距离，不能显示自身经纬度。
- 不选择外部导航，不点鸣笛/锁车/解锁/座桶，不执行 OTA 扫描、连接、推送或安装。完整生产壁纸布局的 submitEnabled 固定 false；图片来自隔离 cache 的合成 JPEG。
- INTERNET 被移除，瓦片/逆地理可能显示失败提示：这是离线合成位置/边界/Sheet验证，不是联网地图、厂商导航或实车验证。

## 构建、安装、运行（仅由 lead 串行执行）

从仓库根使用 Bash/MSYS 和已配置 Android SDK/adb。`SERIAL` 必须指向当前的专用 `zeeho_probe` 模拟器；设备重连后序列号可能变化，不要沿用上次的值。

~~~bash
cd app-shell
JAVA_HOME='E:/Java/jdk-21.0.12.1+1' ./gradlew.bat --no-daemon -I ../test/coui-ui-acceptance-20261128.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --console=plain
cd ..
test "$(adb -s "$SERIAL" emu avd name | head -n 1 | tr -d '\r')" = zeeho_probe || exit 1
APK_ROOT=app-shell/build/coui-ui-acceptance-20261128/webnext/outputs/apk
adb -s "$SERIAL" install -r "$APK_ROOT/debug/webnext-debug.apk"
adb -s "$SERIAL" install -r "$APK_ROOT/androidTest/debug/webnext-debug-androidTest.apk"
adb -s "$SERIAL" shell pm clear io.github.lswlc33.zeehocoui.uiaccept20261128
adb -s "$SERIAL" shell am instrument -w -r io.github.lswlc33.zeehocoui.uiaccept20261128.test/io.github.lswlc33.zeehowebnext.CouiUiAcceptanceInstrumentation
~~~

APK 名称以本次 output-metadata 核对，安装前确认 applicationId。不能清除正式 io.github.lswlc33.zeehocoui 或旧版数据。该构建使用独立输出目录，不覆盖标准 Debug；不要叠加其他隔离 init 脚本，不发布本 APK。无版本或签名变更。

单页断言或清理失败单独记录并计入失败；仅当隔离 Activity 位于前台时才抓失败图和树。隔离/GPS 初始化失败会终止。命令的 INSTRUMENTATION_CODE: 0 且报告 PASS ALL AUTOMATED CHECKS 才表示自动断言通过；仍须人工视觉验收。可用 `-e scenes map-hidden-light,replay-dark-landscape` 指定逗号分隔的场景名跑最小复现；空选项或不存在的场景不通过，部分通过只覆盖所选场景。

## 拉取与证据命名

隔离 Debug 包私有输出目录：

~~~text
files/ui-acceptance-20261128/
~~~

从仓库根拉取到本轮专属目录；人工修正横屏键盘布局后的复核轮使用 docs/verification/ui-acceptance-20261128-delivery/，先前轮次证据分别保留，不能混用旧 PNG：

~~~bash
mkdir -p docs/verification/ui-acceptance-20261128-delivery
adb -s "$SERIAL" exec-out run-as io.github.lswlc33.zeehocoui.uiaccept20261128 tar -C files -cf - ui-acceptance-20261128 > ui-acceptance-20261128.tar
tar -xf ui-acceptance-20261128.tar -C docs/verification/ui-acceptance-20261128-delivery
~~~

每张 PNG 都有同名 .accessibility.json（text/description/visible/enabled/clickable/bounds）；report.txt 列出断言、fixture 请求与失败。运行前清隔离包避免旧证据误判。任何 *-failure.png 均需关联报告排查，不能当通过证据。

预期主要前缀（浅/深色为 light/dark）：

- map-hidden-*、map-car-*、map-navigation-*、map-both-*、map-me-*。
- ride-month-*、ride-year-*、ride-year-lower-*、ride-day-*、ride-day-trips-*。日页两段中一段有本地电量样本，另一段无样本，后者须省略电耗而非补零。
- ride-detail-chart-*、tire-chart-*、battery-history-*、battery-ocv-*，以及 probe/lower。胎压含 null 空段，轨迹/电池是不等间隔样本，OCV 由原始合成电池记录进入生产估算流程。
- firmware-light/dark-idle/result、firmware-current-idle/result、firmware-unknown-idle/result。未知输入为字符串 false，不冒充 Boolean false。
- firmware-push-settings-entry-*、firmware-settings-via-toolbar-*、firmware-advanced-settings-*；真实 firmware→ota_push→ota_settings 路由，只展示不推送。
- wallpaper-*-top/submit/ime，另有 wallpaper-landscape-*；完整表单与底栏预览、卡片外禁用提交按钮。
- wallpaper-framing-*-speed；速度卡取景与游戏手柄式方向键，验证单次微调、长按连调、返回取消和一键对齐。
- replay-*-fit/zoom-before/rate-menu/zoom-follow/rate-half/refit，另有 replay-dark-landscape-*。

## 人工验收清单（自动树不能代替 Canvas 几何及连续交互）

1. 地图隐藏时无地图/位置卡/地址；展示时车辆/我的位置/两个都看与导航 Sheet 完整，圆角正确。我的位置只显示距车直线距离，无自身经纬度；离线失败提示如实保留。
2. 日页六项等层级、占本月/碳贡献位置、三项更多统计及有/无电耗摘要；月历居中；年热图恰九行、等宽高大圆角正方形。
3. 固件进入不自动发检查，true/false/string-unknown 文案正确；右上设置到原推送页、再到设置页。不按扫描/连接/推送控件。
4. 壁纸 top/submit 对照，preview 不随设置滚动；提交位于卡片外。IME/横屏/小屏无控件、文字或预览裁切。进入整屏或速度卡取景，拖动图片或用方向键调整，确认完成后观察合成图更新。提交按钮在隔离包中禁用。
5. 通用/多序列、ride speed/SOC、OCV 曲线圆滑但无越界或空段桥接；探针对应原始/拟合样本。probe PNG 仅代表尝试长按，不能自动证明数值正确。
6. 回放 fit 下播放不移动全览；轻微捏合且路线仍全可见时不强制跟随；明显放大不能容纳全路线后，对比 zoom-before/zoom-follow，中心随播放点且 zoom 不变。拖拽/捏合不抢视口，松手 1.5 秒后恢复。倍速为贴按钮的 COUI 下拉非 Sheet，0.5/16 立即生效；外点/返回/离页无残留。

自动断言仅证明隔离guard、严格固件布尔/按需请求、fixture请求白名单、真实设置路由、隐藏态无导航/位置文本、我位无经纬度、preview滚动前后位置稳定、原生输入框点击及真实IME窗口出现、完整输入框位于固定预览上方、禁用submit、倍速选择与关闭以及控件可达。视觉比例/插值/跟随连续性留人工判定。

Activity 非导出，不能 adb am start 直开；重复运行 instrumentation 可得干净场景，不为截图放宽导出。标准包材料扫描、Release/R8、签名、真实账号/实车/厂商、外部导航、联网瓦片、壁纸发布、OTA 均未由本工具验证。只有用户确认真实隔离模拟器截图后，lead 才另按授权处理 push/发布。
