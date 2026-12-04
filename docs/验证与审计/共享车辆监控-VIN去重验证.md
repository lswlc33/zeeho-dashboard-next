# 共享车辆监控按 VIN 去重：实现与验证

本记录对应分支 `fix-shared-vin-monitor` 相对基线 `45b0e46353aa4214a5c8fb161ecfb94950c3c818` 的 Android 源码修改。问题场景为同一物理车辆同时出现在自有账号和共享账号中，两个合法账号监控任务分别请求和发布充电通知。

**最终行为与身份边界**

车辆轮询和车辆通知按 VIN 唯一选源。账号消息、积分、车辆历史、事件回执和通知点击路由继续使用账号及车辆的完整身份。选源不会为未授权账号创建监控权限，也不会把某个账号的历史复制到另一个账号。

| 层次 | 实现 | 保留的边界 |
| --- | --- | --- |
| 候选与选源 | [MonitorIdentity](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/MonitorIdentity.kt) 先筛合法监控或已登记的小组件来源，再依次优先监控来源、自有车辆、当前账号及稳定账号顺序，每个 VIN 选一票 | 凭据、授权代次、成员关系、后台代次、选源代次均参与重验；相同账号返回也不能复用旧选源票 |
| 调度 | [MonitorPolling](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/MonitorPolling.java) 使用 VIN 摘要作为车辆任务键；[MonitorQueue](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/MonitorQueue.java) 在同一物理槽位交接账号来源 | 旧请求实际结束前仍占预算，新来源等待；全局并发 2、单账号并发 1、凭据鉴权退避保持独立 |
| 样本与展示 | [StatusFeed](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/StatusFeed.java) 仅接收当前选源的新车辆样本；[NativeStore](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/NativeStore.java) 对已验证的查看身份提供只读车辆展示 | 原始样本仍写来源账号 scope；查看账号的消息和积分独立合并，展示数据不回存到查看账号车辆历史 |
| 通知 | [Notify](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/Notify.java) 的车辆 tag 使用 VIN 摘要，同类通知复用同一卡片，卡片额外保存真实来源 scope | 点击收据仍绑定来源账号、凭据和车辆；旧账号撤权仅处理属于它的卡片和路由；前台同 VIN 抑制车辆通知 |
| 充电事件 | [PendingEvents](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/PendingEvents.java) 保存连续授权来源集合的充电阶段与物理事件代次 | 存在重叠合法来源时允许 A/B/A 连续交接；全部来源撤销后重置阶段授权；新周期可替换原账号旧事件墓碑，持续同阶段不会重复提醒 |
| 小组件 | [BaseWidget](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/BaseWidget.java) 删除回调及车辆配置写入立即更新选源 | 不等待下一次轮询才撤销旧票；配置变更在统一锁顺序内先失效、写入、重新登记；手动刷新临时来源单独管理 |

旧账号的传输不会被描述为已经撤回；它结束后的结果必须重新通过选源闸门。已进入历史流水线的样本继续遵守原有冻结属主授权规则。

**代码审查与修复**

规范与需求分别由独立上下文审查，之后对修复做了独立复核。发现的问题均先用可失败的回归确认，再修改生产实现：

- 小组件删除/改车立即撤销旧来源，首次冷启动可正常登记；独立手动来源保留自己的生命周期。
- 共享查看身份读取当前合法来源的物理状态，消息和积分仍来自查看账号；页面与续航派生设置使用原始来源，避免把展示副本写进其他账号 scope。
- A/B/A 新充电周期可替换旧账号墓碑；全部授权中断后不能继承旧阶段。仅稳定 scope 与凭据摘要绑定的连续充电阶段可跨冷重启恢复，瞬时选源、成员和凭据票仍全部失效；恢复同时校验最新授权与通知保存时间，拒绝时钟回拨。
- [PanelStore](../../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/PanelStore.java) 提供按冻结 scope 读取的纯倍率函数，通知闸门内不再通过 VIN 路由获取原生锁，消除 GATE → LOCK 反向路径。
- 页面和后台的来源读、按域时钟合并、来源写在同一 LOCK → GATE 事务中完成。两种真实交错调度分别验证车辆域不能回退、电池域可以独立接受更新值；历史、日志和界面副作用保留在 GATE 外。
- 物理来源在提交前交接而被拒绝时，账号域独立重验并接受合法消息/积分，拒绝的物理字段不参与回退。

确定性测试只在临时编译副本插入一个选源捕获调度钩子，生产身份与合并判定保持原样；另一组测试仅阻塞 Android 偏好存储的本地写入，让实际后台接收完成交错。冷重启测试保留偏好存储并清空真实监控身份 State，执行真实事件存储和生产充电调用方法。

**验证命令与覆盖**

