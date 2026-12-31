# 任务交接单｜爱车首页双条提醒（已实现并交付调试包）

## 1. 任务目标与验收口径
用户确认：首页车模上方原更新条位置最多同时显示两条提醒，其余排队。没有提醒时不占位；关闭一条或告警解除后自动补位，不定时轮播。首版接入前轮、后轮胎压告警和应用更新。

## 2. 已完成改动
- 共享 UI 目录 `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/`：新增 `HomeNotices.kt`，按轮位独立判断，告警同级先到先显示，同时到达先前轮。普通更新排在告警后，下载或失败重试卡保留一个位置，计入两条上限。
- `HomePageHost.kt`：使用当前账号、车辆属主、车辆及其代次隔离提醒；只用车辆匹配、未过期且非保留的胎压响应判断告警。预览保留示例读数，不产生车辆提醒。
- `HomeStartupUpdateBanner.kt`：复用 COUI TopTips 和原更新操作卡；查看进入胎压详情，关闭提醒不发送已读回执。`app-shell/composeApp/src/commonMain/composeResources/` 的 `values/strings_home_dashboard.xml` 和 `values-zh/strings_home_dashboard.xml` 各增加三条文案。
- `app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/HomeNoticesTest.kt`：增加六项合成场景测试。
- `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidMediaHostPort.kt`：现有投屏预览的 `return@key` 生成非法返回标记，导致 D8 打包失败。将空预览的提前返回移到 `key` 外，保留原预览和手势逻辑，重编译后通过。

## 3. 已验证状态
- `:composeApp:jvmTest` 定向执行 HomeNoticesTest 6 项、HomePreviewTest 2 项、ProfileUpdateFeedbackTest 13 项，全部通过。
- `test/` 下九个脚本通过：`coui-home-topbar-contract.mjs`、`coui-feedback-device-focus.mjs`、`coui-system-host-contract.mjs`、`coui-home-shared-contract.mjs`、`coui-system-feature-parity.mjs`、`coui-tire-contract.mjs`、`coui-projection-navigation-contract.mjs`、`coui-cast-page-wiring.mjs`、`coui-cast-carwithin-contract.mjs`。`git diff --check` 通过。
- `:webnext:assembleDebug` 成功。已将 `几何面板-首页双条提醒-0.27.0-92-debug.apk` 复制到手机下载目录 DSH-Go，包名 `io.github.lswlc33.zeehocoui.test`，40,164,659 字节。ZIP、v2 签名、队列类入包、复制后逐字节和 SHA-256 比对通过。

## 4. 下一步立刻执行
本轮开发和调试包交付已完成。待真机验证：两轮同时告警时普通更新候补；关闭其一后更新补位；下载或失败时仍可操作且总数不超过两条。核对切换账号与车辆、缺测后恢复、查看详情、窄屏和大字号。未做真实账号、实车、真机或 iOS 构建验收。

## 5. 关键约束与已排雷事项
- 关闭状态仅保留在当前首页身份的内存中。缺测不能证明告警解除；收到明确正常标记后同轮再次告警才重新提示。普通更新仍按版本关闭。
- 不使用消息中心收起流程，不新增网络请求或远端消息正文，不按自设电量阈值生成建议。
- 核对时 main 为 db1427a4，工作区另有停车、骑行、投屏等未提交变更。调试包基于当前工作区，不是纯主线版本。未暂存、提交、推送、升号或发布。
