package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.ColorSwatchPicker
import io.github.suqi8.coui.kmp.basic.expandableGroup
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.RangeSliderPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.preference.SwitchLoadingPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import io.github.suqi8.coui.kmp.squircle.isSquircleEnabled
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.basic.ExpandableGroupContent
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Layers
import io.github.suqi8.coui.kmp.icon.extended.Lock
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Timer
import io.github.suqi8.coui.kmp.icon.extended.Tune
import io.github.suqi8.coui.kmp.icon.extended.VolumeUp
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import androidx.compose.foundation.clickable

/**
 * AE7 氛围灯官方选色页的 6×4 固定色板：顺序即色号 1..24，不可按名字重排。
 * 色值来自旧网页版 settings-model.js 的 LIGHT_COLOR_ROWS（车主提供的官方 App 选色页截图取色），
 * 车机只回色号，本地需要同一份色值才能画出对应色块。
 */
private val LIGHT_PALETTE_HEX = listOf(
    0xFFFFFFFF, 0xFFEA3323, 0xFFF7D246, 0xFF7EDF42, 0xFF52B5F9, 0xFF7616F6,
    0xFFD09748, 0xFFF1DDA8, 0xFFFCF350, 0xFFD7F150, 0xFFE4782F, 0xFFDC7882,
    0xFFEA3386, 0xFFEC5BF8, 0xFFD2F8E9, 0xFFC0E2E3, 0xFF75FBC8, 0xFFBDEBFB,
    0xFF6BD6FA, 0xFF334BF3, 0xFF1A2167, 0xFFCEABA9, 0xFFAC9DF8, 0xFF6E79ED,
)

