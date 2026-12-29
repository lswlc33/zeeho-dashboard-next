# HANDOFF

## 目标与基线
按用户要求，以 `origin/main` 为主线整合现有本地工作，完成相关验证、构建并交付调试 APK；不升版本、不执行正式发布。起点为 `4e0175d6c1ed36e4cb87fb58e549f17a1bfe1f90`。

## 整合结果
- 整合工作树：`/tmp/zeeho-origin-main-integration`，分支 `origin-main-integration`。代码修复提交：`4f277d10`（`fix: safely parse custom drive mode route`）。
- 原本地脏工作区快照保留在 `local-main-wip-snapshot`（`6f96cfc0`）；没有重置或删除原本地 `main` 与工作区。
- 冲突审阅保留主线 tile-map/navigation 实现、身份及位置隐私门控、GCJ-02→WGS 转换；拒绝旧 MapLibre 视图、样式和删除主线 tile-map 的修改。
- 唯一移植的代码差异：未知/非法自定义驾驶模式 route 改由 `DrivingModeCode.fromWire(...).takeIf { it.custom }` 解析，并回退 `CUSTOM_M1`，避免 `valueOf` 抛异常。

## 已通过验证
- `node test/coui-vehicle-settings-contract.mjs`：197 assertions。
- `node test/coui-projection-navigation-contract.mjs`。
- `node test/coui-android-media-shared.mjs`：8 tests。
- `node test/coui-cast-page-wiring.mjs`。
- `node test/coui-ios-carwithin-contract.mjs`：仅源码契约检查。
- `node tools/coui-third-party-notices.mjs check`：112 项、111 第三方、7 项 vendored browser resources、无 unresolved。该检查的 `runtimeVerified` 与 `apkVerified` 字段仍为 false。
- `git diff --check`；确认应用源码没有旧 MapLibre projection 引用。
- Android `:webnext:assembleDebug` 成功（`bash ./gradlew :webnext:assembleDebug --console=plain`）。

## APK 交付
- 文件：`/sdcard/Download/DSH-Go/zeeho-dashboard-origin-main-debug-20261229.apk`。
- SHA-256：`0744fc24d690f59b1bbb06fbfde3ff1b964eca3167e36c132cc79cea0f46a221`。
- 大小：30,811,465 bytes；Python ZIP integrity 检查通过，Manifest 存在；`apksigner verify --verbose` 通过，使用 APK Signature Scheme v2。
- 元数据：`io.github.lswlc33.zeehocoui.test`，versionName `0.26.8` / versionCode `91`，minSdk 26。复制后 SHA-256 与构建输出一致。

## 未验证与同步状态
未验证真实账号、实车、实体设备导航或 iOS。旧本地基线构建的 APK 不是本次交付件。远端同步已通过普通 fast-forward push 完成；随后 fetch 已确认 `origin/main` 与整合分支 HEAD 一致，没有强推或正式发布。
