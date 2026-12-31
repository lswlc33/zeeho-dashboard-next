package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.*

/**
 * 仪表主题（主题商城 / 我的主题）的纯解析与策略层：不依赖 Compose、主机端口或网络，
 * 便于离线真值表核对（test/coui-theme-shop-contract.mjs）。
 *
 * 只做仪表主题：themeScope=2 的纯 App 主题一律过滤；themeScope=3 的双主题保留，但只读取/渲染
 * 它的仪表侧素材；应用时 useScope 固定 1（只应用仪表）。App 侧内容（appThemeImage/appChargeImage/
 * appThemeResource/appDetailImages）不参与任何渲染。
 */
internal const val THEME_SCOPE_DASH = 1
internal const val THEME_SCOPE_APP = 2
internal const val THEME_SCOPE_DUAL = 3

/** useTheme 的作用域：1=只应用仪表，2=只应用 App，3=全部。[推断] 双主题也只应用仪表侧。 */
internal const val THEME_USE_SCOPE_DASH = 1

/** 恢复默认仪表主题使用 themeId=0。[推断] 与官方壁纸恢复默认（wallpaperId="0"）同口径。 */
internal const val THEME_DEFAULT_ID = 0L

/** 官方 ThemeUseProgerssStrategy.APPLY_THEME_DURATION_UNIT=1500：轮询节拍与上限（90s）。 */
internal const val THEME_APPLY_TICK_MS = 1_500L
internal const val THEME_APPLY_MAX_TICKS = 60

/** 下发阶段：Unconfirmed = 进度走完但回读没有确认，Failed = 未走完/请求被拒绝。 */
internal enum class ThemeApplyStage { Idle, Sending, Verifying, Done, Unconfirmed, Failed }

internal data class ThemeRating(val code: String, val name: String, val grade: String)

internal fun JsonObject.modelText(vararg keys: String): String {
    for (key in keys) {
        val value = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
        if (!value.isNullOrBlank() && value != "null") return value
    }
    return ""
}

internal fun androidThemeInt(value: JsonElement?): Int? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return if (primitive.isString) primitive.content.trim().toIntOrNull() else primitive.intOrNull
}

internal fun androidThemeLong(value: JsonElement?): Long? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    val text = primitive.content.trim()
    return if (Regex("[0-9]{1,12}").matches(text)) text.toLongOrNull() else null
}

internal fun androidThemeDecimal(value: JsonElement?): Double? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    val parsed = primitive.content.trim().toDoubleOrNull() ?: return null
    return parsed.takeIf { it.isFinite() && it >= 0.0 }
}

internal fun androidThemeFlag(value: JsonElement?): Boolean? {
    val primitive = value as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    primitive.booleanOrNull?.let { return it }
    return when (primitive.content.trim().lowercase()) {
        "1", "true", "yes", "on" -> true
        "0", "false", "no", "off" -> false
        else -> null
    }
}

internal fun androidThemeId(row: JsonObject): Long? = androidThemeLong(row["themeId"])?.takeIf { it > 0 }

/** 1=纯仪表，2=纯 App，3=仪表+App；服务端缺字段时不臆造作用域。 */
internal fun androidThemeScope(row: JsonObject): Int? = androidThemeInt(row["themeScope"])

/** 只展示/只处理仪表主题：纯 App 主题（themeScope=2）过滤掉；双主题（3）保留但只显示仪表部分。 */
internal fun androidThemeDashboardVisible(row: JsonObject): Boolean = androidThemeScope(row) in setOf(THEME_SCOPE_DASH, THEME_SCOPE_DUAL)

internal fun androidThemeNewFlag(row: JsonObject): Boolean = androidThemeFlag(row["newFlag"]) == true

internal fun androidThemeUseFlag(row: JsonObject): Boolean =
    androidThemeFlag(row["useFlag"]) == true || androidThemeFlag(row["useState"]) == true

internal fun androidThemePurchased(row: JsonObject): Boolean = androidThemeFlag(row["purchased"]) == true

internal fun androidThemeActivityPrice(row: JsonObject): Double? =
    androidThemeDecimal(row["activityPrice"])?.takeIf { it > 0.0 }

internal fun androidThemeSalePrice(row: JsonObject): Double? =
    androidThemeDecimal(row["salePrice"])?.takeIf { it > 0.0 }

