package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import android.util.Base64
import org.json.JSONObject

/** 实验和共享车市场统一走本机 PNG→原生打包，不调用官方 save/use。 */
internal fun couiWallpaperLocalIntent(
    context: Context, frame: WallpaperIdentity, canvas: WallpaperCanvas, home: JSONObject, slot: String,
    main: CouiWallpaperUpload.Image?, speed: CouiWallpaperUpload.Image?, manual: Boolean,
): Intent {
    val input = couiWallpaperLocalInput(frame, canvas, home, slot, main, speed)
    return WallpaperActivity.localEntryIntent(context, frame.session, WallpaperLocalPackage.parse(input.spec),
        input.mainPng.orEmpty(), input.speedPng.orEmpty(), manual)
}

internal fun couiWallpaperLocalInput(
    frame: WallpaperIdentity, canvas: WallpaperCanvas, home: JSONObject, slot: String,
    main: CouiWallpaperUpload.Image?, speed: CouiWallpaperUpload.Image?,
): WallpaperTransferInput {
    require(home.optString("vinNo") == frame.vin)
    require(main != null || speed != null)
    require(main == null || main.width == canvas.width && main.height == canvas.height)
    require(speed == null || speed.width == canvas.speed.pixelWidth && speed.height == canvas.speed.pixelHeight)
    val payload = JSONObject().put("fileName", "local-wallpaper.zip").put("wallpaperNum", slot)
        .put("displayWallpaperSet", "1").put("wifiAddress", home.optString("wifiAddress"))
        .put("carIp", (home.opt("mmiWifiIp") as? String).orEmpty())
        .put("mainWidth", main?.width ?: 0).put("mainHeight", main?.height ?: 0)
        .put("speedWidth", speed?.width ?: 0).put("speedHeight", speed?.height ?: 0)
    val request = WallpaperLocalPackage.parse(payload.toString())
    require(request.spec.profile != null)
    fun png(image: CouiWallpaperUpload.Image?) = image?.let {
        "data:image/png;base64," + Base64.encodeToString(it.bytes, Base64.NO_WRAP)
    }.orEmpty()
    return WallpaperTransferInput(payload.toString(), png(main), png(speed))
}
