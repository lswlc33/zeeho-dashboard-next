# Agent Guide

本文件是 `dashboard coui` 的开发者与编码代理工作指南。用户向产品介绍见 [README.md](README.md)。项目是独立 Android 原生迁移工程；旧的 `../dashboard/` 只能作为只读参考，除非用户另行要求，不得修改旧项目。

## 开始工作

1. 在 `dashboard coui/` 内检查 `git status --short --branch`，并阅读本文件及目标代码。工作区可能有其他任务的未提交文件；不要覆盖、清理、暂存或还原与本任务无关的改动。
2. 确认目标属于本 COUI 工程，而非旧 `dashboard/`、发布产物仓库或本机 `_work/` 资料。
3. 先查调用方、共享状态、资源和既有契约，再做最小范围变更。UI 代码须遵守仓库内 `.claude/skills/coui-app/SKILL.md` 及其 references；技能来源与库版本固定，升级 COUI 前必须复核依赖内部行为。
4. 完成后运行与改动范围匹配的契约测试或构建，记录实际通过与未验证部分。离线替身、模拟器和静态检查不得描述为真实账号、实车或厂商系统验收。

## 工程地图

- `app-shell/`：Android 工程根。
- `app-shell/webnext/`：应用模块。旧 Java 业务能力与新原生 Kotlin/Compose 前端共存于此。
- `native-shared/`：共享协议与纯算法模块。
- `test/`：迁移事务、设置、壁纸、访问流程和运行时契约检查。
- `tools/`：电池算法验证、版本管理、发布检查及发布工具。
- `AUDIT-2026-11-25.md`：阶段性功能对照、验证证据和限制；它是历史记录，不保证覆盖最新源码。
- `docs/`：文档索引见 [docs/README.md](docs/README.md)；`docs/架构与维护/` 放长期有效的维护指南，`docs/验证与审计/` 放一次性验证与审计记录，`docs/工作日志/` 放夜间改进和交接记录。
- `docs/verification/`：历史 UI 取证，仅用于历史比对，不作为当前验收依据。
- 车辆设置集中在 `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/`；先查[维护指南](docs/架构与维护/车辆设置-维护指南.md)与[生产目录生成的完整索引](docs/架构与维护/车辆设置-完整条目索引.md)，新增条目从 Catalog 登记，不另写页面白名单或手工计数。

应用显示名为“几何面板”，`applicationId=io.github.lswlc33.zeehocoui`，与旧面板并装。工程使用 Kotlin、Jetpack Compose、COUI 2.1.0；COUI skill 固定自 `suqi8/coui` 的 `coui17` commit `550c1c51a18ca97eec7b706cdafb2a8fb6da4ff0`。Android `minSdk=26`、`targetSdk=35`、`compileSdk=37`，JVM target 17。

## 架构与修改边界

- 新界面和导航使用 COUI Compose；不要为新功能扩张旧 Web UI。保留在 `webnext` 的 Java 逻辑仅在边界明确时复用，不以“迁移完成”描述尚未接入或未验证的能力。
- 首次安装必须保持空账号待登录。账号只能由用户显式添加或导入；不得加入内置 token、自动演示、自动申请 root/通知/监控或将 Debug 演示资源带入正式包。
- 账号身份与车辆属主身份分别捕获。异步请求完成前如果账号或车辆已切换，应丢弃迟到结果；写操作必须在用户确认后才发送。取消只能阻止尚未发送的副作用，不能声称撤回已经到达服务端的请求。
- 位置隐私使用既有 `zeeho.map-visibility.v1`。地址与地图必须由同一开关控制，默认隐藏；隐藏时不要渲染地址/地图、发起逆地理请求或构建不必要的轨迹几何。
- 电池详情顺序固定为健康/容量（Ah）、周期历史、OCV、充电记录。健康使用旧版有限补算和独立会话规则；不要用 SOC 或服务端 SOH 冒充本机容量反解。样本不足应保持未知，不填猜测值。
- 「爱车」充电信息卡的记录按钮只打开充电历史面板。
- 迁移优先使用旧 Android App 主动导出的账号 JSON 或完整 ZIP，通过系统文件选择器导入，无需 root。完整 ZIP 由旧包在原 Keystore 仍可用时解密旧历史并规范化，新版预检后以事务恢复账号、车辆、历史和兼容素材；未兼容的旧样式参数与待上传任务只私有留档，不自动执行。直接读取旧包私有数据仍只允许同一 Android 用户主动授权 root；遇到无法解密或不兼容历史须拒绝整批并保留源数据。重复导入按既定身份和记录键去重，失败可回滚。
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
- 文档中的发布状态、版本和安装包完整性以线上 `app/version3.json` 及实际产物核验为准；源码版本不表示已发布。README 面向使用者，不写本机绝对路径、工作区清理记录、密钥细节或未经核对的当前发布结论。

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

## 版本与发布

- 版本源为 `app-shell/gradle.properties`。仅在本会话已获授权发布产物时递增版本：修复/界面完善升 patch，新能力升 minor，破坏兼容或重大架构变化升 major；低位到 99 时按项目规则进位。源码提交、测试构建和文档修改均不单独升号。
- 版本规划前必须核对当前线上发布清单和本机预约高水位。用 `node tools/android-version.mjs plan|bump patch|minor|major`；显式提供 `--published` 或配置 `COUI_PUBLISHED_MANIFEST`。缺清单即停止，不猜测，不绕过校验。
- 源码仓库为私有仓库 `lswlc33/zeeho-dashboard-next`。APK 分发到 `lswlc33/zeeho-3d-models` 的 `app/zhbnext.apk` 与 `app/version3.json`；不得覆盖旧 Android、iOS 或网页产物。只有用户明确授权发布时才进行产物操作。
- 正式发布在同一会话连续完成检查、预约、签名构建、独立验签、移交和远端核对，使用 `tools/release-android.mjs` 与独立 `.state/android-release.json` 高水位。预约消耗的版本号不能复用；不允许只升号后搁置。
- 发布前执行 `node tools/release-inspect.mjs`、清空数据首装检查、相关算法/迁移/后台回归、Release 构建和 APK 材料扫描。核对 package/version、签名证书、APK SHA-256、线上清单与下载字节；任何一步未做都如实记录。
- COUI 安卓更新说明维护在 `app-shell/release-notes-android.txt`，发布脚本校验后原样写入 `app/version3.json`。每行一句，使用“新增 / 修复 / 优化”等简短动宾句，每行约 12 个汉字，直接说明用户可见的变化。此格式仅适用于 COUI 安卓通道。
- 提交说明按“正文 / 动因 / 回归结果”三段组织；提交、推送与发布遵循用户当次授权。
