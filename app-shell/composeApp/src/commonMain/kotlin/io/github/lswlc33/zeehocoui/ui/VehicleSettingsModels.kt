package io.github.lswlc33.zeehocoui.vehicle.settings

/** 分组身份保持稳定；渲染顺序由 [CouiVehicleSettingCatalog] 统一决定。 */
enum class VehicleGroup(val title: Int) {
    Ride(VehicleSettingsText.cv_ride), Assist(VehicleSettingsText.cv_assist), Key(VehicleSettingsText.cv_key), Safety(VehicleSettingsText.cv_safety),
    Sensor(VehicleSettingsText.cv_sensor), Meter(VehicleSettingsText.cv_meter), Sound(VehicleSettingsText.cv_sound), Light(VehicleSettingsText.cv_light),
    // 快捷方式设置：原网页 CUSTOM_KEY_SET 与 AE7 的 CUSTOM_BUTTON_* 都归在 `shortcut` 这一组里，
    // 之前这里多出一个独立的「自定义按键」组，导致「快捷方式设置」空着、按键项另开一组（与原版不符）。
    Shortcut(VehicleSettingsText.cv_shortcut), Battery(VehicleSettingsText.cv_battery), Smart(VehicleSettingsText.cv_smart),
    // 记录仪设置：与 GROUPS 的 `recorder` 同一顺序（智能外设之后）。
    Recorder(VehicleSettingsText.cv_recorder),
}
enum class VehicleControl { Switch, Choice, Slider, Value, Palette }
data class VehicleSetting(
    val group: VehicleGroup,
    val title: Int,
    val key: String,
    val capabilities: Set<String>,
    val command: String,
    val control: VehicleControl,
    val options: List<Pair<String, Int>> = emptyList(),
    val range: ClosedFloatingPointRange<Float> = 0f..1f,
    val steps: Int = 0,
    val endpoint: String = "set_property",
    val supportParents: Set<String> = emptySet(),
    val bodyKind: String = "property",
    val modelAe7: Boolean = false,
    /** Joystick 车型（AE7 / AE4 MY25）专属行：自定义按键的独立/组合入口，非 Joystick 车型置灰。 */
    val modelJoystick: Boolean = false,
    val version: String = "v2",
    /** 只读行：云端写入指令还没实测到（或本来就没有写通道），只展示当前值，不画点不动的开关。 */
    val noWrite: Boolean = false,
    /** 值取另一个字段：最高车速限制把「开关位 maximumSpeed」与「限速值 maximumSpeedLimit」合成一个下拉。 */
    val displayKey: String? = null,
    /** 开关位：为 0/空时整行显示「关闭」，否则才显示 displayKey 的数值。 */
    val gateKey: String? = null,
    /** 只读展示用的单位（充电功率 W 之类）。 */
    val unit: String = "",
    /** 多步写入里的第二条指令码：最高车速限制先发 71/1 打开，再发 69/<速度>。 */
    val valueCommand: String = "",
    /** 值不来自 vehicleSetInfo，而来自 battery_info（原版 AE7 的「充电信息」current/voltage）。 */
    val fromBattery: Boolean = false,
    /**
     * 去重键 / 列表 key。默认与 [key] 相同；同一个车机字段在界面上是两个不同设置时
     * （两条简易骑行、chargingPower 的「充电功率档位」与「电池信息」）
     * 必须各给一个，否则会被 [distinctBy] 合并掉、或让 LazyList 的 key 冲突。
     */
    val dedupeKey: String = "",
    val optionLabels: Map<String, String> = emptyMap(),
    /** 无可靠开关状态的接口照常可写，但绝不从其它字段推断状态。 */
    val noState: Boolean = false,
) {
    val rowKey: String get() = dedupeKey.ifBlank { key }
}

/** 条目的交互归属；独立入口属于位置而非交互种类。 */
enum class VehicleEntryKind { CloudSetting, LocalSetting, ReadOnly, Navigation }

/** 附加行和协议行共用同一个排序目录；AfterSetting 必须带 [VehicleEntryDefinition.afterId]。 */
enum class VehicleEntrySlot { Prepend, Setting, AfterSetting, Append, Independent }

/** 值与选项的命名口径，不授予可写权限，也不提供回读替身。 */
enum class VehicleValueNaming { None, Option, SwitchState, Percentage, RawTestValue, ReadOnly, LocalChoice, CloudRange }
enum class VehicleOptionNaming { DeclaredResource, PaletteNumber, Minutes, Seconds, Speed, Watts, ButtonAction }
data class VehicleEntryNaming(
    val value: VehicleValueNaming = VehicleValueNaming.Option,
    val options: VehicleOptionNaming = VehicleOptionNaming.DeclaredResource,
)

/** 可见性只登记已有口径；hasVehicle 和无车外设专用布局由 Resolver/PageModel 决定。 */
enum class VehicleVisibilityRule { VehicleSelected, CustomKey, Independent, ExternalDeviceFallback, MeterBattery, WsFirmware }

