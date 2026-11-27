# 三项功能隔离 UI 验证

本测试直接渲染生产 COUI 页面，覆盖虚拟仪表空态、小组件全局／实例配置回读，以及合成轨迹的播放、暂停、进度、倍速和释放。仅通过显式 Gradle init script 启用，普通构建不会加入测试 Activity 或改动应用包名。

## 构建和运行

在工程的 app-shell 目录，用已配置 Android SDK 的 JDK 17+ 环境执行：

~~~bash
./gradlew -I ../test/coui-feature-completion.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --offline --console=plain
adb -s emulator-5580 install -r webnext/build/outputs/apk/debug/webnext-debug.apk
adb -s emulator-5580 install -r webnext/build/outputs/apk/androidTest/debug/webnext-debug-androidTest.apk
adb -s emulator-5580 shell appwidget grantbind --package io.github.lswlc33.zeehocoui.featureprobe --user 0
adb -s emulator-5580 shell am instrument -w io.github.lswlc33.zeehocoui.featureprobe.test/io.github.lswlc33.zeehowebnext.CouiFeatureCompletionInstrumentation
~~~

设备序列号及 `--user 0` 的数字用户按实际模拟器调整，可用 `adb -s emulator-5580 shell am get-current-user` 查询。部分系统的旧版 appwidget 命令不会解析 current，必须传数字用户。绑定授权只授予隔离测试包。测试分配临时 4×2 和 4×4 实例，验证全局修改继承到两个实例、单个实例覆盖不污染另一个实例。测试仓库保持空账号，不调用 initialize，不导入正式应用数据，不连接车辆。

截图位于测试包外部文件目录的 feature-completion 子目录。自行检查浅色／深色小组件、仪表空值和轨迹地图控件布局。测试结束后可卸载两个隔离包，清除临时实例与绑定授权：

~~~bash
adb -s emulator-5580 uninstall io.github.lswlc33.zeehocoui.featureprobe.test
adb -s emulator-5580 uninstall io.github.lswlc33.zeehocoui.featureprobe
~~~

## 行程图表和回放

构建并安装上述两个隔离 APK 后，可单独运行生产图表套件（不需要小组件绑定授权）：

~~~bash
adb -s emulator-5580 shell am instrument -w -e suite ride-chart io.github.lswlc33.zeehocoui.featureprobe.test/io.github.lswlc33.zeehowebnext.CouiFeatureCompletionInstrumentation
adb -s emulator-5580 shell am instrument -w -e suite battery-chart io.github.lswlc33.zeehocoui.featureprobe.test/io.github.lswlc33.zeehowebnext.CouiFeatureCompletionInstrumentation
~~~

浅色和深色覆盖同刻重复 SOC、相邻相同 SOC、无 SOC 样本、图内平均速度与行程耗电、点地图进入回放，以及倍速菜单、重播和暂停。另验证生产 OCV 的拟合标注和长按拖动，捕获窄版充电图。采样和假身份只写入隔离包，使用合成时间和坐标，不连接账号或车辆。截图保存在隔离包的 feature-completion 目录。

## 验证边界

离线生产策略回归分别见 test/coui-gauge-contract.mjs、test/coui-gauge-boundaries.mjs、test/coui-widget-settings-contract.mjs 和 test/coui-track-playback-contract.mjs。它们不替代真实 BLE 仪表连接、真实桌面厂商缩放／壁纸效果，以及已登录账号的实车骑行验收。
