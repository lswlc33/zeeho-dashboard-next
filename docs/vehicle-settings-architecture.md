# 车辆设置维护入口

[完整设置索引](<vehicle-settings-index.md>)由编译后的生产目录导出，包含完整定义库存、活动展示组、移出展示的保留项、显隐规则、可用条件、选项来源和实现引用。[无车样例与真实车辆显隐](<vehicle-settings-visibility.md>)说明两类页面的路由、只读边界和眼睛按钮口径。新增设置先登记目录，再接入行为；不要另写一份页面白名单或手工计数。

## 代码职责

领域源码集中在 `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/`。Kotlin package 保留原值，既有调用方无需迁移导入。

- [Models](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingModels.kt>)：稳定条目 ID、协议字段、展示组与业务组、布局资格、控件、条目类型、命名口径和规则/操作引用。ID 独立于服务端字段，同一个字段的不同入口保留不同 ID。
- [Catalog](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingCatalog.kt>)：设置定义、附加入口、展示分组及行顺序的唯一登记处。`entries` 保留完整定义，`visibleEntries` 选择 `visibleInLayout=true` 的展示项，`orderedGroups` 只排列活动展示组。导航、本地偏好、只读值与云端设置全部登记，桌面小组件保留独立位置。
- [Resolver](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingResolver.kt)：把目录、车型、共享状态、当前读取证据与本地模式解析成行模型，计算显隐、问题原因、选项、可打开和可编辑状态。真实车辆的页面渲染与数量直接使用同一 `VehicleSettingsPageModel`。
- [Preview](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingPreview.kt>)：已确认无真实车辆场景使用的纯离线样例模型。`required(preview, accountsLoaded, noVehicleConfirmed)` 以 `accountsLoaded && (preview || noVehicleConfirmed)` 决定是否走样例，`resolve()` 从目录布局资格生成全禁用的分组及独立入口，`rawValue(spec)` 只提供合成展示值；不接收账号、VIN 或网络回读。既有 [CouiReadOnlyVehicleSettings](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/ui/CouiReadOnlyVehicleSettings.kt>)消费该模型，设置行没有编辑、保存或导航回调。
- [Actions](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingActions.kt)：准备请求步骤、写前比较值、确认关联字段、必须匹配的回读目标与只观察的副作用字段。生成计划本身不发送网络请求。
- [Policy](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingPolicy.kt)：保留已验证的纯算法与协议规则，包括按键代际、速度、档位、输入值域和 property 请求。`supportParents` 仍是原有登记信息，未因抽离而启用通用父能力继承。
- [Service / Guard / Loader](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingsService.kt)：并发读取、准备确认草稿、核对身份并执行写前读取、顺序发送和写后回读。服务由页面协程调用，不持有全局协程作用域，也不是 Android 后台服务。
- [COUI 页面](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/ui/CouiVehicleSettingsPage.kt)：控件、分组展开、弹层生命周期、输入及确认交互；承接本地偏好的存储和原生回执，以及向既有 Repository 的适配。

[Repository](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRepository.kt)仍负责最终路由、凭据、共享车辆权限、请求体和指令值域校验。目录元数据与 UI 状态不能绕过这层限制。

## 数量和显隐口径

静态目录是所有已登记入口的全集，不等于页面展示数或某辆车可编辑的数量。完整库存、协议设置、布局资格、分组行、独立入口、移出展示项及活动展示组分别统计；数字和逐组顺序由生产导出的[完整索引](<vehicle-settings-index.md>)生成，维护指南不另存一套手工计数。不能从分组枚举项数或原业务组推算页面分组。

`VehicleEntryDefinition.group` 是实际展示组，决定分组位置与布局顺序；`definition.setting?.group` 是原协议业务组，继续用于既有业务判断。JSON 导出的 `group` 与 `businessGroup` 分别对应这两者，无协议设置的附加入口 `businessGroup=null`。重排展示组时只调整定义的展示元数据，不改写原 `VehicleSetting.group`。例如原 Sensor 业务组的条目可分散到其它展示组，Sensor 并非活动展示组；Recorder 原业务组及其实现保留，也不列入活动展示组。