/** 车型/演示/加载等公共门禁仍从同一 setting 读取；这里只命名分支，不重述判断结果。 */
enum class VehicleEligibilityRule { Speed, TirePressure, Management, RearCollision, Local, ReadOnly, ChargePower, Nitro, Capability, Navigation }

enum class VehicleOptionsRule { SpeedPresets, ChargePowers, CustomButtons, Declared }

/** 保留对现有操作的引用；执行仍须经过原有确认、身份捕获与回读。 */
enum class VehicleActionKind { Navigation, LocalSetting, ReadOnly, SpeedWrite, TirePressureWrite, SoundSizeWrite, PhoneReminderWrite, ChargePowerWrite, PropertyWrite }
data class VehicleActionRef(
    val kind: VehicleActionKind,
    val destination: String? = null,
    val localKey: String? = null,
    val settingKey: String? = null,
    val bodyKind: String? = null,
    val endpoint: String? = null,
    val command: String? = null,
    val valueCommand: String? = null,
    val version: String? = null,
)

/** 每个稳定 UI key 只登记一次；协议字段来自 [setting]，不在元数据中复制一份。 */
data class VehicleEntryDefinition(
    val id: String,
    /** 展示分组；协议业务分组独立保存在 setting.group。 */
    val group: VehicleGroup?,
    val title: Int,
    val setting: VehicleSetting? = null,
    val kind: VehicleEntryKind,
    val slot: VehicleEntrySlot,
    val destination: String? = null,
    val naming: VehicleEntryNaming = VehicleEntryNaming(value = VehicleValueNaming.None),
    val afterId: String? = null,
    /** 展示目录移除时仍保留完整定义，避免误删原有业务能力。 */
    val visibleInLayout: Boolean = true,
) {
    val visibilityRule: VehicleVisibilityRule
        get() = when {
            slot == VehicleEntrySlot.Independent -> VehicleVisibilityRule.Independent
            id == CouiVehicleSettingCatalog.meterBatteryId -> VehicleVisibilityRule.MeterBattery
            destination == "app_center" -> VehicleVisibilityRule.WsFirmware
            destination == "external_devices" -> VehicleVisibilityRule.ExternalDeviceFallback
            setting?.group == VehicleGroup.Shortcut -> VehicleVisibilityRule.CustomKey
            else -> VehicleVisibilityRule.VehicleSelected
        }

    val eligibilityRule: VehicleEligibilityRule
        get() {
            val spec = setting
            return when {
                spec?.bodyKind?.startsWith("speed:") == true -> VehicleEligibilityRule.Speed
                spec?.bodyKind == "tire_band" -> VehicleEligibilityRule.TirePressure
                spec?.bodyKind in setOf("nfc", "share") -> VehicleEligibilityRule.Management
                spec?.key == "radarRcw" -> VehicleEligibilityRule.RearCollision
                kind == VehicleEntryKind.LocalSetting -> VehicleEligibilityRule.Local
                kind == VehicleEntryKind.ReadOnly -> VehicleEligibilityRule.ReadOnly
                spec?.bodyKind == "chargePower" -> VehicleEligibilityRule.ChargePower
                spec?.key == "nitro" -> VehicleEligibilityRule.Nitro
                spec == null -> VehicleEligibilityRule.Navigation
                else -> VehicleEligibilityRule.Capability
            }
        }

    val optionsRule: VehicleOptionsRule
        get() {
            val spec = setting
            return when {
                spec?.bodyKind?.startsWith("speed:") == true -> VehicleOptionsRule.SpeedPresets
                spec?.bodyKind == "chargePower" -> VehicleOptionsRule.ChargePowers
                spec?.group == VehicleGroup.Shortcut && spec.bodyKind !in setOf("button_test", "ck_mode") -> VehicleOptionsRule.CustomButtons
                else -> VehicleOptionsRule.Declared
            }
        }

    val actionRef: VehicleActionRef
        get() {
            val spec = setting
            if (kind == VehicleEntryKind.Navigation) return VehicleActionRef(VehicleActionKind.Navigation, destination = destination)
            if (kind == VehicleEntryKind.LocalSetting) return VehicleActionRef(VehicleActionKind.LocalSetting,
                localKey = spec?.bodyKind ?: id, settingKey = spec?.key)
            if (kind == VehicleEntryKind.ReadOnly) return VehicleActionRef(VehicleActionKind.ReadOnly, settingKey = spec?.key)
            val writable = checkNotNull(spec)
            val action = when {
                writable.bodyKind.startsWith("speed:") -> VehicleActionKind.SpeedWrite
                writable.bodyKind == "tire_band" -> VehicleActionKind.TirePressureWrite
                writable.bodyKind == "volume" -> VehicleActionKind.SoundSizeWrite
                writable.bodyKind == "phoneReminder" -> VehicleActionKind.PhoneReminderWrite
                writable.bodyKind == "chargePower" -> VehicleActionKind.ChargePowerWrite
                else -> VehicleActionKind.PropertyWrite
            }
            return VehicleActionRef(action, settingKey = writable.key, bodyKind = writable.bodyKind,
                endpoint = writable.endpoint, command = writable.command, valueCommand = writable.valueCommand,
                version = writable.version)
        }
}
