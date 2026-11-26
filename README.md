# 几何面板

基于 COUI 的独立 Android 原生应用，使用 Kotlin、Jetpack Compose 与 COUI，包名 `io.github.lswlc33.zeehocoui`，与旧面板并装。

## 开发入口

| 目录 / 文件 | 内容 |
|---|---|
| [AGENTS.md](AGENTS.md) | 本工程开发约定与本地验证方式 |
| [app-shell/](app-shell/) | Android 工程根；`webnext/src/main/` 包含原生页面、桥接与资源 |
| [native-shared/](native-shared/) | 共享协议与纯算法模块 |
| [test/](test/) | 本工程迁移事务等契约检查 |
| [tools/](tools/) | 电池算法验证、保活模块构建等工具 |
| [本轮审查与验证记录](AUDIT-2026-11-25.md) | 当前功能迁移、修复与验证边界；保留原报告 |
| [历史界面取证](docs/verification/README.md) | 原来散落在根目录的截图与 UI 层级 XML |

## 构建输出

在 `app-shell/` 设置 `JAVA_HOME=E:\Java\jdk-21.0.12.1+1` 后按 AGENTS.md 构建。安装包只使用标准输出路径：

- Debug：`app-shell/webnext/build/outputs/apk/debug/webnext-debug.apk`。
- Release：未配置密钥时为 `webnext-release-unsigned.apk`；正式签名构建为 `app-shell/webnext/build/outputs/apk/release/webnext-release.apk`。
- Release 混淆映射：`app-shell/webnext/build/outputs/mapping/release/mapping.txt`，与对应产物配套保留，供崩溃定位。

不在仓库根累积带时间戳的 APK、构建日志、HTML 报告或界面截图。构建过程可能重新生成 `build/` 下的报告与缓存；需要保留的验证证据整理到文档或本机 `../_work/`，不将旧安装包作为研究成果长期堆积。

2026-11-25 内部清理记录见本机 [清理清单](../_work/workspace-cleanup-20261125-coui-internal/README.md)。本机绝对路径和历史包文件名不作为版本、签名或上线状态依据。

## 后台保护

入口为「我的 → 后台与通知」。透明悬浮窗默认关闭，按用户显式设置控制。root 增强取消独立开关：实际确认本 APP 获得 root 后自动启用，授权、监督连接和后台业务分别显示。

- 透明悬浮窗：用户确认并授予“显示在其他应用上层”后，在后台同步已开启且有有效监控配置时挂载透明 1×1 窗口，不接收触摸或焦点。关闭、撤权或配置失效后清理；页面重建不会重复创建，旧回调与重试不能覆盖新选择。
- 快捷磁贴：Android 13+ 可在页面请求添加“后台同步”，旧版本按说明手动添加。点击恢复已有同步；用户主动关闭时跳转设置，不替用户打开开关。监听回调只更新状态。
- 后台页：分别展示同步服务、任务排程、窗口挂载、权限和 root 监督握手；增加业务心跳、自启动与最近任务锁定说明。自启动/任务锁定无法可靠读取时不冒充已授权。root 监督只支持 root；当前应用包名、应用 UID、APK、进程实例与双向挑战回执均须匹配，不把授权或命令启动当作已连接。Magisk 第一次需要用户点击验证，之后有成功记录才自动复核；外部管理器预授权不等于本 APP 已验证。
- 回到前台时幂等核对现有调度；后台服务类型、轮询频率与系统配额处理继续沿用。窗口只能降低回收概率，不能保证采样准时或突破系统配额。

验证：运行 `test/run-background-window-lease.ps1`，生产窗口管理器的 14 项生命周期检查通过；2026-11-25 在 Android 15 隔离测试包上完成 11 项真实窗口检查，并核对磁贴启动设置入口后后台关闭状态保持不变。浅色/深色页面用空账号隔离入口观察。Debug/Release 构建通过；未验证 HyperOS 真机熄屏保活收益、真实账号的磁贴恢复、root 监督实机授权及耗电变化。模拟器窗口测试只注入挂载资格，不写入假账号、token 或车辆数据。

Android 测试入口位于 `src/androidTest/`，仅允许包名以 `.backgroundprobe` 结尾的隔离包；标准构建不带测试页面或额外导出组件。本机日志、隔离构建脚本与截图保存在 `../_work/coui-background-20261125/`。

