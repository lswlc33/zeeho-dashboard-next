# iOS 通信适配审计与下一批实施边界

审计日期：2026-12-04。对象：当前 `ios-full-parity` 工作树；本次只读源码，仅新增本文，不修改平台实现、版本或发布配置。结论依据是仓库静态代码和已实际抓取的 Apple 官方资料；Linux 环境没有 Xcode，本次不代表 iPhone、账号、车辆、厂商或 App Store 验收。

## 1. 结论与能力分级

| 能力 | 当前仓库事实 | 下一步可承诺的范围 | 不能承诺的部分 |
| --- | --- | --- | --- |
| 通用 BLE 外设读取 | Android 有六族只读协议；iOS 有独立 I6328A OBD 透传 | 迁移纯协议、做 CoreBluetooth 前台扫描/选中/订阅/读数及错误状态 | 不能把现有 OBD 管理器或通用 FFE0 UUID当作六族协议已支持 |
| BLE 车钥匙 | Android BLE1 控制帧、认证、登记、系统 bond 独立；iOS COUI 尚无同等 delegate | 做前台 GATT 通道、共享编解码、真实授权/失败状态；先只读认证试验 | iOS 没有可照搬的 Android `createBond()` / bond 状态接口；HID 近身解锁、BLE2/3.0 未证实 |
| 已知热点和局域网 | iOS 已接 NEHotspotConfiguration、SSID 读取及原生 TCP 投屏 | 用户明确加入已知 AP、校验网络/探针/会话、LAN 失败与取消 | 系统接受热点配置不代表已关联、IP可用或车机接受 |
| Android Wi-Fi Direct/P2P | 使用 WifiP2pManager、PBC 和目标 GO | 对端另提供普通 AP / 可加入的 legacy-client 网络时再测试 LAN 替代 | 不能把 NEHotspotConfiguration、Multipeer、Apple P2P、iOS26 Wi-Fi Aware 当作同协议替换 |
| 仓库 CarPlay 接收链 | Swift Receiver → iAP2/MFi/RTSP → 专用 iOS PXC 输出 | 宿主接线和前台失败可观测、已有协议的分层测试 | 源码存在或模拟器推流不证明官方授权、合法身份材料、实车或后台成功 |

优先顺序：先保持 Android 界面/状态语义，再做前台只读 BLE 与已知 AP/LAN；钥匙写入、系统配对、后台与 CarPlay 认证分别设验证门槛。历史仅保存零散实测点；不移植 Android 连续统计、容量衍生或靠 SOC/SOH 补容量。

## 2. 实际入口和接线

以下代码路径均相对仓库根；行号是本次审计定位，后续变更时以函数名为准。

### 2.1 Android 的真实桥接请求

`app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ShellBridge.java` 暴露的是扁平 `@JavascriptInterface` 方法，不存在可直接照抄到当前 iOS Compose 的通用 `platform.request("ble.pair")` 契约。

| 请求标识 | 源码定位 | 当前语义 |
| --- | --- | --- |
| `beginInductiveSession(navigationId, vin, frame, mode)` | ShellBridge.java:1099；MainActivity.java:1636 | 模式只接受 `pair2` / `twin` / `debug`；先验证可信前台导航、账号/车辆回执和 epoch；debug另需一次入口许可 |
| `pollInductiveSession` / `inductiveSessionAction` / `cancelInductiveSession` | ShellBridge.java:1104–1115 | 按导航和 ticket 查询、动作、释放；接受动作不等于业务完成 |
| `openInductive(vin, frame, navigationId)` | ShellBridge.java:1198 | 打开原生感应连接入口 |
| `beginNearbyVehicle` / `cancelNearbyVehicle` / `requestNearbyPermission` | ShellBridge.java:1125–1137 | 当前车辆近场短扫/RSSI与显式权限；入队不等于发现 |
| `btDebugCommands` / `btDebugSend` / `btDebugFrames` / `btDebugClear` | ShellBridge.java:1221–1239 | 调试模式白名单，不能顺便给普通 UI 任意 HEX 写能力 |
| `beginAe4ControllerWrite` / `pollAe4ControllerWrite` / `cancelAe4ControllerWrite` | ShellBridge.java:1084–1095 | 独立控制器写入，不是感应钥匙注册 |
| `window.ZeehoCast.available/getStatus/getDiagnostics/pair/start/stop/requestProjection` | cast/ZeehoCastBridge.java:21–52 | Android 投屏桥，事件入口 `window.__zeehoCastEvent`，录屏 requestCode `0x5C01` |

