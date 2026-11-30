# COUI Android 工程与共享界面

> 当前工程以仓库根 [README](../README.md)、[AGENTS.md](../AGENTS.md) 和实际 Gradle 配置为准。`:webnext` 是现有 COUI Android 应用，`:composeApp` 是新增 Compose Multiplatform 共享界面与 iOS 框架；iOS 构建见 [宿主说明](../ios-shell/README.md)。下方保留的是旧 WebView 壳的历史记录，其中包名、版本、网页和已失效的文档路径不代表本 COUI 工程的当前实现，也不能作为本轮验证证据。

## 旧壳历史记录

系统 WebView 宿主 + 原生后台能力。APK **不打包网页静态资源，也不内置 WebView 引擎**；首次联网仍下载完整 `index.html` 与原有资源，随后以同源 HTTPS URL 从应用私有快照加载。页面负责交互与签名，所有官方 API 固定经 `ZeehoShellTxn` 原生白名单代发；后台请求仍由原生独立执行。原生另负责快照、自更新、私有存储、任务、通知、小组件、感应连接测试和车机投屏。

**2026-11-11 源码入口契约（尚未发布）**：产品只有 Android / iOS；普通浏览器默认打开合成数据 UI 预览，全部控件可见，但不接收真实账号、不请求官方 API / H5 或车控，不伪造原生桥。真实业务与系统操作仍逐方法核验桥能力；平台归属只作内部渲染/执行判据，界面不展示平台标签。`download.html` 仍是单独安装 APK 的 sidecar，不是禁止网页预览的闸门。KMP 已有独立共享核心源码，iOS 构建能力及当前阻塞见 [iOS 能力与 Windows 构建](../docs/iOS能力与Windows构建.md)，标签规则见 [功能环境标记](../docs/功能环境标记.md)。下方 Android 快照 / 更新与历史验证范围不因此扩大。

官方逻辑地址：<https://lswlc33.github.io/zeeho-3d-models/>

CF 静态资源根：<https://zhb.xn--fiqz59cpva341l.top/>；CF APK：<https://zhb.xn--fiqz59cpva341l.top/app/zeehowebnext.apk>。

> 2026-11-06 的线路合同：沿用 GitHub 官方 / CF 两项，无任意输入。下方启动/更新章节按当时集成目标同步，不代表本轮已发布；后续新网页与 APK 的定版发布须另行确认。10 月基线及验证记录仅作历史证据。

## 当前基线与目录

**2026-10-30 收尾源码基线 `9e5ad9b`**：壳 **1.5.80 / versionCode 96**（`gradle.properties`），网页 **7.19**（`../public/js/app/core.js`）。此后版本随发布推进，**当前源码（2026-11-07 核对）**：壳 **1.8.12 / versionCode 154**、网页 **12.89**；详细核对与下方完整构建/测试记录基于 `1df5efb` 的壳 1.5.79(95)、网页 7.18；收尾已补同期公告时序和点阵图例改动，未重新宣称全量真机验证。源码版本不证明设备或线上清单已更新，网页 `build` 与 APK `versionCode` 是独立版本线。

| 项目 | 当前值 |
| --- | --- |
| 显示名 | 几何面板；网页仍叫极核面板 |
| release 包名 | `io.github.lswlc33.zeehowebnext` |
| debug 包名 | `io.github.lswlc33.zeehowebnext.debug`；Activity 类仍在无 `.debug` 的 Java 包下 |
| SDK / Java | compileSdk 37 / minSdk 26 / targetSdk 35；Java 源码及字节码 17 |
| 构建工具 | AGP 9.2.1、Gradle wrapper 9.6.1；本机使用 JDK 21，CI 配置 JDK 17 |

源码在私有 `dashboard/app-shell/`，与 `dashboard/public/` 同仓库。公开产物仓库 `zeeho-3d-models/app/` 不是壳工程；只存 APK、更新/公告清单等部署内容。签名复用工作区模块仓库已有密钥，不生成新密钥、不输出密码。

| 位置（相对本工程） | 职责 |
| --- | --- |
| `settings.gradle.kts`、`build.gradle.kts`、`gradle.properties` | 模块声明、AGP、版本唯一来源 |
| `webnext/build.gradle.kts`、`webnext/proguard-rules.pro` | SDK、debug 包名后缀、release 压缩/签名、导出任务、桥保名 |
| `webnext/src/main/AndroidManifest.xml` | 组件、权限、Provider、四个小组件 provider |
| `webnext/src/main/java/io/github/lswlc33/zeehowebnext/` | 下述原生类；投屏实现另在 `cast/` 子包 |
| `webnext/src/main/res/` | 原生文案、主题、RemoteViews 布局、桌面选择器静态预览 |
| `webnext/src/debug/AndroidManifest.xml` | 仅 debug 允许明文 HTTP |
| `tools/devserver.mjs` | debug 静态测试服；仅 `DEV_BROWSER=1` 同源转发固定业务域名，见根 README |
| `keystore.properties.example` | 签名配置字段模板；实际配置与 `local.properties` 被忽略 |
| `icon-work/` | 图标源图与中间产物，不是 `app/icon-work/` |

本轮重点来自 10 月 25～30 日壳相关提交：`935e44e`（多账号）、`0ddf8d9`（任务 patch）、`8017af6` / `a2789bb`（快照自愈与状态修复）、`8d878c3` / `d2a6082`（感应基础逻辑与测试室）、`a4ae5f5`（逐账号任务通知）、`104d450` / `57222db`（小组件配置）、`cf2dcb4`（独立诊断/缓存管理）、`01d6765`（内置投屏）、`b7ac840`（统一预览契约与 API 兼容）。以下以现行实现为准，不沿用旧版本的体积、耗时或布局结论。

### 历史证据入口

旧 1.4.x～1.5.17 逐版记录不是当前使用契约，但不丢弃研究证据：

- [开发笔记](../docs/开发笔记.md) 的 V5.97～V6.13 保留代理→TUN→手动粘贴的演进、证书拒绝证据与抓取入口历史，V5.96 保留开屏测量，车控章保留云解锁请求/签名研究。
- [通知与轮询审计](../docs/通知与轮询审计.md) 保留身份、Job 生命周期、采样/提醒的边界；[性能与体积研究](../docs/性能与体积研究-20261030.md) 保留不同版本/实验批次的测量，不把旧大小当当前 APK。
- [小组件预览修复与近期收尾](../docs/小组件预览修复与近期收尾-20261030.md)、[vivo 微件尺寸历史](../docs/vivo微件尺寸适配.md)、[投屏协议](../docs/CAST.md) 保留专题证据；历史 ROM 特调不能直接抄回当前 provider。
- 需要原 README 中的完整旧发布记录（包括 1.4.1 体积实验、1.5.3～1.5.12 抓取、1.5.16/17 静态修复证据）时，在 dashboard 仓库运行 `git show 1df5efb:app-shell/README.md`。该固定提交保存本轮同步前全文，不会随当前 README 重整丢失；其中旧协议、示例和权限结论须结合上述现行章节阅读。

## 启动与更新机制

### 原生欢迎与恢复入口

桌面、通知和小组件入口先经过 `RecoveryActivity` 的后台本地预检；首次安装与 APK 升级显示欢迎页，已经看过欢迎且主文档快照可用时直接进入面板。手动「返回恢复页」以及明确的内核、资源或页面启动失败才停留在原生恢复页。它不创建 WebView，账号备份、版本查看与软件更新不依赖网页 ready。

- 本地预检与资源下载分开：旧有效主文档缺少可选图标、许可或投屏资料页时仍能离线进入，不要求清缓存。首次初始化及用户「重新初始化」继续检查实际资源和 build，进度只使用真实下载字节。
- 「取消本次任务」只取消主动初始化，不取消只读预检；取消后重新检查已有资源。重新初始化会从所选线路联网获取新资源，失败保留可用的普通快照；账号、偏好、历史与配对物料不在清理范围内。
- 初始化任务属于 Application，页面暂停或重建只解绑界面，回到前台重新订阅。软件须知必须先处理，不把暂停当作同意，也不让旧窗口的 continuation 启动新任务。
- 账号备份格式为 `[{"token":"…","userid":"…"}]`，只在用户点击后复制或预览，恢复采用条件事务，不删除现有账号和记录。只新增账号或重复恢复不能清空当前车辆路由；切换或替换当前登录凭据时才撤销旧车辆授权。恢复后的旧网页停止请求和凭据写入，重新进入后加载新身份。
- Android 8/9 不自动把账号池写到系统剪贴板，而是在防截图的原生文本框中交给用户手动处理。新系统的敏感剪贴板标记仅用于隐藏预览，不提供凭据加密；备份仍需用户妥善保管。
- 正式 APK 不包含网页包。仅内测构建可携带固定 `internal-panel.zip`；明确联网重置后，同一份内部包不自动复活，新内容的内部包可重新准备。这不改变正式 APK 的在线资源更新路径。

### WebView 快照与自愈

`MainActivity` 管生命周期、主文档身份和遮罩；`WebCache` 在串行 worker 下载、校验、激活并拦截同源资源。浏览器侧 `checkBuild()` / Service Worker 注册在壳内跳过，`/sw.js` 被原生返回 404，避免 SW 绕过快照拦截。

