# Agent Guide

本文件是 `zeeho-dashboard-next` 的开发者与编码代理工作指南。用户向产品介绍见 [README.md](README.md)。项目是 Android 与 iOS 共用 Compose Multiplatform UI 的跨平台工程；`app-shell` 提供 Android 与共享 KMP 实现，`ios-shell` 提供 iOS 宿主和系统扩展。旧工程（若另行检出）只能作为只读参考，除非用户另行要求，不得修改旧项目。

## 开始工作

1. 在当前仓库根目录检查 `git status --short --branch`，并阅读本文件及目标代码。工作区可能有其他任务的未提交文件；不要覆盖、清理、暂存或还原与本任务无关的改动。
2. 确认目标属于本 COUI 工程，而非旧 `dashboard/`、发布产物仓库或本机 `_work/` 资料。
3. 先查调用方、共享状态、资源和既有契约，再做最小范围变更。UI 代码须遵守仓库内 `.claude/skills/coui-app/SKILL.md` 及其 references；技能来源与库版本固定，升级 COUI 前必须复核依赖内部行为。
4. 完成后运行与改动范围匹配的契约测试或构建，记录实际通过与未验证部分。离线替身、模拟器和静态检查不得描述为真实账号、实车或厂商系统验收。

## 工程地图

- `app-shell/`：Android 工程根。
- `app-shell/webnext/`：应用模块。旧 Java 业务能力与新原生 Kotlin/Compose 前端共存于此。
- `native-shared/`：共享协议与纯算法模块。
- `test/`：迁移事务、设置、壁纸、访问流程和运行时契约检查。
- `tools/`：电池算法验证、版本管理、发布检查及发布工具。
- `docs/README.md`：文档总索引，分三套：`docs/构建配置与验证/`（怎么配置/构建/验证/发布）、`docs/架构与维护/`（我们怎么实现、改哪里）、`docs/官方APP实现/`（官方 App 的接口、字段、门控与流程）。
- `docs/官方APP实现/` 只写行为与接口：来源统一表述为「官方 App 的接口契约、界面行为与账号实测」，不写获取方式、分析环境或本机路径；不确定处标「未确认/待验证」。
- `docs/verification/`：历史 UI 取证目录仅在外部证据工作区按需生成，不是当前仓库入口；不把本机归档或未提交截图当作当前验收依据。
- 车辆设置集中在 `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/`；先查[车辆设置](docs/架构与维护/05-车辆设置.md)与[生产目录生成的条目索引](docs/架构与维护/A-车辆设置条目索引.md)，新增条目从 Catalog 登记，不另写页面白名单或手工计数。

应用显示名为“几何面板”，`applicationId=io.github.lswlc33.zeehocoui`，与旧面板并装。工程使用 Kotlin、Jetpack Compose、COUI 2.3.0；COUI skill 对应 `suqi8/coui` 的 `v2.3.0` commit `4b87ffbfca58a8d5faa3952a9c34304c3afc0bf5`。Android `minSdk=26`、`targetSdk=35`、`compileSdk=37`，JVM target 17。

## 架构与修改边界

- 新界面和导航使用 COUI Compose；不要为新功能扩张旧 Web UI。保留在 `webnext` 的 Java 逻辑仅在边界明确时复用，不以“迁移完成”描述尚未接入或未验证的能力。
- 首次安装必须保持空账号待登录。账号只能由用户显式添加或导入；不得加入内置 token、自动演示、自动申请 root/通知/监控或将 Debug 演示资源带入正式包。
- 账号身份与车辆属主身份分别捕获。异步请求完成前如果账号或车辆已切换，应丢弃迟到结果；写操作必须在用户确认后才发送。取消只能阻止尚未发送的副作用，不能声称撤回已经到达服务端的请求。
- 位置隐私使用既有 `zeeho.map-visibility.v1`。地址与地图必须由同一开关控制，默认隐藏；隐藏时不要渲染地址/地图、发起逆地理请求或构建不必要的轨迹几何。
- 电池详情顺序固定为健康/容量（Ah）、周期历史、OCV、充电记录。健康使用旧版有限补算和独立会话规则；不要用 SOC 或服务端 SOH 冒充本机容量反解。样本不足应保持未知，不填猜测值。
- 「爱车」充电信息卡的记录按钮只打开充电历史面板。
- 「备份与迁移」入口、页面与路由已按用户要求移除（`00000be`，2026-12-11），新旧两侧均无 UI 入口；当前版本不提供备份/恢复，不要按「入口可用」设计新功能，恢复它属于需用户明确要求的新增功能。以下为旧数据处理的既有约束，仅在恢复入口或维护导入契约时适用：迁移优先使用旧 Android App 主动导出的账号 JSON 或完整 ZIP，通过系统文件选择器导入，无需 root。完整 ZIP 由旧包在原 Keystore 仍可用时解密旧历史并规范化，新版预检后以事务恢复账号、车辆、历史和兼容素材；未兼容的旧样式参数与待上传任务只私有留档，不自动执行。直接读取旧包私有数据仍只允许同一 Android 用户主动授权 root；遇到无法解密或不兼容历史须拒绝整批并保留源数据。重复导入按既定身份和记录键去重，失败可回滚。
- 后台 root 监督连接必须校验当前应用包名、应用 UID、APK、进程实例和双向挑战回执。root 授权、监督连接、后台业务是不同状态；一次获得授权或启动命令不代表已连接。首次安装不得自动请求 root。外部管理器预授权不等于本应用已主动验证。
- 后台悬浮窗是用户可选的回收概率优化，不保证准时执行或绕过系统配额。不要把权限状态、调度注册和业务心跳混为一谈。
- COUI 弹层登记清理由 `CouiOverlayLifetime` 持有；已知适配依赖 COUI 2.1.0 内部 registry。升级库时检查组件卸载、系统返回和动画结束清理，不能只验证弹层能显示。
- 下拉刷新统一使用 `rememberCouiPullRefresh`。手势状态独立于业务 busy；每次刷新都须跨帧翻转，并有超时释放，避免刷新指示器锁死。
- 标准构建不能包含隔离测试 Activity、测试组件、演示数据或调试注入材料。验证包使用约定的隔离 applicationId 后缀和私有数据目录，不污染正式应用数据。