上述缩写文件的完整目录均为 `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/`；`cast/` 为其子目录。旧 Java 注释提到 `IOSVehicleTools` 同名桥，但本次 `ios-shell/` 搜索未找到实现，不能以注释冒认接线已存在。

Android 原生 Compose 外设不经上述钥匙桥：`app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt:265` 的 `external_devices` 路由 → `CouiExternalDevicesPage` → `ExternalDeviceController.startScan/connect/disconnect/forget/retry`。`CouiExternalDeviceSession.kt:12–51` 捕获当前账号、车辆归属账号和各自 epoch；前台持有会话，后台释放 GATT，身份变化重建空会话。

### 2.2 iOS COUI 宿主

- `ios-shell/ZeehoCouiApp/ComposeView.swift:8–25`：`CarPlayHostController` 创建 Compose，并传 `IosSystemSurfaces.shared` 和 CarPlay presenter。
- `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt:23–24`：现有接口 `IosCarPlayDelegate.openCarPlay(dark: Boolean, colors: Map<String,String>)`；没有六族外设、钥匙或 Wi-Fi Direct 的通用接口。
- `ios-shell/CarPlay/Integration.swift:75–120`：`IosCarPlayPresenter.activate()` 绑定自动启动 coordinator；`openCarPlay` → 原生 `ReceiverViewController`，`dashboardHosted = true`、全屏导航。present guard要求 owner 有窗口且无其它 presented controller；这不是后台拉起授权。
- `app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehiclePages.kt:118`：设置入口仅说明可以打开现有宿主，不能据此标记 BLE/Wi-Fi 会话已连通。
- `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosAppPlatform.kt` 是基础平台能力实现；迁移通信须显式新增边界和状态回传，不能让 UI 自行造成功值。

## 3. BLE 协议不能混线

### 3.1 六族电池外设

依据 `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ExternalDeviceModels.kt:89–165` 与 `ExternalDeviceProtocol.kt:24–42`。短 UUID按 `0000XXXX-0000-1000-8000-00805F9B34FB` 扩展。顺序是服务 / 写入 / 通知：

| 家族 | 已有 GATT 候选 | 读取协议证据 |
| --- | --- | --- |
| ANT | `FFE0 / FFE1 / FFE1` | ExternalDeviceProtocol.kt:274–298，查询 `7E A1 01 00 00 F5 58 62 AA 55`；旧式/扩展字段仍有未验证语义，遵守现有拒绝边界 |
| JIKONG | `FFE0 / FFE1 / FFE1` | ExternalDeviceProtocol.kt:414–462，AA55 90EB 查询0x97版本，随后0x96状态；不能只凭名称或服务认已连 |
| JBD | `FF00 / FF02 / FF01`，或 `FFE0 / FFE1 / FFE1` | ExternalDeviceProtocol.kt:313–335，DD A5 只读03/04轮询，校验/帧尾保持原实现 |
| YANYANG | `FFE0 / FFE2 / FFE1`；`FEE9 / D44BC439-ABFD-45A2-B575-925416129600 / FEE1`；`FEE9 / 8EC90001-F315-4F60-9FB8-838830DAEA50 / 8EC90002-F315-4F60-9FB8-838830DAEA50`；`FFE0 / FFE1 / FFE1` | ExternalDeviceProtocol.kt:356–361，Modbus只读探测/轮询；依现有完整校验解码 |
| LANBAO | `FFE0 / FFE2 / FFE1` | ExternalDeviceProtocol.kt:118–167，用户匹配码参与读取；表1/表2不能互相覆盖实测数据 |
| LUXING | `FFE0 / FFE2 / FFE1` | ExternalDeviceProtocol.kt:170–200，Modbus读4000/4092/4152/4200；未知哨兵保留null |

YADI/MINGTANG/XINGHENG/ZHIBA/SHANCHONG/XIAOHA/UNKNOWN 目前 `supportsConnection=false`。名称、厂商ID和服务只提供候选，不是所有权或可用会话证据。`ExternalDeviceModels.kt:46–56` 要求本轮连接且近期真实发现；保存名称/MAC不造发现。`ExternalDeviceController.kt:424–427` 按字段15秒过期；null不更新、0是有效值，正放电负充电。

