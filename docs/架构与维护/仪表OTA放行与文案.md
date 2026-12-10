# 仪表 OTA 放行、文案与设置口径

长期有效的维护说明：仪表 OTA（手机 OTA 与离线整包刷写）的车型放行表、界面文案口径、刷写行为与对应回归入口。
**最后按实现核对：2026-12-09**（源码层与离线契约；未做真实仪表刷写）。

## 代码分层

| 位置 | 职责 |
| --- | --- |
| `webnext/.../MeterOtaPolicy.kt` | 纯策略：放行表、`modelAllowed` / `available` / `ae5iOnly`；型号归一化复用 `meterVehicleModel`，不依赖 Compose 与 Android |
| `webnext/.../CouiAe5iMeterControls.kt` | 页面判据薄封装：`meterOtaVehicle` = OTA 放行，`ae5iMeterVehicle` = AE5i 专属仪表控制（显示与自定义按键） |
| `webnext/.../CouiMeterOtaPage.kt` | OTA 推送页：选包、连接仪表、离线整包刷写、手机 OTA |
| `webnext/.../CouiFirmwareCheckPage.kt` | 固件入口页：只检查更新；顶栏「本机 OTA 推送」（fwc_advanced）仍作为 `ota_push` 入口保留，不再有设置页 |
| `webnext/.../CouiDashboard.kt` | 路由 `ota`（检查更新）与 `ota_push`（本页）；`ota_settings` 已删除 |
| `webnext/src/main/res/values{,-en}/strings_coui_meter_ota.xml` | 本页全部文案（中英键集必须一致） |
| `webnext/src/main/res/values{,-en}/strings_coui_firmware_check.xml` | 固件检查页文案 |

## 车型放行（2026-12-09 起）

- 型号取自官方 `vehicleType`：同 VIN 时优先 `vehicle_home`，否则用 `CouiVehicle.raw`；由 `CouiAe5iMeterControls.meterVehicleModel` 去掉全部空白并转大写后**精确匹配**，不按前缀猜系列。
- 放行（手机 OTA 与离线整包刷写共用同一判断）：
  - `AE5I`；
  - AE4 非黑白屏（TFT）配置：`AE4PROMY25`、`AE4MAXMY25`、`AE4PRO2`、`AE4PRO2+`、`AE4MAX2`、`AE4MAX2+`、`AE4SE+升级版`、`AE4IPRO+`。
- 保持不放行：`AE4`/`AE4旧款`、`AE4MY25`、`AE4SE+旧款`（LCD 黑白屏）以及其它非 AE5i 车型；AE3 系列有自己的仪表包页面（`CouiAe3MeterPackagePage`），不在本页放行表内；演示车辆与共享车辆一律不放行。
- AE5i 专属的仪表显示与自定义按键控制**不随本次放开**，仍只对 `AE5I` 生效。
- 依据 2026-11-12 官方屏幕资料表（机型 → TFT/LCD）。新增同平台配置时，在 `MeterOtaPolicy.OTA_MODELS` 追加一条精确型号，并同步扩展 `test/MeterOtaPolicyContract.kt` 的用例。

## 文案口径（2026-12-09）

- 危险功能横幅只写**方法与注意事项**：进入仪表升级模式（先按住 DOWN，再按住 SET/Enter 约 10 秒，直到屏幕显示 OTA Update；反序进入 BT960）、连接方式、电量/充电/Ready 条件、不可逆、包来源。
- 不再出现：限定机型平台（Gemini）、具体固件版本（SW.x.xx.xx）、离线升级端口号（10086/10950）与「仅支持 xxx 平台」一类表述。
- 按钮文案：离线整包刷写显示「离线整包刷写（默认使用这个）」；手机 OTA 显示「手机 OTA（原厂包）」。
- 固件检查页只保留一句「检查当前车辆的仪表固件是否有可用更新。」，不再复述离线升级步骤与端口等待。

## 刷写行为

- 固定「传完触发刷写」：`push()` 的 `flash` 为 `true`；`MeterPushSettings`（`coui_meter_push` 偏好）与「仅推包 / 传完刷写」开关、其设置页、顶栏齿轮入口、`ota_settings` 路由全部删除。
- 仍然保留一次不可逆确认框（`cmota_confirm_flash`），点按钮先确认再传输；这是对刷写的唯一人工确认，不要因为「默认刷写」而删除。
- 传输完成后的结果文案仍由 `cmota_done_flash` / `cmota_done_fail` 给出；`cmota_done_push`（未触发刷写）在固定刷写后不可达，保留作防御分支。

## 整包尺寸判定（2026-12-10 起）

- AE4 与 AE5 是同一平台、逻辑一致，不同版本或不同人编译出的整包字节数会有差异，**不再按唯一字节数放行**。
- `MeterPackVerify.MIN_PACK_BYTES = 80 MiB`：低于此值视为截断、拼接或半包，直接拒绝。
- `KNOWN_PACK_PROFILES` 改为**互不重叠的区间**：`80 MiB–135 MiB` 覆盖 AE4/AE5 平台整包，`135 MiB+1–143 MiB` 覆盖 AE7 较大档；命中任一区间即通过尺寸判定，真正的完整性由分区表 / 脚本 / payload 结构检查判定。
- 手机 OTA 与离线整包刷写都只调用 `profileForSize(...) != null`，型号判断走 `MeterOtaPolicy`；AE3 走自己的 `Ae3MeterPackage` 校验，不含 80 MiB 下界。
- 超出全部区间时错误信息会区分「低于下界（截断/拼接）」与「高于上界（别的平台或未确认的新版本）」。

## 已知边界

- 区间上界（135 / 143 MiB）目前是按两份实测包外推的保守值；出现更大或更小的合法整包时按上面的注释补区间，不要恢复成唯一字节数比较。
- 真实仪表刷写、AE4 实车 OTA 均未验证；本页改动只按源码与离线契约核对。

## 回归入口

```bash
# 车型放行策略 + 文案与「仅推包」移除的源码约定
node test/coui-meter-ota-policy-contract.mjs
# 整包尺寸区间（合成字节数，不需要真实整包）
node test/coui-meter-pack-profile-contract.mjs
# OTA 页接线、路由、包校验与协议边界
node test/coui-detail-presentation-contract.mjs
# 手机 OTA 本地 TCP 日志边界（固定元数据，不落包内容）
node test/coui-network-log-contract.mjs
```

Linux 上运行上述契约需要 `JAVA_HOME` 指向 JDK 21、`GRADLE_USER_HOME` 指向含 Gson/Kotlin 缓存的目录、`NATIVE_ANDROID_JAR` 指向 `android-37.0/android.jar`，并设置 `LANG=C.UTF-8`（否则含中文文件名的用例会因 `InvalidPathException` 失败）。Windows 本机按 `AGENTS.md` 的默认路径即可。