/** 分组身份保持稳定；渲染顺序由 CouiSettingDisplayPolicy 统一决定。 */
private enum class VehicleGroup(val title: Int) {
    Ride(R.string.cv_ride), Assist(R.string.cv_assist), Key(R.string.cv_key), Safety(R.string.cv_safety),
    Sensor(R.string.cv_sensor), Meter(R.string.cv_meter), Sound(R.string.cv_sound), Light(R.string.cv_light),
    // 快捷方式设置：原网页 CUSTOM_KEY_SET 与 AE7 的 CUSTOM_BUTTON_* 都归在 `shortcut` 这一组里，
    // 之前这里多出一个独立的「自定义按键」组，导致「快捷方式设置」空着、按键项另开一组（与原版不符）。
    Shortcut(R.string.cv_shortcut), Battery(R.string.cv_battery), Smart(R.string.cv_smart),
    // 记录仪设置：与 GROUPS 的 `recorder` 同一顺序（智能外设之后）。
    Recorder(R.string.cv_recorder),
}
private enum class VehicleControl { Switch, Choice, Slider, Value, Palette }
private data class VehicleSetting(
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
private data class PendingVehicleWrite(
    val setting: VehicleSetting,
    val value: String,
    val before: String,
    val account: CouiAccount,
    val owner: CouiAccount,
    val vin: String,
    val native: NativeStore.Session,
    val accountEpoch: Long,
    val vehicleEpoch: Long,
)

/** 快捷方式组首行的「独立/组合」显示口径（原版 local_ck_mode），按 VIN 存本机、不写车机。 */
internal object CkModeStore {
    private const val PREFS = "coui_ck_mode"
    fun isCombo(context: android.content.Context, vin: String): Boolean =
        vin.isNotBlank() && context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getString("ck_mode_$vin", null) == CouiVehicleSettingPolicy.CkMode.Combo.key
    fun write(context: android.content.Context, vin: String, combo: Boolean): Boolean =
        vin.isNotBlank() && context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
            .putString("ck_mode_$vin", if (combo) CouiVehicleSettingPolicy.CkMode.Combo.key
            else CouiVehicleSettingPolicy.CkMode.Independent.key).commit()
}

/**
 * 设置页里全部行，**一条一条对着** dashboard/public/js/model.js 的 SET_ROWS 与 EXTRA_ROWS 抄下来。
 *
 * 这里不再用「按 capability 过滤」的方式兜底：原版 2026-11-23 优化时把已经点名移除的能力码
 * （防盗 / 电子围栏 / 固件版本 / 投屏开关 …）从 SET_ROWS 里删掉了，而不是靠代码过滤，
 * 所以本清单本身就是白名单——**没有在这张表里的设置不会出现**，不需要再叠一层 REMOVED 判断。
 * （曾经那层判断把 `SOUND_EFFECT` / `INSTRUMENT_SETTING` 整族一起挡掉，导致音量、里程单位
 * 这些明明有值的行永远灰着，正是「车辆设置页少项目」的一部分原因。）
 */
private val vehicleSettings = listOf(
    // ---- 骑行偏好 ----
    // 最高车速限制：一个下拉合成两个车机字段（原版 SET_ROWS 的 gate/displayKey 写法）——
    // 开关位 maximumSpeed（0 关 / 1 开）+ 限速值 maximumSpeedLimit（10/15/20/25 km/h）。
    // 写入按目标值拆两条：0 → 只发 commond 71/0；其它 → 先 71/1 打开，再 69/<速度>。
    VehicleSetting(VehicleGroup.Ride, R.string.cv_max_speed, "maximumSpeed", setOf("MAXIMUM_SPEED"),
        "71", VehicleControl.Choice,
        listOf("0" to R.string.cv_switch_off, "10" to 0, "15" to 0, "20" to 0, "25" to 0),
        gateKey = "maximumSpeed", displayKey = "maximumSpeedLimit",
        valueCommand = "69", bodyKind = "maxspeed"),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_kinetic, "kineticEnergyRecovery", setOf("KINETIC_ENERGY_RECOVERY"), "62", VehicleControl.Choice, listOf("0" to R.string.cv_switch_off, "1" to R.string.cv_standard, "2" to R.string.cv_enhanced)),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_cruise, "cruiseControlHold", setOf("CRUISE_CONTROL_HOLD"), "64", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_etcs, "etcsTractionControl", setOf("E_TCS_TRACTION_CONTROL", "TCS_TRACTION_CONTROL"), "59", VehicleControl.Switch),
    // 保留 SET_ROWS 的协议项；常用功能优先的顺序统一交给展示策略。
    VehicleSetting(VehicleGroup.Ride, R.string.cv_extended, "extendedRange", setOf("LOW_BATTERY_LONG_RANGE", "EXTENDED_RANGE"), "72", VehicleControl.Switch, version = ""),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_precision, "precisionEndurance", setOf("PRECISION_ENDURANCE"), "55", VehicleControl.Switch, version = ""),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_brake, "barkePower", setOf("BRAKE_POWER"), "57", VehicleControl.Switch),
    // 2026-11-25 官方请求确认为 109，写后继续核对本次回读。
    VehicleSetting(VehicleGroup.Ride, R.string.cv_steep_descent, "steepSlopeDescent", setOf("STEEP_SLOPE_DESCENT"), "109", VehicleControl.Switch),
    // AE7 双电动力模式（160，powerMode 0/1）；驾驶模式汇总已按旧版移除，不复用这条写码。
    VehicleSetting(VehicleGroup.Ride, R.string.cv_dual_power, "powerMode", setOf("DRIVING_MODE_SETTING", "POWER_MODE"), "160", VehicleControl.Switch, modelAe7 = true, dedupeKey = "dualPower"),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_eco_speed, "ecoMaxSpeed", setOf("CUSTOMIZE_MAX_SPEED", "CUSTOMIZE_MAXIMUM_SPEED"), "63", VehicleControl.Choice, bodyKind = "speed:eco"),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_street_speed, "streetMaxSpeed", setOf("CUSTOMIZE_MAX_SPEED", "CUSTOMIZE_MAXIMUM_SPEED"), "63", VehicleControl.Choice, bodyKind = "speed:street"),
    VehicleSetting(VehicleGroup.Ride, R.string.cv_sport_speed, "sportMaxSpeed", setOf("CUSTOMIZE_MAX_SPEED", "CUSTOMIZE_MAXIMUM_SPEED"), "63", VehicleControl.Choice, bodyKind = "speed:sport"),
    // NITRO 能力项与补充字段合为一行，避免重复占位；官方写码 161。
    VehicleSetting(VehicleGroup.Ride, R.string.cv_nitro, "nitro", setOf("NITRO"), "161", VehicleControl.Switch),

    // ---- 辅助驾驶 ----
    VehicleSetting(VehicleGroup.Assist, R.string.cv_bsd, "radarBsd", setOf("RADAR_BLIND_MONITOR"), "81", VehicleControl.Choice, listOf("0" to R.string.cv_switch_off, "1" to R.string.cv_standard, "2" to R.string.cv_sensitive)),
    VehicleSetting(VehicleGroup.Assist, R.string.cvp_lane_assist, "driverAssistSetting.laneAssist", setOf("VISUAL_ASSIST_DRIVING"), "180", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Assist, R.string.cvp_reverse_image, "driverAssistSetting.reverseImage", setOf("REVERSE_IMAGING"), "181", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Assist, R.string.cv_rcw, "radarRcw", setOf("RADAR_RCW", "RADAR_BLIND_MONITOR"), "82", VehicleControl.Choice, listOf("0" to R.string.cv_switch_off, "1" to R.string.cv_standard, "2" to R.string.cv_sensitive), supportParents = setOf("RADAR_BLIND_MONITOR")),
    VehicleSetting(VehicleGroup.Assist, R.string.cv_parking, "automaticParking", setOf("AUTOMATIC_PARKING_GO"), "51", VehicleControl.Switch),

    // ---- 解锁与钥匙 ----
    VehicleSetting(VehicleGroup.Key, R.string.cv_inductive_distance, "inductiveDistance", setOf("INDUCTIVE_UNLOCKING_2", "INDUCTIVE_UNLOCKING"), "54", VehicleControl.Choice, listOf("1" to R.string.cv_near, "3" to R.string.cv_default, "5" to R.string.cv_far)),
    VehicleSetting(VehicleGroup.Key, R.string.cv_password, "passwordUnlocking", setOf("PASSWORD_UNLOCKING"), "74", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Key, R.string.cv_nfc, "originNfc", setOf("CUSTOM_NFC", "CUSTOM_NFC_SETTING"), "", VehicleControl.Value, bodyKind = "nfc"),
    // 车辆分享与 NFC 都保留管理页导航入口，面板的接口由主代理接入。
    VehicleSetting(VehicleGroup.Key, R.string.cv_share, "vehicleShare", setOf("SHARE"), "", VehicleControl.Value, bodyKind = "share"),

    // ---- 安防设置：保留原读写通道；主开关与对应时长由展示策略相邻排列。----
    VehicleSetting(VehicleGroup.Safety, R.string.cv_vibration, "inducedVibration", setOf("INDUCED_VIBRATION_GO"), "61", VehicleControl.Choice, listOf("0" to R.string.cv_weak, "1" to R.string.cv_standard, "2" to R.string.cv_sensitive, "3" to R.string.cv_switch_off)),
    VehicleSetting(VehicleGroup.Safety, R.string.cv_timeout, "automaticShutdownSwitch", setOf("AUTOMATIC_SHUTDOWN_TIMEOUT"), "103", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Safety, R.string.cv_timeout_time, "automaticShutdownTimeout", setOf("AUTOMATIC_SHUTDOWN_TIMEOUT"), "108", VehicleControl.Choice, listOf(5, 10, 20, 30, 60).map { it.toString() to 0 }, supportParents = setOf("AUTOMATIC_SHUTDOWN_TIMEOUT")),
    VehicleSetting(VehicleGroup.Safety, R.string.cv_shutdown, "automaticShutdown", setOf("AUTO_SHUTDOWN_TIME_GO"), "32", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Safety, R.string.cv_shutdown_time, "leaveOffTime", setOf("AUTO_SHUTDOWN_TIME_GO"), "33", VehicleControl.Choice, listOf(3, 5, 10, 30, 60, 120, 180).map { it.toString() to 0 }, supportParents = setOf("AUTO_SHUTDOWN_TIME_GO")),

    // ---- 便捷骑行 ----
    // 两条通道共用 easyReadyGo 回读，行 key 分开；63/62 组合预设与 38 独立开关并存。
    VehicleSetting(VehicleGroup.Sensor, R.string.cv_easy, "easyReadyGo", setOf("EASY_RIDE", "QUICK_RIDE"), "63", VehicleControl.Switch, bodyKind = "easy"),
    VehicleSetting(VehicleGroup.Sensor, R.string.cvp_easy_two, "easyReadyGo", setOf("EASY_RIDE", "QUICK_RIDE"), "38", VehicleControl.Switch, dedupeKey = "easyReadyGoV2"),
    VehicleSetting(VehicleGroup.Sensor, R.string.cv_cushion, "cushionSensor", setOf("E_CUSHION_SENSOR"), "66", VehicleControl.Switch, supportParents = setOf("E_CUSHION_SENSOR")),
    VehicleSetting(VehicleGroup.Sensor, R.string.cv_edge, "edgeSupportSensing", setOf("EDGE_SUPPORT_SENSING"), "73", VehicleControl.Switch),

    // ---- 仪表设置（EXTRA_ROWS：2 里程单位 / 3 温度单位 / 5 时间格式，各是独立 commond） ----
    VehicleSetting(VehicleGroup.Meter, R.string.cv_mileage, "mileageUnit", setOf("INSTRUMENT_SETTING", "MILEAGE_UNIT"), "2", VehicleControl.Choice, listOf("1" to R.string.cv_metric, "2" to R.string.cv_imperial)),
    VehicleSetting(VehicleGroup.Meter, R.string.cv_temperature, "temperatureUnit", setOf("INSTRUMENT_SETTING", "TEMPERATURE_UNIT"), "3", VehicleControl.Choice, listOf("1" to R.string.cv_celsius, "2" to R.string.cv_fahrenheit)),
    VehicleSetting(VehicleGroup.Meter, R.string.cv_time, "timeFormat", setOf("INSTRUMENT_SETTING", "TIME_FORMAT"), "5", VehicleControl.Choice, listOf("1" to R.string.cv_12hour, "2" to R.string.cv_24hour)),

    // ---- 音效 ----
    // 蓝牙音乐声音通道：只有回读值，没有实测写入码（原版 kind=value）。
    VehicleSetting(VehicleGroup.Sound, R.string.cv_audio_channel, "mediaBluetoothMusicChannel", setOf("AUDIO_SET"), "", VehicleControl.Value, noWrite = true),
    // 节日音效（EXTRA_ROWS，能力表里没有对应的可写通道）。
    VehicleSetting(VehicleGroup.Sound, R.string.cv_easter_egg, "easterEggSwitch", emptySet(), "", VehicleControl.Switch, noWrite = true),
    // 音量：走 soundSize 专属接口（0-100，按 10 一档），原版是 EXTRA_ROWS（不靠能力表门禁）。
    // 只有一条：之前按 SOUND_EFFECT / SOUND_SIZE 写了两条，靠去重合并，反而能被「被移除的能力码」误判成置灰。
    VehicleSetting(VehicleGroup.Sound, R.string.cv_volume, "soundEffectSetting.soundSize", emptySet(), "", VehicleControl.Slider, range = 0f..100f, steps = 9, endpoint = "set_sound_size", bodyKind = "volume"),

    // ---- 灯效设置（顺序同 SET_ROWS：紧急制动提示 → 伴我回家(含时长) → AE7 灯效各项 → 自动近光灯）----
    VehicleSetting(VehicleGroup.Light, R.string.cv_emergency, "emergencyBrakeFlash", setOf("EMERGENCY_BRAKE_FLASH"), "107", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Light, R.string.cv_comehome, "comeHomeWithYou", setOf("COME_HOME_WITH_YOU"), "56", VehicleControl.Switch),
    VehicleSetting(VehicleGroup.Light, R.string.cv_comehome_time, "comeHomeWithYouTime", setOf("COME_HOME_WITH_YOU"), "58", VehicleControl.Choice, listOf(3, 10, 30, 60, 120, 180).map { it.toString() to 0 }, supportParents = setOf("COME_HOME_WITH_YOU")),
    VehicleSetting(VehicleGroup.Light, R.string.cv_park_effect, "lightEffectSetting.parkingDynamicEffect", setOf("LIGHTING_EFFECT"), "150", VehicleControl.Choice, listOf("1" to R.string.cv_switch_off, "2" to R.string.cv_solid, "3" to R.string.cv_flow, "4" to R.string.cv_breathing), modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
    VehicleSetting(VehicleGroup.Light, R.string.cv_ride_effect, "lightEffectSetting.cyclingDynamicEffect", setOf("LIGHTING_EFFECT"), "151", VehicleControl.Choice, listOf("1" to R.string.cv_switch_off, "2" to R.string.cv_solid, "3" to R.string.cv_flow, "4" to R.string.cv_breathing), modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
    VehicleSetting(VehicleGroup.Light, R.string.cv_charge_effect, "lightEffectSetting.chargingDynamicEffect", setOf("LIGHTING_EFFECT"), "158", VehicleControl.Choice, listOf("1" to R.string.cv_switch_off, "2" to R.string.cv_solid, "3" to R.string.cv_breathing), modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
    VehicleSetting(VehicleGroup.Light, R.string.cv_eco_color, "lightEffectSetting.ecoColor", setOf("LIGHTING_EFFECT"), "152", VehicleControl.Palette, (1..24).map { it.toString() to 0 }, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
    VehicleSetting(VehicleGroup.Light, R.string.cv_street_color, "lightEffectSetting.streetColor", setOf("LIGHTING_EFFECT"), "153", VehicleControl.Palette, (1..24).map { it.toString() to 0 }, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
    VehicleSetting(VehicleGroup.Light, R.string.cv_sport_color, "lightEffectSetting.sportColor", setOf("LIGHTING_EFFECT"), "154", VehicleControl.Palette, (1..24).map { it.toString() to 0 }, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
    VehicleSetting(VehicleGroup.Light, R.string.cv_lowbeam, "lightEffectSetting.lowBeamLight", setOf("LIGHTING_EFFECT"), "156", VehicleControl.Switch, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),

    // ---- 快捷方式设置（原版 CUSTOM_KEY_SET 与 AE7 的 CUSTOM_BUTTON_* 同属 `shortcut` 组） ----
    VehicleSetting(VehicleGroup.Shortcut, R.string.cv_custom_single, "customButtonSingle", setOf("CUSTOM_KEY_SET"), "142", VehicleControl.Choice, supportParents = setOf("CUSTOM_KEY_SET")),
    // Joystick 车型（AE7 / AE4 MY25）按官方 App 流程：先选独立/组合——独立设左/右，组合设一个组合键。
    VehicleSetting(VehicleGroup.Shortcut, R.string.cv_ck_mode, "ckMode", emptySet(), "", VehicleControl.Choice, bodyKind = "ck_mode", dedupeKey = "ckMode"),
    VehicleSetting(VehicleGroup.Shortcut, R.string.cv_custom_left, "customButtonLeft", setOf("CUSTOM_BUTTON_LEFT", "CUSTOM_BUTTON_HIGH"), "136", VehicleControl.Choice, modelJoystick = true),
    VehicleSetting(VehicleGroup.Shortcut, R.string.cv_custom_right, "customButtonRight", setOf("CUSTOM_BUTTON_RIGHT", "CUSTOM_BUTTON_HIGH"), "137", VehicleControl.Choice, modelJoystick = true),
    VehicleSetting(VehicleGroup.Shortcut, R.string.cv_custom_combo, "customButtonCombination", setOf("CUSTOM_BUTTON_COMBINATION", "CUSTOM_BUTTON_HIGH"), "149", VehicleControl.Choice, modelJoystick = true),
    VehicleSetting(VehicleGroup.Shortcut, R.string.cvp_button_test, "customButtonSingle", emptySet(), "142", VehicleControl.Choice, bodyKind = "button_test", dedupeKey = "buttonTest"),

    // ---- 电池与充电：读写行均保留，充电功率优先展示。----
    // 电池信息与设置：原版 noWrite —— 只展示充电功率读数（W），没有写通道。
    VehicleSetting(VehicleGroup.Battery, R.string.cv_battery_info, "chargingPower", setOf("BATTERY_INFO_AND_SETTINGS"), "", VehicleControl.Value, noWrite = true, unit = "W", dedupeKey = "batteryInfo"),
    VehicleSetting(VehicleGroup.Battery, R.string.cv_lowpower, "lowPower", setOf("LOW_BATTERY_WARN"), "", VehicleControl.Slider, range = 10f..50f, steps = 7, endpoint = "set_lowpower", supportParents = setOf("LOW_BATTERY_WARN"), bodyKind = "lowpower"),
    // 档位来自本车 options；45 的参数只发瓦数，version 按官方实码为空串。
    // 锂电车型由页面改画成 350–1750 W 每 100 W 一档 + 1900 W「无限制」滑块。
    VehicleSetting(VehicleGroup.Battery, R.string.cv_chargepower, "chargingPower", setOf("CHARGING_POWER_AE8", "CHARGING_POWER_STANDARD", "BATTERY_INFO_AND_SETTINGS"), "45", VehicleControl.Choice, bodyKind = "chargePower", version = "", dedupeKey = "chargePower"),
    VehicleSetting(VehicleGroup.Battery, R.string.cvp_phone_reminder, "lowPowerPhoneReminder", setOf("LOW_POWER_PHONE_REMIND"), "", VehicleControl.Switch, endpoint = "set_low_power_phone_remind", bodyKind = "phoneReminder", noState = true),
    // 锂电实时读数（电压/温度/健康）合并进「电池信息与设置」一行，标题下直接显示；
    // 点进去还有二级菜单与 App 本地采样的电压/温度历史，不再单列三条只读行。
    // 充电信息：current/voltage/power 来自 battery_info 实时字段，只有读数、没有设置码。
    VehicleSetting(VehicleGroup.Battery, R.string.cv_charge_info, "current", emptySet(), "", VehicleControl.Value, noWrite = true, unit = "A", fromBattery = true, dedupeKey = "chargeInfo"),

    // ---- 智能外设（原版只剩本机胎压区间这一项；投屏 Motoplay 已在 REMOVED_CODES 里） ----
    VehicleSetting(VehicleGroup.Smart, R.string.cv_tire_band, "tireBand", emptySet(), "", VehicleControl.Choice, bodyKind = "tire_band"),

    // ---- 记录仪设置（EXTRA_ROWS：drivingRecorderSetting.*，云端没有写通道） ----
    VehicleSetting(VehicleGroup.Recorder, R.string.cv_recorder, "drivingRecorderSetting.privacyMode", emptySet(), "", VehicleControl.Switch, noWrite = true),
)

private fun buttonLabel(action: CouiVehicleSettingPolicy.ButtonAction): Int = when (action.functionCode) {
    "NO_OPERATION" -> R.string.cv_button_31
    "SAY_HELLO" -> R.string.cv_button_hello
    "TCS_SWITCH" -> R.string.cv_button_5
    "MEDIA_MUTE" -> R.string.cv_button_10
    "VEHICLE_SOUND_EFFECT_MUTE" -> R.string.cv_button_9
    "ENERGY_RECOVERY_ADJUST" -> R.string.cv_button_11
    "CUSHION_UNLOCK" -> R.string.cv_button_cushion_unlock
    "STEEP_SLOPE_DESCENT" -> R.string.cv_button_steep_slope_descent
    else -> legacyButtonLabel(action.value)
}

private fun legacyButtonLabel(value: Int): Int = when (value) {
    1 -> R.string.cv_button_1; 2 -> R.string.cv_button_2; 3 -> R.string.cv_button_3; 4 -> R.string.cv_button_4
    5 -> R.string.cv_button_5; 6 -> R.string.cv_button_6; 7 -> R.string.cv_button_7; 8 -> R.string.cv_button_8
    9 -> R.string.cv_button_9; 10 -> R.string.cv_button_10; 11 -> R.string.cv_button_11; 12 -> R.string.cv_button_12
    13 -> R.string.cv_button_13; 14 -> R.string.cv_button_14; 15 -> R.string.cv_button_15; 16 -> R.string.cv_button_16
    17 -> R.string.cv_button_17; 18 -> R.string.cv_button_18; 19 -> R.string.cv_button_19; 20 -> R.string.cv_button_20
    21 -> R.string.cv_button_21; 28 -> R.string.cv_button_28; 31 -> R.string.cv_button_31; else -> R.string.cv_button_6
}

private fun couiBatteryLiveText(value: Double?, digits: Int): String =
    value?.let { String.format(java.util.Locale.getDefault(), "%.${digits}f", it) } ?: "—"

/** Capability-gated COUI settings; every cloud write is confirmed once and verified by server read-back. */
@Composable
fun CouiVehicleSettingsPage(
    repository: CouiRepository,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onOpen: (String) -> Unit = {},
    // 顶栏三颗按钮（消息/主题/APP 设置）由调用方注入主题状态；二级页只显示返回箭头时可不传。
    themeMode: String = "system",
    accentKey: String = "blue",
    monetEnabled: Boolean = false,
    onThemeModeChanged: (String) -> Unit = {},
    onAccentChanged: (String) -> Unit = {},
    onMonetChanged: (Boolean) -> Unit = {},
) {
    val state by repository.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vin = state.selectedVin
    val accountId = state.currentAccountId
    val vehicleIdentity = listOf(state.accountEpoch.toString(), state.vehicleEpoch.toString(),
        state.currentAccountId, state.account?.token.orEmpty(), state.account?.userid.orEmpty(),
        state.vehicle?.ownerAccountId.orEmpty(), vin)
    val appFeedback = LocalCouiAppFeedback.current
    val snackbar = appFeedback ?: remember { SnackbarHostState() }
    var capabilities by remember(vehicleIdentity) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var chargeOptions by remember(vehicleIdentity) { mutableStateOf<List<CouiVehicleSettingPolicy.ChargePowerOption>>(emptyList()) }
    var editor by remember(vehicleIdentity) { mutableStateOf<VehicleSetting?>(null) }
    var editorOpen by remember(vehicleIdentity) { mutableStateOf(false) }
    var editorChoice by remember(vehicleIdentity) { mutableStateOf<Pair<VehicleSetting, String>?>(null) }
    var seatVisibility by remember(vehicleIdentity) { mutableStateOf<CouiVehicleSettingPolicy.SeatVisibility?>(null) }
    var seatDraft by remember(vehicleIdentity) { mutableStateOf<SeatVisibilityEdit?>(null) }
    var seatSaving by remember(vehicleIdentity) { mutableStateOf(false) }

    var tireBandSheet by remember(vehicleIdentity) { mutableStateOf(false) }
    // 「电池信息与设置」二级菜单：实时读数 + 本机电压/温度历史入口。
    var batteryInfoSheet by remember(vehicleIdentity) { mutableStateOf(false) }
    var tireBandEdit by remember(vehicleIdentity) { mutableStateOf<TireBandEdit?>(null) }
    var tireBandSaving by remember(vehicleIdentity) { mutableStateOf(false) }
    var tireBandError by remember(vehicleIdentity) { mutableStateOf<Int?>(null) }
    var values by remember(vehicleIdentity) { mutableStateOf<JSONObject?>(null) }
    var speedReadValid by remember(vehicleIdentity) { mutableStateOf(false) }
    var home by remember(vehicleIdentity) { mutableStateOf<JSONObject?>(null) }
    var inductiveGeneration by remember(vehicleIdentity) { mutableStateOf(-1) }
    // AE7「充电信息」的读数来自 battery_info（不在 vehicle_set_info 里），单独取一份。
    val battery = state.obj("battery_info")
    var loading by remember(vehicleIdentity) { mutableStateOf(false) }
    var writing by remember(vehicleIdentity) { mutableStateOf(false) }
    // 正在写入/回读的那一项：开关在「请求发出→回读完成」之间显示加载中，而不是先跳状态。
    var writingKey by remember(vehicleIdentity) { mutableStateOf("") }
    var pending by remember(vehicleIdentity) { mutableStateOf<PendingVehicleWrite?>(null) }
    var status by remember(vehicleIdentity) { mutableStateOf("") }
    // 读取失败与写入结果只用浮层反馈，不在列表顶部插入临时行。
    LaunchedEffect(status, writing) {
        if (status.isNotBlank() && !writing) snackbar.showSnackbar(status)
    }
    var reload by remember(vehicleIdentity) { mutableStateOf(0) }
    // 折叠分组默认全收起：与原网页 viewSettings 一致（展开态只在内存，重进页面回到收起）。
    // 用 rememberSaveable 存展开的分组名：从「车机壁纸」等子页返回时（根 entry 会离开组合），
    // 展开状态仍能恢复，不再「一返回就全收起重来一遍」（用户反馈的返回体验差）。
    var expandedCsv by rememberSaveable(vehicleIdentity) { mutableStateOf("") }
    fun isGroupExpanded(name: String): Boolean = expandedCsv.split(',').any { it == name }

    val localIdentity = state.tireBandIdentity()
    val sharedVehicle = localIdentity.shared
    LaunchedEffect(localIdentity) {
        if (vin.isBlank() || state.demo) return@LaunchedEffect
        val mode = withContext(Dispatchers.IO) { NativeStore.seatVisibilityFor(context, vin) }
        if (repository.state.value.tireBandIdentity() == localIdentity) {
            seatVisibility = CouiVehicleSettingPolicy.SeatVisibility.fromKey(mode)
        }
    }

    LaunchedEffect(vehicleIdentity, reload) {
        if (state.vehicle == null) return@LaunchedEffect
        loading = true; status = ""
        // 极速入口只认本次成功回读，刷新失败后不得继续借用上次读数放行。
        speedReadValid = false
        home = null
        try {
            val (items, info, vehicleHome, powers) = coroutineScope {
                val itemsRequest = async { repository.call("vehicle_set_items") }
                val infoRequest = async { repository.call("vehicle_set_info") }
                val homeRequest = async { repository.call("vehicle_home") }
                // 即使某车型尚未开放 options，也不能让它阻断其余设置读取。
                val powerRequest = async { repository.call("charge_power_options", mapOf("flag" to "0")) }
                listOf(itemsRequest.await(), infoRequest.await(), homeRequest.await(), powerRequest.await())
            }
            if (repository.state.value.accountEpoch != state.accountEpoch ||
                repository.state.value.vehicleEpoch != state.vehicleEpoch ||
                repository.state.value.selectedVin != vin || repository.state.value.vehicle?.ownerAccountId != state.vehicle?.ownerAccountId) return@LaunchedEffect
            home = (vehicleHome.data as? JSONObject)?.takeIf { vehicleHome.ok && it.optString("vinNo") == vin }
            val settingsSnapshot = (info.data as? JSONObject)?.takeIf { info.ok }
            val generation = InductiveVehicle.resolveGeneration(home, settingsSnapshot)
            if (generation >= 0) inductiveGeneration = generation
            if (!items.ok || items.data !is JSONArray || !info.ok || info.data !is JSONObject) {
                status = context.getString(R.string.cv_read_error)
            } else {
                capabilities = (0 until items.array().length()).mapNotNull(items.array()::optJSONObject)
                values = info.obj(); speedReadValid = true
                chargeOptions = parseChargePowerOptions(if (powers.ok) powers.data else null)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { status = context.getString(R.string.cv_read_error) }
        finally { loading = false }
    }

    /**
     * 行的「当前值」。
     *
     * 最高车速限制（gate/displayKey）要把两个车机字段合成一个下拉值：开关位 maximumSpeed
     * 为 0/空 → 就是「关闭」(0)；开着才取 maximumSpeedLimit（10/15/20/25）。
     * 不合成的话，开关位的 0/1 会被当成档位键去查 options，界面出现一个谁都不认识的「1」。
     */
    fun valueOf(spec: VehicleSetting): String {
        if (spec.bodyKind.startsWith("speed:")) return if (speedReadValid)
            CouiTireSpeedPolicy.currentSpeed(values?.opt(spec.key)).orEmpty() else ""
        val gate = spec.gateKey
        if (gate != null) {
            val g = values.vehicleSettingValue(gate)
            val off = g.isBlank() || g == "0" || g.equals("false", ignoreCase = true)
            if (off) return "0"
            return values.vehicleSettingValue(spec.displayKey ?: spec.key)
        }
        // 电池实时字段读 battery_info（含 batteryInfoList 首项），不是 vehicleSetInfo。
        if (spec.fromBattery) {
            val nested = couiBatteryNativeNumber(battery, spec.key)
            if (nested != null) return nested.toString().removeSuffix(".0")
            return battery.vehicleSettingValue(spec.key)
        }
        return values.vehicleSettingValue(spec.key)
    }

    val confirmedModel = home?.optString("vehicleType").orEmpty()
    // 锂电车型由原生报文证明：有电池温度或健康状态读数才开放锂电读数行。
    val lithiumBattery = CouiVehicleSettingPolicy.isLithiumBattery(
        couiBatteryNativeTempC(battery), couiBatteryNativeSoh(battery),
    )
    val controllerSupported = CouiVehicleSettingPolicy.controllerSupported(confirmedModel)

    fun supported(spec: VehicleSetting): Boolean {
        if (spec.bodyKind.startsWith("speed:")) return !state.demo && !sharedVehicle &&
            CouiVehicleSettingPolicy.modeTopSpeedSupported(confirmedModel, capabilities.any { cap ->
                cap.optString("functionCode") in spec.capabilities && cap.opt("isSupport") == true &&
                    cap.opt("isSupportSetting") != false
            }, valueOf(spec))
        // 演示模式保留全部行供查看，实际写入仍由确认与仓库门禁拒绝。
        if (state.demo) return true
        // 共享车辆的普通设置同样按本车能力与回读开放；请求仍由捕获身份和服务端鉴权。
        // 仍属 AE7 专属的双电动力、灯效等行保留车型门禁，充电不限车型。
        // 注意不再据此「整行隐藏」——用户要求全显后置灰。
        if (spec.modelAe7 && !CouiVehicleSettingPolicy.isAe7(confirmedModel)) return false
        // Joystick 车型的独立/组合按键行同口径置灰；模式行的可见性由 customKeyRowVisible 统一过滤。
        if (spec.modelJoystick && !CouiVehicleSettingPolicy.isJoystick(confirmedModel)) return false
        // 管理面板没有单独的开关回读；由导航目标负责自己的接口和二次确认。
        if (spec.bodyKind in setOf("share", "nfc")) {
            val reportedSupport = capabilities.filter { it.optString("functionCode") in spec.capabilities }
                .map { it.opt("isSupport") as? Boolean }
            return CouiVehicleSettingPolicy.managementPanelSupported(sharedVehicle, reportedSupport)
        }
        // Shared rows are never granted write access merely because another row was supported.
        if (spec.key == "radarRcw") {
            val direct = capabilities.firstOrNull { it.optString("functionCode") == "RADAR_RCW" }
            if (direct != null) return direct.opt("isSupport") == true
            return capabilities.any { cap -> cap.optString("functionCode") == "RADAR_BLIND_MONITOR" && cap.opt("isSupport") == true &&
                cap.optJSONArray("blueToothServiceCodeList")?.let { rows ->
                    (0 until rows.length()).mapNotNull(rows::optJSONObject).any { it.optString("functionName") == "RADAR_RCW" && it.opt("isSupportSetting") != false }
                } == true }
        }
        // 纯本地项（胎压区间）没有能力字段，也不写车机：永远可用。
        if (spec.bodyKind == "tire_band") return true
        // 锂电实时读数：仅原生报文证明该车的电池类型时可用，且必须有真实读数。
        if (spec.bodyKind == "lithiumReadout") return lithiumBattery && valueOf(spec).isNotBlank()
        // 只读行只看「这辆车的能力表/回读里有没有这个值」：
        // 没有值就不算支持（否则列表里会有一堆恒为「—」的空开关）。
        if (spec.noWrite) {
            if (spec.capabilities.isNotEmpty()) {
                return capabilities.any { cap -> cap.optString("functionCode") in spec.capabilities &&
                    cap.opt("isSupport") != false && cap.opt("isSupportSetting") != false }
            }
            // EXTRA_ROWS 那类没有能力码的行：看回读字段有没有值。
            return valueOf(spec).isNotBlank()
        }
        // 固定写法已知的行：能力缺项只代表未知，不据此误判不支持；明确拒绝的能力仍置灰。
        if (spec.bodyKind == "chargePower") return valueOf(spec).isNotBlank() || capabilities.any { cap ->
            cap.optString("functionCode") in spec.capabilities && cap.opt("isSupport") == true
        }
        if (spec.key == "nitro" && capabilities.none { it.optString("functionCode") == "NITRO" }) return valueOf(spec).isNotBlank()
        if (spec.capabilities.isEmpty()) return true
        val reported = capabilities.filter { it.optString("functionCode") in spec.capabilities }
        val capable = reported.isEmpty() || reported.any { it.opt("isSupport") != false && it.opt("isSupportSetting") != false }
        return capable && (spec.noState || valueOf(spec).isNotBlank())
    }

    fun validIdentity(write: PendingVehicleWrite): Boolean {
        val now = repository.state.value
        val owner = now.accounts.firstOrNull { it.id == now.vehicle?.ownerAccountId }
        return now.accountEpoch == write.accountEpoch && now.vehicleEpoch == write.vehicleEpoch &&
            now.account == write.account && owner == write.owner && now.selectedVin == write.vin &&
            NativeStore.receiptState(write.native) == 1
    }

    fun offer(spec: VehicleSetting, value: String) {
        // 只读行（noWrite）永远不弹确认框：它们没有已确认的写入指令，点了也不该有任何副作用。
        if (spec.noWrite || !supported(spec)) return
        val raw = valueOf(spec)
        val frozenState = repository.state.value
        val account = frozenState.account ?: return
        val owner = frozenState.accounts.firstOrNull { it.id == frozenState.vehicle?.ownerAccountId } ?: return
        if (!CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind, spec.noState) || frozenState.selectedVin != vin ||
            frozenState.accountEpoch != state.accountEpoch || frozenState.vehicleEpoch != state.vehicleEpoch || loading || writing) return
        // 充电功率的 45 请求只认瓦数，和下拉 options 的档位码无关；
        // 即使车辆当前档位不在 options 里，也不能在这里把写入悄悄丢掉。
        if ((spec.control == VehicleControl.Choice || spec.control == VehicleControl.Palette) &&
            spec.bodyKind !in setOf("button_test", "chargePower") && !spec.bodyKind.startsWith("speed:") &&
            spec.options.none { it.first == value }) return
        if (spec.bodyKind == "button_test" && CouiVehicleSettingPolicy.customValue(value, speed = false) == null) return
        if (spec.bodyKind.startsWith("speed:") && CouiVehicleSettingPolicy.customValue(value, speed = true) == null) return
        val fingerprint = comparisonValue(values, spec)
        scope.launch {
            val native = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
            val draft = PendingVehicleWrite(spec, value, fingerprint, account, owner, vin, native,
                frozenState.accountEpoch, frozenState.vehicleEpoch)
            if (validIdentity(draft)) pending = draft else status = context.getString(R.string.cv_stale)
        }
    }

    suspend fun execute(write: PendingVehicleWrite) {
        if (!validIdentity(write)) {
            status = context.getString(R.string.cv_stale); return
        }
        writing = true; writingKey = write.setting.rowKey; status = ""
        try {
            if (write.setting.bodyKind.startsWith("speed:")) speedReadValid = false
            val before = repository.call("vehicle_set_info")
            if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
            if (!before.ok || before.data !is JSONObject) {
                status = before.message.ifBlank { context.getString(R.string.cv_read_error) }; return
            }
            if (write.setting.bodyKind.startsWith("speed:")) { values = before.obj(); speedReadValid = true }
            if (write.setting.bodyKind.startsWith("speed:") &&
                CouiTireSpeedPolicy.currentSpeed(before.obj().opt(write.setting.key)) == null) {
                values = before.obj(); status = context.getString(R.string.cvs_speed_not_applicable); return
            }
            val currentSpecValue = comparisonValue(before.obj(), write.setting)
            if (currentSpecValue != write.before) { values = before.obj(); status = context.getString(R.string.cv_current_changed); return }
            if (!validIdentity(write) || !supported(write.setting)) {
                status = context.getString(R.string.cv_stale); return
            }
            val sent = when (write.setting.bodyKind) {
                "volume" -> repository.call("set_sound_size", body = JSONObject().put("size", write.value.toInt()).put("vcu", write.vin), isCurrent = { validIdentity(write) })
                "lowpower" -> repository.call("set_lowpower", body = JSONObject().put("ruleId", "").put("value", write.value).put("vcu", write.vin), isCurrent = { validIdentity(write) })
                "motoplay" -> repository.call("set_motoPlay", body = JSONObject().put("vinNo", write.vin).put("motoPlay", write.value.toInt()), isCurrent = { validIdentity(write) })
                "phoneReminder" -> repository.call("set_low_power_phone_remind", body = settingBody(CouiVehicleSettingPolicy.phoneReminderBody(
                    write.value == "1", write.vin, before.obj().vehicleSettingValue("withdrawalStartTime"), before.obj().vehicleSettingValue("withdrawalEndTime"))), isCurrent = { validIdentity(write) })
                else -> {
                    val plan = CouiVehicleSettingPolicy.propertyWrites(write.setting.command, write.value,
                        write.setting.bodyKind, write.setting.version, write.setting.valueCommand.ifBlank { "69" })
                    if (plan.isEmpty()) { status = context.getString(R.string.cv_unconfirmed); return }
                    var result: CouiReply? = null
                    for (step in plan) {
                        // 每一步都守住原捕获身份；首步等待期间同 VIN 换属主也必须取消第二步。
                        if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
                        result = repository.call("set_property", body = settingBody(step.body(write.vin)), isCurrent = { validIdentity(write) })
                        if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
                        if (!CouiVehicleSettingPolicy.writeAccepted(result.ok, result.data)) break
                    }
                    result ?: return
                }
            }
            if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
            if (!CouiVehicleSettingPolicy.writeAccepted(sent.ok, sent.data)) {
                status = context.getString(R.string.cv_toast_failed)
                return
            }
            status = context.getString(R.string.cv_accepted)
            if (write.setting.noState) {
                // 电话提醒只确认服务端应答；刷新资料以保留时段，绝不伪造开关回读成功。
                delay(650)
                if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
                val refreshed = repository.call("vehicle_set_info")
                if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
                if (refreshed.ok) values = refreshed.obj()
                status = context.getString(R.string.cvp_phone_accepted)
                return
            }
            var verified = false
            // 回读要核对的键与目标值：多数行就是「自己的 key == 目标值」，
            // 最高车速限制要核对开关位与限速值两个字段（关闭态只核对开关位）。
            val targets = verifyTargets(write.setting, write.value)
            val observed = if (write.setting.key == "easyReadyGo") listOf("kineticEnergyRecovery", "barkePower", "cruiseControlHold", "steepSlopeDescent")
                else if (write.setting.command == "149") listOf("passwordUnlockSwitch", "lightEffectSetting.pixelLight") else emptyList()
            var sideChanges = emptyList<String>()
            for (attempt in 0 until 3) {
                delay(650)
                if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
                val read = repository.call("vehicle_set_info")
                if (!validIdentity(write)) { status = context.getString(R.string.cv_stale); return }
                if (read.ok) {
                    values = read.obj()
                    verified = targets.all { (key, want) ->
                        val actual = if (write.setting.bodyKind.startsWith("speed:"))
                            CouiTireSpeedPolicy.currentSpeed(read.obj().opt(key)) else read.obj().vehicleSettingValue(key)
                        actual == want
                    }
                    sideChanges = observed.filter { before.obj().vehicleSettingValue(it) != read.obj().vehicleSettingValue(it) }
                }
                if (verified) break
            }
            status = context.getString(if (verified) R.string.cv_verified else R.string.cv_toast_not_applied) +
                if (sideChanges.isEmpty()) "" else "\n" + context.getString(R.string.cv_side_changed, sideChanges.joinToString("、") { context.getString(settingFieldTitle(it)) })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            status = context.getString(R.string.cv_unconfirmed)
        }
        finally { writing = false; writingKey = "" }
    }

    // 用户反馈（选项跳动 + 应该全显后置灰）：不再按能力「隐藏」整行，而是**默认渲染全部选项**，
    // 数据回来后再把不受支持的项置灰（enabled=false）。这样进页面时结构稳定、不会忽然多出一堆行。
    // 去重用 rowKey：同一个车机字段（powerMode / chargingPower）在界面上是两个不同设置，不能合并。
    // 例外是 Joystick 车型（AE7 / AE4 MY25）的自定义按键：独立/组合按官方 App 流程**整组切换显隐**
    // （原版 local_ck_mode 同口径：模式只是本页显示偏好，按 VIN 存本机、不下发车机）。
    val joystickModel = CouiVehicleSettingPolicy.isJoystick(confirmedModel)
    var ckModeCombo by remember(vin) { mutableStateOf(CkModeStore.isCombo(context, vin)) }
    val allByGroup = vehicleSettings
        .filter { CouiVehicleSettingPolicy.customKeyRowVisible(it.rowKey, joystickModel, ckModeCombo, state.demo) }
        .map { resolveVehicleSetting(it, capabilities, chargeOptions, inductiveGeneration, lithiumBattery, context) }
        .distinctBy(VehicleSetting::rowKey).groupBy(VehicleSetting::group).mapValues { (group, rows) ->
            CouiSettingDisplayPolicy.vehicleRows(group.name, rows, VehicleSetting::rowKey)
        }
    val orderedGroups = CouiSettingDisplayPolicy.vehicleGroups(VehicleGroup.entries, VehicleGroup::name)
    // 顶栏右侧：用户要求只保留三颗（消息通知 / 主题 / APP 设置），消息仍然有未读才出现。
    val topBar = rememberCouiCommonTopBarState()
    // 下拉刷新令牌：isRefreshing 一定能翻转，不会把页面卡在 Refreshing。
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loading || writing) { reload++ }

    CouiPage(title = stringResource(R.string.cv_title), onBack = onBack, modifier = modifier,
        snackbarHostState = snackbar.takeIf { appFeedback == null },
        actions = { CouiCommonTopBarActions(state = state, bar = topBar) },
        // 车辆设置页也支持下拉刷新：重新读 vehicle_set_items / vehicle_set_info。
        // 写入过程中不放开刷新，避免回读值把正在确认的那一项冲掉。
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            val seatEdit = seatDraft
            CouiSeatVisibilitySheet(
                edit = seatEdit?.takeIf { it.identity == localIdentity },
                saving = seatSaving,
                current = seatVisibility,
                onDismiss = { if (!seatSaving) seatDraft = null },
                onChoose = { seatDraft = seatEdit?.copy(mode = it) },
                onSave = save@{
                    val edit = seatDraft ?: return@save
                    if (seatSaving || repository.state.value.tireBandIdentity() != edit.identity) return@save
                    seatSaving = true
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) {
                                if (repository.state.value.tireBandIdentity() != edit.identity) false
                                else NativeStore.setSeatVisibility(context, edit.native, edit.mode.key)
                            }
                            if (repository.state.value.tireBandIdentity() != edit.identity) return@launch
                            if (saved) {
                                seatVisibility = edit.mode
                                seatDraft = null
                                withContext(Dispatchers.IO) {
                                    runCatching { ShortcutHelper.ensure(context) }
                                    runCatching { WidgetProviders.updateAll(context) }
                                }
                            } else status = context.getString(if (NativeStore.receiptState(edit.native) != 1)
                                R.string.cv_stale else R.string.cvs_seat_save_failed)
                        } finally { seatSaving = false }
                    }
                },
            )
            val tireEdit = tireBandEdit
            var frontRange by remember(tireEdit, tireBandSheet) {
                mutableStateOf((tireEdit?.front ?: CouiTireSpeedPolicy.defaultBand).let { it.low.toFloat()..it.high.toFloat() })
            }
            var rearRange by remember(tireEdit, tireBandSheet) {
                mutableStateOf((tireEdit?.rear ?: CouiTireSpeedPolicy.defaultBand).let { it.low.toFloat()..it.high.toFloat() })
            }
            val tireEditable = tireEdit != null && CouiTireSpeedPolicy.editable(tireEdit.identity)
            val validTireRanges = CouiTireSpeedPolicy.band(frontRange.start.toDouble(), frontRange.endInclusive.toDouble()) != null &&
                CouiTireSpeedPolicy.band(rearRange.start.toDouble(), rearRange.endInclusive.toDouble()) != null
            CouiBottomSheet(
                show = tireBandSheet,
                title = stringResource(R.string.cv_tire_band),
                subtitle = stringResource(if (state.demo) R.string.ctsp_tire_demo_read_only else R.string.ctsp_tire_hint),
                onDismiss = { if (!tireBandSaving) tireBandSheet = false },
            ) {
                TireBandSlider(
                    title = stringResource(R.string.cv_tire_band_front),
                    range = frontRange,
                    enabled = tireEditable && !tireBandSaving,
                    onRangeChange = { frontRange = it; tireBandError = null },
                )
                TireBandSlider(
                    title = stringResource(R.string.cv_tire_band_rear),
                    range = rearRange,
                    enabled = tireEditable && !tireBandSaving,
                    onRangeChange = { rearRange = it; tireBandError = null },
                )
                val error = tireBandError ?: if (!validTireRanges) R.string.ctsp_tire_invalid else null
                if (error != null) Text(
                    text = stringResource(error),
                    modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.error,
                )
                Button(
                    onClick = {
                        val edit = tireEdit ?: return@Button
                        if (tireBandSaving) return@Button
                        tireBandSaving = true
                        tireBandError = null
                        val front = CouiTireSpeedPolicy.Band(frontRange.start.toDouble(), frontRange.endInclusive.toDouble())
                        val rear = CouiTireSpeedPolicy.Band(rearRange.start.toDouble(), rearRange.endInclusive.toDouble())
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    CouiTireSpeedPolicy.saveBands(edit.identity, repository.state.value.tireBandIdentity(), front, rear) { f, r ->
                                        TireBandStore.write(context, edit.identity.vin, f, r)
                                    }
                                }
                                // 等待磁盘时发生切换，只丢弃旧面板回执，绝不向新账号报成功。
                                if (repository.state.value.tireBandIdentity() != edit.identity) return@launch
                                when (result) {
                                    CouiTireSpeedPolicy.SaveResult.Saved -> {
                                        status = context.getString(R.string.cv_tire_band_saved)
                                        tireBandSheet = false
                                    }
                                    CouiTireSpeedPolicy.SaveResult.Invalid -> tireBandError = R.string.ctsp_tire_invalid
                                    CouiTireSpeedPolicy.SaveResult.Stale -> tireBandError = R.string.cv_stale
                                    CouiTireSpeedPolicy.SaveResult.ReadOnly -> tireBandError = R.string.ctsp_tire_read_only
                                    CouiTireSpeedPolicy.SaveResult.Failed -> tireBandError = R.string.ctsp_tire_save_failed
                                }
                            } finally { tireBandSaving = false }
                        }
                    },
                    enabled = tireEditable && !tireBandSaving && validTireRanges,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    minHeight = 48.dp,
                    colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(stringResource(if (tireBandSaving) R.string.ctsp_tire_saving else R.string.cv_tire_band_save),
                        style = COUITheme.textStyles.bodyL)
                }
            }
            // 「电池信息与设置」二级菜单：三项实时读数 + App 本地电压/温度历史入口。
            CouiBottomSheet(
                show = batteryInfoSheet,
                title = stringResource(R.string.cv_battery_info),
                subtitle = stringResource(R.string.cbt_live_hint),
                onDismiss = { batteryInfoSheet = false },
            ) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.cbt_live_title), style = COUITheme.textStyles.headlineS)
                        Text(stringResource(R.string.cbt_live_summary,
                            couiBatteryLiveText(couiBatteryNativeNumber(battery, "voltage"), 1),
                            couiBatteryLiveText(couiBatteryNativeTempC(battery), 1),
                            couiBatteryLiveText(couiBatteryNativeSoh(battery), 0)), style = COUITheme.textStyles.bodyL)
                    }
                }
                CardListGroup {
                    item {
                        ArrowPreference(title = stringResource(R.string.cbt_title),
                            summary = stringResource(R.string.cbt_hint),
                            onClick = { batteryInfoSheet = false; onOpen("battery_telemetry_history") })
                    }
                }
            }
            CouiCommonTopBarSheets(
                state = state,
                repository = repository,
                bar = topBar,
                themeMode = themeMode,
                accentKey = accentKey,
                monetEnabled = monetEnabled,
                onThemeModeChanged = onThemeModeChanged,
                onAccentChanged = onAccentChanged,
                onMonetChanged = onMonetChanged,
                onOpen = onOpen,
            )
            // 弹层保持在 Scaffold 的 overlays 中，不随折叠/滚出列表而卸载。
            val editing = editor
            CouiVehicleSettingEditor(
                show = editorOpen,
                spec = editing,
                current = editing?.let(::valueOf).orEmpty(),
                busy = writing || loading,
                onDismiss = { editorOpen = false; editorChoice = null },
                onSelect = { spec, value -> editorChoice = spec to value; editorOpen = false },
                onDismissFinished = {
                    val choice = editorChoice
                    editorChoice = null; editor = null
                    if (choice != null) offer(choice.first, choice.second)
                },
            )
            val change = pending
            CouiOverlayDialog(show = change != null, title = stringResource(R.string.cv_confirm_title),
                summary = change?.let {
                    val linked = when {
                        it.setting.key == "easyReadyGo" -> listOf(R.string.cv_kinetic, R.string.cv_brake, R.string.cv_cruise, R.string.cv_steep_descent)
                        it.setting.command == "136" -> listOf(R.string.cv_custom_left, R.string.cv_custom_single)
                        it.setting.command == "149" -> listOf(R.string.csd_password_switch, R.string.csd_pixel_light)
                        else -> emptyList()
                    }
                    context.getString(if (it.setting.noState) R.string.cvp_phone_confirm else R.string.cv_confirm_body,
                        it.vin, context.getString(it.setting.title),
                        if (it.setting.noState || it.before.isBlank()) context.getString(R.string.cv_not_available) else settingValueLabel(it.setting, it.before, context),
                        settingValueLabel(it.setting, it.value, context)) +
                        (if (it.setting.bodyKind == "button_test") "\n\n" + context.getString(R.string.cvp_button_test_warning) else "") +
                        if (linked.isEmpty()) "" else "\n\n" + context.getString(R.string.cv_side_effects, linked.joinToString("、") { key -> context.getString(key) })
                },
                onDismissRequest = { if (!writing) pending = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cv_cancel), onClick = { pending = null }),
                    positive = DialogButtonBarAction(stringResource(R.string.cv_confirm), recommended = true, enabled = !writing, onClick = {
                        val selected = pending ?: return@DialogButtonBarAction
                        pending = null
                        scope.launch { execute(selected) }
                    }),
                )
            }
        }) {
        if (state.vehicle == null) item("no-vehicle") {
            Text(
                text = stringResource(R.string.cv_no_vehicle),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
            )
        }
        // 外设是手机本地能力；没有云端车辆时仍可从智能外设进入。
        if (state.vehicle == null) item(key = "local-smart-peripherals") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { ArrowPreference(title = stringResource(R.string.cext_title),
                        summary = stringResource(R.string.cext_entry_hint), onClick = { onOpen("external_devices") }) }
                }
            }
        }
        // 原网页 viewSettings 的分组是「默认全部收起、点开才展开」的 COUI 折叠组。
        // 注意这段在 CouiPage 的 LazyListScope 里、不是 Composable 上下文，所以用 context.getString
        // 取标题（不能用 stringResource），否则编译期就会报 @Composable invocation 错误。
        val groupTitles = mutableMapOf<VehicleGroup, String>()
        val groupCounts = mutableMapOf<VehicleGroup, Int>()
        // 仪表设置 / 音效 这两组即使云端项被「设置页优化」全部移除，也仍带工具入口
        // （投屏/壁纸/固件、自定义音效），必须照常显示，否则这些二级入口会跟着消失。
        fun extraEntries(group: VehicleGroup): Int = when (group) {
            VehicleGroup.Key -> 1
            VehicleGroup.Ride -> 1
            VehicleGroup.Meter -> 3
            VehicleGroup.Sound -> 1
            VehicleGroup.Smart -> 1
            else -> 0
        }
        for (group in orderedGroups) {
            groupTitles[group] = context.getString(group.title)
            groupCounts[group] = allByGroup[group].orEmpty().size + extraEntries(group)
        }
        if (state.vehicle != null) {
            for (group in orderedGroups) {
                // 全部组都渲染（即使暂时没有能力数据），避免加载完成前后列表长度跳动。
                val list = allByGroup[group].orEmpty()
                // 原版每组是一个独立圆角行：左边图标 + 标题，右边数字徽标 + 展开箭头。
                // COUI 的 ExpandableGroupHeader 只有标题/箭头，所以这里用 BasicComponent 的
                // startAction / endBadgeCount / endIcon 三个槽位自己拼出同样的结构。
                val groupKey = "group-${group.name}"
                // 用户要求：分组展开后「分组和设置要连在一起」，不能变成两块独立圆角卡。
                // 原版 .group-card 就是一张卡：上半 .group-head、下半 .group-body，展开时整卡变高。
                // 所以这里把头部与内容放进同一个 item、同一张 Card。
                item(key = groupKey) {
                    val isExpanded = isGroupExpanded(group.name)
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                        cornerRadius = 18.dp,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        Column {
                            GroupHeaderRow(
                                title = groupTitles[group].orEmpty(),
                                count = if (loading || values == null) null else groupCounts[group],
                                expanded = isExpanded,
                                icon = groupIcon(group),
                                onClick = {
                                    val set = expandedCsv.split(',').filter { it.isNotBlank() }.toMutableSet()
                                    if (!set.add(group.name)) set.remove(group.name)
                                    expandedCsv = set.joinToString(",")
                                },
                            )
                            ExpandableGroupContent(expanded = isExpanded) {
                                CardListGroup {
                                if (group == VehicleGroup.Key) item(key = "inductive-unlock") {
                                    ArrowPreference(
                                        title = stringResource(R.string.cf_inductive),
                                        summary = stringResource(R.string.cf_inductive_hint),
                                        enabled = state.vehicle != null && !state.demo,
                                        onClick = { onOpen("inductive") },
                                    )
                                }
                                list.forEach { spec -> item(key = spec.rowKey) {
                                    val raw = valueOf(spec)
                                    // 展示策略只解释门禁；可用性仍完全取自原有 supported/offer 判定。
                                    val usable = supported(spec)
                                    val actionOnly = spec.noState || spec.bodyKind in setOf("nfc", "share", "tire_band", "button_test", "ck_mode")
                                    val missing = !actionOnly && !CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind)
                                    val reported = capabilities.filter { it.optString("functionCode") in spec.capabilities }
                                    val denied = reported.isNotEmpty() && reported.all {
                                        it.opt("isSupport") == false || it.opt("isSupportSetting") == false
                                    }
                                    val modelAllowed = state.demo ||
                                        (!spec.modelAe7 || CouiVehicleSettingPolicy.isAe7(confirmedModel)) &&
                                        (!spec.modelJoystick || CouiVehicleSettingPolicy.isJoystick(confirmedModel))
                                    val issue = CouiSettingDisplayPolicy.issue(
                                        shared = !state.demo && sharedVehicle && spec.bodyKind in setOf("share", "nfc"),
                                        loaded = values != null || spec.bodyKind == "tire_band",
                                        modelAllowed = modelAllowed,
                                        supported = usable || (missing && !denied),
                                        missingValue = missing,
                                        invalidValue = !actionOnly && raw.isNotBlank() && when (spec.control) {
                                            VehicleControl.Switch -> raw !in listOf("0", "1")
                                            VehicleControl.Slider -> if (spec.bodyKind == "chargePower")
                                                spec.options.none { it.first == raw }
                                            else raw.toFloatOrNull()?.let { it.isFinite() && it in spec.range } != true
                                            VehicleControl.Palette -> raw.toIntOrNull() !in 1..24
                                            else -> spec.bodyKind.startsWith("speed:") && CouiVehicleSettingPolicy.customValue(raw, speed = true) == null
                                        },
                                        unknownOption = !actionOnly && spec.control in setOf(VehicleControl.Choice, VehicleControl.Palette) &&
                                            !spec.bodyKind.startsWith("speed:") && raw.isNotBlank() && spec.options.none { it.first == raw },
                                        readOnly = spec.noWrite,
                                    )
                                    val explanation = when {
                                        spec.bodyKind == "nfc" -> context.getString(R.string.cvp_nfc_hint)
                                        spec.bodyKind == "share" -> context.getString(R.string.cv_share_hint)
                                        spec.noState -> {
                                            val start = values.vehicleSettingValue("withdrawalStartTime")
                                            val end = values.vehicleSettingValue("withdrawalEndTime")
                                            if (start.isBlank() || end.isBlank()) context.getString(R.string.csd_phone_hours_missing)
                                            else context.getString(R.string.cvp_phone_state, start, end)
                                        }
                                        spec.bodyKind == "button_test" -> context.getString(R.string.cvp_button_test_hint)
                                        spec.bodyKind == "easy" -> context.getString(R.string.csd_easy_hint)
                                        spec.rowKey == "easyReadyGoV2" -> context.getString(R.string.csd_easy_two_hint)
                                        spec.bodyKind == "chargePower" -> context.getString(R.string.csd_charge_power_hint)
                                        else -> null
                                    }
                                    val descriptor = when {
                                        spec.rowKey == "batteryInfo" -> context.getString(R.string.cbt_live_summary,
                                            couiBatteryLiveText(couiBatteryNativeNumber(battery, "voltage"), 1),
                                            couiBatteryLiveText(couiBatteryNativeTempC(battery), 1),
                                            couiBatteryLiveText(couiBatteryNativeSoh(battery), 0))
                                        spec.bodyKind.startsWith("speed:") -> if (usable) settingValueLabel(spec, raw, context)
                                            else context.getString(R.string.cvs_speed_not_applicable)
                                        !modelAllowed && confirmedModel.isNotBlank() -> context.getString(R.string.cvs_speed_ae7_only)
                                        else -> settingDescriptor(spec, raw, issue, explanation, context)
                                    }
                                    if (spec.bodyKind == "tire_band") {
                                        // 原版 local_tire_band：本机胎压警戒区间（不写车机）。
                                        // 交互按用户要求：行内只显示当前区间，点行展开底部面板，
                                        // 面板里前轮 / 后轮各一个区间滑块（1.5–3.0 bar），底部一颗长按钮保存。
                                        val frontBand = runCatching { TireBandStore.read(context, vin, front = true) }.getOrNull()
                                        val rearBand = runCatching { TireBandStore.read(context, vin, front = false) }.getOrNull()
                                        ArrowPreference(
                                            title = stringResource(spec.title),
                                            summary = CouiSettingDisplayPolicy.summary(if (frontBand != null && rearBand != null)
                                                tireBandSummary(context, frontBand, rearBand) else context.getString(R.string.ctsp_tire_read_failed),
                                                issue?.let { context.getString(settingIssueTitle(it)) }, null, controlShowsValue = false),
                                            enabled = usable && !writing,
                                            onClick = {
                                                try {
                                                    val identity = repository.state.value.tireBandIdentity()
                                                    if (identity != state.tireBandIdentity()) {
                                                        status = context.getString(R.string.cv_stale)
                                                    } else {
                                                        tireBandEdit = TireBandEdit(identity,
                                                            TireBandStore.read(context, identity.vin, front = true),
                                                            TireBandStore.read(context, identity.vin, front = false))
                                                        tireBandError = null
                                                        tireBandSheet = true
                                                    }
                                                } catch (_: Exception) { status = context.getString(R.string.ctsp_tire_read_failed) }
                                            },
                                        )
                                    } else if (spec.rowKey == "batteryInfo") {
                                        // 电压/温度/健康合并到本行；点开是二级菜单（实时读数 + 本机历史入口）。
                                        ArrowPreference(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = usable && !loading,
                                            onClick = { batteryInfoSheet = true },
                                        )
                                    } else if (spec.bodyKind == "ck_mode") {
                                        // 原版 local_ck_mode：独立/组合只是本页显示口径（按 VIN 存本机），
                                        // 切换不写车机；下面的左/右/组合键行随模式整组显隐。
                                        OverlayDropdownPreference(
                                            items = listOf(stringResource(R.string.cv_ck_mode_independent),
                                                stringResource(R.string.cv_ck_mode_combo)),
                                            selectedIndex = if (ckModeCombo) 1 else 0,
                                            title = stringResource(spec.title),
                                            summary = stringResource(R.string.cv_ck_mode_hint),
                                            enabled = !loading && !writing,
                                            onSelectedIndexChange = { index ->
                                                val combo = index == 1
                                                if (combo != ckModeCombo) {
                                                    ckModeCombo = combo
                                                    CkModeStore.write(context, vin, combo)
                                                }
                                            },
                                        )
                                    } else if (spec.bodyKind in setOf("share", "nfc")) {
                                        // 导航由主代理接入对应管理面板，本行不再错误切换 NFC 属性。
                                        ArrowPreference(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = usable && !writing && !loading,
                                            onClick = { onOpen(if (spec.bodyKind == "nfc") "vehicle_nfc" else "vehicle_share") },
                                        )
                                    } else if (spec.noState || spec.bodyKind == "button_test" || spec.bodyKind.startsWith("speed:")) {
                                        ArrowPreference(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = usable && !writing && !loading &&
                                                CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind, spec.noState),
                                            onClick = { editor = spec; editorChoice = null; editorOpen = true },
                                        )
                                    } else if (spec.noWrite) {
                                        // 只读行：没有实测到的云端写入指令（或本来就没有写通道）。
                                        // 只展示当前值 + 「只读」说明，不画一个点不动、也不弹确认框的假控件。
                                        BasicComponent(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = usable,
                                        )
                                    } else when (spec.control) {
                                        VehicleControl.Switch -> SwitchLoadingPreference(
                                            checked = raw == "1",
                                            onCheckedChange = { checked -> offer(spec, if (checked) "1" else "0") },
                                            title = stringResource(spec.title),
                                            // 请求发出 → 回读完成之间显示 COUI 开关的加载态（用户要求）。
                                            // 判据必须是「正在写的这一项」：writingKey 在 execute() 里被设成 rowKey。
                                            isLoading = writing && writingKey == spec.rowKey,
                                            summary = descriptor,
                                            enabled = usable && !writing && !loading && raw in listOf("0", "1"),
                                        )
                                        VehicleControl.Choice -> {
                                            val knownIndex = spec.options.indexOfFirst { it.first == raw }
                                            val offset = if (knownIndex < 0) 1 else 0
                                            val options = (if (offset == 1) listOf(context.getString(R.string.cvp_choose_value)) else emptyList()) +
                                                spec.options.map { (value, _) -> optionLabel(spec, value, context) }
                                            OverlayDropdownPreference(items = options, selectedIndex = if (knownIndex < 0) 0 else knownIndex,
                                                title = stringResource(spec.title), summary = descriptor,
                                                enabled = usable && !writing && !loading &&
                                                    CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind, spec.noState),
                                                onSelectedIndexChange = { index -> spec.options.getOrNull(index - offset)?.let { offer(spec, it.first) } })
                                        }
                                        VehicleControl.Palette -> {
                                            // 官方取色版：行尾保留当前色号，点行进 6×4 色板；
                                            // 写入仍走统一的确认 + 回读链路，选色本身不直接下发。
                                            ArrowPreference(
                                                title = stringResource(spec.title),
                                                summary = descriptor,
                                                startAction = {
                                                    val id = raw.toIntOrNull()
                                                    if (id != null && id in 1..LIGHT_PALETTE_HEX.size) {
                                                        // 色板色值来自官方截图，是固定样本色，不是自绘 UI 配色。
                                                        Box(Modifier.size(18.dp).background(
                                                            Color(LIGHT_PALETTE_HEX[id - 1]), CircleShape))
                                                    }
                                                },
                                                enabled = usable && !writing && !loading &&
                                                    CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind, spec.noState),
                                                onClick = { editor = spec; editorChoice = null; editorOpen = true },
                                            )
                                        }
                                        VehicleControl.Slider -> {
                                            // 功率滑块的值是「档位下标」；其余滑块的值就是实际数值。
                                            val power = spec.bodyKind == "chargePower"
                                            val current = if (power) {
                                                spec.options.indexOfFirst { it.first == raw }.takeIf { it >= 0 }?.toFloat()
                                            } else raw.toFloatOrNull()
                                            var draft by remember(spec.rowKey, raw) { mutableStateOf(current ?: spec.range.start) }
                                            if (current == null || current !in spec.range) BasicComponent(title = stringResource(spec.title), summary = descriptor, enabled = false)
                                            else SliderPreference(value = draft, onValueChange = { draft = it },
                                                title = stringResource(spec.title), summary = descriptor,
                                                valueText = if (power) {
                                                    spec.options.getOrNull(draft.roundToInt())?.first?.let { watt ->
                                                        spec.optionLabels[watt] ?: CouiVehicleSettingPolicy.chargePowerStepText(watt.toIntOrNull() ?: 0)
                                                    } ?: context.getString(R.string.cv_not_available)
                                                } else "${draft.roundToInt()}%",
                                                enabled = usable && !writing && !loading,
                                                valueRange = spec.range, steps = spec.steps, onValueChangeFinished = {
                                                    // 功率滑块的 draft 是档位下标，但写入参数必须是瓦数本身；
                                                    // 之前把取到的瓦数又当下标查 options，必然拿到 null 而不发请求。
                                                    val value = if (power) {
                                                        CouiVehicleSettingPolicy.chargePowerWriteValue(
                                                            draft.roundToInt(),
                                                            spec.options.mapNotNull { it.first.toIntOrNull() })
                                                    } else {
                                                        val increment = if (spec.key == "soundEffectSetting.soundSize") 10 else 5
                                                        (draft / increment).roundToInt().let { (it * increment).toString() }
                                                    }
                                                    if (value != null && value != raw) offer(spec, value)
                                                    draft = current
                                                })
                                        }
                                        // 值型行（Value）永远只读：没有可点的控件，只把当前值摆在行尾。
                                        VehicleControl.Value -> BasicComponent(
                                            title = stringResource(spec.title),
                                            summary = descriptor,
                                            enabled = usable,
                                        )
                                    }
                                }
                                    if (group == VehicleGroup.Sound && spec.rowKey == "soundEffectSetting.soundSize") {
                                        item(key = "action-audio") {
                                            ArrowPreference(title = stringResource(R.string.cv_tool_audio),
                                                summary = stringResource(R.string.cv_tool_audio_hint), onClick = { onOpen("audio") })
                                        }
                                    }
                                }
                                // 原版把「车机投屏 / 车机壁纸 / 仪表固件」放在仪表设置组内，
                                // 「自定义音效」放在音效组内（model.js 的 local_* 行）。这里按同一归属追加。
                                when (group) {
                                    VehicleGroup.Key -> {
                                        item(key = "local-seat-visibility") {
                                        val mode = seatVisibility
                                        ArrowPreference(
                                            title = stringResource(R.string.cvs_seat_title),
                                            summary = mode?.let { stringResource(seatVisibilityLabel(it)) },
                                            enabled = mode != null && CouiTireSpeedPolicy.editable(localIdentity) && !seatSaving,
                                            onClick = {
                                                val receipt = NativeStore.receiptSnapshot()
                                                if (mode == null || receipt == null ||
                                                    repository.state.value.tireBandIdentity() != localIdentity ||
                                                    !localIdentity.matchesSeatReceipt(receipt)) {
                                                    status = context.getString(R.string.cv_stale)
                                                } else seatDraft = SeatVisibilityEdit(localIdentity, receipt, mode)
                                            },
                                        )
                                        }
                                    }
                                    VehicleGroup.Ride -> item(key = "local-controller") {
                                        CouiControllerEntry(supported = controllerSupported, onOpen = { onOpen("controller") })
                                    }
                                    VehicleGroup.Meter -> {
                                        item(key = "action-cast") { ArrowPreference(title = stringResource(R.string.cm_cast_title),
                                            summary = stringResource(R.string.cv_tool_cast_hint), onClick = { onOpen("cast") }) }
                                        item(key = "action-wallpaper") { ArrowPreference(title = stringResource(R.string.cv_tool_wallpaper),
                                            summary = stringResource(R.string.cv_tool_wallpaper_hint), onClick = { onOpen("wallpapers") }) }
                                        item(key = "action-firmware") { ArrowPreference(title = stringResource(R.string.cv_tool_firmware),
                                            summary = stringResource(R.string.cv_tool_firmware_hint), onClick = { onOpen("ota") }) }
                                    }
                                    VehicleGroup.Smart -> item(key = "local-external-device") {
                                        ArrowPreference(title = stringResource(R.string.cext_title),
                                            summary = stringResource(R.string.cext_entry_hint), onClick = { onOpen("external_devices") })
                                    }
                                    else -> Unit
                                }
                            }
                                }
                            }
                        }
                    }
                }

            // 原版 viewSettings 末尾的独立 widgetCard：桌面小组件入口不在「我的」页，
            // 而是设置项列表之后单独一张卡（2026-10-20 用户要求它是独立卡，不混进云能力表）。
            item(key = "widget_entry") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            ArrowPreference(
                                title = context.getString(R.string.cf_widgets),
                                summary = context.getString(R.string.cf_widgets_hint),
                                onClick = { onOpen("widgets") },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 每个分组对应的图标（原版 group-head .gi 里那组线性图标）。 */
// 组图标 2026-11-28 按车主指定换 Material Symbols（车主列了九组；音效/快捷方式/行车记录仪保持 COUI 图标）。
private fun groupIcon(group: VehicleGroup) = when (group) {
    VehicleGroup.Key -> CouiMaterialSymbols.Key
    VehicleGroup.Ride -> CouiMaterialSymbols.CarGear
    VehicleGroup.Assist -> CouiMaterialSymbols.AssistantNavigation
    VehicleGroup.Safety -> CouiMaterialSymbols.ShieldLock
    VehicleGroup.Sensor -> CouiMaterialSymbols.Accessible
    VehicleGroup.Meter -> CouiMaterialSymbols.Speed4Progress
    VehicleGroup.Sound -> COUIIcons.VolumeUp
    VehicleGroup.Light -> CouiMaterialSymbols.Lightstrip
    VehicleGroup.Shortcut -> COUIIcons.Settings
    VehicleGroup.Battery -> CouiMaterialSymbols.EvStation
    VehicleGroup.Smart -> CouiMaterialSymbols.TireRepair
    VehicleGroup.Recorder -> COUIIcons.Settings
}

/**
 * 原版设置页的折叠分组卡（.group-card + .group-head）。
 *
 * COUI 的 ExpandableGroupHeader 只有标题和箭头、没有图标块与数字徽标，所以按原版 CSS 自绘：
 * 56dp 高、18dp 圆角、水平 14dp / 垂直 12dp、元素间距 10dp；图标块 32×32 圆角 10、
 * 底色是 primary 9% 混合（展开时换成 primaryContainer）；数字是透明底的 11sp tabular；
 * 箭头在展开时旋转 180°（原版 `.group-head.open .gv`）。
 */
@Composable
private fun GroupHeaderRow(
    title: String,
    count: Int?,
    expanded: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    // 点击高亮（ripple）必须跟着**卡片本来的形状**裁切。卡片开了 COUI 平滑圆角（超椭圆），
    // 只用 RoundedCornerShape 裁，圆角处仍会露出一圈方角高亮；开了 squircle 就用同一套
    // squircleClip（与 Card 的 squircleSurface 同 radius / 同 weight），形状完全对齐。
    // 注意：展开时头部不是卡片底边，底部圆角裁不裁都看不见，所以这里统一四角。
    val clipModifier = if (isSquircleEnabled()) Modifier.squircleClip(18.dp, COUIRoundCorner.Normal.Weight)
        else Modifier.clip(RoundedCornerShape(18.dp))
    // 只画头部行，卡片由调用方开——这样展开时头部与内容在同一张卡里，视觉上连成一块。
    Row(
        modifier = modifier.fillMaxWidth().height(56.dp)
            .then(clipModifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primary.copy(alpha = if (expanded) 0.18f else 0.09f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = colors.primary)
        }
        Text(title, modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyL,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        if (count != null) Text(count.toString(), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
        Icon(COUIIcons.ExpandMore, null, Modifier.size(18.dp).rotate(if (expanded) 180f else 0f),
            tint = colors.labelSecondary)
    }
}


/** 边界层只负责读 JSON；去重、范围和请求计划均调用纯策略。 */
private fun parseChargePowerOptions(data: Any?): List<CouiVehicleSettingPolicy.ChargePowerOption> {
    val array = when (data) {
        is JSONArray -> data
        is JSONObject -> data.optJSONArray("data")
        else -> null
    }
    val pairs = if (array == null) emptyList() else (0 until array.length()).mapNotNull { index ->
        array.optJSONObject(index)?.let { it.optString("key") to it.optString("value") }
    }
    return CouiVehicleSettingPolicy.chargePowerOptions(pairs)
}

private fun resolveVehicleSetting(
    spec: VehicleSetting,
    capabilities: List<JSONObject>,
    powers: List<CouiVehicleSettingPolicy.ChargePowerOption>,
    inductiveGeneration: Int,
    lithium: Boolean,
    context: android.content.Context,
): VehicleSetting {
    if (spec.bodyKind.startsWith("speed:")) {
        val mode = spec.bodyKind.substringAfter(':')
        val config = capabilities.firstOrNull { it.optString("functionCode") == "CUSTOMIZE_MAX_SPEED" }?.optJSONArray("functionConfig")
        val matching = config?.let { list -> (0 until list.length()).mapNotNull(list::optJSONObject)
            .firstOrNull { it.optString("driveMode").equals(mode, ignoreCase = true) } }
        return spec.copy(options = CouiVehicleSettingPolicy.speedPresets(mode, matching?.optString("minSpeed"), matching?.optString("maxSpeed"))
            .map { it.toString() to 0 })
    }
    if (spec.bodyKind == "chargePower") {
        // 锂电按车主指定固定滑块档位；其它车型继续用本车 options 下拉。
        val watts = if (lithium) {
            // 固定刻度优先；车辆当前档位若不在固定刻度里（例如 200 W），补进刻度，
            // 否则 current 算不出下标，整行会被禁用，用户根本没机会改。
            (CouiVehicleSettingPolicy.chargePowerSlideWatts + powers.map { it.watts }
                .filter { it > 0 && it !in CouiVehicleSettingPolicy.chargePowerSlideWatts }).sorted()
        } else powers.map { it.watts }.ifEmpty { CouiVehicleSettingPolicy.chargePowerOptions(emptyList()).map { it.watts } }
        return spec.copy(
            control = if (lithium) VehicleControl.Slider else VehicleControl.Choice,
            range = 0f..(watts.size - 1).toFloat(), steps = watts.size - 1,
            options = watts.map { it.toString() to 0 },
            optionLabels = watts.associate { watt ->
                watt.toString() to if (watt == 1900) context.getString(R.string.cv_unlimited)
                    else context.getString(R.string.cvp_watts, watt)
            },
        )
    }
    if (spec.group == VehicleGroup.Shortcut && spec.bodyKind !in setOf("button_test", "ck_mode")) {
        val combination = spec.command == "149"
        val table = capabilities.firstOrNull { it.optString("functionCode") == "CUSTOM_BUTTON_LOW" }?.optJSONObject("customButtonCodeList")
        // 组合键按原顺序合并云端三组，再用与单键相同的代际码表补全。
        val groups = if (combination) listOf("buttonTypeCombination", "customButtonSingle", "buttonTypeLongPress")
            else listOf("customButtonSingle", "buttonTypeLongPress")
        val cloud = groups.flatMap { group ->
            val items = table?.optJSONArray(group)
            if (items == null) emptyList() else (0 until items.length()).mapNotNull { index ->
                val item = items.optJSONObject(index) ?: return@mapNotNull null
                val raw = if (item.has("commandCode") && !item.isNull("commandCode")) item.optString("commandCode") else item.optString("value")
                val number = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it <= Int.MAX_VALUE && it % 1.0 == 0.0 }?.toInt()
                    ?: return@mapNotNull null
                val name = item.optString("functionName").ifBlank { item.optString("commandName").ifBlank { item.optString("label") } }
                if (!CouiVehicleSettingPolicy.validButtonCode(spec.command, number)) return@mapNotNull null
                CouiVehicleSettingPolicy.ButtonAction(number, name,
                    functionCode = item.optString("functionCode", "").takeIf { it.isNotBlank() })
            }
        }
        val actions = CouiVehicleSettingPolicy.buttonActions(cloud, inductiveGeneration)
        return spec.copy(options = actions.map { it.value.toString() to 0 }, optionLabels = actions.mapIndexed { index, action ->
            action.value.toString() to if (action.fromCloud) action.label.ifBlank {
                context.getString(R.string.csd_unnamed_action, index + 1)
            } else context.getString(buttonLabel(action))
        }.toMap())
    }
    return spec
}

private fun comparisonValue(info: JSONObject?, spec: VehicleSetting): String = if (spec.noState) {
    // 无开关状态的整份接口，只冻结它会一同发送的时段，防止确认期间覆盖别处的时段修改。
    JSONObject().put("start", info.vehicleSettingValue("withdrawalStartTime"))
        .put("end", info.vehicleSettingValue("withdrawalEndTime")).toString()
} else specValueOf(info, spec)

private fun settingBody(fields: Map<String, Any?>) = JSONObject().apply {
    fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}

@Composable
private fun CouiVehicleSettingEditor(
    show: Boolean,
    spec: VehicleSetting?,
    current: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSelect: (VehicleSetting, String) -> Unit,
    onDismissFinished: () -> Unit,
) {
    val context = LocalContext.current
    val speed = spec?.bodyKind?.startsWith("speed:") == true
    val palette = spec?.control == VehicleControl.Palette
    // ColorSwatchPicker 要求色表跨重组保持同一实例，按 6×4 切成官方 App 的四行。
    val paletteRows = remember(spec?.rowKey) { LIGHT_PALETTE_HEX.chunked(6).map { row -> row.map { Color(it) } } }
    var tab by remember(spec?.rowKey, show) { mutableStateOf(0) }
    var custom by remember(spec?.rowKey, show) { mutableStateOf(if (speed) current else "") }
    val parsed = CouiVehicleSettingPolicy.customValue(custom, speed)
    CouiBottomSheet(
        show = show,
        title = spec?.let { stringResource(it.title) },
        subtitle = when {
            palette -> stringResource(R.string.cvp_light_palette_hint)
            spec?.noState == true -> stringResource(R.string.cvp_phone_unknown)
            speed -> stringResource(R.string.cvp_speed_custom_hint)
            else -> stringResource(R.string.cvp_button_test_warning)
        },
        onDismiss = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        if (spec != null) {
            if (palette) {
                val currentId = current.toIntOrNull()
                val currentLabel = if (currentId != null && currentId in 1..LIGHT_PALETTE_HEX.size)
                    stringResource(R.string.cv_color_id, currentId)
                else stringResource(R.string.cv_not_available)
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.cvp_light_palette_current, currentLabel),
                            style = COUITheme.textStyles.bodyM,
                        )
                        paletteRows.forEachIndexed { rowIndex, row ->
                            ColorSwatchPicker(
                                colors = row,
                                selectedIndex = currentId?.minus(1)?.takeIf { it / 6 == rowIndex }?.rem(6) ?: -1,
                                // 选色只落到待确认写入，确认与回读仍由调用方统一处理。
                                onSwatchSelected = { index -> onSelect(spec, (rowIndex * 6 + index + 1).toString()) },
                                enabled = !busy,
                            )
                        }
                    }
                }
            } else {
                if (speed) io.github.suqi8.coui.kmp.basic.ChipTabRow(
                    tabs = listOf(stringResource(R.string.cvp_preset), stringResource(R.string.cvp_custom)),
                    selectedTabIndex = tab,
                    onTabSelected = { tab = it },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        if (spec.noState) {
                            // 不把未知状态伪装成关；提供明确的开启和关闭动作。
                            item { BasicComponent(title = stringResource(R.string.cv_switch_on), enabled = !busy,
                                onClick = { onSelect(spec, "1") }) }
                            item { BasicComponent(title = stringResource(R.string.cv_switch_off), enabled = !busy,
                                onClick = { onSelect(spec, "0") }) }
                        } else if (speed && tab == 0) {
                            item {
                                val labels = listOf(stringResource(R.string.cvp_choose_preset)) + spec.options.map { optionLabel(spec, it.first, context) }
                                val selected = spec.options.indexOfFirst { it.first == current } + 1
                                OverlayDropdownPreference(items = labels, selectedIndex = selected,
                                    title = stringResource(R.string.cvp_preset),
                                    summary = if (selected == 0 && current.isNotBlank()) stringResource(R.string.csd_speed_outside) else null,
                                    enabled = !busy,
                                    onSelectedIndexChange = { index -> spec.options.getOrNull(index - 1)?.let { onSelect(spec, it.first) } })
                            }
                        } else {
                            item { InputPreference(value = custom, onValueChange = { custom = it },
                                title = stringResource(if (speed) R.string.cvp_custom_speed else R.string.cvp_test_value),
                                hint = stringResource(if (speed) R.string.cvp_speed_input_hint else R.string.cvp_button_input_hint),
                                enabled = !busy, maxCount = if (speed) 3 else 4,
                                errorMessage = if (custom.isNotBlank() && parsed == null) stringResource(if (speed) R.string.cvp_speed_invalid else R.string.cvp_button_invalid) else "") }
                            item { BasicComponent(title = stringResource(R.string.cv_apply), enabled = !busy && parsed != null,
                                onClick = { parsed?.let { onSelect(spec, it) } }) }
                        }
                    }
                }
            }
        }
    }
}