纯编解码接口可迁移：`initialFrames()` / `nextPollFrames()` / `onNotification(bytes)` / `reset()`。Models目前有 `java.util.Locale` / `MessageDigest`，需替换平台依赖后才是 commonMain，不能原文件直接放入 KMP 就宣称可编译。迁移时保留来源许可证。

### 3.2 iOS 既有 OBD 是另一种设备

`ios-shell/CarPlay/App/ZeehoOBDBleManager.swift:49–72`：I6328A BLE-485 透传，`FFE0 / 写FFE1 / 通知FFE2`，使用 `ZeehoCfStreamParser` 与 `ZeehoCfDecoder`。注意写/通知方向与六族常用组合不同。它的全局 `obdBoundUUID`/`obdBoundName` 存于 UserDefaults（:53–55），不能直接接到按账号/车辆隔离的新外设记忆槽。

该类可借鉴串行回调、快照和资源释放方式；不能复用其CF数据解码来读 ANT/JBD/JK，也不能用其连接状态代替车钥匙认证。

### 3.3 车钥匙与固定控制器命令也不同

`app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/InductiveKeyBleClient.java:45–49`：

- service：`0000B354-D6D8-C7EC-BDF0-EAB1BFC6BCBC`。
- write：`0000B356-D6D8-C7EC-BDF0-EAB1BFC6BCBC`。
- notify：`0000B357-D6D8-C7EC-BDF0-EAB1BFC6BCBC`。
- CCCD `2902`，HID `1812` 仅是标准服务发现事实，不等于 HID 业务已认证。

`InductiveKeyCodec.java:14–45、81–94` 和 `native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/InductiveKeyCodec.kt`：本批 BLE1 小控制帧为 `AB CD | command:u8 | length:u16LE | payload | sum8 | CF`，不是CRC；通知可分片粘包，有界解帧和校验必须保持。其它代际、较大载荷和部分opcode只见静态常量，不能扩成已验证实车协议。

`app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiControllerProtocol.java:8–24` 恰好也用 B354/B356，但载荷为固定13字节 `6A A5 00 70 57 45 77 76 65 6E <电压索引+1> <电流枚举> 39`。这是控制器设置，不能因UUID一样就套钥匙ABCD帧，更不能在移植只读BLE时顺带允许写入。

## 4. 车钥匙实际流程和 iOS 阻点

代码依据 `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/InductiveKeyManager.java:540–729`：

1. 先取得本轮车主核验和本车辆凭据、密钥材料；有效连接、enabled、显式用户动作与身份epoch均需满足。
2. `90 AUTH`：protobuf field1携64字节encryptValue；等待 `91 CHALLENGE`，解出field1。共享challenge函数计算应答后发 `92 RESPONSE`，只在 `93 AUTH_RESULT` 显式field1 result=0时确认应用层认证。
3. 用户要求2.0配对时，发 `119 BIND {device_id:8bytes}` → `F7` 空ACK；仅表示受理。
4. 若云端还非HID，发 `120 {broadcast_type=2}` → `F8`，须明确结果1；再走 Android `createBond()` 等待系统BOND_BONDED。云端broadcastType字符串`1`是现有HID分支判据，不能和wire枚举混成一个数。
5. 云端 `save` 登记2.0及本机稳定identity；受理仍不代表车端登记。request-only路径会在此停留requested。
6. `127 PAIR_QUERY {ble_type=role,device_id}` → `FF PairStatusResult`，必须role匹配、result合法：0已登记，1未登记，2同步失败。系统bond/云save/F7不能替代它；登记确认也不是近身物理解锁证据。
7. `124 PERIOD` → `FC` 后的 `FD` 是周期遥测；`114 VIRTUAL` / `F2` / `F3` 的仪表流是独立开关。不能因收到任一帧宣称所有功能启用。

只实现 wantedGeneration=2；代码中的 BLE2/3.0 常量、云API支持字段或界面名称不是代际协议已完成证据。

云请求白名单见 `app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/InductiveKeyCloud.java:37–41、125–168`：

