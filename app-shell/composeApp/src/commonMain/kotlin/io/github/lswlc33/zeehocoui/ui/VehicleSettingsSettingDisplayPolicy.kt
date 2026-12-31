package io.github.lswlc33.zeehocoui.vehicle.settings

/** 只决定展示顺序与摘要；车辆条目顺序来自 Catalog，显隐与编辑门禁由 Resolver 判断。 */
object CouiSettingDisplayPolicy {
    private data class Order(val primary: List<String>, val trailing: List<String> = emptyList())

    private val features = Order(
        listOf("vehicle_share", "vehicle_nfc", "battery", "battery_history", "charge", "tire", "ride",
            "messages", "tasks", "inductive", "inductive3", "cast", "wallpapers", "audio", "services",
            "ota", "settings", "background", "notifications", "widgets"),
        listOf("cache", "logs"),
    )

    fun <T> vehicleGroups(entries: List<T>, id: (T) -> String): List<T> =
        CouiVehicleSettingCatalog.orderGroups(entries, id)
    fun <T> vehicleRows(group: String, entries: List<T>, id: (T) -> String): List<T> =
        CouiVehicleSettingCatalog.orderRows(group, entries, id)
    fun <T> featureEntries(entries: List<T>, id: (T) -> String): List<T> = ordered(entries, features, id)

    /** 未登记项保留原相对顺序，不删除、不按状态/语言重排，也不挤到危险或试验项之后。 */
    private fun <T> ordered(entries: List<T>, order: Order, id: (T) -> String): List<T> {
        val ranks = order.primary.withIndex().associate { it.value to it.index } +
            order.trailing.withIndex().associate { it.value to order.primary.size + 1 + it.index }
        return entries.sortedBy { ranks[id(it)] ?: order.primary.size }
    }

    enum class Issue { SharedVehicle, NotLoaded, UnsupportedModel, Unsupported, MissingValue, InvalidValue, UnknownOption, ReadOnly }

    /** 诊断提示优先于普通说明；这里只解释既有门禁，不授予任何写权限。 */
    fun issue(
        shared: Boolean = false,
        loaded: Boolean = true,
        modelAllowed: Boolean = true,
        supported: Boolean = true,
        missingValue: Boolean = false,
        invalidValue: Boolean = false,
        unknownOption: Boolean = false,
        readOnly: Boolean = false,
    ): Issue? = when {
        shared -> Issue.SharedVehicle
        !loaded -> Issue.NotLoaded
        !modelAllowed -> Issue.UnsupportedModel
        !supported -> Issue.Unsupported
        missingValue -> Issue.MissingValue
        invalidValue -> Issue.InvalidValue
        unknownOption -> Issue.UnknownOption
        readOnly -> Issue.ReadOnly
        else -> null
    }

    /** 选项组件已显示的值不再进摘要；保留完整原因/说明，绝不按“错误关键词”过滤。 */
    fun summary(current: String?, issue: String?, explanation: String?, controlShowsValue: Boolean): String? =
        listOfNotNull(current.takeUnless { controlShowsValue }, issue, explanation)
            .map(String::trim).filter(String::isNotEmpty).distinct().joinToString(" · ").ifEmpty { null }

    fun distinctSummary(title: String, summary: String): String? =
        summary.trim().takeIf { it.isNotEmpty() && it != title.trim() }
}
