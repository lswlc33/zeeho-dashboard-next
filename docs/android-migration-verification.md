# Android 导入验证记录

本次改动使用旧 Android App 主动导出的本地 ZIP/账号 JSON，保留 COUI 独立包并装。iOS 不参与本次构建或发布。

## 历史设备路径（账号保留整合前）

初期记录使用 emulator-5580；2026-11-30 最新冷用户验证仅使用 emulator-5592 的新 Android user 10，Android 15/API 35、x86_64，1080×2400、density 420。旧 user 0 的失败尝试不计作本轮通过。飞行模式开启、Wi-Fi 关闭且路由表为空；源端为 .fullprobe，目标为 io.github.lswlc33.zeehocoui.migrationprobe，全部数据为显式合成值，未读取正式应用或真实账号。

目标底座为 23092926267dba4c3f18ad564f46bdd1118720dc（versionCode 34 / versionName 0.8.1），加根 lead 的首页一行修复：空账号 gear 打开已有 appSettingsSheet，复用既有 cm_title → recovery 路由。首次导入没有预置账号。

- 旧端真实 FullExportActivity/系统 CreateDocument 保存，未在主机替造文件。全量 ZIP 为 22081 bytes，SHA-256 `ff4bce2c06d8524362e01cf2eda0e7d31dd3e1cd2f3036995b017f36132a34dc`；账号 JSON 为 79 bytes，SHA-256 `24303c510f2323ac627a40ed2d662aaa893911b9f7cbd4bb993fa6efb4c6a084`。
- 首次浅色 mode=ui、fresh=true 从无账号开始，目标真实 CouiMainActivity → 备份与迁移 → OpenDocument 选择上述旧源文件，预览 → 真实 Cancel → 业务字节与账号快照不变 → 再次 OpenDocument 选择同一文件 → 真实确认 → 实际“导入完成”前缀及全部 native 消费者通过，INSTRUMENTATION_CODE: 0。
- 深色全量 ZIP 重复导入、ui-accounts 浅色及深色也各自返回 INSTRUMENTATION_CODE: 0，均实际执行预览、取消、重新选择与确认；账号 JSON 两次前后全量 native 历史、素材、账号成员/车辆选择语义不变。四条 UI 路径都保留原来的 strict nav-height + 8dp 安全边界与完整可点击按钮断言。
- 原生结果：1 个合成账号、2 辆车，属主/选车路由正确；2 个真实 v4 电量点及由旧包真实 Android Keystore 解密的 2 个 v3 点；1 条充电、1 条骑行；1 份 IndexedDB PNG 素材能被原生图片库解码，自定义样式选中。

## 一致性与恢复

- 2026-11-30 账号保留整合后的 JVM 离线迁移契约为 37/37：新增真实 `storage.save()` 成功后的 committed 标记写入失败，以及回滚账号文件复制再次失败；检查磁盘与 helper 授权一致、恢复期间拒绝授权、同进程重试、retired/proofs/historyVins、冻结字节与清除墓碑。图片与 GLB 用例核对 materials=0、仅私有留档、保留现有账号 scope 和重复导入。保留数据契约另有 19/19 通过，覆盖验证后身份恢复、不同属主隔离、30 天下限、冻结历史与明确清除。这些是显式合成数据及 Android 边界替身，不代表设备断电、真实账号或实车验收。
- 既有 [coui-migration-contract.mjs](../test/coui-migration-contract.mjs) 的 35 个合成契约通过记录包含严格凭据配对、属主/选车、PNG/GLB、事务与偏好回滚、重复导入及私有留档队列，以及小组件投影改变后的重复导入和精确恢复标记的骑行追加；修改原始内容、错误原因、额外行或小数计数字段均拒绝。这是独立的合成合同证据，不等同于本次冷源覆盖。
- 本次 nativeImport 初次因 harness 假定 ZIP 必含 widget_car_custom_*.png 触发 NoSuchElement，在 apply 前失败。根 lead 只修正 harness 对可选旧 widget 的假定；完整原生 import 新 run 以 INSTRUMENTATION_CODE: 0 通过。总类目与所有原生读取、真实生成可解码 widget PNG、重复导入后消费者语义与生成投影不变、转移 ZIP 哈希不变仍全部断言；真实 RideStore.parse 在合成未完成记录副本只追加一次恢复标记并拒绝额外编辑。截断 ZIP 被预检拒绝、目标业务字节与账号快照不变；真实 recover 恢复一个合成未提交 journal 的备份并删除 journal。
- 当前冷源没有旧 widget 图片，本轮不计“旧 widget 原图与投影差异及原图私有保留”分支为设备覆盖。源 ZIP 有旧 widget 时仍要求上述差异和原图保留，widget=true 显式要求源 widget 存在；既有 35-case 合同与前期实测另有证据，不能混作本次覆盖。
- 上述 recover 夹具写入生产格式的未提交 journal 并破坏测试电池文件，用真实启动恢复还原。它不是在 repository.apply 中途注入 I/O 失败，也不覆盖每种磁盘/断电故障。
- 账号保留整合后，旧素材只有 VIN/baseId，缺少可证明的历史属主，图片/GLB 仍进行完整预检，但只随 panel/web-data/web-assets 在 migration-retained 私有留档。预览和报告的 materials 固定为 0，retainedStyles 包含全部旧样式选择及不兼容参数；上传任务单独留档，不自动执行。不会生成 raw-VIN 活动文件或偏好，也不覆盖现有账号 scope。真实 UID 与当前车辆验证仍是 scope 授权前提，本轮没有增加自动迁入 scope 的流程。旧底座“自定义样式选中”的设备记录不代表整合后的素材激活。

