# COUI 独立工作树交接 — 2026-11-29

本文是北京时间约 21:35 的合并前收尾快照。用户于约 21:18 要求收尾，持续改进目标已暂停；随后于约 21:35 授权将本轮改动提交并合入本地主线 main。下文“未提交、未合并”均描述授权前的快照，最终提交和合并状态以 Git 记录为准。本记录只包含本轮工作，不将此前历史日志中的修复、构建或发布算作本轮成果。

## 工作区边界

- 当前 HEAD：bb64722beffc3a8f21a579144a59b746e69ecbeb。本轮没有提交、暂存、推送、合并、发布、递增版本或更换依赖。
- 源码改动和新增测试保留在当前独立工作树。开始时的 272 个已修改文件经忽略行末空白的 diff 核对为既有行尾变化，本轮未清理或还原。
- 未修改旧 dashboard，未使用真实账号、凭据、位置或车辆数据。COUI 固定为 2.1.0。

## 已完成的改动

1. 壁纸市场拆为三列懒加载行，避免整批网格放在一个 lazy item 中；卡片补上点击/长按语义及中英操作标签。涉及 [CouiWallpaperMarket.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperMarket.kt) 和双语市场资源。
2. 目录搜索显隐期间保留滚动位置，将滚动状态提升到搜索条件外并传入设置内容。涉及 [CouiDashboard.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt) 和 [CouiSettings.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSettings.kt)。
3. 历史月/年请求取消时不登记为已加载，修复切走再回来后一直加载；按启动时捕获的月份及刷新键登记结果。历史身份键加入账号和车辆 epoch，拒绝 A→B→A 后的旧会话结果。涉及 [CouiHistoryPage.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHistoryPage.kt)。
4. 两步鸣笛/锁车/解锁请求逐步检查确认是否有效；通用 repository.call 将调用方 isCurrent 继续传到发送前及回包检查，覆盖删帖等非消息端点。涉及 [CouiRepository.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRepository.kt)。只能阻止尚未发送的步骤、丢弃迟到回执，不能撤回已发送请求。
5. 社交积分/文章/点赞/粉丝/关注使用固定 0.85 高度的有界弹层和扁平 LazyColumn，帖子图片改为 72dp LazyRow。首屏、分页、删帖、确认和预览按账号 ID、epoch、内容类别隔离；关闭或切换会话后取消旧任务，回包再检查归属。有效业务 ID 去重，匿名行保留；业务 ID 与匿名对象分别分配稳定、唯一的 Long 行键。图片预览补双语操作和序号说明。逐行外壳保留 COUI 公开卡片颜色、圆角、位置、内容色和辅助访问分组。涉及 [CouiSocialSheet.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSocialSheet.kt)、[CouiDialogs.kt](../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDialogs.kt) 和双语社交资源。

共享弹层的 scrollContent 默认开启，有界列表可关闭外层 verticalScroll；其它调用保留原有滚动模式，overlay 登记、退出动画、字幕及底部留白仍在。历史布局测试读取源码时归一化 CRLF，修复静态边界解析误报。

## 实际验证结果

静态契约和离线 JVM 替身均不能替代设备或厂商系统验收。

- [目录滚动契约](../test/coui-catalog-scroll-contract.mjs)：静态检查通过。
- [壁纸流程 wiring](../test/coui-wallpaper-flow-wiring.mjs)：77 项通过；[壁纸布局契约](../test/coui-wallpaper-layout-contract.mjs)：28 项通过。
- [历史取消契约](../test/coui-history-cancellation-contract.mjs)：抽取生产月/年 effect，coroutine 屏障验证取消重入、刷新取消、捕获键、普通失败和身份失效，通过。
- [历史布局与能量契约](../test/coui-history-layout-contract.mjs)：通过；[地图与历史会话身份契约](../test/coui-map-session-identity-contract.mjs)：24 组通过，移除 epoch 的临时副本按预期失败。
- [车控契约](../test/coui-remote-control-contract.mjs)：既有路径、单航班及清理检查通过，新增 12 个自有/共享车辆 × 鸣笛/锁车/解锁 × 确认保留/撤销组合通过，收尾复跑通过。
- [通用请求确认契约](../test/coui-call-confirmation-contract.mjs)：17 个真实 Repository + 合成 transport/mutex 场景通过，含 capture 前后撤销、同账号 epoch 变化、已发送后的迟到成功/错误/401、取消清理及消息 read-all 合并；收尾复跑通过。
- 共享请求守卫调整后，代理复跑了既有消息收件箱、认证性能和请求稳定性契约，均通过。
- [底部弹层滚动契约](../test/coui-bottom-sheet-scroll-contract.mjs)：静态生命周期、单次 content 和有界分支检查通过。
- [社交 lazy/session 静态契约](../test/coui-social-lazy-session-contract.mjs)：12 组通过，最后的内容色及辅助访问调整后再次通过。
- [社交运行时契约](../test/coui-social-session-runtime-contract.mjs)：生产 helper、CouiModels、真实 StateFlow + 合成 JSON，21 场景、65 断言通过。仅临时抽取副本的四项负控按预期失败：移除 epoch 检查 5 场景失败、移除去重 5 场景失败、不清除匿名引用 1 场景失败、clear 后复用行键 1 场景失败；未修改生产源码。最终额外修改仅为卡片内容色及辅助访问外壳，helper 未变。
- 相关改动的 git diff --check（配置 cr-at-eol）通过。

Android 命令在 app-shell 运行：

```bash
ANDROID_HOME='E:/Android/Sdk' ANDROID_SDK_ROOT='E:/Android/Sdk' JAVA_HOME='E:/Java/jdk-21.0.12.1+1' ./gradlew :webnext:compileDebugKotlin :webnext:processDebugResources --no-daemon --console=plain
```

合并后的 Kotlin 与双语资源编译成功：BUILD SUCCESSFUL in 2m 44s，20 tasks，exit 0。
最后补回 COUI 卡片内容色和辅助访问分组后，再次编译成功：BUILD SUCCESSFUL in 56s，exit 0。

## 尚未完成或未验证

- 未执行本轮最终源码的 assembleDebug、assembleRelease、R8 或 lint，未生成可交付 APK。Kotlin/资源编译成功不等于完整打包或发布验证。
- 未做 Android 设备/模拟器上的 Compose 截图、辅助访问操作、弹层测量/手势/退出动画或长列表交互验收。社交逐行外壳的分隔线及按压联动仍需设备比对。
- 未做帧率、卡顿追踪、堆内存或图片解码峰值实测。懒加载改善了组合和引用边界，没有可报告的性能提升百分比。
- 未做真实账号、厂商网络、root、硬件或实车验证。取消后的服务端副作用是否已发生仍以真实服务回读为准。
- 既有 Kotlin 警告（空安全、Any? 的 when 分支等）未扩大处理。
- 未提交、推送、合并或发布；后续集成前应复核 diff，并完成所需的完整构建及设备验收。

此前 [overnight-2026-11-29.md](overnight-2026-11-29.md) 属于历史记录，其测试、签名、版本和产物证据不代表本轮重新执行。