所有夹具均为合成账号、凭据和 VIN。运行时测试编译相关生产实现，Android 系统、传输和未涉及的外围副作用按各脚本声明使用边界替身。

| 命令 | 重点覆盖 |
| --- | --- |
| `node test/coui-monitor-core-runtime.mjs` | 实际身份选源、租约边界、选源 ABA、连续充电授权、冻结历史、队列换源和并发预算 |
| `node test/coui-monitor-vin-runtime.mjs` | 实际身份 + 轮询 + 队列；相同 VIN 的各车辆接口只请求一份，独立账号消息；阻塞旧源后串行换源与迟到丢弃 |
| `node test/coui-monitor-widget-authority-runtime.mjs` | 实际删除/配置回调；无需再次刷新即拒绝旧票；X/Y/X、冷启动、手动临时来源及配置提交并发 |
| `node test/coui-monitor-status-runtime.mjs` | 完整生产存储和状态接收；共享页面展示、账号隔离、源/查看身份失效、两种并发域时钟交错、提交前换源但账号仍可写；48 项断言 |
| `node test/coui-monitor-polling-runtime.mjs` | 实际 Service + 轮询 + 队列的订阅取消、慢请求、重复到期调度、全局及账号并发 |
| `node test/coui-monitor-history-runtime.mjs` | 历史流水线的冻结身份和入库隔离 |
| `node test/coui-notify-publisher-runtime.mjs` | 完整生产通知发布器与 PendingEvents；同 VIN 单卡、换源回执、事件周期、旧 tag 清理、通知权限与失败恢复 |
| `node test/coui-notification-identity-contract.mjs --monitor` | 消息/车辆通知身份、官方告警、提交回执、前台抑制、A/B/A 事件与不连续授权 |
| `node test/coui-monitor-notification-restart-runtime.mjs` | 真实身份与 PendingEvents、生产充电调用；9 个授权场景、8 个 START/FULL 提交/抑制/待补交与多次冷重启场景 |
| `JAVA_HOME=<本机 JDK 21> node test/coui-native-vehicle-authority-contract.mjs` | 完整 NativeStore 当前成员和身份边界，114 项断言与调用方静态契约 |
| `node test/coui-dual-battery-projection.mjs` | 显示倍率、原始证据及车辆隔离，5 项检查 |
| `node test/coui-range-parity-contract.mjs` | 续航设置、共享展示不回写、派生提交时源时钟重验；1,553 项 Kotlin 断言、239 个旧版差分场景和 10 项小组件检查 |
| `ANDROID_HOME=<本机 SDK> bash app-shell/gradlew -p app-shell :webnext:assembleDebug --offline --console=plain` | Android Kotlin/Java 编译与 Debug APK 打包 |

**最终实际结果**

- `node test/coui-monitor-core-runtime.mjs`：通过；身份选源、连续授权、冻结历史、队列换源与并发预算均通过。
- `node test/coui-monitor-vin-runtime.mjs`：274 项检查通过；相同 VIN 的车辆请求唯一、迟到结果和换源串行化通过。
- `node test/coui-monitor-widget-authority-runtime.mjs`：通过；删除、改车、ABA、冷启动和并发配置提交通过。
- `node test/coui-monitor-status-runtime.mjs`：48 项断言通过；包括两种交错域时钟、提交前换源后的账号域回退。
- `node test/coui-monitor-polling-runtime.mjs`：12 项检查通过；Service/Job、小组件订阅和全局/账号预算通过。
- `node test/coui-monitor-history-runtime.mjs`：89 项断言通过。
- `node test/coui-notify-publisher-runtime.mjs`：15 个场景、266 项断言通过。
- `node test/coui-notification-identity-contract.mjs --monitor`：14 个场景通过。
- `node test/coui-monitor-notification-restart-runtime.mjs`：9 个授权场景、8 个生产事件冷重启场景通过。
- `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 node test/coui-native-vehicle-authority-contract.mjs`：114 项断言及静态调用方契约通过。
- `node test/coui-dual-battery-projection.mjs`：5 项检查通过。
- `node test/coui-range-parity-contract.mjs`：1,553 项 Kotlin 断言、239 个差分场景、10 项小组件检查通过。
- `ANDROID_HOME=/opt/android-sdk bash app-shell/gradlew -p app-shell :webnext:assembleDebug --offline --console=plain`：`BUILD SUCCESSFUL`，42 个任务（6 执行、36 已是最新）。

规范/需求复核及最后 P2 修复复核均无剩余直接阻塞。上述验证针对本分支最终源码，未执行远端推送。

**验证限制**

本次未进行真实双账号登录、实车充电、安装后厂商 Live Updates 展示或设备后台保活验收。iOS 的 ActivityKit 残留与竞态属于独立链路，本次没有改动 iOS。没有变更版本、签名、远端发布资产或执行发布。
