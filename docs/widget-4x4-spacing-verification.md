# 4×4 小组件指标间距验证（2026-12-01）

验证覆盖离线合成数据和电脑 Android 模拟器，不代表 REDMI/HyperOS 实机、真实账号或车辆操作验收。

## 根因与修复

此前只把三列高度改为 `wrap_content`，未处理小组件宿主继承的 `textViewStyle`。原生主题下没有大间距；将真实 `AppWidgetHostView` 的宿主文字样式设为 `android:minHeight=42dp` 后，旧布局六项指标全部出现 27.33–29.67dp 的标题到数值墨迹间距，与反馈症状相符。

`TextView.setMinHeight()` 只更改 TextView 自身的 minimum，不会清除 View 构造时由主题继承的 `minimumHeight`。旧布局的标题、数值和单位都仍受 42dp 最小高度限制。

生产 4×4 及深浅色预览现在显式声明：标题 `android:minHeight=14dp`，数值、单位 `android:minHeight=0dp`，三类文字 `android:padding=0dp`。六个数值/单位横排关闭 `baselineAligned`，消除混合单位基线导致的负 1px 顶部裁切。指标绑定及按钮行为不变。

## 环境和结果

桌面 `emulator-5554`：Android 15 / API 35，1080×2400，覆盖密度 480dpi（density=3），fontScale=1，locale=en-US。隔离包 `io.github.lswlc33.zeehocoui.legacyprobe` 调用实际生产 `BaseWidget.draw` 和 `WidgetTheme.fitCard`，通过 Android `AppWidgetHostView` 测量和绘制，数据全部合成。42dp 宿主主题只在显式隔离构建时生成。

每次传入独立 `runId`，同时核对报告的 `RUN id` 和最终 `SUMMARY`。断言标题到数值行边界间距 ≤1px、数值行多余高度 ≤2dp、文字墨迹间距 ≤8dp。截图先于墨迹检测保存；检测恢复原始布局、测量值和滚动位置。

| runId | 条件 | 实测可见指标 | 最大墨迹间距 | 失败数 |
| --- | --- | ---: | ---: | ---: |
| final-stock-dark | 312×360dp，原生宿主，深色 | 6 | 4.67dp | 0 |
| final-stock-light | 312×360dp，原生宿主，浅色 | 6 | 4.67dp | 0 |
| final-min42 | 312×360dp，42dp 宿主主题 | 6 | 4.67dp | 0 |
| final-square | 280×280dp，42dp 宿主主题 | 6 | 4.67dp | 0 |
| final-tight | 280×240dp，紧凑模式，42dp 宿主主题 | 3（另 3 项按规则隐藏） | 4.67dp | 0 |
| final-reapply | 312×360dp，42dp 宿主主题，再次应用 | 6 | 4.67dp | 0 |
| final-card | 既有 W4x4 / hyperos 整卡裁切检查 | 整卡 1 次 | 不适用 | 0 |

`reapply` 仅验证相同 RemoteViews 复用后的几何，不覆盖内容切换。`hyperos` 是探针的高度场景，不是小米系统。42dp 反例主题也影响非指标文字，不能据此声称整卡兼容任意宿主样式；完整外观以原生宿主截图及整卡检查为准。

## 复现

在 `app-shell/` 设置 JDK 21 与 Android SDK 后：

```bash
./gradlew -I ../test/coui-legacy-probe.init.gradle :webnext:assembleDebug --console=plain
```

安装隔离 Debug 包后（其他尺寸、深浅色及紧凑选项按上表替换）：

```bash
adb -s emulator-5554 shell am start -S -W -f 0x10008000 -n io.github.lswlc33.zeehocoui.legacyprobe/io.github.lswlc33.zeehowebnext.WidgetLayoutCheckActivity --ez spacing true --ez hostView true --ez fillHost true --ei widthDp 312 --ei heightDp 360 --ez hostMinHeight true --es runId final-min42
adb -s emulator-5554 shell run-as io.github.lswlc33.zeehocoui.legacyprobe cat files/widget-spacing-report.txt
```

需等报告 `RUN id` 与本次一致且包含完整 `SUMMARY` 后判断结果；Activity 启动命令退出不等于几何检查通过。

## 构建和材料边界

标准 `:webnext:assembleDebug :webnext:assembleRelease`、隔离 Debug 及 `:webnext:assembleShip` 均成功，小组件设置契约 40 项通过。Release 未配置本机正式签名，仅校验编译及 R8。Ship 是既有 debug-key 签名的本地验证变体；未升号或上传发布。

仓库 APK 检查器验证正式 package、不可调试及材料边界。SDK 工具确认探针类匹配 0、隔离宿主主题匹配 0，编译后 4×4 XML 含显式最小高度及 padding，且签名与此前安装包一致。截图与原始报告保留在本地忽略构建目录 `app-shell/build/coui-legacy-probe/` 中。
