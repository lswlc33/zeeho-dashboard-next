# 任务交接单｜主线整合（2026-12-29）

## 1. 任务目标与验收口径
以 `origin/main` 的 `85753e46` 为基线，择取有用的本地改动，最终只保留根工作树和本地 `main`，跟踪 `origin/main`。远端其他分支不在清理范围内。

## 2. 已完成改动
- `9551aeaa`：修复 Android 投屏导航运行中明暗主题不同步。`ProjectionNavigationHud.kt` 的 `ProjectionHudState` 增加 `dark`；`ProjectionNavigationPage.kt` 随路况传递当前明暗状态；`ProjectionNavigationRenderer.kt` 首帧使用启动参数，后续按实时 HUD 状态重绘地图和仪表。`test/coui-projection-navigation-contract.mjs` 新增对应检查。
- 旧本地 `main`（`f19e990e`）与主线历史 `37ed3053` 的 Git 文件树完全相同，无需重复合并。保留主线瓦片地图、导航进度、坐标转换、位置隐私、车辆写入门控、车联系统分平台文案和 `4f277d10` 的驾驶模式路由修复。未引回旧地图实现、重复资源或用默认值代替未上报参数的改动。
- 已逐项核对仓库外恢复包的 SHA-256、Git 对象、旧工作树补丁和未跟踪源码，再移除 6 棵附加工作树与 5 个多余本地分支。根目录本机构建配置未改动。

## 3. 已验证状态
- 通过：`git diff --check`、投屏导航、投屏页面接线、iOS 车联源码契约、Android 共享媒体（8 项）、车辆设置（197 项）、车辆设置索引（68 条，其中 55 项设置）。
- `COUI_NOTICES_PYTHON=/usr/bin/python3 node tools/coui-third-party-notices.mjs check` 通过：112 项，无未解析项。仅限静态清单，不代表已核验最终运行时依赖和包内声明。
- `:webnext:assembleDebug` 构建通过。已交付 `几何面板-0.26.8-投屏主题同步-9551aeaa-debug.apk`，包名 `io.github.lswlc33.zeehocoui.test`，版本 `0.26.8`（91），33,827,355 字节。ZIP、v2 签名、包元数据及复制前后逐字节比对均通过。
- APK SHA-256：`903d9bea8934ee2b3216f3de235d2e64085fb33b7402441860c310191958cc14`。

## 4. 下一步立刻执行
本地整合已完成。后续开发从根目录 `main` 开始，不再使用旧工作树。真机复验时，在持续投屏导航中切换深色、浅色和跟随系统，核对手机与仪表地图及 HUD 同步变化，且无需重启导航。

## 5. 关键约束与已排雷事项
- 首次启动参数和会话内实时主题属于两个阶段，不能只读启动参数。保留现有身份校验、定位隐私和路况更新逻辑。
- 本次未做真实账号、手机投屏、实车或 iOS 构建验证。未升版本、未正式发布。
