# 连接外部设备验证记录

日期：2026-11-27。验证对象为当前工作区源码；不是产物发布或实物兼容性认证。没有升号、提交、推送、发布或向真实手机安装。

## 已完成

- 标准 `:webnext:assembleDebug :webnext:assembleRelease` 成功，Release 完成 R8 与 lintVital；产物为 unsigned，仅编译验证。包名保持 `io.github.lswlc33.zeehocoui`，版本保持本轮开始时的 0.2.7 / 10。
- `node test/coui-external-protocol-test.mjs`：184 项合成协议断言通过。覆盖实际生产模型/解码文件、六族只读请求、分包/粘包/噪声/伪长帧重同步、CRC/和校验、单位与符号、逐帧字段新鲜度。
- `node test/coui-vehicle-settings-contract.mjs`：111 项断言通过。
- `node test/coui-widget-nearby-contract.mjs`：46 项生产投影/BLE 断言与 67 项附近设备权限、生命周期、身份、TTL 断言通过。
- `node test/coui-auth-performance-contract.mjs`：17 个合成场景 / 61 项身份验证断言及刷新、取消、总时限回归通过。编译时对既有 Triple 结果解构只补足被忽略的中间项，未改请求语义。
- `node test/external-device-ui/check-static.mjs`：9 组静态隔离检查通过；双语、独立包名、源集隔离、无 BLE/定位能力、匹配码不进 savedstate。
- 隔离 Android 运行已通过六项会话断言：初始空态、选择性过期、断连清掉六项与时间戳、断连后再次过期不恢复 stale、手断后环境/前台变化不自行连接（未授权环境）、重复 close。

## 最终标准安装包

最终源码（包括停车位置之后的卡片排序）已重新执行标准 Debug / Release 任务：`BUILD SUCCESSFUL in 6m 2s`，92 个任务全部执行，Release 包含 R8 与 lintVital。因默认生成目录在一次重建中出现既有页面 dex 缺失，最终运行使用仅重定向输出的本机 init 脚本及独立项目缓存，未更改源集、应用 ID、依赖或正式权限。产物保留在 `app-shell/build/external-device-standard-final/webnext/outputs/apk/`。

| 产物 | 字节 | SHA-256 |
| --- | ---: | --- |
| Debug | 21123431 | `262e89bc6c9b249d58c03300d0fb9ea39be9255e4a1983fcffca06f5402c7938` |
| Release unsigned | 4349266 | `4d10b3504efda8d5ce3d7f9c8928ebc530f0c1ca65a630f85c5decf459f7f2af` |

两包 aapt2 均确认 `io.github.lswlc33.zeehocoui`、0.2.7 / 10、正式入口 CouiMainActivity；DEX 外设探针类标记未检出，maibms MIT 许可已随包保留。该标记检查结合源集静态检查使用，不是完整 SBOM 或签名发布验收。Release 未签名，仅用于编译/R8 验证。

## Android 界面取证

隔离包 `io.github.lswlc33.zeehocoui.externalprobe`，仅安装到模拟器。最终完整矩阵在本任务专用的只读 `emulator-5582` 执行，取证后已关闭该实例；未关闭其他会话的模拟器。使用独立平台 Application，移除蓝牙/定位权限，不授予权限、不改系统主题/字体、不访问正式应用数据。`empty` 通过真实 remember/lifecycle 工厂展示空态；`preview` 使用正式共享六项卡与明确标注的合成值；`devices` 使用从不进入前台连接态的控制器与非法地址合成列表。

最终运行 `external-20261127-f`：`passed=true`，17 项运行断言通过，12 张截图的 SHA-256 全部与运行记录一致。矩阵覆盖浅色 1.0 字体、深色 1.3 字体，以及真实空态、六项共享卡合成值、合成设备列表、家族确认弹层及系统返回；取消弹层后未写入记住设备。证据保留在本机工作区的 `_work/coui-external-20261127-f/`，包括结果、路由记录、截图与可访问节点。

探针早期运行曾遇到节点就绪/滚动末端的更新等待，以及 UiAutomation 注册冲突；另有一次模拟器启动 ANR。已补充有界等待、独立模拟器与独立构建输出，最终完整矩阵在编译空闲时通过。未因这些探针问题修改生产页面，也不以 adb 退出码代替测试通过结果。

最终接线复核：爱车外设卡紧接“停车位置 / 骑行数据”并排区域，在“最近充电”之前；车辆设置的“智能外设”包含本地入口，未登录/未选车时也可从车辆设置进入。

## 未验证边界

- 没有连接任何实物电量计、计量器或 BMS；不把合成协议断言、模拟器画面或 GATT 成功等同于硬件互通。
- 真实扫描、实际家族提示、CCCD/通知、厂商不同固件和匹配码、真实持续回包、Android Keystore 跨进程恢复、蓝牙断开重连及 OEM 电源策略仍需实物逐族联调。
- 重连限定应用前台；离开本页停止扫描，应用退后台关闭外设 GATT，返回前台按记住的设备重新连接。未实现或宣称后台常驻连接。
- JK04 均衡板仅有有效单体总压/压差；其余缺失项保持未知。其他只识别家族不发送未验证协议。

研究依据与支持矩阵见 [协议研究](<external-devices-research.md>)，页面与交互约定见 [页面设计](<external-devices-design.md>)。