| 标识 | 方法与路径 |
| --- | --- |
| HOME | GET `/v1.0/app/cfmotoserverapp/vehicleHomePageV2/{vin}` |
| SETTINGS | GET `/v1.0/app/cfmotoserverapp/vehicleSet/vehicleSetInfo/{vin}` |
| SETTING | POST `/v1.0/app/cfmotoserverapp/app/inductiveUnlock/airLock/setting` |
| SAVE | POST `/v1.0/app/cfmotoserverapp/app/inductiveUnlock/airLock/save` |

POST字段 `inductiveUnlockType/openStatus/uniqueIdentify/vinNo`；签名和Bearer使用车辆归属账号，保持原始请求体签名一致；encryptInfo/密钥/identity不进入日志或UI。本文不复制任何真实凭据或实车标识。

iOS可使用CoreBluetooth连接/读写/通知，但公开接口没有 Android `createBond()`、bond枚举或任意设置PIN的等价能力。系统是否显示安全配对取决于外设安全要求和系统行为，不能发一个自创“pair”API假装配对成功。用只读安全特征触发系统协商也须先取得对端真实特征/权限证据；禁止猜测写入去触发配对。iOS无法按云端MAC直接 `getRemoteDevice`；系统给的是CBPeer UUID，需要新鲜扫描、用户选择及协议内可验证身份，不能仅靠同名匹配车辆。

## 5. Wi-Fi / P2P / PXC 的平台报文差异

### 5.1 Android现状

`app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/CastProfile.java:32–43、131–164`：二维码version=1，action/mode=`9`；参数有 modelid/model_id/modelId/channel、ssid、pwd/password、mac/p2pmac/p2p_mac、sn/serial。MAC是车机P2P目标，不是iOS BLE UUID。

`app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/CastP2pLink.java:552–567、584–637、659–708`：先用WifiP2pManager，WPS PBC、groupOwnerIntent=0，请求车机做GO；onSuccess只表示接受，之后核实groupFormed、目标组和实际IPv4。另支持已连普通Wi-Fi的LAN路线。探测socket绑定目标Wi-Fi/P2P，避免误走默认蜂窝。先开所有反连端口，再连车机10930。

`app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/CastWire.java:30–39、91–122`：10920数据、10921媒体、10922控制；探针 `0x70000010` → `0x70000011` 且JSON `status:true`；16字节控制头、小端、length XOR type；媒体8字节头；112启动→113 ACK，114拉帧。`CastP2pLink.java:90` 的平台报文为 `phoneType:"Android", packageName:<应用包名>`。

### 5.2 iOS现有实现是真正不同的分支

`ios-shell/CarPlay/App/ZeehoConnection.swift:46–51、87–119`：

| 字段/通道 | Android实现 | iOS实现 |
| --- | --- | --- |
| 10930探针phoneType | `Android` | `iOS` |
| packageName | Android context.packageName | `ZeehoPhoneInfo.package` |
| 控制反连 | 10922 | 10922 |
| 媒体/辅助反连 | 10921 | 10711 |
| 视频/数据反连 | 10920 | 10710 |

不能把Android端口和phoneType复制进iOS来制造兼容。iOS先绑定localIP上的三个监听，再公告并等待签名HUID、video、mediaStarted、reverseControl齐备（:141–154）。这只证明代码存在，尚需目标固件认可该分支。

发现一个应优先复核的接收边界：`ios-shell/CarPlay/App/ZeehoConnection.swift:128–139` 当前仅在JSON明确 `status=false` 时拒绝，缺status或部分非JSON响应会继续协商；Android要求明确true。应在下一批用真实已脱敏回包证据定义接受格式，未知必须保留unverified/unsupported，不能由宽容解析转为“对端确认”。本文未改源码。

### 5.3 加热点不是Wi-Fi Direct

`ios-shell/CarPlay/App/WiFiPresetStore.swift:82–143` 支持标准WIFI码及URL查询，只校验Wi-Fi信息；action被保存而不是严格证明Android version1/mode9完整profile。`ReceiverViewController.swift:1550–1563` 用已知SSID/密码生成NEHotspotConfiguration，`joinOnce=false`；后续fetchCurrent和实际TCP协商才是连接证据。

只有车机提供普通基础设施AP，或P2P GO确实开放允许iPhone以legacy client加入，才可试此路线。二维码有SSID/密码不证明legacy模式存在；需实车观察AP可见性、认证、路由、平台报文接受与反向端口。纯WifiP2pManager发现/PBC流程不能用iOS公开API等价移植。