1. **无可用快照**：后台读取所选线路的 `version.json`，下载 HTML 与资产，检查 UTF-8/格式、大小、合理路径、build 与主 HTML meta 一致性后激活。新版不依赖 `release-manifest.json`，不做发布 RSA/hash pin/sequence highwater 准入；错误页或半文件仍不能当候选。官方保留原镜像策略并加 CF，选 CF 则全部静态更新资源只走 CF，详见[面板线路与配置恢复](../docs/面板线路与配置恢复.md)。
2. 写 `version.json` / `meta.json` 后临时目录转正。先暂存同 build 旧目录为 `.bak-*`，转正失败尝试恢复，不能先删唯一旧副本。首启只等主 HTML；manifest、四个图标及可选 `vehicle-info.html` 随后补齐，可选资源使用 `.part` 防半文件读取。
3. **后续启动**：先提升 pending，再检查 active 健康并加载本地页面。首屏 commit 后约 3 秒、回前台约 1.5 秒排版本检查，受跨进程启动可比较的 30 秒防抖约束；后台服务另有 30 分钟检查节流。有新 build 只下载成 pending。
4. pending 在下次启动或前台**无交互 5 秒**时应用。弹层、打开的 dialog、INPUT/TEXTAREA/SELECT 或 contenteditable 聚焦时不自动切页；手动「更新并重启」走同一主文档加载路径。键盘由 insets 调整 WebView 底边，当前空闲判据**没有独立的 IME 可见检查**，不能把“键盘仍开但焦点已离开输入框”宣称为已覆盖。

```text
files/webcache/snapshots/<build-id>/
  index.html / version.json / meta.json
  manifest.webmanifest / icons/*.png / vehicle-info.html   # 可选资源
files/webcache/.tmp-<build-id>/                            # 下载临时目录
```

通常只保留 active + pending，不保留可选回滚历史。新缓存与已有 signed/unsigned 快照按普通 cache 和原有健康/容量规则离线保留，不因认证状态隔离、清空或强迫联网；线路切换的候选/恢复需保留必要旧原件。`download.html` 是 browser-only sidecar，不加入 Android 的 `NATIVE_PATHS` / `OPTIONAL_PATHS` / `INTERNAL_PATHS` 或旧 13 项签名清单；壳仍加载完整面板首页，不以下载页替代快照。只缓存页面静态壳；业务数据另存、车图/地图/字体仍可走网络和 WebView HTTP 缓存。**离线能打开壳不等于接口或车控可用**；首次安装断网没有离线页面。

**“页面下载成功但脚本跑不起来”也有原生恢复出口**：

- 每次主面板加载生成新的 `_shellNav`，冻结 URL、候选快照及实际来源；只有真正从快照返回的主文档才记启动失败次数。
- `pageReadyV2({navigationId,url,build})` 必须匹配本轮文档；ID 必须取自页面自身 URL。本地来源还须同 build；辅助页、旧导航的 ready 不能冒认磁盘快照健康，网络 ready 也不能冒认另一份本地快照。旧无参 `pageReady()` 保留，但原生会探测实际 DOM 的 URL/build/已渲染标记。
- **3 分钟未 ready** 撤销当前文档并返回原生恢复页，提供资源初始化与手动进入；commit / finished 不是脚本 ready。离开的旧文档不能用迟到 ready 撤掉恢复状态。
- 同快照连续 **2 次启动未 ready**，下次启动丢弃它并重新初始化；同 build 也须允许重下，不把“已是最新”当成修复成功。健康恢复和网络重试仍绑定所选线路，CF 失败不能借 `fallback=1` 绕回官方网络 HTML。
- 丢快照不碰 `panel_store.json` 的账号/记录。初始化失败保留可用旧快照/恢复原件并给重试提示；不绕过资源预检直接加载在线 HTML。真断网不推荐用户以“清应用数据”排错。
- `onRenderProcessGone` 撤销坏文档并返回原生恢复页，同时结算文件选择、摄像头和录音回调。没有系统 WebView 时也显示独立的原生错误出口，无法靠重下页面解决。

### APK 自更新与线路选择

`UpdateChecker` 读取所选线路的固定 `app/version.json`（`versionCode/versionName/url/notes`），新版不读取签名清单作为更新入口。只按合法整数 `versionCode` 判断更新，自动弹窗仍等页面 ready；Recovery 的原生手动检查使用独立窗口票据，不需要打开网页。页面手动检查优先 `beginAppUpdate()` / `pollAppUpdate()`，页面检查优先 `beginPageUpdate()` / `pollPageUpdate()`，旧同步入口仅兼容。

沿用「我的 → 登录与账号」的 GitHub 官方 / CF 两项，无任意地址输入，不增 CF 配置或远程 `sources.json`。应用级 `panel_line` 不随账号切换；WebView logical origin 固定为官方地址，线路变化不拷贝/清空账号、localStorage、PanelStore 或业务记录，不改变 API 请求通道和 `sign`。

- **CF**：基址 `https://zhb.xn--fiqz59cpva341l.top/`，所有 HTML、`mock.json`、PWA 资产、`version.json`、`app/version.json`、`app/notices.json` 与 `app/zeehowebnext.apk` 都只走 CF；失败、慢速、清单 URL、旧测速偏好或在线恢复都不能使它串到外源。
- **官方**：保留现有 GitHub/raw mirror 的竞速、兜底与调度策略，加入 CF 固定静态候选；镜像名单、顺序和实际能力以集成后的 `RemoteSources` 为准，不把历史吞吐数字当永久首选。
- **拼接与跳转**：Pages/CF 静态根直接接仓库相对路径；raw/反代含仓库与 `main/` 前缀，jsDelivr 使用 `@main/`。不能将 `app/` 子目录当根后重复拼路径，也不能给 CF 补仓库/main。只允许有限次 HTTPS 跳转，逐跳校验认可站点与路径；CF 不跳外源。
- **下载/复制**：点动作后先显示简称 source picker，票据、实际下载及复制地址绑定所选源；同源可重试，失败明确报告，让用户重新选择，不能暗中切到测速赢家。CF 线路的 picker 不能绕过仅 CF 限制。

下载使用版本化文件并绑定世代，保留格式、size、固定包名、与 `app/version.json` 广告版本一致性、原子保存、取消与安装 Provider 实际文件检查；新版移除发布 RSA/hash pin/sequence highwater 和 APK officialCERT pin，不需要重签例外开关。**Android 系统继续验证 APK 签名/覆盖安装关系，发布仍用原 keystore**。发布工具继续签旧格式 `release-manifest.json`，使旧 App 直接升到新 APK，无需中间包；发布侧验签/hash/sequence 守门不等于新版客户端认证。

安装由非导出的只读 `UpdateProvider` 授予安装器 content URI，不暴露任意文件路径。Android 8+ 未允许未知来源时转系统设置，回来继续；待安装 APK 保留，未处于下载/待安装时才清更新缓存。debug 可用 `update_manifest` extra 指向测试清单，release 忽略。历史 `test/update-mirror-smoke.mjs` 是离线入口，不证明新线路/source picker、真机吞吐、系统安装或时序已验收。

详细合同见[面板线路与配置恢复](../docs/面板线路与配置恢复.md)、[发布认证与迁移](../docs/发布认证与迁移.md)。发布顺序、版本与清单一致性、notes 文案、源码备份和产物移交只按[发布规范](../docs/发布规范.md)；这里不指定本次新版本。

### 可选增强保活（root 外部监督器）

「[后台保护指引](../docs/后台保护指引.md)」在四项常规设置后提供可选「增强保活」，文案为「在 root 管理器中为本应用授予 root 后自动启用」。用户直接在 root 管理器中为本应用授权；App 静默确认已授权后自动启动外部监督器。页面不提供申请 root 按钮，不导出 ZIP 或安装模块。缺少新桥的旧壳显示「更新App后可使用增强保活」，不回退旧模块导出流程。

监督器只保活 `MonitorService`，不执行业务请求、采样或每日自动任务，不迁移电量／充电记录；原服务继续使用默认进程与原存储。App 启动／唤醒时反向检查监督器并尝试恢复。**重新启动手机后，需要等待 App 再次启动或唤醒，增强保活才会恢复**；没有 root 开机入口，不承诺自动开机恢复或永远运行。停用可选增强不关闭常规后台同步。

`rootSupervisorStatus()` 同步返回 JSON 快照，`setRootSupervisorEnabled(String '1'/'0')` 只存默认开启的可选偏好并请求异步检查，`checkRootSupervisor()` 只请求静默重检。后两者为 void，返回不代表已授权或启动成功，页面按后续快照显示状态；操作不申请权限。`backgroundStatus().rootEnhance` 使用同一合同：

- `supported:true`、`mode:'supervisor'` 标识新能力；`enabled` 默认 `true`。
- `rootGranted` 仅表示验证过的授权；`running` 仅表示已确认且新鲜的握手，兼容 `installed` 与它同值；`active` 为监控门控，`monitorRunning` 为服务存活。网页不凭旧模块标记或 `installed` 单字段判断增强中。
- `at`、`lastRecoveryAt` 为 epoch 毫秒；状态枚举为 `checking/unavailable/running/paused/disabled/failed`，原因是空字符串或 `not_granted/unsupported_manager/background_disabled/unconfigured/start_failed/legacy_module`。不在 UI 展示 PID、路径等工程细节。

