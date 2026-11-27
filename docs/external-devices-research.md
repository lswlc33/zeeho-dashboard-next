# 外部设备只读协议与证据

本次外设实现参考本机 **麻衣 BMS**，工程为 `ant_bms_open`，包名为 `io.github.lswlc33.maibms`，不是同名联网服务。参考目录位于面板工作区的相邻项目；研究只读取其源码，没有修改、执行其中业务或移植账号、签名、设备身份、配对预设和控制命令。

## 来源与许可

参考根目录：`E:/AI_Program/ant_bms_open`（本机资料位置，不是应用运行依赖）。其 [LICENSE](<E:/AI_Program/ant_bms_open/LICENSE>) 为 MIT，Copyright (c) 2026 lswlc33。当前 [协议适配](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ExternalDeviceProtocol.kt>) 和 [模型/家族提示](<../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ExternalDeviceModels.kt>) 文件头保留完整版权与许可。全文已随 APK 纳入 `app-shell/webnext/src/main/assets/third-party-notices/maibms-MIT.txt`。本次没有新增运行时依赖；适配代码编译进应用。

参考工程的 [多品牌接入资料](<E:/AI_Program/ant_bms_open/docs/17-多品牌生态适配.md>) 明确区分格式事实与第三方源码：没有 LICENSE 或受 PolyForm 限制的实现不可直接复制。本次适配来源为该 MIT 工程已独立实现的只读布局，不把它引用的所有项目视为同一许可，也不移植原厂 App、固件、升级器或控制接口。

证据文件均在 `composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/` 下：

