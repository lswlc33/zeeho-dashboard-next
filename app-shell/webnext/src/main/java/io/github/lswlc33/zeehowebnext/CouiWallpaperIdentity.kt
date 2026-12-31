package io.github.lswlc33.zeehowebnext

internal fun wallpaperSessionMatches(state: CouiState, session: NativeStore.Session): Boolean {
    val account = state.account ?: return false
    val vehicle = state.vehicle ?: return false
    val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return false
    return !state.demo && session.accountId == account.id && session.token == account.token && session.uid == account.userid &&
        session.vin == vehicle.vin && session.vehicleAccountId == owner.id && session.vehicleToken == owner.token &&
        session.vehicleUid == owner.userid && NativeStore.receiptState(session) == 1
}

/** 首页尺寸优先；旧车况不能污染新车，未知/歧义型号保持无尺寸。 */
internal fun couiWallpaperCanvas(state: CouiState): WallpaperCanvas? {
    val vehicle = state.vehicle ?: return null
    val home = state.obj("vehicle_home")
    val raw = if (home.optString("vinNo") == vehicle.vin) home else vehicle.raw
    val cap = state.responses["vehicle_set_items"]?.array()?.couiObjects()?.firstOrNull {
        it.optString("functionCode") == "INSTRUMENT_SET_CUSTOM_WALLPAPER"
    }
    val flag = cap?.opt("isSupport")?.takeUnless { it == org.json.JSONObject.NULL } ?: raw.opt("supportCustomWallpaper")
    val supported = when (flag?.toString()?.lowercase()) { "true", "1" -> true; "false", "0" -> false; else -> null }
    fun value(key: String): Any? = raw.opt(key)?.takeUnless { it == org.json.JSONObject.NULL }
    return CouiWallpaperCanvasPolicy.resolve(raw.optString("vehicleType").ifBlank { vehicle.raw.optString("vehicleType") },
        value("wallpaperResolutionWidth"), value("wallpaperResolutionHeight"), supported)
}

internal fun couiExperimentalWallpaperCanvas(state: CouiState): WallpaperCanvas? {
    val vehicle = state.vehicle ?: return null
    val home = state.obj("vehicle_home")
    val homeModel = home.takeIf { it.optString("vinNo") == vehicle.vin }?.opt("vehicleType") as? String
    val model = homeModel.orEmpty().ifBlank { vehicle.raw.opt("vehicleType") as? String ?: "" }
    return CouiWallpaperCanvasPolicy.resolve(model, null, null)
}

/** 页面身份还要绑定 Repository 的代次，覆盖同凭据 A→B→A 和原生同步之前的窗口。 */
internal data class WallpaperIdentity(
    val account: CouiAccount, val owner: CouiAccount, val vin: String,
    val accountEpoch: Long, val vehicleEpoch: Long, val session: NativeStore.Session,
)

internal fun captureWallpaperIdentity(state: CouiState, session: NativeStore.Session): WallpaperIdentity? {
    if (!wallpaperSessionMatches(state, session)) return null
    val account = state.account ?: return null
    val vehicle = state.vehicle ?: return null
    val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return null
    return WallpaperIdentity(account, owner, vehicle.vin, state.accountEpoch, state.vehicleEpoch, session)
}

internal fun wallpaperIdentityCurrent(state: CouiState, frame: WallpaperIdentity): Boolean =
    state.accountEpoch == frame.accountEpoch && state.vehicleEpoch == frame.vehicleEpoch &&
        state.account == frame.account && state.accounts.any { it == frame.owner } &&
        state.selectedVin == frame.vin && wallpaperSessionMatches(state, frame.session)

/** 官方接口 HTTP/业务码成功但 data=false 仍是明确拒绝。 */
internal fun wallpaperMutationAccepted(reply: CouiReply): Boolean = reply.ok && reply.data != false

/** 本地共享车入口不授予任何官方壁纸写权限；写前仍按当前共享标记复核。 */
internal fun wallpaperCloudWritable(state: CouiState, frame: WallpaperIdentity): Boolean =
    wallpaperIdentityCurrent(state, frame) && state.vehicle?.raw?.optString("sharedFlag") !in setOf("1", "true")