为避免触发 root 授权框，原生先用不提权的版本查询识别管理器，仅对 KernelSU／KSU、APatch 环境进行已有授权探测。Magisk／未知管理器报告 `unsupported_manager`，页面显示「当前 root 管理器暂不支持静默检测」，不误判为未授权或偷偷尝试提权。检测到旧模块时报告 `legacy_module` 并暂停新监督器，避免双重看门狗；用户可在管理器中停用或移除旧模块后重新检查。旧模块源码与资产的清理由原生集成负责，前端不再调用导出桥。

## 感应解锁（前台主动，待实车验收）

COUI「感应解锁」页显示车辆报告的代际，并在车主身份、车型能力和蓝牙权限允许时，接回感应解锁 2.0 的新手机配对流程。蓝牙诊断与虚拟仪表仍有独立入口；虚拟仪表只读取遥测，不复用配对写入。私有材料只在原生会话内使用，切后台或切换账号、车辆会终止旧操作；不提供网页密钥或 GATT 写入接口，也不提供后台自动开锁。

云回执、系统 bond 与车端记录分别报告；BLE2／3.0 配对与实时单位校准尚待实车适配，不能称近身解锁已通过。日志上限、协议证据更正、用户测试清单见 [感应钥匙管理与后续实车验收](../docs/感应钥匙管理与后续实车验收.md)。

## 原生存储与多账号

| 层 | 实际内容与边界 |
| --- | --- |
| `PanelStore` / `files/panel_store.json` | 页面 KV，包括账号池、偏好与记录；应用私有 **JSON，不是 Keystore 加密库** |
| `NativeStore` / 私有 prefs | 当前账号/车主双身份、车辆路由、按车快照、通知/任务/小组件设置及记账；不是页面账号池的第二份权威来源 |
| `AppLog` / `files/app-log/journal.json` | 统一应用日志；旧 `requests.json` 与 KV 诊断仅兼容，启动时安全洗回敏感字段 |
| `ChargeLog` / `files/charge-history/` | 按车主 ID、UID 和 VIN 隔离的完整充电账本与清除墓碑；旧 `charge_log.json` 仅作通知估算 |
| `BatteryHistory` | 按车散列文件名、Deflate + Keystore AES-GCM 的电量采样 |
| `InductiveVault` / noBackup | 按车作用域、Keystore AES-GCM 加密物料；无导出桥 |
| `zeeho_cast` prefs | 重连车机所需 profile，含 Wi-Fi 凭据，应用私有**明文**；不是感应 Vault |

Manifest `allowBackup=false`；私有存储隔离不等于对 root、已解锁设备或调试导出提供秘密保护。不要把账号库、prefs、捕获地址、二维码原文或原始 API 响应作为文档/工单样例。

### 保存与迁移

- 页面 `Store` 在 App 中走桥，在普通浏览器仍走独立的单账号 localStorage，二者不会自动互通。
- `storeVersion()==2` 表示有可靠事务桥。`storeCommit` 接受 `puts/removes`，只认 `zeeho.` 前缀、字符串值、严格 JSON/UTF-8；键长至多 256 字符，单值至多 2 MiB，整库至多 8 MiB。磁盘 sync + 原子 rename 成功后才交换内存快照并返回 true；同值可免重写。
- 库读取时损坏/IO 失败返回不可用（`storeAll` / `storeBootstrap` 为 `"null"`），本进程拒绝写入，保留原件，重启后再尝试；**不能回空池后覆写**。事务写入失败返回 false、回滚临时文件，不提交新内存值。
- 新页面首屏用 `storeBootstrap()` 排除旧诊断正文，`storeAll()` 留给旧页面。旧 localStorage 迁移仅在可靠持久化回执后删**仍等于原值**的旧源；现行迁移闸门到 **2026-12-01 00:00 +08:00**，这是源码截止时间，不是新账号必须迁移的要求。清登录态/删除墓碑防旧副本复活。
- `beginDiagStore` / `pollDiagStore` 与 `beginCacheManagement` / `pollCacheManagement` 返回 ticket，实际 IO 在有界串行队列；页面不能传文件路径。诊断清空写空数组墓碑，不能删文件后从旧 KV 复活日志。
- 缓存管理只接受固定分类：旧/临时页面快照、WebView HTTP 缓存、电量历史、原生充电估算、完整充电账本及应用日志。完整充电历史包含进行中段，清理后保留删除水位；估算清理不删除完整账本。**保留 active/pending/当前导航快照、账号偏好、配对物料、密钥和安装包**。新回执分别返回 `cleared/clearErrors/statsErrors`，统计警告不否认成功删除；使用中的缓存和新采样仍可能再次产生。

`WebViewCache` 最多每 7 天统计一次 HTTP Cache，超过 32 MiB 才整块清理；创建 WebView 前最多等 400ms。不是每次启动清缓存，也不是严格实时 32 MiB 硬配额。

### 电量历史（App 专属）

`BatteryHistory` 只消费通过身份/域时间核验的**本轮完整电池 sample**：有限 SOC/电压/电流/功率。充电状态优先取本轮电池自己的明确 `chargeState`；缺失时才使用同轮已接受且时钟对齐的车辆域，非法值不能借缓存兜底。不得拿合并缓存补齐缺字段、用消息响应或旧 charging 制造新采样；保留 31 天，按车辆散列文件名存于 `files/battery/`。

- **采样节奏随车况动态**（2026-11-03 用户定）：静置 5 分钟、整车开机（`headLockState=0`）1 分钟、充电 2.5 分钟；**状态跃迁（插枪/拔枪、开机/关机）立刻落一条**，不等间隔——否则短充会被下一次静置档整段吞掉。轮询节奏 `MonitorService.nextTickMs` 与之一致。
- 文件为 ZBAT v3，24 字节定点记录：`long t / byte soc / short 电压(0.1V) / short 电流(0.1A, 带符号) / short 功率(W, 带符号) / byte 温度 / byte 充电态 / byte 整机开机 / int 总里程(米) / short 已充分钟`，未知各用哨兵（`short.MIN_VALUE` / `-1` / `-128`）。**不用 double 存电参**：车机刻度本来就是 0.1，double 的低位全是噪声、Deflate 压不动。旧 v1(16B)/v2(36B) 仍可读，写入时原子升级到 v3、沿用密钥与文件名。每块先 Deflate 再 Keystore AES-GCM（随机 IV）。实时尾块每 8 点落盘，生命周期补 flush；历史重写每块 256 点。
- **为什么只有一张表**：电量曲线、充电曲线、行程叠线、容量反解读的本来就是同一批采样。以前同一分钟的数据写三遍（电量历史二进制 + `charge-history` 的 JSON + `charge_log.json`），三次 fsync 且全程在 `NativeStore.LOCK` 里。现在采样只落一次盘，充电会话在**读取时**按「充电态」切段派生。
- **绝不在身份锁里做 TEE 解密**：2026-11-02 真机 ANR（`Waited 5000ms for MotionEvent(DOWN)`，keymint 占 46% CPU）就是锁内做 AES-GCM。写盘走单线程串行、读路径锁内只冻结身份。`ChargeLog.estimateMinutes` 由通知路径在持锁时调用，因此只读 `BatteryHistory` 的内存环（`warmRecent` 在写线程预热），不碰磁盘。
- 失败保留未落盘尾块，不能换车后写进另一车辆；杀进程仍可能丢未持久点，不能说一定只丢几条。
- `beginBatteryHistory(range)` / `pollBatteryHistory()` 优先异步，报告按车/范围缓存 60 秒；`24h/3d/7d/30d` 的曲线桶分别为 5/15/30/120 分钟，桶内留最后一点。当前 `30d` 桥范围实际使用 31 天保留期，不要把 UI 近一个月标签误当精确 30 天统计。
- 返回 `points/summary/lastCharge`，不返回放电量/lastDischarge。summary 最高/最低电量、充电量/时长只计两端都 `state==1` 的真实相邻采样，超过 5 分钟缺测不补算，按所选窗口裁切，未知/已满不计；趋势估算不是电表读数。
- 页面「我的」卡固定最近 24 小时，查看记录为半屏范围弹层；切弹层不改变卡片口径。`batterySpan(from,to)` 则返回行程窗口内原始点供叠曲线，原生**不额外放宽窗口**，窗口余量由调用方决定，并截保留期/当前时间。没有点就空数组，不能借相邻行程补线。浏览器无原生历史桥，隐藏这块能力。

### 完整充电记录与图片保存

- **只存「哪几段是充电」，不存第二份采样**（2026-11-03 合并）：账本按车主 ID、UID 和 VIN 散列保存至 `files/charge-history/`，内容是段 id + `from/to`、清除水位、revision，最近 12 段、最多 12 个作用域。曲线点由 `BatteryHistory.chargeSamples` 按段窗口取 `state==1` 的真实采样派生。旧 v2 账本（带 `pts`）读入时一次性折叠，原曲线降采样进 `legacy` 保留，不让升级丢历史。
- `charge_log.json` 已不再写（只读残留给旧装置兜底）；`ChargeLog.append` 保留签名但不再落盘或记日志。
- `beginChargeHistory` / `beginClearChargeHistory` / `pollChargeHistory` 使用有界异步票据，冻结所选车主和车辆代次，读取排在已接受的网页样本之后。页面镜像以原生 `revision/clearAt` 为准；后台停止和多次充电分别恢复，清除成功后旧点不能复活。冷启动先权威读取，不先显示旧镜像；旧网页历史保留为有界只读迁移记录，同一车主后续刷新不丢，明确清除时一起清掉。
- 写入失败保留旧账本并有界重试，重启仍可能丢失尚未落盘的点。新作用域先保存成功再整理容量；整理暂失败最多保留第 13 份，后续读写重试恢复到 12，不继续无限增长。轮询间隔按车况在 1/2.5/5 分钟之间切换，**不是系统精确保证**（后台限制、省电策略都会延后）。
- 图片导出通过 `imageExportInfo` / `beginImageExport('save', json)` / `pollImageExport`，仅接受 JPEG/PNG 的固定字段和有界字节，最多 4 MiB、4096×4096。Android 10+ 默认保存至 `Download/zeehodashboard/`，输出流关闭后再发布；Android 8/9 走本机 SAF。只报告匹配票据的成功/取消/失败，不因页面关闭把已保存文件改报取消；不提供任意 URL、路径或云盘上传能力。
- 公告、引导和更新使用 `DialogCoordinator` 单槽排队，两个结果顺序均互斥；重载/销毁撤销旧窗口票据并保留未确认内容，返回前台或关闭窗口后继续唤醒。