private fun JSONObject?.vehicleSettingValue(key: String): String {
    var value: Any? = this
    for (part in key.split('.')) value = (value as? JSONObject)?.opt(part)
    return when (value) {
        is String -> value.takeUnless { it == "null" }.orEmpty()
        is Number -> value.toString().removeSuffix(".0")
        is Boolean -> if (value) "1" else "0"
        else -> ""
    }
}


/**
 * 行的当前值（与页面里的 valueOf 同一口径，供写前快照 / 回读核对使用）。
 * gate 行（最高车速限制）必须按「开关位 + 限速值」合成，否则核对的是开关位而不是用户选的档位。
 */
private fun specValueOf(info: JSONObject?, spec: VehicleSetting): String {
    val gate = spec.gateKey
    if (gate != null) {
        val g = info.vehicleSettingValue(gate)
        if (g.isBlank() || g == "0" || g.equals("false", ignoreCase = true)) return "0"
        return info.vehicleSettingValue(spec.displayKey ?: spec.key)
    }
    if (spec.bodyKind.startsWith("speed:")) return CouiTireSpeedPolicy.currentSpeed(info?.opt(spec.key)).orEmpty()
    return info.vehicleSettingValue(spec.key)
}

/**
 * 写完回读要核对的「字段 → 期望值」。
 * 默认就是「自己的 key == 目标值」；两个特例：
 *   · 自定义左键（commond 136）一次把左键 / 单键 / 长按写成同一个值；
 *   · 最高车速限制（71 + 69）关闭态只核对开关位，选速态还要核对限速值。
 */
