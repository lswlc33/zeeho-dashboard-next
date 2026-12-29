# 任务交接单｜Android 0.27.0（92）

## 1. 任务目标与验收口径
仅发布几何面板 Android 正式版。以线上 `app/version3.json` 和实际下载的 `app/zhbnext.apk` 与已验签正式产物一致为准，不能用预发布或 CI 成功代替。

## 2. 已完成改动
- 在 `66ce3305` 上整合孪生仪表实时通知与会话、充电进度跳转、爱车卡片排序和电池展示、车辆模型预览修复，含双语资源与相关契约。
- 线上 Android 与 iOS 均为 0.26.8（91）时，用 `tools/version.mjs` 升至 0.27.0（92）。更新 `app-shell/gradle.properties`、`ios-shell/Configuration/Base.xcconfig`、`ios-shell/ZeehoCouiApp.xcodeproj/project.pbxproj` 和 `app-shell/release-notes-android.txt`。iOS 只同步共享版本号。

## 3. 已验证状态
- 本地检查 39/43 通过，含正式工作流所需的全部 6 项契约。`HomeEditorTest` 和 `AppHostRequestTest` 合计 6 项通过。运行时依赖 112 项，未解析 0 项，另有 7 项随包资源。
- 在干净基线 `66ce3305` 复现相同的 4 项失败：`test/coui-first-run-preview-contract.mjs` 与 `test/coui-first-run-app-settings-contract.mjs` 仍断言旧页面接线，`test/coui-device-shared-parity.mjs` 的文案和布局断言不符，`test/coui-notification-identity-contract.mjs` 的替身缺少生产代码使用的接口。已复核当前空账号只读预览和授权校验，未修改这些脚本。
- `:webnext:assembleDebug` 成功，已交付 `几何面板-0.27.0-92-debug.apk`（隔离包，30,860,648 字节）。ZIP、包名、版本、v2 签名及复制后字节比对通过。

## 4. 下一步立刻执行
核对 `.state/android-release.json` 与源码提交，未预约才执行预约。使用对应提交的 Android 正式工作流产物，核验原证书、通道、材料及许可证，经 `tools/release-android.mjs stage` 移交后核对线上清单和下载字节。

## 5. 关键约束与已排雷事项
- 使用独立产物工作树，只更新 Android 两个文件。不变更 iOS 清单、旧面板或其他未提交工作。预约后的构建号不得重新使用。
- 未做真机、真实账号、厂商通知展示或实车验收。