### 身份与摘要契约

`syncSessionV2(json)` 区分**当前账号**（消息、资料、积分、任务）与**车辆属主**（车况、骑行、设置、车控），同步合法车辆路由并返回车辆代次。`syncSession()` 只兼容旧单身份页面，不能拼“当前账号 token + 别人 VIN”。聚合车辆列表不意味着所有请求都改用车主账号。

`NativeStore.Session` 同时核对账号 epoch、车辆 epoch、凭据与 VIN；切号、换 token、切车后旧回包、车控动作和任务提交失效。`syncStatus` 有独立 `vehicleAt/batteryAt/msgAt` 和请求时间，按域拒绝迟到数据；**消息成功不刷新车辆年龄，不生成电池历史**。真实电池 `sample` 与本轮身份/时间核验后才入历史。页面 `syncNative()` 是后台/小组件数据通道，不可因已有网页缓存而删掉。

## 壳与网页的约定

原生桥不是通用 SDK：`window.ZeehoShell` 提供确定能力，`window.ZeehoCast` 是独立投屏桥，`window.ZeehoShellTxn` 是**白名单内**的官方 API 请求桥（1.5.90 起提供，当前页面固定使用）。`ZeehoShell` **没有任意 URL 的原生 API 代理、任意路径文件读写或任意 Intent 接口**；页面不再提供「网页直连 / App 代发」选择。

### 官方 API 请求通道（ZeehoShellTxn）

页面在 `API.fetchT` 将签名好的官方请求固定交给 `TXN`，包括预登录、H5、车控与媒体上传；旧 `zeeho.transport` 偏好或 `setTransport('web')` 不能恢复网页请求。`WebRequestBridge.beginRequest` 接收 URL / 方法 / 头 / 请求体 Base64，`pollRequests` 批量取回结果；网络在 4 线程池执行，结果队列 64 条、TTL 120 秒。**守护边界**：host 只允许 `tapi.zeehoev.com` / `h5.zeehoev.com`，方法只允许 GET/POST/PUT/DELETE，请求头按固定签名/鉴权/内容协商名单透传（含两个旧签名头别名，其余静默丢弃），体 ≤8 MiB、URL ≤4096 字符、头 ≤32 条；传输失败回 `http:0 + err`，响应体超过 4 MiB 截断并置 `truncated`。`public/js/nativetx.js` 负责排队、轮询与超时收尾；缺桥、拒绝或异常一律失败，**不补发网页 fetch**。这仍是固定形状的协议桥，不是通用代理。

| 桥族（精确方法名） | 使用约束 |
| --- | --- |
| `insets`、`setDark`、`dynamicColors`、`setThemeColors`、`setInductiveTheme` | CSS 安全区和系统栏主题；动态色有能力检测/网页降级，感应页只接有限语义颜色 |
| `appVersion`、`updateStatus`、`beginAppUpdate/pollAppUpdate`、`beginPageUpdate/pollPageUpdate` | APK/页面版本分别显示；下载 APK 与重启页面是不同动作 |
| `downloadAppUpdate`、`restartPage`、`applyPanelUpdate` | 下载交安装器；页面 pending 应用走统一导航/健康流程 |
| `syncSessionV2`、`syncStatus`、`pageReadyV2` | 分别核对双身份/域时间/主文档导航，不能相互替代 |
| `storeBootstrap/storeAll/storeVersion/storeCommit` | 私有 KV 的持久化与不可用契约，见上节；单键兼容 `storePut/storeRemove` |
| `beginAppLog/pollAppLog`、`appLogSession` | 统一日志的增量读取、追加、清空和 TXT 导出；旧诊断桥仅兼容 |
| `beginDiagStore/pollDiagStore`、`beginCacheManagement/pollCacheManagement` | 异步 ticket + 固定操作/分类，清理结果与统计警告分离，不接受路径 |
| `beginChargeHistory/beginClearChargeHistory/pollChargeHistory` | 仅当前选车及车主作用域的完整分段账本，冻结 frame，清理保留墓碑 |
| `imageExportInfo/beginImageExport/pollImageExport` | 用户触发的有界图片保存；固定格式/目录、实际持久化回执 |
| `autoTask/setAutoTask`、`pendingPrize/prizeCelebrated` | patch 设置及当前稳定账号奖品；不是网页替原生调通用接口 |
| `background/setBackground/backgroundStatus/restartBackground` | 服务存活、真实前台保障、周期 Job 分开报告 |
| `notifyGroups/setNotifyGroup`、`notifyLog/clearNotifyLog` | App 分组与历史；不是系统所有 App 的通知读取 |
| `beginBatteryHistory/pollBatteryHistory`、`batterySpan` | 降采样趋势 vs 指定行程窗口原始采样；同步 `batteryHistory` 仅兼容 |
| `widgetSettingsFor`、`widgetSettingsForSize`、`setWidgetSettingFor`、`setWidgetStatsForSize`、`resetWidgetSettings` | 实例/尺寸边界，保存须回读；旧无参/4×4 专用别名保留 |
| `beginWidgetPreview/pollWidgetPreview` | 单活 ticket，纯预览，无发布/控车能力，见小组件契约 |
| `inductiveCapabilities/openInductive` | 只开当前会话的非导出钥匙管理页；不提供密钥或网页 GATT 写桥，旧测试室保留原边界 |
| `openBtDebug` | 隐藏入口（长按「车辆设置」标题 3 秒 / 设置页底部小字）：复用 `openInductive` 的整套身份/文档/前台闸门，只多带初始 Tab 让原生页直接落在第 4 个「调试」Tab；不额外授予 BLE 能力，调试白名单仍按「调试 Tab 可见」开合 |
| `requestNotifications/openSettings` | 系统通知、自启动、电池优化等有限入口；失败可回应用详情 |
| `setKeepScreenOn` | 屏幕常亮开关，只切窗口 `FLAG_KEEP_SCREEN_ON`（不申请 WAKE_LOCK、不持锁）。孪生仪表全屏可见时打开，收起/最小化/切后台由页面撤销，原生 `onPause` 再兜底清一次；旧壳没有这条桥时仪表照常可用，只是按系统超时熄屏 |
| `startCapture/stopCapture/openOfficialApp/launchOfficialApp/captureStatus/clearCapture` | 用户主动授权的 VPN 抓取辅助；日志走 `captureDiag/copyCaptureDiag/clearCaptureDiag` |

**维护安全边界**：