private fun verifyTargets(spec: VehicleSetting, value: String): List<Pair<String, String>> = when {
    spec.bodyKind == "maxspeed" -> if (value == "0") listOf((spec.gateKey ?: spec.key) to "0")
        else listOf((spec.gateKey ?: spec.key) to "1", (spec.displayKey ?: spec.key) to value)
    spec.command == "136" -> listOf("customButtonLeft", "customButtonSingle", "customButtonLongPress").map { it to value }
    else -> listOf(spec.key to value)
}

/**
 * 一档的显示文案。
 * options 里第二项是 0 表示「按 key 的语义自动生成」（各模式极速 / 灯色 / 时长…），
 * 这里集中一处，避免下拉选项与行内摘要各拼一套、两边不一致。
 * 注意 `automaticShutdownTimeout` 的自动档位是**分钟**：它的 key 里也含 "Time"（Timeout），
 * 所以必须先判断这条，否则会被当成秒（旧实现就是这个坑）。
 */
private fun optionLabel(spec: VehicleSetting, value: String, context: android.content.Context): String {
    spec.optionLabels[value]?.let { return it }
    val declared = spec.options.firstOrNull { it.first == value }?.second ?: 0
    if (declared != 0) return context.getString(declared)
    val number = value.toIntOrNull() ?: return context.getString(R.string.csd_unknown_value)
    return when {
        // 官方 App 选色页没有色名，只按色板格子的色号展示，不把协议内部值编造成颜色名称。
        spec.key.endsWith("Color") -> context.getString(R.string.cv_color_id, number)
        spec.key == "automaticShutdownTimeout" -> context.getString(R.string.cv_minutes, number)
        spec.key.contains("Speed") && number in 0..999 -> if (value == "999") context.getString(R.string.cv_unlimited)
            else context.getString(R.string.cv_speed, number)
        spec.key.contains("Time") -> context.getString(R.string.cv_seconds, number)
        else -> context.getString(R.string.csd_unknown_value)
    }
}