| 事实 | 参考文件与位置 |
| --- | --- |
| 名称、家族与控制器排除 | [DeviceFamily.kt:29](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/transport/DeviceFamily.kt#L29>)、[名称补充规则:79](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/transport/DeviceFamily.kt#L79>) |
| 服务提示不能独自证明品牌 | [BoardBle.kt:19](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/transport/BoardBle.kt#L19>) |
| GATT 优先通道 | [BmsTransport.kt:41](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/transport/BmsTransport.kt#L41>) |
| 蚂蚁 CRC 与实时布局 | [Frame.kt:33](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/Frame.kt#L33>)、[RealtimeDecoder.kt:51](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/RealtimeDecoder.kt#L51>) |
| 蓝宝帧验证、字段、私有 CRC | [LanBaoProtocol.kt:103](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/meter/LanBaoProtocol.kt#L103>)、[CRC:228](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/meter/LanBaoProtocol.kt#L228>) |
| 陆行接收长度、实时字段 | [LuXingProtocol.kt:42](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/meter/LuXingProtocol.kt#L42>)、[实时字段:100](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/meter/LuXingProtocol.kt#L100>) |
| 嘉佰达基本/单体读取 | [JbdProtocol.kt:321](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/board/JbdProtocol.kt#L321>) |
| 彦阳 B 代魔数、比例、状态 | [YanYangProtocol.kt:459](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/board/YanYangProtocol.kt#L459>) |
| 极空版本与布局判定 | [JikongProtocol.kt:109](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/board/JikongProtocol.kt#L109>)、[JK04限制:221](<E:/AI_Program/ant_bms_open/composeApp/src/commonMain/kotlin/io/github/lswlc33/maibms/protocol/board/JikongProtocol.kt#L221>) |

## 本次范围

| 家族 | 可连接读取范围 | 限制 |
| --- | --- | --- |
| 蚂蚁 ANT | 实时电压、电流、功率、压差、温度、充放电态 | 主地址 A1、实时 11 段；不接蓝屏、充电机、控制/参数写入通道 |
| 蓝宝 LANBAO | 表 1 六项实测；每五拍读表 2 资料 | 仅在匹配码经用户确认并加密保存后生成请求；缺失/非法不发送；不移植工厂密码表；表 2 不生成实时度量 |
| 陆行 LUXING | 108 字节实时块六项；轮询其他已确认只读资料块 | 接收端新增标准 Modbus CRC 验证；178/90/96 字节块不冒充电量计实测值 |
| 彦阳 YANYANG | 只支持魔数 0x4D444253 的 B 代；基础块 V/I/P，状态块压差/温度/状态 | 先尝试地址 1，再用地址 0 的既有只读发现命令；旧 A、C 未移植；HB/O2 等未确认热敏子型隐藏温度 |
| 嘉佰达 JBD | 经典 DD 的 03 基本量与 04 单体压差 | 不做密码/root/工厂模式；需要额外认证才开放标准读取的模块不支持 |
| 极空 JIKONG | JK02 24S/32S；设备信息验证后判定实时布局 | JK04 均衡板仅总压（有效单体之和）与压差，电流/功率/温度/充放电态保持未知 |
| 亚迪、明唐、星恒星蓝、智霸、闪充、小哈 | 名称/候选提示 | 没有满足本次六项可靠读取的证据，工厂返回 null，不发帧；小哈 SOC 广播也不等于 GATT 可读 |
| UNKNOWN | 显示未知候选 | 不回退蚂蚁，不探测控制协议 |

名称仅用于候选提示。BLUEBABE/BLUE/LB 属蓝宝，EM2APP 属陆行；CJ01 是同厂控制器，应排除。FFE0 共用，Nordic UART 也共用，不单靠这些 UUID 断言家族。FF00 可提示 JBD，FEE9 可提示彦阳，FFE0 加厂家号 0x0B65/0x4B4A 可提示极空。实际连接仍以用户选择、当前 GATT 实例的属性与校验正确的有效响应为准。

## GATT 与请求

短 UUID 统一扩展为 `0000XXXX-0000-1000-8000-00805F9B34FB`。每个三元组为 服务 / 写入 / 通知；仅使用当前连接发现的实例。

| 家族 | 优先通道 |
| --- | --- |
| ANT / JK | FFE0 / FFE1 / FFE1 |
| 蓝宝 / 陆行 | FFE0 / FFE2 / FFE1 |
| JBD | FF00 / FF02 / FF01；再 FFE0 / FFE1 / FFE1 |
| 彦阳 | FFE0 / FFE2 / FFE1；再 FEE9 / D44BC439-ABFD-45A2-B575-925416129600 / FEE1；再 FEE9 / 8EC90001-F315-4F60-9FB8-838830DAEA50 / 8EC90002-F315-4F60-9FB8-838830DAEA50；再 FFE0 / FFE1 / FFE1 |

CCCD 为 2902，通知写 0100、指示写 0200，选择须看该特征的 notify/indicate 属性。GATT 或 CCCD 成功只表示传输就绪，不能显示读数已连接。

允许请求只有：ANT 的实时 01；蓝宝的 15 读表；陆行 FC03 4000/89、4092/54、4200/45、4152/48；彦阳 FC03 0/1、1/79、80/80；JBD A5 的 03/04；JK 的 97 信息/96 实时。最长 20 字节，可在默认 MTU 23 内写入；轮询必须串行，不能共用车控队列或插入未确认认证命令。

## 数据契约与校验

`ExternalReading` 是**本帧测得的更新量**，不是缓存快照。null 表示本帧没有可刷新的值，不能把它转成 0 或静置。0.000 V 的压差为有效值。每项更新时间由会话独立维护；断开、过期或新连接须清除旧显示/旧解析状态。JBD 04 仅发压差，不能刷新之前 03 的 V/I/P/温度；彦阳状态块也不回填基础块的 V/I/P。信息块、地址发现、协议版本块不生成虚假实时响应。

单位为 V、A、W、V、℃。电流和功率统一为放电正/充电负；蓝宝和陆行对原始符号取反。JBD/JK02/彦阳功率来自本帧同时测得的 V×I；ANT/电量计使用各自实测功率字段。温度取当前帧有效探头的最高温，不把缺失探头的 -40 或哨兵值当真实温度。JK04 总压特别注明来自单体之和。

充放态：ANT 按状态码（2充、4放、1/3静置，故障/未知不猜）；蓝宝/陆行电流死区 ±0.3 A，JBD ±0.01 A，JK02 ±0.05 A；彦阳状态字 1充/2放/0静置，基础块可由本帧电流给出态。彦阳有已确认状态时按状态规范电流方向，符合参考工程对合成夹具符号冲突的保守处理。

接收流有固定上限，支持任意分片、连续多帧、噪声、伪长帧后的完整帧重同步。ANT 每段 Modbus CRC 校验独立；本次仅消费带头的实时第一段，组合尾段不当实时数据。蓝宝只接受完整 130/153 字节、FA50/15/E5 与私有反射 CRC（init FFFF，poly C328，存储大端）都成立的帧；实际验证长度决定表号，不信任回显表号。陆行/彦阳 Modbus CRC 低字节在前；JBD 状态+长度+数据的二补和大端；JK 固定 300 字节响应最后一字节为和校验。

## 本地验证与待验范围

在仓库根运行 `node test/coui-external-protocol-test.mjs`，直接使用本机缓存 Kotlin 2.4.20 编译实际协议文件并执行 [合成帧契约](<../test/coui-external-protocol-contract.kt>)，不运行 Gradle、不使用真实设备或账号。断言包含家族误识别边界、只读请求白名单、请求长度/校验、任意字节分片、多帧与伪长帧恢复、接收 CRC/和校验拒绝、符号、零值、缺失字段、重置与逐帧新鲜度。

这证明纯算法与合成协议契约，不代表蓝牙扫描、权限、厂商模块互通、真实设备传感器精度或持续重连已实测。仍需各族实物逐一验证，并特别核对陆行接收 CRC、新旧彦阳模块地址发现及各版本 JK 布局。APK 构建和 Android/UI 验证由集成任务记录。
