package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import io.github.lswlc33.zeehocoui.ui.AndroidMediaPublicCloud
import io.github.lswlc33.zeehocoui.ui.DashboardCardVisibility
import kotlinx.coroutines.CancellationException

internal fun AppState.profileIdentity() = AppFeatureIdentity(currentAccountId, selectedVehicleAccountId,
    selectedVin, accountEpoch, vehicleEpoch)

internal data class ProfileAvatarPolicy(val shouldDisplay: Boolean, val shouldRequest: Boolean)

internal fun profileAvatarPolicy(
    hasImage: Boolean,
    focused: Boolean,
    identityCurrent: Boolean,
    url: String,
): ProfileAvatarPolicy = ProfileAvatarPolicy(
    shouldDisplay = hasImage && identityCurrent,
    shouldRequest = !hasImage && focused && identityCurrent && url.isNotBlank(),
)

/** The URL was projected from the verified own profile. Reuse the existing bounded media decoder. */
@Composable
internal fun ProfileRemoteAvatar(identity: AppFeatureIdentity, hasAccount: Boolean, url: String, modifier: Modifier = Modifier) {
    val repository = LocalProfileHostPort.current.repository
    val media = LocalMediaHostPort.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val identityCurrent = rememberUpdatedState(hasAccount && repository?.featureIdentityCurrent(identity) == true)
    val requestActive = rememberUpdatedState(focused && identityCurrent.value)
    val client = remember(media) { media.createResourceClient() }
    var image by remember(identity, url) { mutableStateOf<ImageBitmap?>(null) }
    val policy = profileAvatarPolicy(image != null, focused, identityCurrent.value, url)
    DisposableEffect(client) { onDispose { client?.close() } }
    LaunchedEffect(identity, url, focused, client) {
        val requestPolicy = profileAvatarPolicy(image != null, focused, identityCurrent.value, url)
        if (!requestPolicy.shouldRequest || client == null) return@LaunchedEffect
        fun current() = requestActive.value && repository?.featureIdentityCurrent(identity) == true
        try {
            val cloud = AndroidMediaPublicCloud(client, ::current)
            val safe = cloud.authorize(url) ?: return@LaunchedEffect
            val bytes = cloud.asset(safe, 4 * 1024 * 1024)
            try {
                val decoded = media.decodeImage(bytes)
                if (current()) image = decoded
            } finally { bytes.fill(0) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) image = null }
    }
    Box(modifier.clip(CircleShape)) {
        val bitmap = image.takeIf { policy.shouldDisplay }
        if (bitmap == null) ProfileAvatarPlaceholder(Modifier.fillMaxSize())
        else DashboardCardVisibility(visible = true, modifier = Modifier.fillMaxSize(), animateInitial = true) { active ->
            if (active) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/**
 * Social avatars and post pictures come from the same CDN as the profile avatar and usually carry no file
 * extension, so the vehicle asset cache rejects them. Reuse the bounded media decoder that already loads
 * the profile avatar. Display and request policies stay with the caller; [shouldDisplay] false clears the image.
 */
@Composable
internal fun profileRemoteImage(
    identity: AppFeatureIdentity,
    url: String,
    shouldDisplay: Boolean,
    shouldRequest: Boolean,
    maxBytes: Int,
): ImageBitmap? {
    val repository = LocalProfileHostPort.current.repository
    val media = LocalMediaHostPort.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val identityCurrent = rememberUpdatedState(repository?.featureIdentityCurrent(identity) == true)
    val requestActive = rememberUpdatedState(shouldRequest && focused && identityCurrent.value)
    val client = remember(media) { media.createResourceClient() }
    var image by remember(identity, url) { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(client) { onDispose { client?.close() } }
    LaunchedEffect(identity, url, shouldDisplay, shouldRequest, focused, client) {
        if (!shouldDisplay) {
            image = null
            return@LaunchedEffect
        }
        if (!requestActive.value || client == null || image != null) return@LaunchedEffect
        fun current() = requestActive.value && repository?.featureIdentityCurrent(identity) == true
        try {
            val cloud = AndroidMediaPublicCloud(client, ::current)
            val safe = cloud.authorize(url) ?: return@LaunchedEffect
            val bytes = cloud.asset(safe, maxBytes)
            try {
                val decoded = media.decodeImage(bytes)
                if (current()) image = decoded
            } finally { bytes.fill(0) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) image = null }
    }
    return image.takeIf { shouldDisplay && identityCurrent.value }
}
