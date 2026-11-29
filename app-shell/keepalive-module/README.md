# Zeeho Dashboard Alive（内嵌模块源码）

KernelSU / Magisk 通用模块，**不单独发布**，构建产物内嵌进 `app-shell/webnext` 的 assets，
由面板「后台状态检查 → root 增强模式」点确认后导出到手机 `下载/zeehodashboard/`，用户自行在管理器安装。

## 它做什么

只做**保活**，不接管业务：

1. 开机后给 `io.github.lswlc33.zeehowebnext` 打 AOSP 后台豁免：
   `cmd deviceidle whitelist +pkg` / `cmd appops set pkg RUN_ANY_IN_BACKGROUND allow` / `am set-standby-bucket pkg active`。
2. 常驻看门狗（60s 一跳，低功耗）：
   - 读应用 `shared_prefs/webnext_native.xml`，**只有 `background=true` 且 identity 就绪时**才拉起；
   - 进程不在 → `am start-foreground-service -n <pkg>/.MonitorService`；
   - 周期 Job 未跑 → `cmd jobscheduler run -f <pkg> 2101`（优先催 Job 而非常驻前台，更省电）；
   - 自身脱离 cgroup 冻结域、低内存不优先回收。
3. 写检测标记（供面板识别）并刷新属性 `zeeho.alive.active`。

## 不做什么（重要）

- **不自动安装、不自动启用**：只产出 zip；安装由用户在 KernelSU/Magisk 管理器完成。
- **不解析业务数据**：电量历史是 AES-GCM + Android Keystore（绑应用 UID），外部无法解密；记账仍由应用完成。
- **不针对特定 ROM**：只用 AOSP 原语，MIUI/HyperOS 专属入口一律不用。
- **不绕过系统限制**：dataSync 前台服务配额、用户「强行停止」由系统强制。

## 低功耗

单跳约 2ms CPU，60s 一跳 = 单核约 0.003%；上下文切换 0（sleep 阻塞）。标记心跳 5 分钟一次。
详见 `docs/设计与实测.md`。

## 配置

- 覆盖包名（如隔离调试壳 `.legacyprobe`）：`echo <pkg> > /data/adb/zeeho_dashboard_alive/pkg`
- 暂停保活：`touch /data/adb/zeeho_dashboard_alive/disable-watch`（应用里关掉后台同步也会自动停拉）

## 构建 / 守门

```bash
node tools/build-keepalive.mjs          # 生成 app-shell/build/coui-legacy-probe-assets/ 下的 ZIP
node tools/build-keepalive.mjs --check  # 与当前模块源码及壳版本逐字节比对
```

仅显式启用 `test/coui-legacy-probe.init.gradle` 才接入生成目录；标准 Debug、Ship、Release
均不内嵌 ZIP。`module.prop` 的版本由打包工具从当前 `app-shell/gradle.properties` 注入。