private fun settingValueLabel(spec: VehicleSetting, raw: String, context: android.content.Context): String = when {
    raw.isBlank() -> context.getString(R.string.cv_not_available)
    // 按键测试就是用户主动输入的试验值，确认框必须如实保留它，不能替换成另一个动作名称。
    spec.bodyKind == "button_test" -> raw
    spec.noState || spec.control == VehicleControl.Switch -> when (raw) {
        "1" -> context.getString(R.string.cv_switch_on)
        "0" -> context.getString(R.string.cv_switch_off)
        else -> context.getString(R.string.csd_unknown_value)
    }
    spec.control == VehicleControl.Value -> when {
        spec.unit.isNotBlank() && raw.toDoubleOrNull()?.isFinite() == true -> "$raw ${spec.unit}"
        spec.key == "mediaBluetoothMusicChannel" -> context.getString(R.string.csd_channel_unrecognized)
        else -> context.getString(R.string.csd_unknown_value)
    }
    spec.bodyKind == "chargePower" -> optionLabel(spec, raw, context)
    spec.control == VehicleControl.Slider && raw.toFloatOrNull()?.isFinite() == true -> "$raw%"
    spec.options.any { it.first == raw } || spec.bodyKind.startsWith("speed:") -> optionLabel(spec, raw, context)
    else -> context.getString(R.string.csd_unknown_value)
}

