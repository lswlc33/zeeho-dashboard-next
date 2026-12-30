生成会话 ID：session-bc9dca28-8bea-4d20-944f-d1f0fe08de5f

## 1. 任务目标与验收口径

- 任务名称（约10字）：保留高德车机版特权投屏
- 任务概述：
  - 目标：移除无法在独立副屏启动的高德手机版入口，只保留高德车机版特权投屏，并提交到主线。
  - 当前进度：参见下方已完成改动与验证状态。
  - 剩余工作：按“下一步立刻执行”核对并继续。
  - 验收：完成目标并运行相关验证。

## 2. 已完成改动

- 删除 `AMAP_PHONE_PRIVILEGED`、`com.autonavi.minimap` 映射、包可见性声明、手机版入口文案和手机版专属契约测试。
- 保留 `AMAP_PRIVILEGED` → `com.autonavi.amapauto`，以及 Shizuku/Root 授权、独立副屏、预览复用、动态画幅和触控链路。
- 共享设置、Android 宿主、双语资源、README 和投屏架构文档已收敛为车机版单目标。
- 交接文件按本会话 ID 覆盖，未清理或覆盖并行骑行/海报改动。

## 3. 已验证状态

- 真机诊断结论保留：高德手机版普通入口和 UCar 入口均为 `RESIZE_MODE_UNRESIZEABLE`，车机版 `UsbFillActivity` 为 `RESIZE_MODE_RESIZEABLE`；手机版不能通过同一 `am start --display` 路径安全绕过。
- 本轮将运行手机版残留搜索、相关 Kotlin/Android 契约、`git diff --check` 和 `:webnext:assembleDebug`；构建产物及 SHA-256 以本轮实际结果为准。
- 真实车辆、副屏触控、锁屏续投仍未由助手完成，不能把静态测试或构建描述为实车验收。

## 4. 下一步立刻执行

1. 完成残留搜索并运行与高德投屏相关的契约测试。
2. 构建调试 APK，复制到 `/sdcard/Download/DSH-Go/` 并核对包名、版本、大小和 SHA-256。
3. 只暂存本次高德车机版范围，提交一次并推送 `main`；检查提交内容不含并行骑行/海报文件。

## 5. 关键约束与已排雷事项

- 不自动申请 Shizuku/Root，不在授权失败时切换方式；旧 `AMAP_ROOT` / `AMAP_SHIZUKU` 继续兼容为车机版授权选择。
- 高德手机版不可调整大小是第三方 APK 的窗口策略限制，不是本项目包名或授权链故障；UCar 是手机版内置车联入口，不是独立应用。
- 工作区包含其他未提交改动；提交必须使用精确文件/补丁暂存，不得全量 `git add`、清理或还原。
- 未升号、未发布到产物仓库；本次用户要求仅为提交并推送主线。

<!-- source-session-id: session-bc9dca28-8bea-4d20-944f-d1f0fe08de5f -->