## 旧 Web 功能同步验证

2026-11-26 对照旧仓库 `eb693559`，并纳入工作期间新增的 `b63f3a66` Android 投屏修复。提交、实现及实车边界见 [审计记录](AUDIT-2026-11-25.md)。实际软件交付按用户版本约定递增；源码升号不代表已发布APK。

仓库根设置本机 `JAVA_HOME` 后可执行以下离线检查；使用缓存依赖，不访问真实账号或车辆：

```powershell
node test/coui-vehicle-settings-contract.mjs
node test/coui-access-parity-contract.mjs
node test/coui-range-parity-contract.mjs
node test/coui-cast-parity-regression.mjs
node test/coui-wallpaper-parity-contract.mjs
node test/coui-wallpaper-publish-cancellation.mjs
node test/coui-widget-nearby-contract.mjs
node test/coui-log-search-contract.mjs
node test/run-coui-runtime-regressions.mjs
```

续航默认使用仓库中的固定旧版差分数据；只有重新生成数据才需要 `COUI_RANGE_LEGACY` 指向指定旧快照。Android集成回归位于 `src/androidTest/.../CouiFeatureParityInstrumentation.kt`，只允许运行在 `.parityprobe` 隔离包；合成账号、图片仅写该测试包私有目录，测试开始前关闭后台同步、服务和调度。标准Debug/Release不包含这些测试入口。

## Android 版本迭代

每轮交付软件改动递增版本：修复/界面完善升末位，新增能力升次位，破坏兼容或重大架构改动升主位；次位或末位到99立即进位并回零。`tools/android-version.mjs` 同时检查本机预约与已发布高水位，Android构建号始终递增。`plan`只预览，`bump`更新gradle.properties。必须传入已发布清单或配置`COUI_PUBLISHED_MANIFEST`；发布仍另行预约、签名、验签与移交。

本轮承接前轮新增功能并完善界面/root，源码版本为0.2.0（3）；构建验证不代表已发布到更新通道。

## Android 发布与更新

私有源码：`lswlc33/zeeho-dashboard-next`。当前只分发 Android APK，包名保持 `io.github.lswlc33.zeehocoui`。产物仓库 `lswlc33/zeeho-3d-models` 仅新增 `app/zhbnext.apk` 和 `app/version3.json`；旧平台产物不改动。

“我的”页检查更新卡片无需登录，支持线路选择、检查、完整更新日志、下载来源选择、包名/版本/大小/SHA-256 校验、取消与系统安装。更新日志沿用既有三行模板。

首次安装保持空账号待登录，不申请 root、不启动监控，不自动申请通知权限、不展示演示车辆或测试公告。演示 JSON 和旧 root 模块 ZIP 只留在 Debug 资源；抓包 TLS 密钥仅在用户启动该功能时由本机 Android Keystore 生成，不随 APK 分发。

发布工具：`node tools/release-inspect.mjs` 审查源码；`node tools/release-android.mjs check <产物仓库>` 只读检查独立高水位。准备完成并提交源码后，`reserve` 预约，随后用本机既有签名配置构建、验签，再 `stage` 移交。检查点默认 `.state/android-release.json`，失败消耗的版本号不得复用。

## 投屏链路修复

2026-11-26 补齐 CarWithin 对照的 Android 投屏参考链恢复、关键帧参数集、数据重连和媒体失联处理。源码版本 0.2.1（4），未发布 APK。回归使用生产 Java 与 Android/Socket 边界桩；系统录屏授权、真实车机首帧与长时间投屏仍需设备验证，未引入 CarPlay。详见审计记录本轮条目。

## 0.2.2 整体复查

本轮修复账号异常数据、规格并发保存、HTTP取消、地图缓存及权限/媒体生命周期，并补齐旧Android网络与音频兼容。35页双主题和交互截图、空数据首装及生产专项回归已执行；详细结果、全量lint遗留和设备限制见审计记录。发布版本与线上状态以独立更新清单为准。

已发布 **0.2.2（5）**：正式源码 `881b5da`，产物 `4998232`。Pages/CF下载字节及APP在线检查已核对；私有v0.2.2保留相同产物备份。完整lint仍有既有翻译/资源读取债务，真实账号与实车验证边界见审计记录。