`visibleInLayout` 是独立的布局资格布尔值，默认 true；false 不删除定义，也不授予或撤销业务权限。`buttonTest` 与 `drivingRecorderSetting.privacyMode` 登记在既有 `hiddenEntryIds`，保留在完整库存末尾，原业务组分别仍为 Shortcut 与 Recorder，`visibleInLayout=false`；其能力、控件、选项、操作引用和协议请求保持原定义。生产目录先排列展示项（含独立小组件），再按原协议定义顺序保留这两项；所有车型、按键模式和 demo 都不显示它们。完整导出与索引不能只遍历 `visibleEntries`，必须从 `entries` 取得全部定义并单列保留项。

真实车辆页面先应用布局资格与现有车型/自定义按键独立/组合等显隐规则，再按顶栏眼睛按钮控制不可用行的展示，默认隐藏。`visibleCount` 包含当前实际渲染的行及独立入口，不计移出展示项；`openableCount` 与 `editableCount` 分别按同一次解析结果计算。每组徽标取其实际列表大小，仍在加载完成且存在设置快照后显示；钥匙组的感应解锁等附加入口与其它行共用该列表，空分组不展示。

真实车辆不可用行默认隐藏，眼睛按钮可恢复其原有置灰展示；已有有效回读的只读信息仍保留。展示筛选忽略加载和保存中的临时忙碌状态，防止请求期间列表消失；实际点击与编辑权限继续使用原状态判定。能力缺项、明确 false、缺少回读、非法值和只读分别处理，不从其它字段猜测未知值。展示筛选不改变现有车型、能力、共享权限、确认、身份校验、请求字段/值类型/顺序或结果回读语义，也不能恢复已移出布局或被既有车型规则排除的条目。

## 已确认无真实车辆的离线样例

账号加载完成后，已确认的 `FirstRun`（无账号）、`OfficialVehicle`（既有指定官方模拟 VIN），或普通账号成功返回原始空 `JSONArray` 并设置 `state.noVehicleConfirmed=true` 的场景，进入既有只读页面。页面调用 `CouiVehicleSettingPreview.required(state.previewMode != CouiPreviewMode.None, state.accountsLoaded, state.noVehicleConfirmed)`，条件为 `accountsLoaded && (preview || noVehicleConfirmed)`。`None` 及 `state.vehicle == null` 本身都不足以触发样例；没有成功空列表证据时，仍保留原加载、无车或错误处理。账号尚未加载完成（含私有存储读取失败），或账号恢复时尚无成功车辆列表证据、车辆列表查询未完成或失败等未知状态不能当作已确认无车，不能用离线值补齐。

