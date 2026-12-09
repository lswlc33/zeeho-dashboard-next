package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap

/** Bundled region names and service codes; no geocoding or location permission is involved. */
public data class MallRegion(val code: String, val name: String, val children: List<MallRegion> = emptyList())

/** Native facilities only. Requests, parsing, confirmation and UI remain in commonMain. */
public interface MallHostPort {
    /** False until the host can durably reserve an unknown write before transport dispatch. */
    val durableWrites: Boolean get() = false
    suspend fun pending(owner: String, slot: String): String? = null
    suspend fun reserve(owner: String, slot: String, expected: String): Boolean = false
    suspend fun clear(owner: String, slot: String): Boolean = false
    suspend fun regions(): List<MallRegion> = emptyList()
    /** Only a URL returned by a verified mall response; never send app credentials to this CDN. */
    suspend fun image(url: String): ImageBitmap? = null
}

public object NoMallHostPort : MallHostPort
public val LocalMallHostPort = staticCompositionLocalOf<MallHostPort> { NoMallHostPort }
