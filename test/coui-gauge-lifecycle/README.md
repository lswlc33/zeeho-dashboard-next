# 原生仪表生命周期隔离验证

此验证只检查真实 Android/Compose 的 effect 与 LifecycleRegistry 行为。连接状态为合成标记，不登录账号、不读取正式包数据、不建立蓝牙或车辆连接。

仅显式传入 init 脚本时加入验证 Activity 与 instrumentation：

```powershell
# 在 app-shell 下，先按 AGENTS.md 配置 JAVA_HOME。
.\gradlew.bat -I ..\test\coui-gauge-lifecycle.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --console=plain
adb install -r webnext\build\outputs\apk\debug\webnext-debug.apk
adb install -r webnext\build\outputs\apk\androidTest\debug\webnext-debug-androidTest.apk
adb shell am instrument -w io.github.lswlc33.zeehocoui.gaugeprobe.test/io.github.lswlc33.zeehowebnext.CouiGaugeLifecycleInstrumentation
```

应用包名为 `io.github.lswlc33.zeehocoui.gaugeprobe`，测试包名为 `io.github.lswlc33.zeehocoui.gaugeprobe.test`。普通构建不包含验证组件。并行工作时应另设构建输出目录，避免多个 Gradle 进程写入相同目录。若输出目录与源码不在同一 Windows 盘符，验证构建可加 `-Pkotlin.incremental=false`，避免 Kotlin 增量缓存的跨盘相对路径错误。

验证覆盖普通重组、前台 owner 换绑、旧 owner 迟到暂停、最新回调、当前 owner 暂停/恢复、身份变更、页面卸载及观察器移除。通过不代表真实仪表长期连接或实车取数已验收。

离线回归在仓库根执行：

```powershell
node test/coui-gauge-contract.mjs
node test/coui-gauge-lifecycle-contract.mjs
node test/coui-gauge-display-clock-contract.mjs
node test/coui-ble-log-contract.mjs
```

生命周期离线检查还会临时恢复“观察器解绑即退役会话”的旧行为，并确认行为断言能拒绝该回归。

显示时钟检查从生产页面提取实际时间表达式，连续输入 72 个合成 6Hz 样本，覆盖秒级刷新间隔中的新帧、无新帧后的过期、时钟回退与认证撤销。测试会恢复旧版的秒级缓存时钟，并确认该闪烁行为被断言拒绝；不放宽未来样本或五秒过期限制。

隔离 Android 验证还从生产页面提取实际显示时钟表达式，检查 24 帧连续合成数据在秒级脉冲之间保持可见；配合原有生命周期检查共 58 项断言。另加 5 项周期观察检查，覆盖后台无重组时立即暂停、回前台补读、STARTED 到 RESUMED 不重复启动和卸载后停止。该项仍不建立真实 BLE 链路。

周期观察与外设连接对象的离线回归：`node test/coui-periodic-lifecycle-contract.mjs`。该测试运行生产 `CouiPagePolling` 与 `rememberCouiExternalDeviceController`，使用合成 Lifecycle/Compose/无线边界，验证不可见时取消、迟到读取丢弃、回前台补读和 owner 换绑不销毁连接对象；不代表真实外设连接已验收。