## 构建、入口与证据

普通 debug 与显式隔离构建均已成功，普通包不使用 .migrationprobe 后缀。标准 debug 源目录中的演示/测试注入仅由明确隔离后缀开启。

壁纸实验入口与任意按键测试入口已从正式产品页面移除，退休路由在 open/back 都被过滤；正常钥匙、稳定设置及 COUI 自身 OTA/投屏按既定边界保留。

本轮冷用户完整截图实际位于工作区 [cold-user10-20261130/android-migration-e2e](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/)，OPS glob 已确认共 28 张 PNG，包含 ZIP/账号 JSON 的迁移页、真实系统选择器、预览、取消、确认与成功，浅色/深色各一组。文件清单不代表全部已读图。根 lead 已另行目视浅色 ZIP 的迁移页、预览底部和成功页；独立文档代理本轮逐一 read_image 核验以下 6 张（均为 1080×2400），并用 OPS stat 核对原始 SHA-256：

- [target-preview-bottom-dark.png](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/target-preview-bottom-dark.png)：`9dc2bfbcb59dec550bdb2b60a9d592de71ea4932ba4793c08ba71131053c71cd`。深色 ZIP 预览显示检查通过，取消/确认按钮完整，位于系统导航栏上方。
- [target-applied-dark.png](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/target-applied-dark.png)：`35121318a68fb3a884d860fa31898e29b5a8faa3231a98f3b767d5f7dbace5aa`。深色 ZIP 结果显示“导入完成”，账号 1、电量点 4、充电 1、骑行 1；离线车辆列表不可达提示清楚。
- [target-accounts-preview-bottom-light.png](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/target-accounts-preview-bottom-light.png)：`f6766225d6dfded99c27c0471e82cc6ca2b141a1016bb681208d5757761943f0`。浅色 JSON 预览明确仅含 1 个账号，取消/确认按钮完整且安全。
- [target-accounts-applied-light.png](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/target-accounts-applied-light.png)：`68c125c07092bae4126c15a9c8794e111fd531417f701ab96d66e14f58173fa1`。浅色 JSON 显示“导入完成”、账号 1 和本次历史计数 0，离线提示可读。
- [target-accounts-preview-bottom-dark.png](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/target-accounts-preview-bottom-dark.png)：`18effe94631b2dcc2b2b18a7d62f8ff91e7314d12ef29aa8809880c40ade50f2`。深色 JSON 预览账号说明、检查通过状态及两按钮完整。
- [target-accounts-applied-dark.png](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/target-accounts-applied-dark.png)：`87374ab362f7dd828072710ef24af9a0c4c433d1f55f253ea10e79bdc6016a2b`。深色 JSON 显示“导入完成”、账号 1 和本次历史计数 0，离线提示可读。

这 6 张均未见 ANR 弹窗、黑屏、异常混语或系统导航裁切；中文主文案和状态在对应浅深主题中可读。JSON 成功页的历史 0 是本次账号文件的内容计数，全量历史保留由 native 前后快照断言证明，不能从这些零数推断历史已清空。静态截图不能单独证明交互或整个运行期间没有 ANR；真实操作结果以各 run 的 code 0 和断言为据，未目视的其余图不宣称完成视觉验收。最初不可靠的历史截图与 user 0 失败不计作本轮验收。源端总体记录与操作脚本见 [旧端验证记录](../../dashboard/test/android-migration-verification.md) 和 [隔离操作说明](../test/android-migration-e2e-README.md)。

## 历史状态与本轮验证边界

整合前新 user 10 的四条 UI 流程和完整 native import 已返回 code 0；这些设备记录不覆盖本轮账号保留、素材隔离或提交后故障窗口修复。上述 6 张截图已独立目视核验。2026-11-30 13:50 起旧版真实 Main 严格断网连续性、浅色与深色更新弹窗也分别返回 code 0；固定来源、首脚本、localStorage 专用标记和 IndexedDB PNG 全字节断言及原五秒派发界限均保留。历史绘制超时仍留档，未据最终成功倒推根因。仍无真实账号/实车/实体手机系统验收。普通包审计与并发主线整合尚在进行；用户已授权两端 Android 双通道发布，但根 lead 尚未分配本轮新版本，也未发布本轮新产物，目标底座版本不表示线上状态。离线更新弹窗使用合成 Metadata，不等于网络下载或安装通过。
