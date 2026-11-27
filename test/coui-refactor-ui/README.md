# 重构隔离 UI suite

suite=refactor 复用显式启用的 featureprobe 测试入口，直接渲染生产 COUI 消息面板、骑行详情/曲线、迁移页和外设页。普通构建不包含这些调试入口。所有账号身份、消息 ID、VIN、时间和轨迹均为 SYNTHETIC；没有真实凭据、账号导入、车辆控制或实际 BLE 连接。

## 由 lead 构建与运行

本轮代理未运行 Gradle 或 adb。四个 production 工作树全部集成后，由 lead 在 integration 的 app-shell 目录执行：

~~~powershell
$env:JAVA_HOME='E:\Java\jdk-21.0.12.1+1'
.\gradlew.bat -I ../test/coui-feature-completion.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --offline --console=plain
adb -s <serial> install -r webnext/build/outputs/apk/debug/webnext-debug.apk
adb -s <serial> install -r webnext/build/outputs/apk/androidTest/debug/webnext-debug-androidTest.apk
adb -s <serial> shell am instrument -w -e suite refactor io.github.lswlc33.zeehocoui.featureprobe.test/io.github.lswlc33.zeehowebnext.CouiFeatureCompletionInstrumentation
adb -s <serial> pull /sdcard/Android/data/io.github.lswlc33.zeehocoui.featureprobe/files/feature-completion/ <evidence-directory>
~~~

此 suite 不分配小组件，无需 appwidget grantbind。设备必须可运行 Android instrumentation 与 UiAutomation。成功应返回 INSTRUMENTATION_CODE: 0 和各项 PASS；任何缺少控件、持久化不符或意外请求均失败，不可只凭截图文件存在判为通过。

## 断言与证据

浅色、深色各运行同一套场景：

- 消息：header 左上“全部已读”、同排右侧刷新；三个独立启动分别点击全部已读、系统返回关闭、移除生产组合。成功加载带 id 与 messageId 的两条合成记录后，使用真正的 coui_message_reads / 合成 userid 读回，要求退出后集合恰好等于这两个 ID，无 ID 行不得制造 fallback ID；用户交互或关闭前不自动写入。transport 仅允许 msg_list/msg_unread，其他请求记录并失败。截图名 refactor-messages-*。
- 骑行：独立调用生产 CouiRideHistoryChart，提供具有真实毫秒时间戳、速度/SOC 缺测的合成样本；只允许一个 combined canvas，检查速度与电量图例，截图 refactor-ride-dual-axis-*。实际详情页验证默认折叠、展开出现生产静态轨迹预览、再次折叠立即移除地址/预览；全过程无眼睛控件且 zeeho.map-visibility.v1 的 Home/ride 内容原样保留。截图 refactor-ride-initial-*、refactor-ride-collapsed-*、refactor-ride-expanded-*。
- 迁移：生产标题与选择文件/完整 ZIP 范围文案可见，无 Root 或一键迁移入口。用 Instrumentation monitor 拦截生产 ACTION_OPEN_DOCUMENT 并回传取消，不提供 URI、不导入任何资料。截图 refactor-migration-saf-only-*。
- 蓝牙：生产 ExternalDeviceController(context, null) { false } 的无当前 VIN 状态，要求“请先选择车辆，再连接外设”、设备列表/remembered/activeDevice 为空，未扫描且未连接；不通过构造已连接状态制造成功。截图 refactor-bluetooth-current-vin-empty-*。

消息测试仅在隔离包反射注入内存 CouiState 并设置 initialized，防止 production initialize 读取私有账号或触发凭据刷新；transport 仍为严格离线替身。浅色返回已归一化的 list（分别带 id 与 messageId）；深色返回 messageVOList/content/unread="0" 原始形状，要求真实仓库完成归一化。面板先保持关闭，等 Scaffold 空闲后显式打开；同时等 transport 调用、仓库缓存中的三条 list 与可见消息内容，不能把请求进入 transport 当作已加载。每例结束等待 Activity 完全销毁，才清空下一例的合成已读集合；失败报告附加载次数、缓存状态/条数、show/mount 状态及意外 endpoint，不输出身份或凭据。消息本地读标记与地图可见性在 finally 中恢复。直接曲线 fixture 与详情页测试分开：详情无本机 BatteryHistory 会话时 SOC 保持未知，不能声称其已取到真实电量历史。

本轮修正后的 fixture 尚未由本代理重跑设备验收；需 lead 在生产消息归一化回传修正集成后重新构建并运行。fixes suite 的更新流程断言已跟随当前“下载 → 选择来源 → 复制/下载”按钮：仅选择来源并以系统返回关闭，不触发复制或下载。fixes 的历史骑行布局断言仍不用于本轮重构验收。

## 人工复核与限制

逐张查看 header 是否一行且按钮未挤压、曲线左右刻度/单位是否清晰（左速度、右 0–100% SOC）、SOC 虚线与速度实线、缺测处是否断线，以及深色主题和轨迹起终点。可访问性树证明一个生产 combined canvas 与两个图例；Canvas 内左右刻度的视觉正确性由截图复核和生产纯 Kotlin 曲线契约共同覆盖，不能仅靠 accessibility 断言冒充像素验收。

此 suite 不覆盖真实账号网络、实车、系统 su 授权、BLE 扫描/握手、蓝牙当前 VIN A/B 的持久化迁移。无名过滤/每设备一行/按 VIN 单记忆由蓝牙 production 合约补充；此处只验真实无 VIN 空态。全量 ZIP 字节保真、事务回滚、旧 WebView localStorage/IndexedDB 和用户素材完整性由迁移 production agent 与独立审计覆盖。没有 URI 输入，未测试文件选择器实际供应商界面、导入预览与确认。默认旧 suite/fixes 的历史骑行断言仍描述旧布局，本轮只以 suite=refactor 验收新布局。