## 6. Apple 官方能力、版本与签名要求

以下均已联网抓取官方正文；当前API的最低版本来自对应官方DocC JSON metadata.platforms。项目最低iOS15；现有CarPlay接收入口iOS16 availability检查。没有因为引入现成BLE/Network/Hotspot API而必须提高最低版本的证据；新能力必须单独availability guard。

| 能力/API | 最低版本与约束 | 官方资料 |
| --- | --- | --- |
| CBCentralManager | iOS5；先poweredOn，检查授权；设备身份是系统分配UUID而非公开MAC | [CBCentralManager](https://developer.apple.com/documentation/corebluetooth/cbcentralmanager)、[CBPeer.identifier](https://developer.apple.com/documentation/corebluetooth/cbpeer/identifier) |
| CoreBluetooth后台 | bluetooth-central仅支持特定事件唤醒；后台重复发现合并、扫描变慢，任务须尽快结束，不能永久运行或保证用户强退后复活 | [Core Bluetooth Background Processing](https://developer.apple.com/library/archive/documentation/NetworkingInternetWeb/Conceptual/CoreBluetooth_concepts/CoreBluetoothBackgroundProcessingForIOSApps/PerformingTasksWhileYourAppIsInTheBackground.html) |
| BLE分片 | 用maximumWriteValueLength(for:)按写类型查询；有响应写与无响应流控分别处理，不复制Android requestMtu/CCCD原始写序列 | [maximumWriteValueLength](https://developer.apple.com/documentation/corebluetooth/cbperipheral/maximumwritevaluelength(for:)) |
| NEHotspotConfiguration | iOS11；Xcode启用Hotspot Configuration，签名profile与entitlements须匹配；系统询问用户后应用已知网络配置 | [NEHotspotConfiguration](https://developer.apple.com/documentation/networkextension/nehotspotconfiguration)、[Hotspot entitlement](https://developer.apple.com/documentation/bundleresources/entitlements/com.apple.developer.networking.hotspotconfiguration) |
| apply | 成功只表示Wi-Fi层配置已应用，不保证加入或TCP/IP就绪；连接应等待可达性，拒绝需如实回传 | [apply](https://developer.apple.com/documentation/networkextension/nehotspotconfigurationmanager/apply(_:completionhandler:)) |
| joinOnce | true在后台超过15秒、睡眠、崩溃/退出等条件下移除；false不等于后台永久联网授权 | [joinOnce](https://developer.apple.com/documentation/networkextension/nehotspotconfiguration/joinonce) |
| 当前SSID | fetchCurrent iOS14；wifi-info entitlement外，还需精确定位授权、本App配置当前网络、有效VPN或DNS配置之一；nil不等于Wi-Fi关闭 | [fetchCurrent](https://developer.apple.com/documentation/networkextension/nehotspotnetwork/fetchcurrent(completionhandler:)) |
| Network/NWConnection | iOS12；真实状态ready/failed/waiting与超时，TCP/IP和服务可用性需独立确认 | [NWConnection](https://developer.apple.com/documentation/network/nwconnection) |
| 本地网络隐私 | iOS14；用途说明；Bonjour声明具体服务类型；多播/广播另需签名multicast entitlement；后台首次未决定会拒绝而不弹窗；模拟器不支持此隐私验证 | [TN3179](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy) |
| Wi-Fi能力边界 | 无通用Wi-Fi扫描/配置API；Apple P2P仅Apple设备；HotspotHelper不能拿来做外设集成 | [TN3111](https://developer.apple.com/documentation/technotes/tn3111-ios-wifi-api-overview) |
| Wi-Fi Aware/NAN | iOS26、iPhone12+；需WiFiAware支持的对端、com.apple.developer.wifi-aware与服务声明，独立新方案，非现有Wi-Fi Direct自动兼容 | [Wi-Fi Aware](https://developer.apple.com/documentation/wifiaware)、[TN3111](https://developer.apple.com/documentation/technotes/tn3111-ios-wifi-api-overview) |
| CarPlay | 官方CarPlay App面向支持类别/模板与申请entitlement；车机端CarPlay/Ultra/car keys另属MFi集成 | [CarPlay](https://developer.apple.com/carplay/) |

availability复核URL：`https://developer.apple.com/tutorials/data/documentation/corebluetooth/cbcentralmanager.json`、`https://developer.apple.com/tutorials/data/documentation/networkextension/nehotspotconfiguration.json`、`https://developer.apple.com/tutorials/data/documentation/network/nwconnection.json`。官方文档可在URL末尾加 `.md` 抓取正文，不能只读JavaScript空壳标题就称验证。

### 6.1 当前仓库权限和签名状态

- `ios-shell/ZeehoCouiApp/Info.plist:20–26` 已有NSLocalNetworkUsageDescription、NSBluetoothAlwaysUsageDescription、相机/前台定位/麦克风/语音用途，UIBackgroundModes含bluetooth-central与audio。声明本身不等于用户授权；audio不能作为任意业务保活借口。
- `ios-shell/Entitlements/App.entitlements:5–8` 已声明HotspotConfiguration、wifi-info、App Group与Keychain group。本次未取得Apple Developer账号、签名后的应用与provisioning profile，不能宣称capability已签名可用。
- 未见NSBonjourServices或multicast entitlement。当前定向TCP不能据此认定缺陷；只有实际引入Bonjour/组播后才按真实服务加入、配置和验签，不能随意扩权。
- `ios-shell/CarPlay/App/VehicleBluetoothAutoStart.swift:421–435` 创建restoration central且扫全部service；后台发现受系统约束，未指定服务的扫描不能当可靠后台唤醒路径。经典蓝牙名单源于AVAudioSession当前音频路由（:389），不是任意附近设备扫描或配对管理API。
- `ios-shell/ZeehoCouiApp/Info.plist:18` 注册 `zeehocoui`；旧接收端文字中的 `zynpgjh://start` 不能当当前URL scheme已接通。
- `ios-shell/README.md` 当前权限说明称未加入蓝牙/局域网等权限，与上面实际plist不一致；维护时应修正文档，不应照旧README反向删除必需声明。本次只在本文记录。

## 7. CarPlay 接收路径与不可外推的成功

`ios-shell/CarPlay/App/ReceiverViewController.swift:1853–1891` 加载AccessoryIdentity，缺失则无真实会话身份。真实路径到 `NativeReceiver.start` 与 `sameDevice.start`（:2177–2179），含iAP2/MFi与RTSP；`ios-shell/CarPlay/Sources/TDSCarKitCore/MFiSAP.swift:11–27` 需证书链和签名能力。这与官方CarPlay App模板界面不是同一个接口边界，也不因仓库可编译就获得平台资格；下一批仅验证已有接线，不加入、生成或分发身份材料。

`ios-shell/CarPlay/App/NativeReceiver.swift:145–152` 和 `ReceiverViewController.swift:1971–2029` 的LANSimulator明确跳过BLE、Wi-Fi绑定、MFi、iAP2/CarPlay，只测试本地画面输出。测试结果必须标记模拟器/合成端，不能成为实车通过或认证通过依据。

`ios-shell/CarPlay/App/ZeehoWiFiOTAInterface.swift:6` 明确 OTA、LinkPhone壁纸10950、投屏通道分离；Receiver:3419说明实车OTA默认关闭。这些端口不能互借，预留接口不能显示“升级已完成”。

## 8. 下一批可实施路径与接口提议

以下是待实施设计，不是当前已存在API。变更应另分批授权范围内实施；本次未写源码。

### A. 先收敛共同状态和只读协议

建议在 `native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/` 新增外设只读模型/协议，不迁Android生命周期和存储。现有 `SharedProtocol.kt:104–139` 已有Swift可用同步门面：`encodeFrameHex(command,payloadHex)`、`feedFramesJSON(fragmentHex,at)`、`decodeTelemetryJSON(frameHex,at)`、`clearStream()`、`challengeResponseHex(cipherHex,keyText)`；其输出含 `protocolVerified=false`，必须保留。`SharedTransport.kt:214+` 是HTTP事务执行器，不是BLE/P2P/socket管理器。

建议契约：

```kotlin
// 提议；以真实扫描句柄选择，禁止UI传MAC或任意HEX。
interface IosExternalDevicesDelegate {
    fun beginScan(scopeJSON: String): String
    fun connect(scopeJSON: String, discoveryId: String, family: String): String
    fun snapshot(scopeJSON: String): String
    fun stop(scopeJSON: String)
}
```

在 `app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt` 显式注入，Swift新controller经专用串行队列管理CBPeripheral。scope需固定当前账号、owner账号、车辆和epoch；真实凭据不出原生层。状态至少区分unsupported/unauthorized/poweredOff/scanning/connecting/discovering/subscribing/waitingData/connected/stale/failed；收到合法帧才更新相应字段。新鲜安装不创建默认设备，不初始化自动扫描/配对。

### B. 前台外设最小闭环

先选择一个已有完整只读协议族，按扫描→显式选择→校验service/characteristic属性→setNotifyValue→didUpdateNotificationState确认→初始只读帧→校验完整通知→显示带时间戳实测读数。分片以maximumWriteValueLength为准，写类型正确、有响应写串行，无响应写有流控；失败不自动升级到任意特征或写配置命令。切账号/车辆、撤权、后台或取消时使旧回调失效并清理。随后按族追加真实设备验收，未支持族保留识别候选。

### C. 已知AP/LAN与平台报文核验

建议独立 `IosLocalNetworkDelegate.applyKnownNetwork(profileJSON)` / `probeSelectedEndpoint(scopeJSON)` / `cancel(ticket)`。JSON只接受已验证字段，用户显式确认后调用系统加入。持久化、热点配置受理、SSID观测、IP可用、探针接受、三个反连、媒体启动分别记录。优先修复当前未知探针继续协商的边界；保留phoneType=iOS和10710/10711/10922，失败报告不回显密码/二维码/原始网络标识。NWConnection用于新的定向TCP层可以等待可达性；改既有BSD socket不能一并重写整个投屏协议。

如对端只有Wi-Fi Direct PBC而无可加入AP，就报告 `unsupported_transport` 并保留手动说明，不伪造“已连接”。Wi-Fi Aware只在厂商确认固件协议/证书与新机型约束后另立方案，不能提高最低版本后宣称旧车机兼容。

### D. 车钥匙先前台只读认证，再讨论写入

先完成iOS设备识别映射、正确GATT属性、共享challenge和超时/取消；仅凭真实90/91/92/93证据报告应用层认证。稳定本机ID放Keychain，按车辆/账号作用域，不能用iPhone MAC或随机每次变化ID代替。用户系统配对状态保持unknown，协议登记状态与云登记分开。只有厂商或真机证明iOS HID安全交互可达且不依赖Android私有bond后，再加独立显式注册确认；不提前实现“一键近身开锁成功”。

### E. 后台与系统表面

CoreBluetooth restoration只恢复系统提供的真实对象/待处理事件。通知提示用户回前台与UIKit自动展示需分别描述；不能拿audio后台模式当通用保活。Widget/ActivityKit/AppIntents消费有时间戳快照或明确用户动作，不由表面刷新自动发BLE配对/车控，也不导入Android连续统计或容量衍生逻辑。

## 9. 验证清单与本次结果

后续静态/单元验证：纯协议同一脱敏fixture覆盖分片、粘包、校验错、未知字段、无响应、合法0与null；跨平台输出一致；账号/owner/车辆epoch切换、延迟回调、取消不自动补发写入；热点apply结果与业务ready分离；平台phoneType和端口明确断言；未知probe不得确认为真。不得把测试fixture放进标准数据路径。

Xcode/macOS验证：iOS15基础宿主及iOS16接收页编译；签名后核对entitlements和profile能力一致；SSID条件、蓝牙/本地网络首次允许及拒绝、撤权、蓝牙关闭、无IP、无AP、后台/睡眠/系统终止与恢复分别测。必须用真iPhone验证隐私弹窗；模拟器不能替代。

实车验收：先记录目标型号/固件与用户选定设备的脱敏关联，再验证AP是否可被普通客户端加入、phoneType=iOS是否接受、iOS端口是否反连、媒体/钥匙各阶段回执、断开/重连和切车不串会话。没有这些证据的能力标记未验证，不能宣传完整通信适配。

本次已完成：只读入口/调用链/报文审计；联网fetch上述Apple正文与API可用性；写本文并回读；检查工作树和文档diff。未执行车控或发送实车请求；未修改源码、版本、签名或发布配置；未提交、推送或发布。现有其他代理未提交改动原样保留。
