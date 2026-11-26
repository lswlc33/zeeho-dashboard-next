# Dashboard COUI

本目录是独立 Android 原生前端迁移工程；旧 `../dashboard/` 只作参考，不修改。

- Kotlin + Jetpack Compose + COUI 2.1.0；UI 编写遵循 [.claude/skills/coui-app/SKILL.md](.claude/skills/coui-app/SKILL.md) 与 `references/`。
- skill 来源 `suqi8/coui` 的 `coui17`，固定提交 `550c1c51a18ca97eec7b706cdafb2a8fb6da4ff0`（2026-11-21 安装）。用户级配置未修改。
- Android 工程根为 `app-shell/`；`webnext/` 保留验证过的 Java 业务能力，新前端在同包 Kotlin 文件中编写；共享协议为 `native-shared/`。
- applicationId 使用 `io.github.lswlc33.zeehocoui`，与旧面板并装；首次安装保持空账号待登录；演示资源仅 Debug 提供，禁止内置测试 token 或自动演示。
- 账号经用户显式添加/导入；「APP 设置 → 欢迎与恢复」支持用户点击后申请 root，只读同一 Android 用户下旧包的账号、设置、电量历史与充电记录。旧包不修改；无 root 只支持既有账号备份，不能声称完整一键跨沙箱。旧 Keystore 加密历史不能跨包解密，整批迁移须拒绝并保留原数据。
- 电池详情顺序固定为健康/容量（Ah）、周期历史、OCV、充电记录；爱车底部充电信息卡的记录按钮只打开充电历史面板。健康采用旧版有限补算/独立会话算法，不用 SOC 或接口 SOH 冒充本机容量反解。
- 位置隐私沿用 `zeeho.map-visibility.v1`；地址与地图必须由同一开关同时隐藏，默认不展示。
- 下拉刷新统一使用 `rememberCouiPullRefresh`，手势态独立于业务 busy；每次必须跨帧翻转并有超时释放。COUI 2.1.0 弹层登记的卸载清理由 `CouiOverlayLifetime` 持有；升级库时复核其内部 registry 适配。
- 账号级身份与车辆属主身份分别捕获；换账号/车辆后丢弃迟到响应，写操作确认后才发送。
- 私有源码仓库为 `lswlc33/zeeho-dashboard-next`，APP 名称“几何面板”，目前仅分发 Android APK。
- 产物按用户授权发布到 `lswlc33/zeeho-3d-models` 的 `app/zhbnext.apk` 与 `app/version3.json`；不得覆盖旧 Android / iOS / 网页产物。更新日志沿用旧版三行模板。
- 每轮交付实际软件改动均递增版本：不兼容或架构重大变更升主版本，新增功能升次版本，问题修复与界面完善升末位；本次同时纳入前轮新增功能，升至0.2.0。次位或末位到99立即向上一位进位并归零，低位同时清零；Android versionCode严格高于本机检查点与已发布高水位。通过 `node tools/android-version.mjs plan|bump patch|minor|major` 计算；必须读取已发布清单（`--published` 或 `COUI_PUBLISHED_MANIFEST`，默认兄弟产物目录，缺失即拒绝），不以源码升号代替发布确认。
- 使用 `tools/release-android.mjs` 的独立 `.state/android-release.json` 高水位，检查、预约、正式签名构建、独立验签、移交和远端核对须在同一会话连续完成。既有正式密钥不入库、不更换，版本单源为 `app-shell/gradle.properties`。
- 发布前执行 `tools/release-inspect.mjs`、清空数据首装检查、相关算法/迁移/后台回归和 Release 构建，确认 APK 无演示资产、测试组件、内置凭据或私钥。
- 修改已有项目文件先检查 Git 状态；只暂存本任务或本轮明确纳入完整源码上传的文件，不覆盖其他会话。所有新提交使用“正文 / 动因 / 回归结果”三段记录。
- 日常验证优先编译与必要契约检查；不运行旧九号主题重测试。
- 不把未迁移功能标作完成，不用演示数据替真实 API 成功；验证区分构建、设备与实车。

## 本地验证

- Android：在 `app-shell/` 设置 `JAVA_HOME=E:\Java\jdk-21.0.12.1+1` 后运行 `gradlew.bat :webnext:assembleDebug :webnext:assembleRelease --console=plain`；未配置本机签名文件时 Release 只验证构建；实际发布须先预约高水位，设置 `RELEASE_KEYSTORE_PROPERTIES` 并验签。
- 电池纯算法及实际桥接脚本：仓库根 `node tools/test-coui-battery-algorithms.mjs`（合成数据，不能代替真实传感器验收）。
- 迁移事务契约：仓库根 `node test/coui-migration-contract.mjs`；Node 无法启动 JDK 时使用 `test/run-coui-migration-contract.ps1`，均只用本机依赖与临时假数据。