- WebView 禁 file/content 访问、file URL 跨源访问、混合内容、自动开窗；开启 Safe Browsing，调试仅 debug。顶层 HTTP(S) 导航按 scheme/host/**port** 与面板目录匹配，仅根页、`index.html`、旧辅助 `vehicle-info.html` 放行。about/data 有兼容分支，不能把导航策略描述成所有 scheme 一律封死。
- 外部网页留在面板；地图等白名单 scheme 交系统，`intent://` 剥 component/selector 并加 BROWSABLE。这不是通用 Intent 桥。
- `@JavascriptInterface` 无可靠逐调用 frame 来源证明；导航 allowlist、可信页面构建和各业务身份闸门共同形成边界，**不要宣称每个桥方法都有同一来源授权检查**。页面 build meta 只校验版本一致性，不提供密码学内容可信证明。
- 摄像头仅接受视频采集，夹带音频或其他资源整体拒绝；当前 `samePanelOrigin` 实际比较 scheme+host，**不比较 port**，不要把它等同顶层导航的完整同源检查。挂起媒体/文件选择回调取消、销毁、renderer 重建时必须结算一次；扫码拒绝后有相册/粘贴兜底，不新增存储权限。
- 桌面 `ActionActivity` 虽导出，但要求本机随机 secret、动作白名单、身份 epoch、车辆路由及真实绑定；切号后的旧按钮、错误 secret 不发请求。刷新广播改由非导出 `WidgetRefreshReceiver` 接收。不要写带 secret 的 adb 车控示例。
- APK release 开 R8/资源压缩，`@JavascriptInterface`、ShellBridge、投屏桥/服务及 RemoteViews 入口保名。源码已有 `BaseWidget` 按类构造反射，不再以“完全没有反射”解释压缩安全；实际规则与 release 构建才是依据。RuntimeClasspath 排除 kotlin-stdlib，若引入 Kotlin 运行时依赖须重新评估，旧 APK 体积不代表当前大小。

### API 与请求诊断边界

原生 `ApiClient.read()` 只将 HTTP 401 或**失败响应的明确鉴权文案**判为登录失效，不扫描成功消息正文。`Poller` 按账号/车主分别冷却 30 分钟后重试，成功清所属鉴权标记；网络超时不等于凭据失效。

每日签到/盲盒使用独立 **H5** 签名通道；不能换成官方 App 原生 signin 端点或调用宿主 OkHttp 栈。原生车控由确定方法构造目标 VIN 与参数，云解锁包含服务端需要的 VIN、lockFlag 和加密载荷，不向网页暴露通用签名/任意请求桥。客户端协议常量仍在代码内，不在文档复写其值。

前台诊断覆盖 `API.call`、预登录 `callPublic`、独立 H5 与媒体请求；原生请求、任务、设置、通知和生命周期进入同一应用日志。发送时冻结账号归属，HTTP/传输、业务结果与是否采用分别保留，旧响应不重新覆盖已经确认的业务分类。新版日志最多 3 天 / 6000 条 / 4 MiB，350ms 合并异步落盘；旧诊断桥维持原有限额。预登录仅记非敏感摘要，真实 `authCode` 在 JSON、文本、URL 和导出中脱敏；升级安全洗回旧 journal、requests 和 KV，失败保留原件并提示，下次启动重试。用户已有导出 TXT 不会自动修改。日志不是完整网络流量抓包，分享前仍应核对。

## 通知、后台与自动化

### 后台与提醒

`MonitorService` 的 dataSync 服务默认 60 秒轮询车况/电池及一条消息；前台页面数据足够新时可跳过重复网络。无变化不重写整份 prefs/重绘小组件，距上次落盘 15 分钟补时间；手动 force 刷新绕过相关节流，遇到在途轮询排补跑。`MonitorJobService` 15 分钟周期兜底依赖 `ACCESS_NETWORK_STATE`，并受系统省电/网络/调度限制。dataSync 配额超时回调会取消工作并无条件停服务，不能靠 sticky 重启绕配额。四个动态 App Shortcuts 与小组件动作共用身份/secret 防护；注册签名包含版本、secret 和账号/车辆代次，变化后才更新，不反复重建。

**有桌面小组件或关闭常驻分组时只退出前台保障**，普通服务可能暂时存活并轮询，但可被系统杀死；周期 Job 保留。`backgroundStatus` 分别报 `foreground`、`serviceRunning`、Job、通知/电池优化和双身份鉴权，兼容 `service` 字段指前台保障。不能把“无常驻通知”写成始终有前台服务，也不能用挂小组件承诺后台永不死。

关闭后台同步：停服务、取消周期 Job 并清相关通知；每日自动任务独立，不随此开关关闭。小组件重绘不撤充电等业务通知。

| 实际渠道 ID | 内容 |
| --- | --- |
| `service` / `messages` | 低优先级常驻同步 / 未读车辆消息 |
| `charging` / `charge_events_v2` | 充电进度 / 开始、充满、停止等事件 |
| `tasks_v2` | 每日任务结果及独立盲盒结果 |
| `alerts_v2` | 低电量、离线、胎压及鉴权提醒 |
| `actions` | 桌面车控结果 |
| `capture_wait` / `capture_done_v2` | 抓取等待 / 抓取结果 |

- App 分组开关与系统总开关/渠道/渠道组共同决定能否提交通知；高重要性也不能强制用户横幅/声音。`NotifyLog` 最多 300 条，只记本 App 的选定业务通知及跳过原因，不含常驻、逐次进度或官方 App 的通知；“已提交”不是送达、响铃或已读证明。
- **充电只认 `chargeState=1`**；状态未知不能写成停止。充满只认非充电状态下服务端明确“充满”文案，不凭 SOC=100 或未确认枚举推断；充满/停止通知 ID 分开。
- **充电进度在 Android 16+ 申请提升为实况通知（Live Updates）**：仍是同一通知 ID 1002、同一条通知，只是换成 `ProgressStyle` 进度条并在状态栏多一个电量胶囊（如 `61%`）。资格 = 清单里的 `POST_PROMOTED_NOTIFICATIONS`（非运行时权限）+ 用户没在「设置 → 通知 → 实况通知」里关掉本 App，由 `NotificationManager.canPostPromotedNotifications()` 探测。**不满足就回落普通进度条**，不是第二条通知，也不会因此不显示；是否真的被系统提升由系统决定，`FLAG_PROMOTED_ONGOING` 才算数。电量未知时不写胶囊文字，进度条走 indeterminate。
- 低电量默认关闭：≤20%、确认未充电才提醒，一次放电一次；SOC≥25% 或确认 charge 为 1/2 后复位。离线须有在线→离线的真实跃迁；胎压在 15 分钟兜底中检查，<1.9 bar 或 warningType>0。提醒设置实际走通知分组键，兼容老默认键，不是两份互不生效的开关。
- `PendingEvents` 有界补发停止/离线/鉴权等事件，过期、关闭分组或身份变化后不得提交不适用事件。前台不重复弹页面已展示的消息/充电提示。

### 每日自动任务（App 专属）

默认关闭，执行时间默认 `09:00`，`AutoTaskScheduler` 使用 persisted 一次性 Job **2102**，按设备本地时区排下一次；盲盒日期核验另按北京时间。运行不保证准点。失败按 20 分钟退避，一天最多 3 轮后排明天；`onStopJob` 与业务重排互斥，旧 worker 不可迟到结束新 Job。

`setAutoTask` 是**缺键保留的 patch**：调开关/时间不重置发帖文案、步骤间隔、删帖策略；参数/提醒变化不无谓打断在跑任务。各账号参数和发帖/奖品记账按稳定账号 ID 保存，当前账号活动键与其他账号槽位相互保存/恢复，同账号换 token 不抹掉每日记账。

- 后台直接读取 `PanelStore` 中 `zeeho.accounts.v1` 的只读 `AccountPool`：最多 20 个有效、参与账号，逐账号用自己的 token/UID/参数执行，账号间隔 2 秒，途中删号、换凭据或退出参与使该账号旧 run 停止。
- **当前兼容例外**：池为空/不可读时退回可签到的当前会话；池非空但未覆盖当前会话时，当前实现仍追加该会话。不能把“参与标记过滤账号池”写成绝对排除当前会话；这不是文档层可改变的行为。
- 每账号提交自己的任务结果通知；非当前账号 401 不置当前会话全局 `authFailed`。任务/盲盒通知 ID 按账号散列到各自 64 槽区间，并非数学上无碰撞；同账号更新原卡，本轮名单外旧卡撤销。
- h5 签到后跑积分发帖/点赞/分享，按任务实际 `completeFlag` 决定步骤。发帖先取本人动态基线、记当天尝试，再最多发一次；响应不确定不能通过重试多发或删除来源不明帖子，删帖须有新发布/本人归属证据。
- **结尾再核验盲盒**：重读签到 count/status；只有严格合法的 `0/3` 已签且连签数为正的 30 倍数才可领取，空值、布尔和未知状态不得当作已签。count 查询失败只接受本轮同日真实签到证据；`prizes` 含义未确认，不参与数量判定。跨北京午夜不消费旧日期资格，不把昨天成功记到今天。
- 只有业务成功才保存奖品并允许当前账号页面庆祝；“已领取”只去重，不制造奖品或积分。盲盒成败另发通知。自动任务 Job 按运行开始的设备本地日期记调度账，用户本地定时时间和重试参数不变。

### 公告与首次引导

`Notices` 读取所选线路的独立 `app/notices.json`，选 CF 时只从 CF 读取，不串官方/镜像；本次仅调整资源路由，不新增公告内容或网页公告入口。引导按 `guide.version`、公告按 `notice.id` 在本机去重，确认才记账；无 text 不弹，无 id 的公告无法去重。1.5.80 起在 `onResume` 尽早异步拉取，成功回 UI 线程由 `applyFetched()` 落 pending 并立即 `flush()`；页面 ready 与回前台仍可补展示，但不再依赖下次回前台才弹。失败释放 fetched 闸门，后续恢复可重试。弹窗仍须页面 ready、与 APK 更新框互斥，并在弹前再查记账；不以登录成功作为触发条件。内容更新无需发 APK，清单须正常部署；失败静默，不阻塞主页面。

## 桌面小组件

四个固定 provider：1×1、2×2、4×2、4×4，`resizeMode="none"`，已绑定实例不能换档。添加/移除仍由用户桌面长按完成；管理页仅给手动添加指引，保留实例编辑、全局默认、恢复默认及原生预览。`requestAddWidget/widgetAddStatus` 仅老页面兼容，当前页面不调用。

在「设置 → 桌面小组件 → 某个实例 → 显示车辆」选择「跟随当前车辆」或固定车辆，只改该实例，不切换 App 当前车。列表合并所有已登录账号的缓存车辆（同 VIN 去重），分离模式（`separate`）也可跨账号选择；显示归属账号和尾号，已失效账号的车辆不可新选。

### 尺寸分档与数据位

**provider 最小占位 ≠ 设计画布 ≠ 实际宿主**：

| 档位 | provider minWidth×minHeight（dp） | 设计画布（dp） | API 31+ 卡片 / 可配数据位 |
| --- | --- | --- | --- |
| 1×1 | 68×68 | 68×68 | 宿主短边内接方形 / 0 |
| 2×2 | 125×125 | 140×140 | 宿主短边内接方形 / 0 |
| 4×2 | 280×125 | 280×175 | 宽度填满宿主，高度封顶 4:2.5 / 2 |
| 4×4 | 280×280 | 280×280 | 填满有效宿主矩形 / 6；高度不足进入紧凑档 |

v31 资源另报对应 `targetCellWidth/Height`，不写 min/maxResize。不要恢复旧 Lawnchair 特调值、把 4×2 强制 2:1，或把 4×4 当作必须正方形。

**4×2 的宽高比上限 4:2.5**（`WidgetTheme.W4X2_MAX_ASPECT`，2026-11-03 用户要求）：部分桌面会把"2 行"报成很高的宿主，四边贴齐后卡片被拉成 4:3 甚至更瘦，内容只占上面一截、下面一大片空白。现在宽度照常贴齐、高度封顶在 `宽 ÷ 1.6`，超出的高度留在透明宿主里（`w_root` 的 `layout_gravity=center` 居中）；宿主本来就比上限矮时保持原样，不会为了凑比例撑高。1×1 / 2×2 / 4×4 不受此限。

实际宿主优先 `OPTION_APPWIDGET_SIZES` 的成对尺寸，最多 16 对；缺失时分别用横竖屏范围端点，不能混用不可能的宽高组合。API 30 及以下不调 API 31 的 RemoteViews 尺寸/边距方法，按 XML 画布兼容。

1×1 显示电量/横条/电压；2×2 增加车名、短时间、充电和锁/坐垫状态；**车图只在 4×2 / 4×4**。宽档有四个车控。字号与固定行高/内边距不线性缩放，系统 fontScale 在绘制末尾反补偿；4×2 车控行 38dp、4×4 48dp，内边距分别 8/14/12/14dp。4×4 当前统计区 72dp，宿主高度 **<280dp** 隐藏电压/第二行统计并收至 36dp；不是早期 hero/stats 54/46 弹性分配方案。

主题保留 `dark=-1/0/1` 为跟随系统/浅色/深色，新增 `2` 半透明白、`3` 半透明黑；按实例保存，未覆盖时继承全局默认。普通与尺寸配置快照返回 `supportedDarkModes: [-1,0,1,2,3]`，网页只在列表明确包含对应值时提供新增选项，旧壳缺字段仍使用原有三档。原生每次 bind 重涂背景、文字、按钮与圆点，旧浅/深主题配色不变。编辑 UI 提供显示车辆、主题及可配置数据位，旧 `showName/showTime/timeMode/tap` 仍读写兼容但不再提供新入口。实例恢复默认只清覆盖配置，重新继承全局默认（含显示车辆），不删除桌面实例。

半透明卡片沿用现有四档布局与 24dp 圆角：白底 `#40FFFFFF`、黑底 `#40000000`（均 25% 不透明），1dp 极淡描边保留卡片边缘；不模拟模糊。**卡面颜色基本由壁纸决定，文字必须跟着换深浅**：`WidgetWallpaper` 只读壁纸主色（反射取 `WallpaperColors`，不需要权限；API 26/动态壁纸/ROM 拒绝时按所选底色同侧兜底），按 `#40` 叠色算出合成底色后，在黑/白里选对比更高的那个；遍历全部壁纸灰度时正文与语义色的最坏对比为 4.608:1。25% 下任何彩色都会掉到 4.5 以下，所以透明主题的辅助字与状态色统一取纯黑/纯白，靠字号、位置与文案表达状态；胶囊、刷新、普通按钮与进度底**底完全透明、只用 1dp 描边界定**（描边不参与文字底，不会把临界灰压到 3.37:1），主解锁按钮也不再走实心亮底。绘制从捕获的 `Config.darkPref` 与 `Config.lightText` 选择配色，预览 `sameSettings` 同时核这两项，实心/透明或壁纸明暗变化都会让旧预览失效。

`WidgetStats.ALL` 当前 **32 个**稳定指标 ID（包括前后胎压合并 `tirePair` 与电池扩展项），来源为身份核验后的原生按车 Status 或已同步的页面同口径衍生摘要，不因选择一格多发请求：骑行、电池/充电、充后天数/里程/耗电、每10%实测续航、按手填容量的 km/Ah 与本机历史剩余续航估值、胎压/胎温、积分、未读。缺值显示 `—`；温度 0 与 BMS SOH 0/空按未上报处理，充电次数 0 是有效值；剩余续航只用页面已就绪的本机历史缓存，绘制不解密历史或联网。两个胎压传感器都未上报时默认胎压位让总里程，不能因单轮失败来回换内容。原生 Poller 的总里程先取车况 `totalRideMile`，缺失再用 `homeRideInfo.totalRideMile`，统一换算为 Status 的米值。

4×4 默认六项顺序为今日/上次/时长/前胎压/后胎压/积分；4×2 为今日/合并胎压。按实例且按尺寸存，id=0 的两套全局默认独立；保留历史 4×4 键。写入必须恰好 2 或 6 个已知、不重复、未下线 ID；读取规整未知/重复并补默认。页面六格按行序 0,1,2 / 3,4,5，XML 三列为 0/3、1/4、2/5；选择已有指标交换两格，没有翻页箭头。

数据来自身份核验后的原生按车快照；指定车无快照不得拿当前其他车补数。桌面与离屏预览共用 `WidgetCar.load`：网页当前车如有自定义静态立绘，会用账号/车主/VIN 隔离的本机缩略缓存优先显示；撤销或切到 3D/默认样式后回落官方车图，不新增桌面实例图片配置。额外绑定车辆按各自车主路由请求 `vehicleHome` + `batteryInfo`，更新车况、电量和电压；home 普通失败仍尝试 battery，home 鉴权失败则不再请求 battery。额外车轮询不补拉积分或胎压。**每轮非当前车预算为 5 台**，超出按轮转分批，不是永久上限；常规轮询跳过的无效路由、鉴权冷却或新鲜快照不占预算。页面当前车数据新鲜也不跳过其他绑定车的刷新判断。隐藏坐垫状态按车同步，同时影响状态胶囊/数据位，**不等于撤掉开坐垫动作**。

### 编辑与原生预览配置契约（10 月 30 日）

1. id>0 必须是真实绑定实例，读取失败/实例已移除不可降级到 id=0。**1×1/2×2 只读普通 `widgetSettingsFor(id)`**，因为尺寸桥仅接受 4×2/4×4。
2. 4×2/4×4 先读普通快照的 `currentVin` 等会话字段，再读 `widgetSettingsForSize(id,size)`，合成 `{...ordinary,...sized}`，尺寸快照覆盖同名字段。尺寸桥失败整份作废，不能退普通缓存掩盖；id>0 校验真实尺寸一致，id=0 必须显式选默认尺寸且不混缓存两套默认。
3. **编辑、begin 及后续回读核验使用同一个 ID/尺寸/合成字段契约**。签名含 provider/绑定、配置/有效/当前 VIN、名称、主题、旧可见性项、隐藏坐垫、stats/slots/指标表、`previewRevision` 及页面主题；签名只在内存，不把身份 scope、ticket 或凭据塞 DOM。
4. 保存 `setWidgetSettingFor` / `setWidgetStatsForSize` 后强制回读正确实例/尺寸/字段，boolean/void 返回不替代回读。切号、切车、旧编辑 handle 或 scope 失效，不得重新捕获新身份把旧操作变合法。
5. `beginWidgetPreview(id,size)` 立即返回不透明 ticket，UI 线程离屏绘制与桌面相同的 `BaseWidget.draw` / `WidgetTheme.fitCard` RemoteViews；仅一条待绘制请求与一份结果。`pollWidgetPreview(ticket)` 回 `done/ok/previewOnly`，成功包含 PNG base64、尺寸、source 与时间等。**不发网络，不绑定桌面、不生成 PendingIntent、不发车控**。
6. 已绑定实例捕获实际宿主配对/方向，全局默认用名义画布；无可信快照使用明确标注的原生示例数据，不冒充实车。PNG 长边 ≤800px，页面校验格式/长度/来源/时间；caption/error 不原样回显，不能用加高画布掩盖裁切。
7. 原生在排队、发布、poll 核对身份/有效车/绑定/配置 revision/宿主；A→B→A 也使旧图失效。网页快轮只 poll（约 200ms），完成后和慢轮约 500ms 回读合成配置；最多 60 次 poll 或 15 秒到期。超时**每个编辑会话只自动重建一次**，保存/重画不重置预算；第二次连续超时停自动重建，手动重试才开新预算。关闭弹层、切实例、主题/尺寸变化或 Activity 销毁清掉旧图/timer，迟到结果不得覆盖新页。

**三种“预览”不要混用**：管理页图形只是尺寸示意；编辑页是上面的原生离屏 PNG；桌面选择器用静态 `previewLayout/previewImage`。当前 XML 的 `previewLayout` **仍写死 `_preview_dark`**，浅色 layout 未被 provider 引用；旧桌面 `previewImage` 是浅/深 WebP 变体。编辑预览修好不表示系统选择器浅色缺口已修复，也不表示真实启动器 RemoteViews 已验收。

## 原生感应配对逻辑版

入口「车辆设置 → 解锁与钥匙 → 感应解锁与配对」打开 COUI 感应解锁页 `CouiInductiveUnlockPage`；页面只使用当前已确认车辆和车主会话，原生后台再次核验当前身份、当前车和合法车辆会话。BLE2／3.0 配对与实时单位校准仍待实车适配。

- `InductiveVehicle` 用原生车况/设置识别 1.0/2.0/3.0，核验车主归属，资料有效期 5 分钟；缺字段保持未知，不把共享车、裸 VIN 或缓存地址当钥匙授权。
- `InductiveVault` 用随机 nonce、作用域 AAD 保存加密物料，按完整 VIN/属主/凭据摘要隔离；换 token 不直接恢复旧物料，损坏原件保留并报错，不导出材料。
- `InductiveGatt` 只直连确认的 BLE1/BLE2，观察服务、RSSI 和系统 bond；不扫描、不写认证帧、不云开锁、不自动登记。API 31+ 按需 `BLUETOOTH_CONNECT`，API≤30 使用旧蓝牙权限；原生检测撤权/蓝牙关闭并失效旧回调。
- `NearbyVehicle` 独立监听当前车辆广播，前台进入时静默短扫至多 8 秒，已有扫描权限才启动，退后台、导航或车辆身份变化即取消；配对、控制器操作和骑行录制优先。只回传本次 RSSI，首页地图隐藏时显示「车在附近」与 dBm，展开地图仍沿用原逻辑。首次权限仅由「APP 设置 → 地图 → 附近车辆蓝牙权限」显式申请；无权限、关闭蓝牙或未命中均安静保留原遮罩。
- 每次只维护所选一辆车的连接，其他车辆资料独立；取消、切车、撤权、离页/锁屏/后台串行释放，不借 MonitorService 常驻，不自动重连。删除本地资料不删除系统 bond/车端登记。
- **仍非完整感应钥匙**：`InductiveProtocol.verified(int)` 对所有代际返回 false，`automaticUnlock/vehicleRegistration/protocolVerified` 都为 false。缺帧/CRC、认证编码、配对顺序和设备标识，不承诺卸载官方 App 后可用；保留官方 App 和备用钥匙。

### 实机连接测试室与诊断

原生 UI 为「准备 / 测试 / 结果」，同页切标签不销毁测试；身份检查、缓存恢复和诊断初始化离开 UI 线程，测试在串行 actor。`InductiveTestPlan` 13 项：资料、连接/服务、5 次新 RSSI、30 秒保持/窗口末新读数、最多两次重连、1 秒本机取消、环境、权限恢复、蓝牙恢复、离页返回、距离、官方 App 人工对照、自愿系统配对。自动项有界运行，失败/取消/不适用暂停；系统动作由用户处理，观察结果不升级成认证或物理解锁证据。

`InductiveDiagnostics` 在 noBackup 最多保留 7 天/16 轮/2 MiB，每轮最多 1024 事件/512 KiB，有队列/截断标记；加盐匿名编号，不记 VIN、车辆名、MAC、账号凭据、钥匙材料、原始接口响应或 BLE 载荷，不写 logcat，不捕获官方 App 流量。

结束本轮/查看日志先释放连接；诊断页通过 `ACTION_CREATE_DOCUMENT` 保存冻结 JSON，输出流成功关闭才报成功。取消、失败、页面重建保留原日志，可重存冻结文件；写入队列隔离、有 30 秒等待及取消，超时不表示外部文件完整，文件服务卡住返回前拒绝新写入。保留两个冻结副本及摘要；无存储权限/上传桥。云盘目标属于用户主动分享第三方，优先本机目录。

完整操作见 [感应配对实机测试与日志反馈](../docs/感应配对实机测试与日志反馈.md)。此日志只能定位本 App 基础连接，不可能仅凭它补齐所有官方认证协议。

### 近期平台兼容修复

`b7ac840` 已补 BLE 撤权异常收口，disconnect 被拒仍尝试 close；ALPN `setApplicationProtocols` 闸门 API 29；RemoteViews 布局尺寸/边距闸门 API 31；`windowLightNavigationBar` 移到 v27 主题资源，投屏/通知使用 SDK 具名常量。离线测试和 lint 验证这些路径，**不替代 API 26/29/31 真机行为验证**。

## 车机投屏与抓取辅助

### 内置车机投屏

当前「车辆设置 → 车机投屏」进入 `public/js/app/cast.js` 内置页面，**不再将正常入口跳到 `vehicle-info.html`**；旧辅助页、导航允许和快照可选文件仍保留兼容。无 `ZeehoCast` 时页面的二维码/本地诊断逻辑保留只读降级，不能组网/录屏；普通浏览器已在首页导流，不再开放此入口。

`ZeehoCastShell.install` 挂独立桥；原生发送端 Wi-Fi Direct + MediaProjection + 三通道，详见 [投屏原生实现与真机验收](webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/README.md) 和 [协议依据](../docs/CAST.md)。Activity 销毁只解绑事件，不主动停止投屏前台服务；系统录屏授权、组网和停止行为需实机验收。

当前 `MainActivity.onCreate` 安装桥后即调用投屏权限申请：API 33+ 附近 Wi-Fi 设备/通知，旧系统走位置；**不能写成“所有权限都只在点击时申请”**。摄像头只在扫码时申请，MediaProjection 单独用户授权；没有麦克风采集。

### token 抓取辅助

现行免 root 流程：先不开 VPN 打开官方 App 到「我的」，再用户授权 VPN 并触发签到页，按提示从失败页面手动复制地址回面板确认，先停 VPN 再验证 token；验证通过才保存。`TunCapture/AutoCaptureService` 的 TUN 不应描述成旧版“仅一个 App、dummy 路由、保证自动抓全 HTTPS”的实现。无需安装用户 CA，不解密其他任意 HTTPS；官方拒绝本地证书正是手动复制兜底的原因。

`CaptureLog` 用有限、打码日志排错，但抓取结果/地址本身可能含登录凭据，不能分享原文、剪贴板或对应截图。复核取消、120 秒超时/手动模式结束后 VPN 释放，避免把全量路由辅助误当长期 VPN。抓取与感应测试/车机投屏是三条不同通道。

## 构建、签名与测试

### 本机构建（Git Bash）

准备 Android SDK 37（本机 `local.properties` 的 sdk.dir）、JDK 和 wrapper。下面命令可从任意目录执行；Java 源码仍编译为 17，不是改用 Java 21 语法。

**wrapper 只在 `app-shell/` 下**（`settings.gradle.kts` 也在这里）。在仓库根直接敲 `gradlew.bat` 会得到
`'gradlew.bat' 不是内部或外部命令，也不是可运行的程序或批处理文件`——**那是 cmd 找不到脚本，不是 javac 报错**，
别当成代码编译失败。

仓库根现在有一层转发脚本，参数原样传给 `app-shell/gradlew.bat` 并自带 `-p app-shell`：

| 位置 | 文件 | 给谁用 |
|---|---|---|
| `dashboard/` | `gradlew.bat` / `gradlew` | cmd/PowerShell 与 Git Bash |
| 工作区根 `zeeho-unlocker/` | `gradlew.bat` / `gradlew` | 两个 shell 都行（自动找 `dashboard/app-shell`） |

**Git Bash 必须写 `./gradlew`**：bash 只查 PATH、不查当前目录，裸敲 `gradlew` 会得到
`bash: gradlew: command not found`（那是 bash 的报错，和上面 cmd 的中文提示是两回事）。
工作区根的两个脚本不入库（那层不是 git 仓库），仅作本地便利。

```bash
export JAVA_HOME='E:/Java/jdk-21.0.12.1+1'
export ANDROID_HOME='E:/Android/Sdk'

# 日常 debug / 完整 release lint
E:/AI_Program/zeeho-unlocker/dashboard/app-shell/gradlew \
  -p E:/AI_Program/zeeho-unlocker/dashboard/app-shell \
  :webnext:assembleDebug :webnext:lintRelease --console=plain

# 只在本地 build/ 生成 release；不会写产物仓库
E:/AI_Program/zeeho-unlocker/dashboard/app-shell/gradlew \
  -p E:/AI_Program/zeeho-unlocker/dashboard/app-shell \
  :webnext:assembleRelease --console=plain
```

APK 分别为 `webnext/build/outputs/apk/debug/webnext-debug.apk`、`webnext/build/outputs/apk/release/webnext-release.apk`；lint 在 `webnext/build/reports/lint-results-release.{html,xml}`。没有签名配置时 assembleRelease **可以编译未签名包**，不是可发布产物。

签名使用现有 `keystore.properties`；首次配置参考 `.example` 的 `storeFile/storePassword/keyAlias/keyPassword` 四字段。storeFile 相对**本工程根**，本工作区既有密钥位于 `../../zeeho-unlocker/keystore/zeeho-unlocker.jks`。不要覆盖已有配置，不打印密码或私钥；`.gitignore` 不应被绕过。

`exportApk` 依赖 assembleRelease，在导出阶段拒绝缺失任一签名字段、缺失 APK 或不存在的部署目录；默认写 `E:/AI_Program/zeeho-unlocker/zeeho-3d-models/app/zeehowebnext.apk`，会覆盖该文件。**仅验证构建不要运行默认导出**；确需隔离验证时先准备临时目录再用 `-PdeployAppDir=<已存在目录>`。真正发布见 [发布规范](../docs/发布规范.md)，不得仅凭 build 成功更新清单。

```bash
# 使用本地 release APK 验签/核对包名、版本、SDK；需同一 shell 中已设 JAVA_HOME
E:/Android/Sdk/build-tools/37.0.0/apksigner.bat verify --print-certs \
  E:/AI_Program/zeeho-unlocker/dashboard/app-shell/webnext/build/outputs/apk/release/webnext-release.apk
E:/Android/Sdk/build-tools/37.0.0/aapt2.exe dump badging \
  E:/AI_Program/zeeho-unlocker/dashboard/app-shell/webnext/build/outputs/apk/release/webnext-release.apk
```

证书应与既有已安装/发布 release 的签名基线核对；debug 使用独立包名/调试签名，不能当 release 覆盖升级验收。CI 已于 2026-11-07 全部停用，`.github/workflows/` 不存在，push 不触发任何自动构建、回归或验签；签名、APK 元数据与内嵌资产只能按本文命令在本机核对。APK 导出跳 `lintVitalRelease`，不等于全量 lint；测试与构建都不等于真机验收，也不自动部署 Pages/CF。

### 现存离线测试

依赖已安装时在 dashboard 运行（或用 `--prefix`）：

```bash
export JAVA_HOME='E:/Java/jdk-21.0.12.1+1'
export ANDROID_HOME='E:/Android/Sdk'
npm --prefix E:/AI_Program/zeeho-unlocker/dashboard run smoke
NATIVE_REQUIRE_EXECUTION=1 npm --prefix E:/AI_Program/zeeho-unlocker/dashboard run smoke:native
npm --prefix E:/AI_Program/zeeho-unlocker/dashboard run test:review
# CI 网页侧集合还包含接口调试台 Node 测试
npm --prefix E:/AI_Program/zeeho-unlocker/dashboard run test:review:web
```

新环境需先在 dashboard `npm ci`；原生测试 helper 只定位已有 SDK/JDK/Gson/JSON 依赖，不下载。可显式设 `NATIVE_ANDROID_JAR`、`NATIVE_JAVAC/NATIVE_JAVA`、`NATIVE_GSON_JAR`；投屏还认 `NATIVE_ORG_JSON_JAR`。找不到依赖的投屏编译默认明确 SKIP，`NATIVE_REQUIRE_EXECUTION=1` 将其视为失败，不能拿静态契约通过冒充 92 项行为执行。

| 排查目标 | 已有测试（位于 dashboard/test） |
| --- | --- |
| 快照/ready/renderer | `cache-recovery-smoke`、`review-cache-bridge-regression`、`blackscreen-smoke` |
| 持久化/缓存/诊断 | `panel-store-native-smoke`、`storage-api-smoke`、`storage-management-native-smoke`、`cache-management-smoke`、`diag-request-coverage-smoke` |
| 双身份/任务/提醒 | `native-contract-smoke`、`review-native-session-regression`、`review-scheduler-regression`、`review-autotask-multiaccount-regression`、`review-notification-regression`、`blindbox-native-smoke` |
| 小组件 | `widget-editor-smoke` / `widget-preview-smoke` 及对应 `*-native-smoke`、`widget-fixed-size-smoke`、`widget-stats-metrics-native-smoke`、`widget-theme-switch-native-smoke` |
| 感应测试室 | `inductive-{model,gatt,controller,ui,diagnostics,diagnostics-ui,test-plan,lab}-native-smoke`、`inductive-web-smoke` |
| 投屏/兼容 | `cast-native-smoke`、`cast-media-smoke`；SDK 签名编译也递归覆盖 `cast/` 子包 |

这些是 Node 沙箱、源码契约、真实 Java 逻辑 + Android 边界桩/SDK 签名编译；不是 Android instrumentation，也不能证明实际桌面绘制、蓝牙、系统配对、MediaProjection、文件服务或后台省电行为。

### debug 静态测试服与设备

只构建到临时目录，不覆盖部署产物；`build-static` 生成 HTML 及配套清单。两版需要不同 build（分别构建，若同秒生成先等待），第 2 版完成后切换服务目录以验证 pending。

```bash
# 在任意目录出临时单文件页面；<临时目录> 必须替换成实际绝对路径
node E:/AI_Program/zeeho-unlocker/dashboard/tools/build-static.mjs <临时目录>/v1/index.html
node E:/AI_Program/zeeho-unlocker/dashboard/app-shell/tools/devserver.mjs <临时目录>/v1 8787
# 可设 THROTTLE=40000 看慢速首启进度；服务只绑定 127.0.0.1，/api/* 返回 404

E:/Android/Sdk/platform-tools/adb.exe -s <serial> reverse tcp:8787 tcp:8787
E:/Android/Sdk/platform-tools/adb.exe -s <serial> install -r \
  E:/AI_Program/zeeho-unlocker/dashboard/app-shell/webnext/build/outputs/apk/debug/webnext-debug.apk
E:/Android/Sdk/platform-tools/adb.exe -s <serial> shell am start \
  -n io.github.lswlc33.zeehowebnext.debug/io.github.lswlc33.zeehowebnext.MainActivity \
  --es base_url http://127.0.0.1:8787/
```

debug 的 base_url/update_manifest 只在可调试包读取；release 固定 HTTPS。该服务器不是 `server.mjs` 签名代理，不能据它验证真实 API。优先演示数据，不在命令行、URL 或日志写真实凭据。

验收重点：

- 首启进度/可选资源不挡首屏；二次断网可开壳；新 build 成 pending 不立刻丢弹层/输入，空闲/下次启动才切。
- 故意破坏**仅临时 debug 快照**的脚本，确认 20 秒原生恢复出口、两次未 ready 后自愈、同 build 重下；账号数据不丢，旧 ready 不撤新错误。不要用生产包“清数据”模拟恢复。
- debug/release 包名与 SDK/版本正确；release 桥保名、系统栏/键盘/返回层级、renderer 重建和文件选择取消可用。
- 多账号换凭据/切车时旧数据和车控不串号；后台自检区别普通服务与前台保障；通知拒绝有跳过原因，提醒按实际状态触发；测试 Job 可先查 `cmd jobscheduler get-job-state <debug包名> 2102`，不要为验收在真实账号强制发帖/领奖。
- 四档桌面实例、API 31+ 横竖宿主配对、<280dp 紧凑 4×4、浅→深→浅、4×2 两格/4×4 六格及全局默认分别保存；真实预览无网络/车控副作用，连续两次超时停止自动重建，关层/移除实例旧图消失。选择器静态深色缺口另记，不混同编辑图。
- 感应按链接的安全步骤、投屏按子文档的实机清单验收；系统权限、Keystore、后台终止和物理解锁不能由离线 PASS 推断。

旧 MuMu 环境曾是 WebView 110，`color-mix()` 等会降级且输入法窗口高度异常；这是**历史测试环境限制**，不是当前设备版本断言。最终视觉/IME/后台以实际设备 WebView 与 ROM 测试为准。

### 本次核对的验证边界（2026-10-30）

现存 `smoke`、`smoke:native`（投屏强制执行）、`test:review`、`test:review:web` 通过；debug/release 构建及完整 `lintRelease` 成功，lint 为 **0 error / 343 warning / 1 hint**，未新增 baseline 或抑制。投屏执行了 89 项源码契约与 92 项 Java 行为断言，本机 JSON 使用 Gson-backed helper **桩**，不是 Android 运行时。release apksigner 验签通过，aapt2 核对 1.5.79(95)、包名和 SDK 正确。

本次不运行部署导出、不改线上清单、不安装真机，不宣称实车连接、真实启动器、录屏或后台行为已验证。文档编辑不代表发布。

### 壁纸市场自动选线路（2026-11-13）

`MarketRoute` 在启动须知放行后后台运行。每次启动先恢复上次优选 IP，立即允许市场读取；后台继续测速，完成后替换结果。没有历史 IP 时沿用 WebView 系统解析，不等待测速。
系统 DNS、阿里云和 Cloudflare 的公开 DoH 提供候选，连同上次地址去重后最多四个 IP。每个候选只建立两次 TCP 443 连接，以平均连接耗时选择最快地址，最多三路并发；不发送 TLS、HTTP 或应用数据，不请求市场域名的任何测速端点，零测速 Worker 调用。
DNS 与连接都有超时，不修改手机 DNS、不申请 VPN，也不向解析服务传递账号凭据。

上次 IP 跨进程和手机重启保留；网络切换立即解除旧网络绑定，在新网络上暂用上次 IP 并后台重测。使用超过 30 分钟时，业务继续用当前 IP，后台重新测速；失败重测有一分钟节流。TCP 测速全部失败时保留上次地址，实际业务连接失败后清除失败记录并回到 WebView 默认通道。
原生通道接管已验证面板文档的市场读取、图片、无请求体的 `POST /session` 和对应 OPTIONS 预检。官方 Bearer 只转发到固定会话验证接口；上传、收藏修改及计数下载仍沿用 WebView，避免重放有副作用的请求。HTTP 5xx 原样返回一次，不因状态码重放业务请求。
连接使用指定网络，不跟随重定向；HTTP Host、TLS SNI、证书链和域名校验仍使用市场域名。CORS、内容类型和图片缓存头原样返回，继续复用网页账号隔离缓存。

TCP 最快不保证 HTTPS 一定可用，也无法指定 Cloudflare Anycast 的具体机房。浏览器和 iOS 行为不变，需要更新 Android 壳才能生效。
`node test/market-route-native-smoke.mjs` 执行真实 SDK 编译、离线 TCP/HTTP 桩和生命周期回归，以及本地 TLS 的 SNI、错误域名、错误证书链验证；不会调用线上市场。测试覆盖有缓存仍后台测速、测速未完成时立即浏览、失败保留上次地址、切网及零 HTTP 测速。
这些检查不能代替 Android 真机 WebView、ROM 和不同运营商网络验收。
