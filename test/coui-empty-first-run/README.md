# 离线首装与进程冷启动验证

夹具只通过显式 init 脚本接入。APK 使用生产 `CouiMainActivity`，没有注入账号、车辆或测试 Activity；独立包名为 `io.github.lswlc33.zeehocoui.emptyfirstrun20261130`，Debug 清单去掉 `INTERNET` 权限。标准 Debug 和 Release 不受影响。

在 `app-shell/` 以项目要求的 JDK 和 Android SDK 运行：

```powershell
cmd /c '.\gradlew.bat -I ..\test\coui-empty-first-run.init.gradle :webnext:assembleDebug --offline --console=plain'
```

本轮输出位于 `app-shell/build/empty-first-run/webnext/outputs/apk/debug/`。用 `aapt2 dump badging` 确认包名、启动 Activity 和无 `INTERNET` 权限后，只安装到 `adb emu avd name` 为 `zeeho_probe` 的专用模拟器。验证真正首装时，仅清除此隔离包数据。接受欢迎声明后，示例须标注为虚拟数据，寻车、解锁和开坐垫须禁用；没有生产账号文件或自动授予通知、定位、蓝牙权限。不要点击车辆控件。

首次体验验证后，从仓库根测进程冷启动。命令不会安装 APK 或清任何数据，但会停止并重新启动隔离包：

```powershell
& './test/measure-coui-offline-startup.ps1' -Serial emulator-5592 -Runs 5
```

`TotalTime` 是 `adb am start -W` 报告的启动耗时，不等同于欢迎页后的业务首屏耗时或帧指标。保留个别值和中位数，不以单轮数值宣称真机性能提升。避免与构建、其他模拟器测试或截图同时测量。