## 数据、安全与表述

- 凭据、账号标识、VIN、位置、日志、抓包内容和车辆数据均按敏感数据处理。不得写入文档、测试快照、源码常量或公开报告；示例一律使用合成值并标明。
- 正式签名密钥、keystore、密码、私有 TLS 材料只从本机显式配置读取，严禁加入仓库或 APK。不得更换现有发布签名密钥。
- 新增、移除或升级直接依赖/构建插件时，核对准确坐标、版本、上游项目和许可证；同步维护 README 的依赖表并标清构建时或运行时。发布前按最终 APK 的 resolved runtime dependency 生成/检查完整第三方许可证清单，不能把直接依赖表冒充 SBOM。
- 有副作用的网络/车辆操作必须遵循现有确认、身份归属、请求取消与结果回读约定；错误或未知状态不能降级为“成功”、零值或空列表。
- 用户文案维护双语资源的一致性。功能/权限说明必须符合当前实现，区分可选、root-only、车型限制和未验证行为。
- 文档中的发布状态、版本和安装包完整性以线上 `app/version3.json`（Android）与 `app/version2.json`（iOS）及实际产物核验为准；源码版本不表示已发布。README 面向使用者，不写本机绝对路径、工作区清理记录、密钥细节或未经核对的当前发布结论。

## 本地验证

在 `app-shell/` 设置 `JAVA_HOME=E:\Java\jdk-21.0.12.1+1`，然后执行：

```powershell
.\gradlew.bat :webnext:assembleDebug :webnext:assembleRelease --console=plain
```

未配置本机正式签名文件时，Release 只用于验证编译与 R8，不是可发布安装包。

在仓库根执行适用的独立检查：

```bash
node tools/test-coui-battery-algorithms.mjs
node test/coui-migration-contract.mjs
node test/coui-vehicle-settings-contract.mjs
node test/coui-page-refresh-reparent-contract.mjs
node test/coui-home-topbar-contract.mjs
node test/coui-loading-placeholder-contract.mjs
node test/coui-vehicle-picker-contract.mjs
node test/coui-profile-background-contract.mjs
node test/coui-app-settings-entries-contract.mjs
node test/coui-access-parity-contract.mjs
node test/coui-range-parity-contract.mjs
node test/coui-cast-parity-regression.mjs
node test/coui-wallpaper-parity-contract.mjs
node test/coui-wallpaper-publish-cancellation.mjs
node test/coui-widget-nearby-contract.mjs
node test/coui-log-search-contract.mjs
node test/run-coui-runtime-regressions.mjs
```

只运行与改动相关的测试；若改动影响跨模块契约，再扩展回归范围。电池算法输入为合成数据。迁移契约不覆盖真实 su 授权、旧包文件读取和硬件历史回放。Android instrumentation 仅在隔离包运行；需要真实设备/车辆的路径须明确标注未验。

## 维护治理（每批必读）

