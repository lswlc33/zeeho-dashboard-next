package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.*

/** 官方布局 `wallpaperName` 的 `maxLength=15`；名称只走 save 请求的 query，不再作为 multipart 字段。 */
internal const val ANDROID_WALLPAPER_NAME_MAX = 15

/**
 * 面板固定两个官方槽位，顺序也是上传 `files`/`types` 的顺序：
 * `2` = 仪表主页大图，`1` = 速度卡（小卡）。
 * 服务端 `subjectWallpaperConfig` 若出现 3/4 号小卡一律忽略，界面与上传都不出现第三、第四槽。
 */
internal val androidMediaWallpaperSlotTypes = listOf("2", "1")

internal data class AndroidMediaWallpaperSlot(val type: String, val name: String = "")
internal data class AndroidMediaWallpaperRaster(
    val width: Int,
    val height: Int,
    /** 官方对速度卡等小图做圆角裁剪；主页大图保持直边。 */
    val rounded: Boolean = false,
)

internal val androidMediaWallpaperFallbackSlots = androidMediaWallpaperSlotTypes.map { AndroidMediaWallpaperSlot(it) }

private val androidMediaWallpaperConfigTypes = androidMediaWallpaperSlotTypes.toSet()

/**
 * 官方 `subjectWallpaperConfig` 只用来取两槽的显示名；顺序与槽位固定为主页在前、速度卡在后。
 * 缺失或格式错误时退回「主页 / 速度卡」，不猜测额外槽位。
 */
internal fun androidMediaWallpaperSlots(home: JsonObject): List<AndroidMediaWallpaperSlot> {
    val raw = home["subjectWallpaperConfig"] ?: return androidMediaWallpaperFallbackSlots
    val decoded = when (raw) {
        is JsonArray -> raw
        is JsonPrimitive -> runCatching { Json.parseToJsonElement(raw.content) as? JsonArray }.getOrNull()
        else -> null
    } ?: return androidMediaWallpaperFallbackSlots
    val names = decoded.mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        val type = row.text("type").trim()
        if (type !in androidMediaWallpaperConfigTypes) null else type to row.text("name", "wallpaperName").trim()
    }.toMap()
    return androidMediaWallpaperFallbackSlots.map { AndroidMediaWallpaperSlot(it.type, names[it.type].orEmpty()) }
}

/**
 * 官方编辑器裁剪尺寸（BigWallPaperEditActivity / SmallWallPaperEditActivity / SmallWallpaperUtils），输出 PNG：
 * - 主页大图按 `wallpaperResolutionWidth/Height`（缺省 1280×672，实测常见 1024×600、800×480）；
 * - 速度卡在 `mmiConfigId==1` 时 307×460（官方行为），其余按默认圆角裁剪 274×392。
 */
internal fun androidMediaWallpaperRaster(
    type: String,
    home: JsonObject,
    canvas: AndroidMediaWallpaperCanvas? = null,
): AndroidMediaWallpaperRaster {
    // 只接受两个官方槽位；新增槽位时需要同时在上面的 slotTypes 与这里的官方裁剪尺寸登记。
    require(type in androidMediaWallpaperConfigTypes) { "WALLPAPER_TYPE" }
    val mmi = home.text("mmiConfigId").trim().toIntOrNull()
    fun resolution(key: String, fallback: Int): Int =
        home.text(key).trim().toIntOrNull()?.takeIf { it in 1..4096 } ?: fallback
    return when (type) {
        "2" -> AndroidMediaWallpaperRaster(
            resolution("wallpaperResolutionWidth", canvas?.width ?: 1280),
            resolution("wallpaperResolutionHeight", canvas?.height ?: 672),
        )
        "1" -> if (mmi == 1) AndroidMediaWallpaperRaster(307, 460)
        else AndroidMediaWallpaperRaster(274, 392, rounded = true)
        else -> error("WALLPAPER_TYPE")
    }
}

