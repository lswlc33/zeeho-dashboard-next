# iOS 共享界面与 Android 对照清单

## 范围与验收边界

首批只调整 composeApp 的共享 UI 与新增双语资源，保留既有账号、车辆身份隔离、控制确认票据、路由和位置隐私契约。Android 参考为 `app-shell/webnext` 的 `CouiHomePage`、`CouiDashboard`、`CouiPage`；共享入口为 `ZeehoCouiApp` / `DashboardPage`。此清单先于实施建立，下方状态随代码与验证结果更新。Linux 没有 Xcode；源码检查与 JVM 编译均不能代替 iOS 真机验收。

## 真实路由

| Android 入口 / 内容 | 共享现有路由 | 实际接线与差距 |
| --- | --- | --- |
| 爱车首页 | `AppRoute.Home` → `DashboardPage` → `HomePage` | 已有刷新、车况、控制确认；首批替换列表式首页布局 |
| 车辆设置 | `DashboardPage` 第二标签 → `SettingsPage` | 已有设置目录，具体车辆设置由其他批次接线 |
| 我的 | `DashboardPage` 第三标签 → `ProfilePage` | 已有账号、应用设置、系统能力入口 |
| 选车面板 | `AppRoute.Vehicles` → `VehiclesPage` | 首批复用同一选车内容到首页常驻 COUI 底部面板，按 owner + VIN 选中 |
| 账号 / Token | `Accounts` / `AddToken` | 真正已接线，继续从我的页进入 |
| 电池 / 充电历史 | `History` → `HistoryPage` | 仅离散采样与未知能力提示，不能冒充 Android 连续历史分析 |
| 应用设置 | `Settings` → `SettingsPage` | 位置隐私等已有设置 |
| Widget / ActivityKit 等 | `SystemSurfaces` / `Capabilities` | 保留现有真实能力入口，不在本批修改 `SystemSurfacesPage` |
| 骑行、胎压、大地图、独立电池详情、充电会话详情 | 无对应共享路由 | 不添加假入口；列为后续工作 |

## 首页卡片顺序与本批计划

| 顺序 | Android 真实组件 / 交互 | 共享首批目标 | 数据与限制 |
| --- | --- | --- | --- |
| 顶栏 | 小顶栏、车名展开选车、主题/设置等真实入口 | 车名展开选车 + 已有设置入口 | 不添加未接消息、主题按钮 |
| 1 | `vehicle_hero` 状态胶囊、SOC / 电压、车辆图、总里程 | 共享 COUI hero：显式未知状态、SOC / 电压 / 温度、总里程 | 原始状态仅取成功车况；缺失不得当作离线/关锁/0%；共享层尚无车辆图 loader，不放假车图 |
| 2 | `vehicle_controls` 寻车短按/长按大声、锁/解锁、座桶 | 短按鸣笛 / 长按大声鸣笛、座桶，复用现有准备与确认票据 | 共享 repository 当前只支持 horn / loud / seat；锁车按钮不展示 |
| 3 | 外接 BMS（条件） | 本批不展示 | 无共享 BLE 外设数据链路 |
| 4 | 正在充电卡（仅 chargeState=1） | 本批只在 hero 呈现真实充电状态 | 功率、剩余时长、会话/趋势未接；不从稀疏采样推导 |
| 5 | 位置卡 + 骑行双列卡 | 位置卡 + 电池/离散采样摘要卡，沿用 Android 卡容器/标题/指标格结构 | 位置经 mapVisible 门禁；历史明确离散采样；骑行连续统计保持未知并说明 |
| 6 | 上次充电 / 更新时间 / 错误 | 离散采样与刷新说明 + 现有错误反馈 | 无完整充电会话，不显示假“上次充电” |

## 选车契约

- 复用现有 `vehiclePickerVehicles(aggregate = false)` 的当前账号范围，保持 Android 默认分离模式，先自有后共享。共享层尚无聚合显示偏好，不新造临时切换。
- 行使用原生 `MarkPreference`；选中状态同时匹配 ownerAccountId 和 VIN。姓名用现有 `accountLabel`，不把内部账号 ID 当人名。
- 车辆列表刷新复用实际 `repository.refresh()`，按钮明确为刷新，不能声称有不存在的单独列表刷新 API。
- 当前车辆详情展示名称、VIN 尾号、账号与总里程；不新曝光完整 VIN。
- 首页面板常驻 overlays 槽，用 `CouiOverlayLifetime`；导航仍使用既有直接 `appEntry(AppRoute.X)` 注册。

## 未完成与真实验证

- [x] 首页首批共享组件与双语资源落地；状态 / 主指标 → 车控 → 位置与离散采样 → 未知骑行统计 → 刷新反馈。
- [x] 共享选车内容同时接首页面板和独立选车页；保留 owner + VIN 选中与真实刷新。
- [x] `node test/coui-ios-source-contract.mjs` 与 `git diff --check` 通过（仅静态源码 / 资源契约）。
- [ ] 由主代理统一执行共享 JVM 编译与相关测试（本代理不启动 Gradle）。
- [ ] iOS 模拟器/真机：字体缩放、滚动/下拉、面板关闭、控制确认、账号切换取消、位置隐藏不渲染地址。
- [ ] 共享车辆图、锁车、BMS、充电详情、骑行/胎压/地图页面和连续监测均未完成；不得据本批 UI 宣称全量 iOS 功能适配。