- 共享 Compose UI 是默认实现层。平台差异必须在能力元数据或清晰的 isIosOnly / isAndroidOnly 边界中表达；页面、按钮和宿主的显示与执行必须读取同一能力来源，当前共享来源是 [AppHostCapabilities.kt](app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/AppHostCapabilities.kt) 的 `AppHostCapabilities`。不得在页面、按钮、宿主各自维护隐含白名单。
- 产品功能默认目标是实现。遇到一端缺口，先复用另一端的共享实现或补原生适配；“当前平台不支持”只能描述经过能力门控且确有底层依赖的边界，不能替代页面、按钮或业务实现。
- 删除 webnext、旧 WebView 资源或 Java 能力前，先用 `rg` 审计源码、资源、路由、Intent、构建脚本、文档和测试引用；若环境没有 `rg`，使用 Node.js FS 递归脚本或等效静态搜索完成同等审计；旧 WebView 仅在真实底层依赖仍存在时保留，删除/迁移后同步目录、注释、README、索引与许可证。
- 星穹铁道 iOS 外部 scheme 的产品契约是 starrailmihoyo://；发现实现、测试或文档仍使用其他 scheme 时，必须在同一批登记缺口并同步相关契约，不能默认为等价。
- 地图模式的产品默认是“两个都看”（中英文资源为 map_mode_both / parking_mode_both）；它与 zeeho.map-visibility.v1 的定位隐私开关分开。隐私默认隐藏时不得渲染地址/坐标、发逆地理请求或构建轨迹几何。图例只保留一个语义来源，缺测/未知必须显式标记，不用猜测色值或把未知当 0。
- iOS 改动先在同一提交里固定跨语言接口（Kotlin delegate、Swift adapter、ComposeView 调用点与 Swift import）：先让 Host target 编译通过，再接 Broadcast Upload target、Embed App Extensions 与 scheme；不要把 PBX、ReplayKit、协议与桥接改动累积到一次 CI 构建。推送前按 `03-iOS构建.md` 的 PBX 接线清单检查；CI 失败先读 `Show first Xcode errors` 与 `ios-xcodebuild-log-*` artifact，先区分源码/PBX/签名/Runner 错误，同一失败最多重跑一次，没有新日志不连续重跑。
- 每批改动由主代理复读受影响代码与契约，运行相关契约测试和静态检查，并在 CI 前审阅差异、文档索引、目录/注释同步和未验证项；静态通过不等于真机、真实账号或实车验收。

## 版本与发布

- 版本源为 `app-shell/gradle.properties` 的 `webnext.versionName` / `webnext.versionCode`。**Android 与 iOS 共用同一个版本号**：一次发布集只占一个构建号，任一平台预约后另一平台不得重复使用。
- CI 分两条，**都不强制升号、随时可构建**；构建成功即把产物存档到本仓库 GitHub Releases：
  - **预发布**：push `main` 自动触发（`Android APK · CI prerelease` / `iOS IPA · CI prerelease`），tag 形如 `<平台>-prerelease-v<版本>-build<构建号>-<短SHA>-<runId>-<attempt>`。它只代表编译与静态契约通过，**未经真机验证**，仅作构建存档，不对外分发、不得写入产物仓库；自动预发布按平台只保留最新有效构建，手动构建、正式版、草稿和 Git 标签不参与滚动清理。
  - **正式版**：手动触发（`Android APK · Release` / `iOS IPA · Release`，`workflow_dispatch`），tag 形如 `<平台>-release-…`。它同样是存档，但可作为可分发来源与产物移交的输入。
- 仅在用户明确提出发布新版本时升号：修复/界面完善升 patch，新能力升 minor，破坏兼容或重大架构变化升 major；低位到 99 按项目规则进位。源码提交、测试构建、文档修改和预发布构建都不单独升号；同一版本号的重复构建靠 `runId` / `runAttempt` 区分（仅预发布通道）。
- 版本规划前必须核对线上发布清单与本机高水位，统一使用中立工具 `node tools/version.mjs plan|bump patch|minor|major`（`--published` 显式提供清单，缺清单即停止，不猜测、不绕过校验）。Android 的历史预约状态（`.state/android-release.json`）只作为输入之一，不再单独决定跨平台版本号。
- 产物仓库为 `lswlc33/zeeho-3d-models`，两个平台各有自己的清单，不得互相覆盖，也不得覆盖旧面板产物（`app/version.json`、`app/zeehowebnext.apk`、`io.github.lswlc33.dashboard.ios` 条目）：
  - Android：`app/zhbnext.apk` + `app/version3.json`（`versionCode` / `versionName` / `url` / `notes` / `sha256` / `size` / `packageName`），更新日志维护在 `app-shell/release-notes-android.txt`。
  - iOS：`app/zeehocoui-ios.ipa` + `app/version2.json`。该文件是 AltStore 风格源文件，按 `bundleIdentifier=io.github.lswlc33.zeehocoui.ios` 的 app 条目更新 `version` / `buildVersion` / `versionDate` / `localizedDescription`（更新日志）/ `downloadURL` / `size`，并在 `versions` 首位追加同一版本记录；`downloadURL` 默认使用 CF 源域名并带 `?sha256=` 摘要。更新日志维护在 `ios-shell/release-notes-ios.txt`。
- **强制**：把任何平台的产物推送到产物仓库前必须升号。客户端按构建号判新，同号覆盖会让用户收不到更新。
- 移交给产物仓库是显式步骤，由用户或在本会话获授权后执行：先 `node tools/stage-ios-release.mjs <ipa> ../zeeho-3d-models`（iOS）或 `node tools/release-android.mjs …`（Android）做校验与原子写入，再推送并核对线上清单与下载字节。CI 正式版成功 **不等于** 已发布。
- 发布前执行与改动范围匹配的检查（`node tools/release-inspect.mjs`、首装空数据检查、相关算法/迁移/后台回归、APK/IPA 材料扫描）；核对包名、通道、版本、签名、SHA-256、大小与线上清单。任何未执行的步骤都必须如实记录，不得把静态检查、模拟或 CI 编译描述为真机/线上验收。
- 提交说明按“正文 / 动因 / 回归结果”三段组织；提交、推送与发布遵循用户当次授权。