private fun settingIssueTitle(issue: CouiSettingDisplayPolicy.Issue): Int = when (issue) {
    CouiSettingDisplayPolicy.Issue.SharedVehicle -> R.string.cv_shared_readonly
    CouiSettingDisplayPolicy.Issue.NotLoaded -> R.string.csd_not_loaded
    CouiSettingDisplayPolicy.Issue.UnsupportedModel -> R.string.csd_model_unavailable
    CouiSettingDisplayPolicy.Issue.Unsupported -> R.string.csd_unsupported
    CouiSettingDisplayPolicy.Issue.MissingValue -> R.string.csd_missing_value
    CouiSettingDisplayPolicy.Issue.InvalidValue -> R.string.csd_invalid_value
    CouiSettingDisplayPolicy.Issue.UnknownOption -> R.string.csd_unknown_option
    CouiSettingDisplayPolicy.Issue.ReadOnly -> R.string.csd_read_only
}

private fun settingFieldTitle(key: String): Int = when (key) {
    "kineticEnergyRecovery" -> R.string.cv_kinetic
    "barkePower" -> R.string.cv_brake
    "cruiseControlHold" -> R.string.cv_cruise
    "steepSlopeDescent" -> R.string.cv_steep_descent
    "passwordUnlockSwitch" -> R.string.csd_password_switch
    "lightEffectSetting.pixelLight" -> R.string.csd_pixel_light
    else -> R.string.csd_related_setting
}

