# 车辆设置：无车样例与真实车辆显隐

本说明补充[维护入口](<vehicle-settings-architecture.md>)的页面边界。逐项 ID、展示顺序、协议元数据、选项及实现引用以生产目录生成的[完整设置索引](<vehicle-settings-index.md#完整条目生产顺序>)为准，不在这里维护另一份页面白名单。

## 已确认无真实车辆的两类场景

1. **无账号**：账号加载完成并确认尚未添加账号，进入既有 `FirstRun` 状态后展示离线样例设置。
2. **账号下无真实车辆**：账号加载完成，且既有指定官方模拟 VIN 被识别为 `OfficialVehicle` 状态，或普通账号的车辆列表请求成功返回原始空 `JSONArray`、设置 `state.noVehicleConfirmed=true` 时，展示相同样例。前者继续保留原无车提示，后者保持 `None` 且不新增横幅；Home 的既有行为不变。不能将任意车辆匹配失败都归入这一场景。

[CouiVehicleSettingsPage](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/ui/CouiVehicleSettingsPage.kt>)通过 `CouiVehicleSettingPreview.required(state.previewMode != CouiPreviewMode.None, state.accountsLoaded, state.noVehicleConfirmed)` 提前选择既有只读页面。纯函数条件为 `accountsLoaded && (preview || noVehicleConfirmed)`：账号加载完成是前提，既有预览标记或成功空列表证据至少有一项成立；`state.vehicle == null` 不是预览依据。

`noVehicleConfirmed` 是非持久化的成功响应证据，只有车辆列表请求成功且原始结果确为长度为零的 `JSONArray` 时才成立；缓存空列表、车辆列表解析失败、该请求失败或未完成都不能提供该证据。多账号时，所有当前账号均须具有匹配凭据身份的成功空列表证据，且当前车辆集合为空；只有一个账号确认空列表不够。`previewMode=None` 且 `noVehicleConfirmed=false` 时，即使没有匹配车辆，也继续原加载、无车或错误处理，不渲染离线样例。账号尚未加载完成（含私有存储读取失败），或账号恢复时尚无成功车辆列表证据、车辆列表查询未完成或失败等状态不代表已确认无车；未知状态不预览，不用合成读数遮盖加载或错误。

## 样例的目录、数量和交互

[CouiVehicleSettingPreview](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingPreview.kt>)直接遍历 Catalog 的 `visibleEntries`，即全部 `visibleInLayout=true` 定义，按 `orderedGroups` 和条目位置生成 `VehicleSettingsPageModel`。当前共有 **67 行：10 个活动展示分组中的 66 行，以及独立的桌面小组件入口 1 行**。小组件不计为第 11 个分组。分组行与徽标共用同一列表，独立入口也计入 `visibleCount`；无需等待真实车辆快照才显示样例数量。

`buttonTest` 和 `drivingRecorderSetting.privacyMode` 仍为 `visibleInLayout=false`。两者只保留定义和协议实现，任何无车场景、车型、按键模式或眼睛状态都不能让其重新出现。完整库存及这两个保留项见[静态计数口径](<vehicle-settings-index.md#静态全量与实际页面计数>)和[移出展示定义](<vehicle-settings-index.md#保留但移出展示的定义>)。

样例覆盖全部具有布局资格的条目，不使用真实车辆的车型、能力、共享权限或眼睛按钮筛选，独立小组件和附加导航行也不例外。每行的 `enabled=false`、`canOpen=false`、`canEdit=false`；协议设置模型同样不开放控件或编辑。因此当前样例的 `visibleCount=67`、`openableCount=0`、`editableCount=0`，不表示某辆车支持 67 项能力。

既有 [CouiReadOnlyVehicleSettings](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/ui/CouiReadOnlyVehicleSettings.kt>)只消费样例行模型：设置行不挂载编辑器、确认、保存、云端操作或目标页面导航回调。本地外设、小组件等入口也禁用。分组展开/折叠、页面返回和 FirstRun 既有添加账号操作属于页面外壳，继续保留；它们不会使设置行获得操作权限。

保留 [CouiPreviewNotice](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiFirstRunPreview.kt>)现有提示规则：FirstRun 显示原无账号提示，OfficialVehicle 显示原无车提示，None 不显示该提示。没有为离线设置样例新增演示横幅或另一套提示。

## 纯模型和数据隔离

`CouiVehicleSettingPreview` 只有三个职责入口：

- `required(preview, accountsLoaded, noVehicleConfirmed)`：以 `accountsLoaded && (preview || noVehicleConfirmed)` 判断是否使用离线样例，不读取账号仓库，不以空车辆对象推断已确认无车。
- `resolve()`：从目录构造有序分组和独立入口，并统一关闭可用、可打开和可编辑标志。可传入资源文本解析函数；选项仍复用现有目录/纯规则，不维护第二份逐项设置表。
- `rawValue(spec)`：提供确定性的合成展示值，供只读标签格式化。它没有真实账号、VIN、网络响应或车辆状态输入，不能作为真实读数、能力证据或保存参数。

样例不写入 `state.responses`，不借用残留网络回读补全展示，也不伪造账号、车辆对象或 VIN。页面提前进入只读分支后，不把样例传给真实车辆的 Loader/Service 写入链路。Repository 仅增加成功空车辆列表的非持久化确认标记，不改变真实车辆的凭据、归属、确认、路由和值域门禁。启动新的车辆列表查询即撤销旧确认，该查询失败时仍不具备确认；缓存空列表不能恢复该标记。普通资料/积分补全的 busy 状态不清除添加账号验证已取得的成功空列表证据；凭据失效或身份切换仍撤销确认。退出样例后仍须由真实读取建立车辆能力与状态证据。

## 真实车辆继续使用现有实现

存在匹配真实车辆且没有预览标记时，页面继续调用现有 [Resolver](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingResolver.kt>)、[Policy](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingPolicy.kt>)与 [Guard/Service](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/vehicle/settings/CouiVehicleSettingsService.kt>)。无车样例的“全部布局行、全部禁用”不写回这条路径，也不放宽真实车辆的能力、共享权限或写入条件。

真实车辆先受 `visibleInLayout`、现有车型及自定义按键独立/组合规则约束，再按可用性筛选；默认隐藏不可用灰显行。顶栏眼睛按钮只恢复通过前述布局/车型规则的不可用行，保留禁用原因，不授予打开或编辑权限，也不能恢复移出布局或被车型规则排除的条目。已有有效回读的只读行继续按现有规则保留。筛选忽略 loading/writing/seatSaving 等临时忙碌标志，实际交互仍使用当前忙碌状态，避免请求期间列表忽隐忽现。

车型、能力、共享与回读必须分别判断；可见、supported、canOpen、canEdit、实际允许发送并不等价。速度、胎压、管理入口和本机附加入口继续走现有专用门禁，不能从“样例里可见”推导实车可用。能力缺项、明确拒绝、缺少回读和非法值仍按当前 main 的分支处理；`supportParents` 仍是目录元数据，未因本次接入启用通用父能力继承，也没有新增全局共享车辆只读规则。逐项条件见[生成规则图例](<vehicle-settings-index.md#规则图例说明不是第二套权限实现>)及其生产实现引用；旧讨论中的未落地建议不视为现有行为。

## 维护与核对

新增或移出条目只调整 Catalog 的登记与 `visibleInLayout`，样例和生成索引都从生产目录取得变化；不要在只读页面另加 ID 白名单或写死每组数量。合成展示值如需支持新控件，在纯模型维护，不能填充真实响应快照。现有维护指南中的[写入约定](<vehicle-settings-architecture.md#写入约定>)和[扩展与回归](<vehicle-settings-architecture.md#扩展与回归>)继续适用。

核对时分别覆盖账号加载完成后的 FirstRun、OfficialVehicle 和普通账号成功返回原始空 JSONArray，以及账号未加载、None 无匹配车辆但未确认空列表、缓存空列表、账号私有存储读取失败、车辆列表请求失败或未完成、多账号仅部分确认空列表、账号恢复尚无车辆列表证据、真实车辆路径。前三种已确认场景具有同一批全禁用样例行、包含独立小组件、排除两个移出定义、不受眼睛影响且没有设置行副作用；其余未知或未匹配状态保留原处理，不显示样例。确认空列表后再次启动车辆列表查询、该查询失败、凭据失效或切换账号/车辆，须验证旧标记不会继续提供样例依据；添加账号验证成功后的普通资料/积分补全 busy 则保留已取得的空列表证据。Home 保持原处理。真实车辆保留当前 main 的车型/能力/共享与眼睛结果。运行索引生成器及 `--check`，确认静态目录、逐项链接和生成说明无漂移。离线模型与契约检查不是实车、真实账号或厂商系统验收。
