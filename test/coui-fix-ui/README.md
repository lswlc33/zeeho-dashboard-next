# 本轮 Android UI 探针

复用 [feature completion init](../coui-feature-completion.init.gradle)；默认旧 suite 不变，新增 `suite=fixes` 不需要小组件绑定授权。只显式隔离包运行，标准 Debug/Release 不包含本测试源。

供 lead 执行（此轮作者未运行 Gradle/adb）：

```powershell
cd app-shell
$env:JAVA_HOME = 'E:\Java\jdk-21.0.12.1+1'
.\gradlew.bat -I ../test/coui-feature-completion.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --console=plain
adb install -r webnext/build/outputs/apk/debug/webnext-debug.apk
adb install -r webnext/build/outputs/apk/androidTest/debug/webnext-debug-androidTest.apk
adb shell am instrument -w -r -e suite fixes io.github.lswlc33.zeehocoui.featureprobe.test/io.github.lswlc33.zeehowebnext.CouiFeatureCompletionInstrumentation
adb pull /sdcard/Android/data/io.github.lswlc33.zeehocoui.featureprobe/files/feature-completion ./fix-ui-screenshots
```

若已有隔离 APK，仅需 runner 命令。多设备时在每条 adb 后加相同 `-s SERIAL`。报告写入 instrumentation stream；失败仍保存当前页面截图和可见文本。

覆盖：

- 真实生产 `rememberCouiThemeController` 在 light/dark 下实际 `COUITheme.colorScheme.isDark`，并在两主题截图所有以下页面。
- 生产 `SigninCalendar` 展示五种可辨语义：已签、礼物、补签、漏签、未知。输入包含协议 0/1/2/3/4 与 null，语义标签用资源匹配。
- 生产消息 BottomSheet：组合标题与刷新图标同一头部高度、刷新可点击、合成空列表可见。不会读取账号消息。
- 真实 `CouiUpdateDialogsState` + `CouiSystemDialogs`：完整合成 notes 尾标可见、立即更新后进入生产 SingleChoiceDialog、取消释放状态、再次进入 notes。在线路选择前取消，不发送下载请求。
- 生产行程详情：测试包私有反射注入 demo=true 合成回执；最初 viewport 显示里程指标、独立速度图有 6 个有效点、全局位置可见时轨迹默认折叠、展开显示合成起终点、再次收起。
- 生产大地图：无坐标、无账号、无真实定位，使用代码自带公共默认中心。相同 Activity 依次观察 amap/amap2 偏好变更，注入真实触屏 DOWN/MOVE/UP；每源每主题保存 before/held/released 三张图，检查拖动未改源偏好，最后还原源偏好。

未覆盖/限制：

- 本轮仅完成静态检查，编译与设备执行由 lead 统一完成；截图只有实际运行后才生成。
- 地图视觉样式连续性、真实瓦片是否到达、松手惯性手感必须审阅成对截图/实际手势；源偏好保持不等同画面视觉通过。地图 HTTP 只针对公共默认中心，离线时会如实截取空白/不可用状态。
- 不覆盖账号网络、真实签到/消息读取、APK 下载/安装、真实定位、车辆控制、SOC 本机采样和厂商系统验收。
- 仓库私有字段 `mutableState` 的反射只存在显式 opt-in 测试 Activity；注入的 transport 遇到任何调用直接失败，demo 回执不触达账号 API。更新元数据也是纯合成，实际源列表来自现有公开内置配置，测试不点击下载线路。
- 测试在隔离包内写入 startup_notice_seen 与合成行程位置显示偏好，不改变正式应用。保留位置展示是测试条件，生产默认隐藏不变。
