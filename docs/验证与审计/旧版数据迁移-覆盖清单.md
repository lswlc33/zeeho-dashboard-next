# 旧版完整导出与 COUI 文件导入覆盖清单

本记录对应 2026-11-27 的源码实现与离线合同测试，不表示已发布，也不表示已经在用户设备执行导出。用户必须主动在旧 App 检查并保存文件，再在新版核对预览并确认导入。

## 可达入口与交互

- 旧版：原生恢复页的备份区域新增「迁移到几何面板」按钮，由 RecoveryActivity 打开内部、不可导出的 FullExportActivity。旧应用内的迁移卡片通过当前可信 shellNav 调用同一页面。原生页面复用既有 RecoveryUi 的 MD3 色板、按钮、排版与系统 Insets，提供检查、分类数量、确认保存、失败提示。即使网页不可用，恢复页入口仍可用。
- 新版：CouiAppSettings 的「备份与迁移」设置项打开 recovery 路由，CouiDashboard 对应 CouiMigrationPage。采用 COUI 原生页面、分组卡片和设置项，执行选择文件→只读预检→分类预览→确认导入或取消；检查期间账号/车辆 epoch 改变则取消，提交期间不接受返回。
- 旧 JSON 账号备份继续兼容，并明确显示「仅账号」，不显示为完整迁移。
- 全部新增原生页面文案有中文、英文资源。归档未加密码，包含凭据、位置、配对和可恢复钥匙资料；保存前明确提示仅保存在自己的手机，迁移后删除。

## 纳入与目标行为

| 来源 | 导出内容 | 新版处理 |
|---|---|---|
| PanelStore / panel_store.json | 全部受现有存储尺寸约束的字符串 KV；账号池、会话、车辆、设置、隐藏镜像、材料引用 | 账号按 UID 合并，冲突旧 ID 重映射；现有登录凭据和设置优先，原始面板资料另存私有留存目录 |
| webnext_native、webnext、market_routes、zeeho_cast、zeeho_cast_learned、inductive_diagnostics、webnext_pending_events_v1、webnext_keepalive、root_supervisor、native_boot_health、release_trust_v1、vin_数字 prefs，以及明确的平台 WebViewChromiumPrefs | 字符串、布尔、int、long、float、StringSet，包含每车快照、小组件绑定与车机配对资料 | 仅既定用户设置、车机/路由设置映射应用；所有源 prefs 保留。Root、后台服务、自动任务开关与任务定义、启动/发布信任和待处理副作用不会自动激活；即使目标已有自动任务开关开启，也不注入源任务。系统 widget ID 绑定资料仅留存供重新设置 |
| battery/hist-16hex.bin 与历史 legacy 分片 | 源 App 在自己的 Keystore 环境严格读取全部规范与旧分片，按时间合并，输出可移植 v4；不搬运旧包密文 | 调用生产历史预检与合并，按时间去重，原目标可回滚；无法解密、损坏、超限或尚有未完成写入时整批拒绝 |
| charge-history/charge-64hex.json、floor.json | 原属主、VIN、采样、当前与历史会话、清除水位 | 按重映射后属主保存，合并同时遵守源/目标清除水位，不复活已清数据 |
| charge_log.json | 旧估算充电账本原文 | 无现有目标时写入；无论是否冲突都另存本批私有原文，保留新版已有账本 |
| rides-v1/属主hash/UUID.jsonl | 头、骑行采样、gap、end，恢复账号与车辆属主五元组作用域 | 检查 JSONL 与原归属，流式处理，映射账号 ID 后写入；相同归属/记录重复导入不追加，差异冲突整批拒绝 |
| widget_car_custom_SHA256.png | 用户选择的自定义车图 | PNG 结构、CRC、尺寸检查后按映射后属主哈希保存；无法恢复作用域则整批拒绝 |
| WebView 固定源 localStorage | zeeho.dash、zeeho_ck_mode、zeeho.inductive-mini-position、zeeho.wallmarket.upload:UID | 当前 zeeho.dash 覆盖旧 native 镜像进入设置映射；其余按原 UID 私有留存，不绑定到当前账号，不执行上传 |
| IndexedDB zeeho-vehicle-style/assets | current、旧 baseId 条目中的母本/派生 GLB、Blob/File 及元数据，包含尚由 VIN 选择引用的素材 | 以 256 KiB 分块完整保存，并保留描述元数据。新版暂无对应消费者的材料只做私有留存，不声称已显示或启用 |
| IndexedDB zeeho-wallmarket-uploads/uploads | 全部持久上传记录及递归 snapshot/manifest/author/main/speed Blob/File 等原稿 | 按原记录私有留存，不恢复排程、分享、审核提交或网络上传 |
| app-log、notify、diagnostics、capture-diag.log、bt-debug、inductive-key | 应用/通知/请求诊断、BLE 帧、钥匙日志 | 每批私有留存，避免混写当前运行中的日志，不自动播放或发送 |
| no_backup/inductive-diagnostics | run-UUID.jsonl、exports/UUID.json 等诊断资料 | 同一导入事务内私有留存 |
| no_backup/inductive-64hex.vault | 源 App 逐个核对已有账号和 VIN 后解密为可移植钥匙资料；原加密信封不直接复制 | 用目标 App 的 Keystore 和映射后身份重新加密；ownerVerified=false，车主权限重新核实。已有目标钥匙不覆盖，新资料另存目标密钥加密的 retained 信封 |