private fun settingDescriptor(
    spec: VehicleSetting,
    raw: String,
    issue: CouiSettingDisplayPolicy.Issue?,
    explanation: String?,
    context: android.content.Context,
): String? {
    val actionOnly = spec.noState || spec.bodyKind in setOf("nfc", "share", "tire_band", "button_test")
    val controlShowsValue = !spec.noWrite && !actionOnly && !spec.bodyKind.startsWith("speed:") &&
        spec.control in setOf(VehicleControl.Switch, VehicleControl.Choice, VehicleControl.Slider, VehicleControl.Palette)
    return CouiSettingDisplayPolicy.summary(
        current = if (actionOnly) null else settingValueLabel(spec, raw, context),
        issue = issue?.let { context.getString(settingIssueTitle(it)) },
        explanation = explanation,
        controlShowsValue = controlShowsValue,
    )
}

/** 胎压警戒区间编辑会话；此处开始为本地偏好，不属于设置行格式化策略。 */
private data class TireBandEdit(
    val identity: CouiTireSpeedPolicy.EditIdentity,
    val front: CouiTireSpeedPolicy.Band,
    val rear: CouiTireSpeedPolicy.Band,
)

/** 账号凭据与车辆属主凭据分别捕获，同 VIN 换属主也会使旧面板失效。 */
private fun CouiState.tireBandIdentity(): CouiTireSpeedPolicy.EditIdentity {
    fun CouiAccount.identity() = CouiTireSpeedPolicy.AccountIdentity(id, token, userid)
    return CouiTireSpeedPolicy.EditIdentity(accountEpoch, vehicleEpoch, account?.identity(),
        accounts.firstOrNull { it.id == vehicle?.ownerAccountId }?.identity(), selectedVin, demo,
        vehicle?.raw?.optString("sharedFlag") in setOf("1", "true"))
}