样例直接采用 Catalog 的全部 `visibleInLayout=true` 定义：当前为 67 行，即 10 个展示分组中的 66 行加独立桌面小组件入口；两个移出定义仍不显示。行模型的 `enabled`、`canOpen`、`canEdit` 全为 false，计数为 `visibleCount=67`、`openableCount=0`、`editableCount=0`；数量仍由目录生成，逐项内容见[完整索引](<vehicle-settings-index.md#完整条目生产顺序>)。样例不按车型、能力、共享状态或眼睛按钮缩减，设置行不挂载编辑器、保存、确认或导航回调，分组折叠及页面返回等原有外壳交互保留。

样例值只存在于纯模型和只读渲染中，不写入 `state.responses`，不创建账号或伪造 VIN。Repository 仅补充成功空车辆列表的 `noVehicleConfirmed` 证据；该标记不持久化，缓存中的空列表不能据此设置为 true；启动新的车辆列表查询即撤销旧确认，该查询失败时也不能沿用它。普通资料/积分补全的 busy 状态不清除添加账号验证已取得的成功空列表证据；凭据失效或身份切换仍撤销确认。保留已有 FirstRun/OfficialVehicle 提示；普通账号空列表的 `None` 不新增该提示或演示横幅，Home 的既有行为不变。真实车辆仍进入现有 Resolver/Policy/Guard/Repository 路径，其凭据、归属、确认、路由及值域门禁不变；本次样例接入没有新增车型授权、父能力继承或全局共享车辆规则。详细边界与回归核对见[显隐说明](<vehicle-settings-visibility.md>)。

## 写入约定

1. 输入完成后冻结目标、写前比较值、当前账号、车辆属主、VIN 与两份 epoch；取得 NativeStore 快照后再次核对身份。
2. 用户确认后重新读取设置；身份或原值已变则停止。当前账号与车辆属主分别核对，同 VIN 更换属主也会失效。
3. 按 Actions 的步骤顺序发送，每步前后核对身份。应答 `data=false` 为失败，第二步未发送时可停止，已经发出的请求不能声称撤回。
4. 普通设置按原约定最多三次、每次间隔 650ms 回读。只有必须匹配的目标全部命中才报告已核实；副作用变化单独说明，不当作主目标。
5. 无可靠状态的电话提醒只报告接口接受并刷新资料，保留执行前新读到的提醒时段，不伪造开关状态。
6. 取消向上传播，不自动重发、不自动回滚。页面离开时不延长原有请求生命周期。
7. 胎压警戒区间属于云端配置，由 `CouiTirePressureService` 独立执行，不走通用属性写入。先从胎压监测获取本车前后轮传感器，再逐轮 GET 配置；位置按 `sensorPosition` 判定，使用服务端可调范围。保存前复核传感器与原值，每轮 POST 仅发送传感器 ID 和低/高压字符串，之后逐轮回读；未确认或部分生效须分别提示，禁止回退本地偏好或自动重发。

## 扩展与回归

1. 在 Catalog 登记稳定 ID、展示组、顺序和布局资格，并使用现有双语资源。协议字段相同时不要复用 UI ID；原协议业务组保留在 `setting.group`，不要为移动展示位置而改写它。附加入口也要登记目的地/类型。移出展示使用 `visibleInLayout=false`，仍保留完整定义、操作和索引记录。
2. 优先复用现有具名规则；新增规则时同时维护 Resolver/Actions 的真实行为及目录引用，不能只添加说明标签。
3. 需要新请求时核对 Repository 的既有确认、身份、路由和值域约定；保持数字/字符串/空串/null 等 wire 类型。
4. 在[架构契约](../test/CouiVehicleSettingsArchitectureContract.kt)增加独立预期，编译生产源码测试。不要复制 Resolver 或 Service，也不要以删除断言的方式修复目录迁移。
5. 运行索引生成器并检查无漂移：

```bash
node tools/vehicle-settings-index.mjs
node tools/vehicle-settings-index.mjs --check
node test/coui-vehicle-settings-contract.mjs
node test/coui-vehicle-settings-access.mjs
node test/coui-setting-display-contract.mjs
node test/coui-accent-order-contract.mjs
node test/coui-detail-presentation-contract.mjs
python test/coui-tire-speed-polish-contract.py --ui
```

默认 stdout 输出完整 Markdown；使用 `--write` 更新索引，再执行 `--check` 检查生成结果是否一致。

[索引生成器](<../tools/vehicle-settings-index.mjs>)通过离线契约 fixture 编译完整生产目录，再读取 JSONL；只解析 XML 资源标签，不解析 Compose 源码构造索引。`--json` 保持完整 `entries` 与生产顺序，附带布尔 `visibleInLayout` 和原业务组 `businessGroup`；`summary.entries/settings` 统计完整库存，`visibleEntries/visibleSettings/groupedEntries/hiddenEntries` 区分布局资格与保留项，`groups/activeGroups/byGroup` 只统计活动展示组。兼容字段仍保留，schemaVersion=1，以新增字段补足口径。它需要已有本机 JDK 与 Gradle 缓存，不下载依赖。离线资源整数只是符号，不能当作 APK 的 R 值。

Debug / Release 的标准构建命令与 SDK 配置见[代理指南](../AGENTS.md)。离线假边界和编译检查不构成实车、真实账号或厂商系统验收；Release 编译产物不代表已签名发布。