作用域恢复同时检查账号池、PanelStore 嵌套 JSON 与 typed preferences 的 vin / widget_vin_* 值，不只依靠当前选中车辆。未知持久文件、未知 prefs、无法恢复的骑行/自定义车图或未知钥匙归属会停止整批导出，避免以「完整」名义漏项。

## 明确排除或必须重设

- webcache 可执行页面缓存、WebView 远程图片缓存 zeeho-wallmarket-images、更新包/系统 cache、可重新生成的 widget_car_时间戳_hexhash.png/.url：不属于用户唯一资料，可重新构建。
- Android 权限、通知授权、OS 蓝牙配对、桌面小组件实例、应用包/UID、安全会话与 Root 授权/监督回执：不能跨包迁移，界面明确要求重新设置。
- 本机 inductive-key-identity.v1 硬件身份：不可搬运，计入需要重新设置的项目；相关用户钥匙材料按上表源解密、目标重封装。
- 验证码和页面瞬时状态：只存在内存，不属于持久迁移项。localStorage 中旧 token 不作为有效会话恢复，避免退出登录后复活旧身份。
- root-supervisor.json 与 supervisor-*.tmp 运行回执不导出；root_supervisor 等持久设置仍留存但不激活。

## 文件、安全上限与一致性

- 格式 zeeho-full-migration，schema 1，固定源包声明。ZIP 中央目录和本地头都验证；拒绝重复/别名、绝对路径、..、反斜线、symlink/目录伪装、加密、多盘、ZIP64、未知类别、未知 schema/包声明、超量条目、尺寸超限、异常解压比和 SHA-256 不符。归档内源包声明是格式约束，不是数字签名或来源认证。
- 单包读入与展开总量分别最多 256 MiB、最多 2048 条目；manifest 最多 1 MiB，metadata/普通实体最多 8 MiB，骑行与诊断实体最多 64 MiB；每个 Web Blob 最多 64 MiB，分块 256 KiB。此限制是明确的整批拒绝条件，不是截断或抽样。电量历史仍遵循生产严格读取上限 8 MiB / 10 万点，充电账本遵循生产 2 MiB 上限。
- 源端导出页使用隔离离线 WebView 固定 origin 语义读取 allowlist localStorage 和两个 IndexedDB。每次 capture 读取两遍元数据及 Blob 分块 SHA；任何差异失败。原生数据在复制前后比较 PanelStore、typed prefs、文件流式 SHA；原生 archive 准备完后再从同 origin 读取 Web 数据逐块核对初次快照，变化则丢弃本次结果。此为乐观一致性检查，不宣称操作系统级原子快照或写入锁。
- Native 历史、诊断、ZIP、事务备份/写入/回读使用文件流，避免将整个 60 MiB 模型或大日志读入堆内存。所有源文件保持不变。系统本地 SAF 保存后按长度与 SHA 回读校验；失败尝试移除未完成文件并显示失败。
- 暂存只在应用私有 cache，目录 0700、敏感文件 0600。Application 同步捕获本进程启动前已存在的迁移 UUID 目录，再由 worker 清理；后启动的活跃任务不在清理列表。清理检查删除结果并以固定无敏感日志报告失败。恢复 journal 在 no_backup 中，不随 cache 清理删除。

## 导入事务与原有能力边界

- 全部类别先解包、校验、准备，再统一 journal。既有 Battery→Charge→Ride 锁防止历史写入交错。文件、PanelStore、typed prefs、账号都纳入原始值恢复；目标钥匙重封装在提交前完成。
- 启动恢复未完成 journal；回滚完成后先撤销 journal，再清理备份，防止旧事务覆盖后来的合法保存。提交标记后清理。保持现有原子文件协议；离线中断用例不等于真实掉电、文件系统目录 fsync 或硬件持久性保证。
- 已删除迁移页 Root 按钮、rootPlan、旧包探测/跨沙箱 rootRead、su 执行链与仅为迁移保留的旧包 queries 声明。Root 监督、诊断、后台保护等与迁移无关的现有功能不在删除范围。

## 实际验证

- 新版 test/coui-migration-contract.mjs：离线 JVM 执行生产 Kotlin 账号/导入事务、生产 archive 与充电合并方法；Android、BatteryHistory、Vault 等边界替身；覆盖 UID/ID 映射、清除水位、整批校验、typed prefs、后期提交失败恢复、模拟进程中断 journal、20/60 MiB 模型分片、已有 legacy charge/key 冲突留存、12 MiB 原生实体流式提交/回滚/重复导入、启动清理隔离。
- 旧版 test/full-migration-export-contract.mjs：全量旧 Java 代码对真实 Android 37 SDK、真实已构建 native-shared Kotlin 签名编译（不运行 Gradle）；生产 snapshot/archive 在明确替身边界下执行，覆盖源状态不改、generated hex 缓存排除、未知文件/正在写入拒绝、typed VIN 独有作用域、12 MiB 单文件。
- 旧版 test/full-migration-web-snapshot-contract.mjs：执行生产 WebView SCRIPT 原文，合成 localStorage/IDB/Blob/FileReader 环境验证两遍读取、分块仅写一次、localStorage 变化或同尺寸 Blob 内容变化均拒绝。
- 未验：真实设备 WebView origin/IndexedDB 权限及兼容性、Android SAF 提供器、真实旧 Keystore 解密与目标重封装、设备 UI/系统返回、实车钥匙与后台行为。尚未以真实用户数据执行导出；无发布、版本递增或提交。