/** 按 VIN 保存本地警戒区间；前后轮共用一次同步提交，只有磁盘确认才报告成功。 */
internal object TireBandStore {
    private const val PREFS = "coui_tire_band"
    private fun key(vin: String, front: Boolean) = "band_" + (if (front) "front_" else "rear_") + vin

    fun read(context: android.content.Context, vin: String, front: Boolean): CouiTireSpeedPolicy.Band {
        val raw = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString(key(vin, front), null)
        return CouiTireSpeedPolicy.readBand(raw)
    }

    fun write(context: android.content.Context, vin: String, front: CouiTireSpeedPolicy.Band, rear: CouiTireSpeedPolicy.Band): Boolean {
        if (vin.isBlank()) return false
        val f = CouiTireSpeedPolicy.band(front.low, front.high) ?: return false
        val r = CouiTireSpeedPolicy.band(rear.low, rear.high) ?: return false
        return context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
            .putString(key(vin, true), "${f.low},${f.high}")
            .putString(key(vin, false), "${r.low},${r.high}")
            .commit()
    }
}

/** 官方分类标题 + 独立卡片 + 区间偏好，数值和拖动区域由 COUI 排版。 */
@Composable
private fun TireBandSlider(
    title: String,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
) {
    Column {
        PreferenceCategory(title = title)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item {
                    RangeSliderPreference(
                        value = range,
                        onValueChange = onRangeChange,
                        title = stringResource(R.string.ctsp_tire_warning_range),
                        summary = stringResource(R.string.ctsp_tire_bounds_hint),
                        valueText = stringResource(R.string.ctsp_tire_range_value, range.start, range.endInclusive),
                        enabled = enabled,
                        valueRange = 1.5f..3.0f,
                        steps = 14,
                    )
                }
            }
        }
    }
}

private fun tireBandSummary(context: android.content.Context, front: CouiTireSpeedPolicy.Band, rear: CouiTireSpeedPolicy.Band): String =
    context.getString(R.string.csd_tire_band_summary, front.low, front.high, rear.low, rear.high)

private data class SeatVisibilityEdit(
    val identity: CouiTireSpeedPolicy.EditIdentity,
    val native: NativeStore.Session,
    val mode: CouiVehicleSettingPolicy.SeatVisibility,
)

private fun CouiTireSpeedPolicy.EditIdentity.matchesSeatReceipt(session: NativeStore.Session): Boolean {
    val account = account ?: return false
    val owner = owner ?: return false
    return CouiTireSpeedPolicy.editable(this) && session.vehicleReady() && session.vin == vin &&
        session.accountId == account.id && session.token == account.token && session.uid == account.userId &&
        session.vehicleAccountId == owner.id && session.vehicleToken == owner.token && session.vehicleUid == owner.userId &&
        NativeStore.receiptState(session) == 1
}

private fun seatVisibilityLabel(mode: CouiVehicleSettingPolicy.SeatVisibility): Int = when (mode) {
    CouiVehicleSettingPolicy.SeatVisibility.ShowAll -> R.string.cvs_seat_show_all
    CouiVehicleSettingPolicy.SeatVisibility.HideStatus -> R.string.cvs_seat_hide_status
    CouiVehicleSettingPolicy.SeatVisibility.HideOpenAction -> R.string.cvs_seat_hide_action
    CouiVehicleSettingPolicy.SeatVisibility.HideAll -> R.string.cvs_seat_hide_all
}

@Composable
private fun CouiSeatVisibilitySheet(
    edit: SeatVisibilityEdit?,
    saving: Boolean,
    current: CouiVehicleSettingPolicy.SeatVisibility?,
    onDismiss: () -> Unit,
    onChoose: (CouiVehicleSettingPolicy.SeatVisibility) -> Unit,
    onSave: () -> Unit,
) {
    CouiBottomSheet(show = edit != null, title = stringResource(R.string.cvs_seat_title),
        subtitle = stringResource(R.string.cvs_seat_hint), onDismiss = onDismiss) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                CouiVehicleSettingPolicy.SeatVisibility.entries.forEach { option ->
                    item(key = option.key) {
                        RadioButtonPreference(title = stringResource(seatVisibilityLabel(option)),
                            selected = option == edit?.mode, enabled = edit != null && !saving,
                            onClick = { onChoose(option) })
                    }
                }
            }
        }
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cv_cancel), enabled = !saving, onClick = onDismiss),
            positive = DialogButtonBarAction(stringResource(R.string.cvs_save_local),
                enabled = edit != null && edit.mode != current && !saving, recommended = true, onClick = onSave),
        )
    }
}
