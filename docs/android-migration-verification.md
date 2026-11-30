# Android 导入验证记录

本次改动使用旧 Android App 主动导出的本地 ZIP/账号 JSON，保留 COUI 独立包并装。iOS 不参与本次构建或发布。

## 实际设备路径

初期记录使用 emulator-5580；2026-11-30 最新完整 ZIP/账号 JSON 浅深色与原生复测使用独立 emulator-5592，Android 15/API 35、x86_64，1080×2400、density 420。飞行模式开启、Wi-Fi 关闭且路由表为空；仅使用 .fullprobe 与 .migrationprobe 隔离包，全部数据为显式合成值，未读取正式应用或真实账号。

- 旧端真实 FullExportActivity/系统 CreateDocument 保存；目标真实 CouiMainActivity → 备份与迁移 → OpenDocument 选择。
- 全量 ZIP 和账号 JSON 浅色/深色均执行预检、真实取消、重新选择、真实确认。取消前后比较业务字节和账号快照，确认后检查真正原生消费者。
- 原生结果：属主/选车路由正确；4 个电量点（含原包真实 Keystore 解密的 v3）；1 条充电、1 条骑行；IndexedDB PNG 能被原生图片库解码，自定义样式选中。
- 账号 JSON 导入保留全量历史、素材与账号车辆选择语义。

## 一致性与恢复

- coui-migration-contract.mjs 的最新 35 个合成契约通过，包含严格凭据配对、属主/选车、PNG/GLB、事务与偏好回滚、重复导入及私有留档队列。新增覆盖真实小组件投影改变后重复导入，以及仅允许原始前缀不变、精确恢复标记的骑行追加；修改原始内容、错误原因、额外行或小数计数字段均拒绝。
- 最新设备原生 import 模式以 INSTRUMENTATION_CODE: 0 通过：真实小组件重新投影后重复导入保持消费者语义并私有保留来源图像；真实 RideStore.parse 在合成未完成记录副本追加恢复标记后接受重复导入且二次解析不再追加。截断 ZIP 被预检拒绝、目的业务字节不变；真实 recover 恢复一个合成未提交 journal 的备份并删除 journal。
- 上述 recover 夹具写入生产格式的未提交 journal 并破坏测试电池文件，用真实启动恢复还原。它不是在 repository.apply 中途注入 I/O 失败，也不覆盖每种磁盘/断电故障。
- 兼容图片/模型按 VIN/baseId 放入原生素材库并事务恢复样式；已有样式优先。camera/orbit、不支持的旧样式参数与上传任务只留档，不自动发起副作用，预览和结果明确说明。

## 构建、入口与证据

普通 debug 与显式隔离构建均已成功，普通包不使用 .migrationprobe 后缀。标准 debug 源目录中的演示/测试注入仅由明确隔离后缀开启。

壁纸实验入口与任意按键测试入口已从正式产品页面移除，退休路由在 open/back 都被过滤；正常钥匙、稳定设置及 COUI 自身 OTA/投屏按既定边界保留。

本地最新截图位于工作区 _work/android-migration-target-evidence/current-all-20261130，共 28 张，包含 ZIP/账号 JSON 的迁移页、真实系统选择器、预览、取消、确认与成功，浅色/深色各一组。四条 UI 流程均明确返回 INSTRUMENTATION_CODE: 0，并断言整个动作按钮位于导航栏以上且留足 8dp；视觉审查仍单独核对，不以测试断言替代读图。最初不可靠的历史截图不计作本轮验收。源端总体记录与操作脚本见 [旧端验证记录](../../dashboard/test/android-migration-verification.md) 和 [隔离操作说明](../test/android-migration-e2e-README.md)。

## 最终状态与限制

待补最终截图核对、最新设备回归与分仓提交结果。没有真实账号/实车/实体手机系统验收。用户已授权最终发布两端 Android，当前尚未分配新版本或发布产物；离线更新弹窗使用合成 Metadata，不等于网络下载或安装通过。
