# Debug 安装包隔离验证

从仓库根运行 `node test/coui-debug-isolation-contract.mjs` 检查源码边界。安装包断言会检查 APK 的 manifest、DEX 和资产，而不是只查看输出路径。`AAPT2` 可覆盖 Windows 上的默认 SDK 工具路径。

在 `app-shell/` 下按顺序执行，每次只启用一个 init 脚本：

```powershell
$env:JAVA_HOME = 'E:\Java\jdk-21.0.12.1+1'
$env:ANDROID_HOME = 'E:\Android\Sdk'
cmd /c '.\gradlew.bat :webnext:assembleDebug :webnext:assembleRelease --no-daemon --console=plain'
node ../test/coui-debug-isolation-contract.mjs --apk debug webnext/build/outputs/apk/debug/webnext-debug.apk
node ../test/coui-debug-isolation-contract.mjs --apk release webnext/build/outputs/apk/release/webnext-release-unsigned.apk

cmd /c '.\gradlew.bat -I ../test/coui-ui-polish.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --no-daemon --console=plain'
node ../test/coui-debug-isolation-contract.mjs --apk ui build/coui-ui-polish/webnext/outputs/apk/debug/webnext-debug.apk
node ../test/coui-debug-isolation-contract.mjs --apk ui-test build/coui-ui-polish/webnext/outputs/apk/androidTest/debug/webnext-debug-androidTest.apk

node ../tools/build-keepalive.mjs
node ../tools/build-keepalive.mjs --check
cmd /c '.\gradlew.bat -I ../test/coui-legacy-probe.init.gradle :webnext:assembleDebug --no-daemon --console=plain'
node ../test/coui-debug-isolation-contract.mjs --apk legacy build/coui-legacy-probe/webnext/outputs/apk/debug/webnext-debug.apk
node ../tools/build-keepalive.mjs --apk build/coui-legacy-probe/webnext/outputs/apk/debug/webnext-debug.apk
```

若已另行显式配置签名，将 Release 路径改为实际生成的 `webnext-release.apk`。通知和小组件验证本身不依赖保活 ZIP，可以在不生成 ZIP 的情况下构建 `.legacyprobe`；上面的 APK 断言验证的是带 ZIP 的场景。

- `.uiprobe` 保留原测试入口，安装目标和测试 APK 后，在隔离模拟器运行 `adb -s <serial> shell am instrument -w -e screens home,profile io.github.lswlc33.zeehocoui.uiprobe.test/io.github.lswlc33.zeehowebnext.CouiUiPolishInstrumentation`。
- `.legacyprobe` 保留两个 `adb shell am start -n` 入口：`io.github.lswlc33.zeehocoui.legacyprobe/io.github.lswlc33.zeehowebnext.NotifyProbeActivity` 和 `io.github.lswlc33.zeehocoui.legacyprobe/io.github.lswlc33.zeehowebnext.WidgetLayoutCheckActivity`。仅用于显式验证，不连接实际账号。
- 两种验证包都不覆盖主 manifest 的明文策略。旧 `app-shell/README.md` 中的 `adb reverse` 明文 Web 调试步骤指向旧 `dashboard/` 壳，不是本 COUI launcher 的使用方式。
- 标准 Debug 仍可调试，包名未变；首装验证使用无该 app 数据的隔离模拟器，不清理真实设备上的正式包。
