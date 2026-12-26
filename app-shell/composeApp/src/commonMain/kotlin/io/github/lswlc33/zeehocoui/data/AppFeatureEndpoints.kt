package io.github.lswlc33.zeehocoui.data

/** Production signatures shared by both hosts, ported from CouiEndpoints/CouiMallEndpoints.
 * Paths are templates, never a URL supplied by a screen. GET mutations are explicit writes. */
public data class AppFeatureEndpoint(
    val id: String, val path: String, val method: String = "GET", val h5: Boolean = false,
    val query: Map<String, String> = emptyMap(), val vehicle: Boolean = false,
    val write: Boolean = method != "GET", val upload: Boolean = false, val readBody: Boolean = false,
)

public object AppFeatureEndpoints {
    private val vehicleIds = setOf(
        "car_share_list", "car_share_save", "car_share_cancel", "nfc_list", "nfc_rename", "nfc_write_status",
        "wallpaper_bt_report", "vehicle_home", "battery_info", "tire_monitor", "tire_stats_24h", "tire_stats_7d",
        "tire_sensor_setting", "set_tire_sensor_setting", "vehicle_set_items", "vehicle_set_info", "custom_driving_mode", "set_custom_driving_mode_enable", "set_custom_driving_mode_setting", "vcu_lock_status",
        "ride_home", "ride_month", "ride_track", "analyse", "service_recharge", "ota_records", "wallpaper_page",
        "wallpaper_count", "wallpaper_detail", "wallpaper_vehicle", "wallpaper_use", "wallpaper_progress",
        "wallpaper_delete", "wallpaper_save", "theme_list", "theme_shop_page", "theme_shop_banners", "theme_shop_detail",
        "theme_use", "theme_use_progress", "ota_info", "ota_content", "ota_check_version", "ota_status",
        "ota_list", "ota_redpoint", "ota_upstatus", "car_horn", "car_ctrl_v2", "car_cmd", "net_unlock", "set_motoPlay",
        "set_property", "set_property2", "set_sound_size", "set_lowpower", "set_low_power_phone_remind", "charge_power_options",
        "set_charge_power", "custom_audio_list", "custom_audio_add", "custom_audio_delete",
        // Binding/unbinding a membership: the DELETE and the alias update address one VIN of the owner.
        "car_unbind", "car_set_save",
    )
    private val getWrites = setOf("adjust_by_share", "msg_read_all", "msg_del_all", "msg_read_one", "msg_del_one", "signin_prize", "signin_lottery")
    private fun e(id: String, path: String, method: String = "GET", h5: Boolean = false, query: Map<String, String> = emptyMap()) =
        AppFeatureEndpoint(id, path, method, h5, query, id in vehicleIds, method != "GET" || id in getWrites,
            id in setOf("custom_audio_add", "wallpaper_save"))
    private const val ROOT = "/v1.0/mall/cfmotoservermall"
    private fun mallEndpoints(): List<AppFeatureEndpoint> {
        fun e(id: String, path: String, method: String = "GET", query: Map<String, String> = emptyMap()) =
            AppFeatureEndpoint(id, ROOT + path, method, query = query,
                write = method != "GET" && id !in setOf("mall_cart_discount", "mall_order_discount", "mall_order_check"),
                readBody = id in setOf("mall_cart_discount", "mall_order_discount", "mall_order_check"))
        return listOf(
        e("mall_categories", "/surrMall/productCategorys", query = mapOf("channel" to "1")),
        e("mall_products", "/surrMall/products/category", query = mapOf("channel" to "1", "page" to "1", "pageSize" to "20", "productCategoryId" to "{productCategoryId}")),
        e("mall_detail", "/mallProduct/productDetail", query = mapOf("productId" to "{productId}")),
        e("mall_skus", "/mallProduct/productCheckInfo", query = mapOf("productId" to "{productId}")),
        e("mall_cart", "/cart/cartListInfo_v2"),
        e("mall_cart_count", "/cart/productCountsInCart"),
        e("mall_cart_add", "/mallRight/cart_v2", "POST"),
        e("mall_cart_quantity", "/cart/cartProductQuantity", "PUT"),
        e("mall_cart_remove", "/cart/cartInfo", "PUT"),
        e("mall_cart_discount", "/app/coupon/calculateCartDiscount", "POST"),
        e("mall_addresses", "/addresses"),
        e("mall_address_save", "/address/one", "POST"),
        e("mall_address_default", "/address/default", "PUT"),
        e("mall_address_delete", "/address/one", "DELETE", query = mapOf("uuid" to "{uuid}")),
        e("mall_order_discount", "/app/coupon/calculateOrderDiscount", "POST"),
        e("mall_order_check", "/order/check", "POST"),
        e("mall_order_create", "/order/one", "POST"),
        // Captured order browsing: the list is paged by the status tab, the detail sheet is keyed by order id.
        e("mall_orders", "/orders", query = mapOf("page" to "1", "pageSize" to "10", "status" to "")),
        e("mall_order_detail", "/mallProduct/order/{orderId}"),
    )
    }
    public val all: List<AppFeatureEndpoint> = listOf(
        e("vehicle_list", "/v1.0/app/cfmotoserverapp/vehicle/list"),
        e("integral_total", "/v1.0/mine/cfmotoservermine/integral/totalIntegral"),
        e("user_info", "/v1.0/mine/cfmotoservermine/setting/other/{uid}"),
        e("signin_info", "/cfmotoservermine/signin/info", h5 = true, query = mapOf("month" to "{month_dash}", "server_name" to "SMART")),
        e("signin_info_h5", "/cfmotoservermine/H5/signin/info", h5 = true, query = mapOf("month" to "{month_dash}", "server_name" to "SMART")),
        e("signin", "/cfmotoservermine/H5/signin", "POST", h5 = true),
        e("signin_prize", "/cfmotoservermine/H5/signin/supplementPrize", h5 = true, query = mapOf("supplementDate" to "{supplementDate}")),
        e("signin_lottery", "/cfmotoservermine/H5/signin/lottery", h5 = true, query = mapOf("boxType" to "0", "version" to "v2")),
        e("account_uid_like", "/v1.0/mine/cfmotoservermine/mine/myLikeInfo"),
        e("account_uid_favorite", "/v1.0/mine/cfmotoservermine/mine/myfavoriteInfo"),
        e("account_uid_activity", "/v1.0/mine/cfmotoservermine/mine/myActivityInfo"),
        e("auth_captcha", "/v1.0/mine/cfmotoservermine/authCode/code/generate", "POST"),
        e("auth_sms", "/v1.0/mine/cfmotoservermine/authCode/V2", "POST"),
        e("auth_login", "/v1.0/mine/cfmotoservermine/user/loginByPhone", "POST"),
        e("integral_tasks", "/v1.0/mine/cfmotoservermine/integral/getByUserId", query = mapOf("userId" to "{uid}")),
        e("signin_count", "/v1.0/mine/cfmotoservermine/signin/count"),
        e("adjust_by_share", "/v1.0/mine/cfmotoservermine/integral/adjustByShare"),
        e("post_mine", "/v1.0/social/cfmotoserversocial/community/mineArticleInfo", query = mapOf("userId" to "{uid}")),
        e("post_square", "/v1.0/social/cfmotoserversocial/community/qbTzInfoNewV2", query = mapOf("postModule" to "1", "slidingType" to "0", "page" to "1", "pageSize" to "20")),
        e("post_publish", "/v1.0/social/cfmotoserversocial/commonArticle", "POST"),
        e("post_like", "/v1.0/social/cfmotoserversocial/socialCommu/likeFavoriteInfo", "POST"),
        e("post_share", "/v1.0/social/cfmotoserversocial/article/share/{postId}", "PUT"),
        e("post_delete", "/v1.0/social/cfmotoserversocial/commonArticle/deleteArticle", "DELETE", query = mapOf("articleId" to "{postId}", "postType" to "1")),
        e("integral_detail", "/v1.0/mine/cfmotoservermine/integral/detail", query = mapOf("integralId" to "{integralId}", "page" to "1", "pageSize" to "50", "topIntegralDetailId" to "0", "userId" to "{uid}")),
        e("mine_like", "/v1.0/mine/cfmotoservermine/mine/myLikeInfo"),
        e("mine_article", "/v1.0/social/cfmotoserversocial/community/mineArticleInfo", query = mapOf("userId" to "{uid}")),
        e("mine_article_more", "/v1.0/social/cfmotoserversocial/community/mineArticlePageSize", query = mapOf("dateTime" to "{cursor}", "userId" to "{uid}")),
        e("post_detail", "/v1.0/social/cfmotoserversocial/article/commonArticle_v2/{postId}", query = mapOf("version" to "1")),
        e("mine_fans", "/v1.0/social/cfmotoserversocial/fans/list", query = mapOf("page" to "1", "pageSize" to "20", "userId" to "{uid}")),
        e("mine_follows", "/v1.0/social/cfmotoserversocial/follows/list", query = mapOf("page" to "1", "pageSize" to "20", "userId" to "{uid}")),
        e("msg_list", "/v1.0/mine/cfmotoservermine/app/Message/list_v2", query = mapOf("messageKind" to "3", "page" to "1", "pageSize" to "20", "userId" to "{uid}")),
        e("msg_unread", "/v1.0/mine/cfmotoservermine/app/Message/list_v2", query = mapOf("messageKind" to "3", "page" to "1", "pageSize" to "1", "userId" to "{uid}")),
        e("msg_read_all", "/v1.0/mine/cfmotoservermine/app/Message/read", query = mapOf("messageKind" to "3")),
        e("msg_del_all", "/v1.0/mine/cfmotoservermine/app/Message/delete", query = mapOf("messageKind" to "3")),
        e("msg_read_one", "/v1.0/mine/cfmotoservermine/app/Message/read", query = mapOf("messageKind" to "3", "messageId" to "{messageId}")),
        e("msg_del_one", "/v1.0/mine/cfmotoservermine/app/Message/delete", query = mapOf("messageKind" to "3", "messageId" to "{messageId}")),
        e("msg_all_unread", "/v1.0/mine/cfmotoservermine/app/Message/allUnRead"),
        e("vehicle_home", "/v1.0/app/cfmotoserverapp/vehicleHomePageV2/{vin}"),
        e("battery_info", "/v1.0/app/cfmotoserverapp/batteryInfo/{vin}"),
        e("tire_monitor", "/v1.0/app/cfmotoserverapp/app/vehicle/tire/monitoring", query = mapOf("sensorType" to "EXTERNAL", "vinNo" to "{vin}")),
        e("tire_sensor_setting", "/v1.0/app/cfmotoserverapp/app/vehicle/tire/sensor/setting", query = mapOf("id" to "{sensorId}")),
        e("set_tire_sensor_setting", "/v1.0/app/cfmotoserverapp/app/vehicle/tire/sensor/setting", "POST"),
        e("tire_stats_24h", "/cfmotoserverapp/H5/vehicle/tire/statistics", h5 = true, query = mapOf("sensorType" to "EXTERNAL", "timePeriodType" to "1", "vinNo" to "{vin}")),
        e("tire_stats_7d", "/cfmotoserverapp/H5/vehicle/tire/statistics", h5 = true, query = mapOf("sensorType" to "EXTERNAL", "timePeriodType" to "2", "vinNo" to "{vin}")),
        e("vehicle_set_items", "/v1.0/app/cfmotoserverapp/vehicleSet/items", query = mapOf("homepageInvoke" to "1", "vinNo" to "{vin}")),
        e("vehicle_set_info", "/v1.0/app/cfmotoserverapp/vehicleSet/vehicleSetInfo/{vin}"),
        e("custom_driving_mode", "/v1.0/app/cfmotoserverapp/app/custom/driving/mode", query = mapOf("vinNo" to "{vin}")),
        e("set_custom_driving_mode_enable", "/v1.0/app/cfmotoserverapp/app/custom/driving/mode/enable", "POST"),
        e("set_custom_driving_mode_setting", "/v1.0/app/cfmotoserverapp/app/custom/driving/mode/setting", "POST"),
        e("ride_home", "/v1.0/app/cfmotoserverapp/homeRideInfo", query = mapOf("vinNo" to "{vin}")),
        e("ride_month", "/v1.0/app/cfmotoserverapp/myRideInfo", query = mapOf("month" to "{month_dot}", "vinNo" to "{vin}")),
        e("ride_track", "/v1.0/app/cfmotoserverapp/ridetrack_v2", query = mapOf("endDate" to "", "page" to "1", "pageSize" to "20", "startDate" to "", "startDateTime" to "{date_dash}", "startTime" to "{month_dash}", "vinNo" to "{vin}")),
        e("analyse", "/v1.0/app/cfmotoserverapp/analyse/analyse", query = mapOf("month" to "{month_dot}", "vinNo" to "{vin}")),
        e("service_recharge", "/v1.0/app/cfmotoserverapp/app/service/recharge/vehicle", query = mapOf("vinNo" to "{vin}")),
        e("ota_records", "/v1.0/app/cfmotoserverapp/otaRecord", query = mapOf("vinNo" to "{vin}")),
        e("nav_addresses", "/v1.0/app/cfmotoserverapp/vehicle/navigation/address/list/0"),
        e("wallpaper_page", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/pageVehicleWallpaper", query = mapOf("vinNo" to "{vin}", "pageNum" to "1", "pageSize" to "50")),
        e("wallpaper_count", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/getUserWallpaperCount", query = mapOf("vinNo" to "{vin}")),
        e("wallpaper_detail", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/vehicleWallpaperDetail/{wallpaperId}", query = mapOf("vinNo" to "{vin}")),
        e("wallpaper_vehicle", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/getWallpaperVehicle/{wallpaperId}"),
        e("wallpaper_use", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/useWallpaper", "POST"),
        e("wallpaper_progress", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/useWallpaperProgress/{recordId}"),
        e("wallpaper_delete", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/deleteWallpaperV2/{wallpaperId}", "DELETE"),
        e("wallpaper_save", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/save", "POST", query = mapOf("vinNo" to "{vin}", "wallpaperName" to "{wallpaperName}")),
        e("theme_list", "/v1.0/app/cfmotoserverapp/vehicleTheme/list", query = mapOf("vinNo" to "{vin}")),
        // 主题商城（官方 ThemeShopService:98-135）。旧接口 vehicleTheme/list、theme/one 不用。
        // purchaseFlag 省略即为不限；模板留空表示「未提供就不下发该参数」。
        e("theme_shop_page", "/v1.0/app/cfmotoserverapp/app/theme/product/page",
            query = mapOf("vinNo" to "{vin}", "sortType" to "0", "purchaseFlag" to "", "pageNum" to "{pageNum}", "pageSize" to "{pageSize}")),
        e("theme_shop_banners", "/v1.0/app/cfmotoserverapp/app/theme/product/banners"),
        e("theme_shop_detail", "/v1.0/app/cfmotoserverapp/app/theme/product/detail/{themeId}",
            query = mapOf("vinNo" to "{vin}", "source" to "{source}")),
        // 应用仪表主题：Body {themeId, useScope, vinNo}。useScope 固定 1（只应用仪表，标 [推断]）。
        e("theme_use", "/v1.0/app/cfmotoserverapp/app/theme/product/useTheme", "POST"),
        e("theme_use_progress", "/v1.0/app/cfmotoserverapp/app/theme/product/useThemeProgress/{id}"),
        e("ota_check_version", "/v1.0/app/cfmotoserverapp/checkVersion", query = mapOf("targetVersion" to "0", "vinNo" to "{vin}")),
        e("ota_info", "/v1.0/app/cfmotoserverapp/ota/mmi/info/v2", query = mapOf("vinNo" to "{vin}")),
        e("ota_content", "/v1.0/app/cfmotoserverapp/app/ota/v2/red-point/content", query = mapOf("vinNo" to "{vin}")),
        e("ota_status", "/v1.0/app/cfmotoserverapp/ota/mmi/status", query = mapOf("recordId" to "{recordId}")),
        e("ota_list", "/v1.0/app/cfmotoserverapp/ota/list", query = mapOf("vinNo" to "{vin}")),
        e("ota_redpoint", "/v1.0/app/cfmotoserverapp/redPoint", query = mapOf("vinNo" to "{vin}")),
        e("ota_upstatus", "/v1.0/app/cfmotoserverapp/upstatus", query = mapOf("vinNo" to "{vin}")),
        // Official ZEEHO 3.1.0: binding is account-scoped (no vehicle is selected yet), and the
        // normal unbind is one DELETE of the membership (IHmService.unBindCar, carSet/{vinNo}).
        // The reviewed 线上解绑申请 (app/vehicle/unbind/apply/add) is a different, applicant flow that
        // this app deliberately does not offer.
        e("bind_vehicle", "/v1.0/app/cfmotoserverapp/bindCar_v3", "POST"),
        e("bind_car_user", "/v1.0/app/cfmotoserverapp/bindCarUser"),
        e("car_unbind", "/v1.0/app/cfmotoserverapp/carSet/{vin}", "DELETE"),
        e("car_set_save", "/v1.0/app/cfmotoserverapp/carSet", "POST"),
        e("car_share_list", "/v1.0/app/cfmotoserverapp/carShare/{vin}"),
        e("car_share_save", "/v1.0/app/cfmotoserverapp/carShare/notRegistered", "POST"),
        e("car_share_cancel", "/v1.0/app/cfmotoserverapp/carShare/{vin}", "DELETE",
            query = mapOf("sharePhone" to "{sharePhone}", "sharedUserId" to "{sharedUserId}")),
        e("nfc_list", "/v1.0/app/cfmotoserverapp/vehicleSet/nfc/list", query = mapOf("vinNo" to "{vin}")),
        e("nfc_rename", "/v1.0/app/cfmotoserverapp/vehicleSet/nfc/rename", "POST"),
        e("nfc_write_status", "/v1.0/app/cfmotoserverapp/vehicleSet/nfc/writeStatus", query = mapOf("vinNo" to "{vin}")),
        e("wallpaper_bt_report", "/v1.0/app/cfmotoserverapp/vehicle/wallpaper/bluetooth/report", "POST"),
        e("set_motoPlay", "/v1.0/app/cfmotoserverapp/vehicleSet/motoPlay/one", "PUT"),
        e("set_property", "/v1.0/app/cfmotoserverapp/vehicleSet/propertyOne/one", "PUT"),
        e("set_property2", "/v1.0/app/cfmotoserverapp/vehicleSet/propertyTwo/one", "PUT"),
        e("set_sound_size", "/v1.0/app/cfmotoserverapp/vehicleSet/soundSize", "PUT"),
        e("custom_audio_list", "/v1.0/app/cfmotoserverapp/vehicleSet/customAudio/list", query = mapOf("vinNo" to "{vin}", "settingFlag" to "1", "vehicleAction" to "")),
        e("custom_audio_add", "/v1.0/app/cfmotoserverapp/vehicleSet/customAudio/add", "POST"),
        e("custom_audio_delete", "/v1.0/app/cfmotoserverapp/vehicleSet/customAudio/del", "POST"),
        e("set_lowpower", "/v1.0/app/cfmotoserverapp/vehicleSet/lowPowerRule/one", "PUT"),
        e("set_low_power_phone_remind", "/v1.0/app/cfmotoserverapp/vehicleSet/lowPowerPhoneReminder", "POST"),
        e("charge_power_options", "/v1.0/app/cfmotoserverapp/vehicleSet/chargePower/options", query = mapOf("flag" to "0", "vinNo" to "{vin}")),
        e("set_charge_power", "/v1.0/app/cfmotoserverapp/vehicleSet/chargePower", "PUT"),
        e("car_horn", "/v1.0/app/cfmotoserverapp/vehicleInfo/control/{vin}", "PUT"),
        e("car_ctrl_v2", "/v1.0/app/cfmotoserverapp/vehicleInfo/controlV2", "POST"),
        e("car_cmd", "/v1.0/app/cfmotoserverapp/dbpoint/send", "POST"),
        e("net_unlock", "/v1.0/app/cfmotoserverapp/vehicleSet/network/unlock", "POST"),
        e("vcu_lock_status", "/v1.0/app/cfmotoserverapp/vehicleSet/vcuLockStatus/{vin}"),
    ) + mallEndpoints()
    public val byId: Map<String, AppFeatureEndpoint> = all.associateBy { it.id } + mapOf(
        "set_items" to all.first { it.id == "vehicle_set_items" },
        "set_info" to all.first { it.id == "vehicle_set_info" },
        "set_custom_driving_mode_speed" to all.first { it.id == "set_property" }.copy(id = "set_custom_driving_mode_speed"),
        "custom_audio_upload" to all.first { it.id == "custom_audio_add" },
        "wallpaper_upload" to all.first { it.id == "wallpaper_save" },
    )
}

internal typealias AppEndpoint = AppFeatureEndpoint
internal object AppEndpoints { val all: Map<String, AppEndpoint> get() = AppFeatureEndpoints.byId }
