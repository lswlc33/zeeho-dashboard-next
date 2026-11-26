package io.github.lswlc33.zeehowebnext

/** 路由保存稳定 id，显示文案始终由 Android resources 提供。 */
internal data class CouiFeatureEntry(
    val id: String,
    val title: Int,
    val summary: Int,
    val group: Int,
)

internal object CouiFeatureCatalog {
    val entries = listOf(
        CouiFeatureEntry("vehicle_share", R.string.cap_share_title, R.string.cap_share_title, R.string.cf_group_vehicle),
        CouiFeatureEntry("vehicle_nfc", R.string.cap_nfc_title, R.string.cap_nfc_title, R.string.cf_group_vehicle),
        CouiFeatureEntry("battery", R.string.cf_battery, R.string.cf_battery_hint, R.string.cf_group_vehicle),
        CouiFeatureEntry("tire", R.string.cf_tire, R.string.cf_tire_hint, R.string.cf_group_vehicle),
        CouiFeatureEntry("ride", R.string.cf_ride, R.string.cf_ride_hint, R.string.cf_group_vehicle),
        CouiFeatureEntry("charge", R.string.cf_charge, R.string.cf_charge_hint, R.string.cf_group_vehicle),
        CouiFeatureEntry("vehicle_props", R.string.cf_vehicle_props, R.string.cf_vehicle_props_hint, R.string.cf_group_vehicle),
        CouiFeatureEntry("messages", R.string.cf_messages, R.string.cf_messages_hint, R.string.cf_group_account),
        CouiFeatureEntry("tasks", R.string.cf_tasks, R.string.cf_tasks_hint, R.string.cf_group_account),
        CouiFeatureEntry("ota", R.string.cf_ota, R.string.cif_summary, R.string.cf_group_device),
        CouiFeatureEntry("wallpapers", R.string.cf_wallpapers, R.string.cf_wallpapers_hint, R.string.cf_group_device),
        CouiFeatureEntry("audio", R.string.cf_audio, R.string.cf_audio_hint, R.string.cf_group_device),
        CouiFeatureEntry("services", R.string.cf_services, R.string.cf_services_hint, R.string.cf_group_device),
        CouiFeatureEntry("inductive", R.string.cf_inductive, R.string.cf_inductive_hint, R.string.cf_group_device),
        CouiFeatureEntry("cast", R.string.cf_cast, R.string.cf_cast_hint, R.string.cf_group_device),
        CouiFeatureEntry("background", R.string.cbs_background_title, R.string.cbs_background_summary, R.string.cf_group_app),
        CouiFeatureEntry("notifications", R.string.cbs_notifications_title, R.string.cbs_notifications_summary, R.string.cf_group_app),
        CouiFeatureEntry("widgets", R.string.cf_widgets, R.string.cf_widgets_hint, R.string.cf_group_app),
        CouiFeatureEntry("logs", R.string.cf_logs, R.string.cf_logs_hint, R.string.cf_group_app),
        CouiFeatureEntry("cache", R.string.cf_cache, R.string.cf_cache_hint, R.string.cf_group_app),
        CouiFeatureEntry("settings", R.string.cf_settings, R.string.cf_settings_hint, R.string.cf_group_app),
        CouiFeatureEntry("battery_history", R.string.cf_history, R.string.cf_history, R.string.cf_group_vehicle),

    )

    fun find(id: String): CouiFeatureEntry? = entries.firstOrNull { it.id == id }
}
