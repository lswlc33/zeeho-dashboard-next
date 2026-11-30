# 移除账号后的本机资料保留（2026-11-30）

## 用户行为

- 在 APP 设置移除账号时，先冻结关联历史，再持久化移除并撤销该账号登录凭据、车辆路由和后台任务资格。若冻结或持久化失败，操作报错，不能冒充移除成功。已经发送的网络副作用不能撤回，迟到响应仍受身份版本保护。
- 关联本机资料从移除时起至少保留 30 天。当前没有自动到期删除任务，资料会继续保留，直至用户显式清理对应类别或清除应用数据。
- 重新抓取并添加账号时，必须通过服务端验证同一 UID 和车辆归属，才复用原本地账号 ID 及可恢复资料。备份声称的 UID 或 VIN 不能自行解封资料。
- 手动清除历史属于独立的显式删除，会先写清理墓碑再清除相应保留副本，重新添加账号也不能恢复已清除类别。

## 保存范围与隔离

[CouiAccountRetention.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAccountRetention.kt) 保存不含登录凭据的移除记录、最短保护时间、属主证明摘要和私有归档。电池原始历史、充电账本、遥测保留冻结副本；车型样式、素材、手动规格和显示设置保留在经过验证的属主命名空间，账号偏好只恢复白名单字段。

冻结充电记录不受在线账本的 31 天滚动窗口、12 个 scope 淘汰影响；电池读取合并冻结记录并保留读失败降级状态。相同 VIN 属于另一 UID 时不得复用旧属主数据。旧的 VIN-only 资料缺少属主证据，只做封存，不能承诺重新添加后显示。

曾验证车辆的历史索引用于冻结资料，当前车辆索引单独控制操作与读取权限；解绑车辆不会遗失历史保护，也不能凭历史索引继续操作旧车。移除期间暂停账号及车辆后台准入，失败后恢复；当前查看者和车辆属主均验证有效后，聚合遥测才能恢复。相关归档缺失会报损坏，不显示为正常空记录。

[CouiAccountStorage.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAccountStorage.kt) 原子保存 active、retired 和 proofs，完成实际磁盘内容回读比对后才发布 canonical 状态。[NativeStore.java](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/NativeStore.java) 对遗留投影及后台账号池再次核对该状态，避免进程在投影更新前中断后继续使用已移除凭据。

## 离线验证

- [coui-account-retention-contract.mjs](../test/coui-account-retention-contract.mjs)：19 个场景通过，覆盖同号换 token、异号同 VIN、伪造备份、迁移绕过、重启及 crash gap、冻结副本、缺少车辆关联、归档失败、设置不可读、显式清理、30 天边界、真实充电解码及 13 scope 驱逐、静默提交失败；新增历史 VIN 合并、移除暂停、聚合遥测和损坏归档隔离。
- [coui-frozen-battery-read-contract.mjs](../test/coui-frozen-battery-read-contract.mjs)：8 项真实生产二进制读取检查通过。
- [coui-native-vehicle-authority-contract.mjs](../test/coui-native-vehicle-authority-contract.mjs)：完整 NativeStore 源码编译并通过 105 条断言，覆盖 canonical 解绑后旧投影拒绝、凭据及路由过滤、同 VIN 跨账号和移除暂停。
- [coui-migration-contract.mjs](../test/coui-migration-contract.mjs)：29 个场景通过。
- [coui-account-pool-selection-contract.mjs](../test/coui-account-pool-selection-contract.mjs)：62 项检查通过。
- [coui-account-name-contract.mjs](../test/coui-account-name-contract.mjs)：18 个生产场景、314 条断言通过，涵盖添加/导入、备注保留、迟到档案和身份变更。旧测试的重复拦截门闩已改为仅拦截最初旧请求，并在 finally 释放；未为此更改生产逻辑。
- 双电池投影 5 项及遥测静态接线检查通过。

Android、NativeStore、调度及网络在独立契约中使用边界替身。真实 SharedPreferences 故障、系统杀进程、并发后台服务、感应钥匙换 token 重验以及真实 30 天时间推进尚未实机验收；无限期保留也不代表应用被卸载或用户清除应用数据后仍可恢复。

以上为实现阶段验证，未增加依赖。版本升级、正式签名与线上产物另按发布流程核验。