internal fun androidThemeOriginalPrice(row: JsonObject): Double? =
    androidThemeDecimal(row["originalPrice"])?.takeIf { it > 0.0 }

/** 实际价：活动价 > 售价 > 原价。 */
internal fun androidThemePrice(row: JsonObject): Double? =
    androidThemeActivityPrice(row) ?: androidThemeSalePrice(row) ?: androidThemeOriginalPrice(row)

internal fun androidThemeFree(row: JsonObject): Boolean = (androidThemePrice(row) ?: 0.0) <= 0.0

/** 未购买且价格>0 只能预览；已购或免费可应用。本面板不做下单/支付/退款。 */
internal fun androidThemeApplicable(row: JsonObject): Boolean = androidThemePurchased(row) || androidThemeFree(row)

internal fun androidThemeDiscount(row: JsonObject): Double? {
    val original = androidThemeOriginalPrice(row) ?: androidThemeSalePrice(row) ?: return null
    val current = androidThemePrice(row) ?: return null
    return (original - current).takeIf { it > 0.0 }
}

internal fun androidThemePriceText(value: Double): String {
    val rounded = kotlin.math.round(value * 100) / 100
    return if (rounded == kotlin.math.floor(rounded)) rounded.toLong().toString() else rounded.toString()
}

/** 列表/我的主题行：PageWrapper {count,list} 或直接数组；只保留仪表侧条目。 */
internal fun androidThemeRows(value: JsonElement?): List<JsonObject> {
    val rows = when (value) {
        is JsonArray -> value
        is JsonObject -> listOf("list", "records", "rows", "items", "productList")
            .firstNotNullOfOrNull { value[it] as? JsonArray }
        else -> null
    }
    return rows?.take(200)?.mapNotNull { it as? JsonObject }.orEmpty()
        .filter { androidThemeId(it) != null && androidThemeDashboardVisible(it) }
        .distinctBy { it.themeIdKey() }
}

private fun JsonObject.themeIdKey(): Long = androidThemeId(this) ?: 0L

internal fun androidThemeCount(root: JsonObject): Int = androidThemeInt(root["count"]) ?: 0

/** JSON 字符串或数组 → 字符串列表（detailImages/appDetailImages 都是 JSON 字符串）。 */
internal fun androidThemeStringList(value: JsonElement?): List<String> {
    val decoded = when (value) {
        is JsonArray -> value
        is JsonPrimitive -> if (value.isString) runCatching { Json.parseToJsonElement(value.content) }.getOrNull() else null
        else -> null
    }
    return (decoded as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
}

/** 只接受 https（443、无凭据、无 fragment、带路径）的素材地址；其它一律不加载。 */
internal fun androidThemeHttpsUrl(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || value.length > 8192 || value.any { it.isWhitespace() || it < ' ' }) return null
    val match = Regex("https://([^/?#]+)([^?#]*)(?:[?#].*)?", RegexOption.IGNORE_CASE).matchEntire(value) ?: return null
    val authority = match.groupValues[1]
    if ('@' in authority || '[' in authority || ']' in authority || ':' in authority) return null
    val host = authority.lowercase()
    if ('.' !in host || host == "localhost" || !host.matches(Regex("[a-z0-9.-]+"))) return null
    if (match.groupValues[2].isEmpty()) return null
    return value
}

/** 详情页只取仪表侧素材：listImageUrl、detailImages；App 侧字段一律不读。 */
internal fun androidThemeImages(detail: JsonObject): List<String> {
    val result = mutableListOf<String>()
    fun add(raw: String) { androidThemeHttpsUrl(raw)?.let { if (it !in result) result += it } }
    add(detail.modelText("listImageUrl"))
    androidThemeStringList(deepField(detail, "detailImages")).forEach(::add)
    return result
}

/** 详情字段既可能在根上，也可能被包在 detail/theme/data 里。 */
private fun deepField(detail: JsonObject, key: String): JsonElement? =
    detail[key] ?: (detail["theme"] as? JsonObject)?.get(key) ?: (detail["data"] as? JsonObject)?.get(key)

internal fun androidThemeVideoCover(detail: JsonObject): String? = androidThemeHttpsUrl(detail.modelText("dashVideoCover"))