private fun androidMediaJsonFlag(value: JsonElement?): Boolean? = when (value) {
    is JsonPrimitive -> when {
        value.booleanOrNull != null -> value.booleanOrNull
        value.isString -> when (value.content.trim().lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
        else -> value.intOrNull?.let { if (it == 1) true else if (it == 0) false else null }
    }
    else -> null
}

/** 官方列表顶层布尔：车辆当前是否在使用自定义壁纸（不指明是哪一张）。 */
internal fun androidMediaWallpaperListUsing(root: JsonObject?): Boolean? =
    androidMediaJsonFlag(root?.get("isUsingWallpaper"))

/**
 * 官方逐项字段 `useState`（1=当前使用）与 `useRecordId`（使用记录）才是「哪一张在用」的标记。
 * 实测：刚成功调用 `useWallpaper`、但还没回传 `bluetooth/report` 时，列表项的 `useState` 仍为 0、
 * `useRecordId` 为 null，而顶层 `isUsingWallpaper` 已经变成 true——所以顶层标记只能证明「有自定义壁纸在用」，
 * 不能用来给某一项打勾。旧布尔字段仅作兼容回退。
 */
internal fun androidMediaWallpaperRowInUse(row: JsonObject): Boolean {
    if (androidMediaJsonFlag(row["useState"]) == true) return true
    val record = row.text("useRecordId").trim()
    if (record.isNotEmpty() && record != "null" && record != "false") return true
    for (key in listOf("isUse", "using", "inUse", "usingFlag", "useFlag")) {
        if (androidMediaJsonFlag(row[key]) == true) return true
    }
    return false
}

internal fun androidMediaWallpaperListInUse(data: JsonElement?): Boolean? {
    val root = data as? JsonObject ?: return null
    androidMediaWallpaperListUsing(root)?.let { return it }
    val array = root["list"] as? JsonArray ?: root["records"] as? JsonArray ?: root["rows"] as? JsonArray ?: return null
    return array.filterIsInstance<JsonObject>().any(::androidMediaWallpaperRowInUse)
}

/** Only a row matching the requested wallpaper ID can verify an apply operation. */
internal fun androidMediaWallpaperTargetInUse(data: JsonElement?, targetId: String): Boolean? {
    val root = data as? JsonObject ?: return null
    val array = root["list"] as? JsonArray ?: root["records"] as? JsonArray ?: root["rows"] as? JsonArray ?: return null
    val target = array.filterIsInstance<JsonObject>().firstOrNull { row ->
        row.text("id", "uuid", "wallpaperId").trim() == targetId.trim()
    } ?: return null
    return androidMediaWallpaperRowInUse(target)
}

/** 官方 `dashThemeUseFlag==1`：当前仪表主题不支持自定义壁纸，应用前必须提示并由服务端恢复默认主题。 */
internal fun androidMediaWallpaperThemeConflict(home: JsonObject?): Boolean =
    androidMediaJsonFlag(home?.get("dashThemeUseFlag")) == true

/** 官方 `useWallpaper` 请求体：`wallpaperId` 是 Bean 的 `Long` 字段，必须发 JSON 数字。 */
internal fun androidMediaWallpaperUseBody(vin: String, wallpaperId: Long): JsonObject {
    require(wallpaperId >= 0) { "WALLPAPER_ID" }
    return mediaJson("wallpaperId" to wallpaperId, "vinNo" to vin)
}

internal fun androidMediaWallpaperUseBody(vin: String, wallpaperId: String): JsonObject {
    val id = wallpaperId.trim().toLongOrNull()?.takeIf { it > 0 } ?: error("WALLPAPER_ID")
    return androidMediaWallpaperUseBody(vin, id)
}

/** 官方 `UseWallpaperReportReqBean`：`{jobId, success, reason}`，缺 reason 时服务端可能不认可这次应用。 */
internal fun androidMediaWallpaperReportBody(jobId: String, success: Boolean, reason: String = ""): JsonObject =
    mediaJson("jobId" to jobId, "success" to success, "reason" to reason)
