package io.github.lswlc33.zeehowebnext

/** 画布和两层代次都绑定到确认。即使重新选择同一 URI，旧确认也不能用于新草稿。 */
internal data class WallpaperReviewKey(val canvas: WallpaperCanvas, val mainRevision: Int, val speedRevision: Int)

/** T 是已经渲染并用于预览的图片。确认后发送同一对象，不在 IO 线程重新读 URI。 */
internal class WallpaperCloudReview<T : Any> private constructor(
    val key: WallpaperReviewKey, val name: String, val main: T, val speed: T?,
) {
    fun matches(current: WallpaperReviewKey, title: String) = key == current && name == title.trim()

    companion object {
        fun <T : Any> capture(key: WallpaperReviewKey, title: String, main: T?, speedSelected: Boolean, speed: T?): WallpaperCloudReview<T>? {
            val name = title.trim()
            if (name.isEmpty() || name.length > 80 || name.any { it.code < 32 } || main == null || speedSelected != (speed != null)) return null
            return WallpaperCloudReview(key, name, main, speed)
        }
    }
}