internal fun androidThemeVideoUrl(detail: JsonObject): String? = androidThemeHttpsUrl(detail.modelText("dashVideoUrl"))

/** 富文本 → 纯文本（不渲染网页、不加载远端 HTML）；脚本/样式整段丢弃。 */
internal fun androidThemePlainText(raw: String): String {
    val value = raw.trim()
    if (value.isEmpty() || value.startsWith("http")) return ""
    val stripped = value.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?s)<[^>]*>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("[ \\t\\r\\n]+"), " ").trim()
    return stripped.take(4000)
}

/** 介绍优先 richTextContent，其次 richTextContentH5、themeIntro。 */
internal fun androidThemeIntro(detail: JsonObject): String {
    androidThemePlainText(detail.modelText("richTextContent")).let { if (it.isNotEmpty()) return it }
    androidThemePlainText(detail.modelText("richTextContentH5")).let { if (it.isNotEmpty()) return it }
    return detail.modelText("themeIntro").trim().take(4000)
}

/** serviceEvaluate 是 JSON 字符串 → StarItemVO{code,codename,grade}。 */
internal fun androidThemeRatings(detail: JsonObject): List<ThemeRating> {
    val field = detail["serviceEvaluate"]
    val decoded = (field as? JsonArray)
        ?: runCatching { Json.parseToJsonElement(detail.modelText("serviceEvaluate")) }.getOrNull() as? JsonArray
        ?: return emptyList()
    return decoded.mapNotNull { it as? JsonObject }
        .map { ThemeRating(code = it.modelText("code"), name = it.modelText("codename", "code"), grade = it.modelText("grade")) }
        .filter { it.name.isNotBlank() && it.grade.isNotBlank() }
        .distinctBy { it.code + it.name }
        .take(12)
}

internal fun androidThemeSales(detail: JsonObject): Int? = androidThemeInt(detail["salesCount"])?.takeIf { it >= 0 }

/** 进度对象：{message, progress}；progress 缺失返回 null，不把未知当成完成。 */
internal fun androidThemeProgress(value: JsonElement?): Pair<Int, String>? {
    val root = when (value) {
        is JsonObject -> (value["data"] as? JsonObject) ?: value
        else -> return null
    }
    val progress = androidThemeInt(root["progress"]) ?: return null
    return progress.coerceIn(0, 100) to root.modelText("message")
}

/**
 * 回读校验：apply 需要「我的主题列表里该主题 useFlag=1」或「vehicle_home.dashThemeUseFlag=1」；
 * 恢复默认需要「dashThemeUseFlag=0 且没有主题在使用」。[推断] dashThemeUseFlag 语义取自官方
 * MyCarHomePageRsp（“当前仪表正在用主题”）。未知不当作成功。
 */
internal fun androidThemeApplied(home: JsonObject, rows: List<JsonObject>, themeId: Long): Boolean {
    val used = rows.filter(::androidThemeUseFlag).mapNotNull(::androidThemeId)
    val flag = androidThemeInt(home["dashThemeUseFlag"])
    return if (themeId == THEME_DEFAULT_ID) flag == 0 && used.isEmpty()
    else themeId in used
}

/**
 * 入口/页面门控：主判据是仪表代际（新仪表 gen3 才显示）；themeShopFlag 只作辅助——服务端明确
 * 为 "0" 时也隐藏。代际未知（-1，缺字段/未加载）按“不支持”处理，与仓库里“无法识别的版本一律
 * 不支持”的口径一致。
 */
internal fun androidThemeShopGate(generation: Int, shopFlag: String, hasVehicle: Boolean): Boolean {
    if (!hasVehicle) return false
    if (generation != 3) return false
    return shopFlag.trim() != "0"
}

/** 详情响应既可能是根对象，也可能被包成 {theme:...}/{detail:...}/{data:...}。 */
internal fun androidMediaDetailOrSelf(value: JsonElement?): JsonObject? {
    val root = when (value) {
        is JsonObject -> value
        is JsonArray -> value.firstOrNull() as? JsonObject
        else -> null
    } ?: return null
    return (root["theme"] as? JsonObject) ?: (root["detail"] as? JsonObject) ?: (root["data"] as? JsonObject) ?: root
}
