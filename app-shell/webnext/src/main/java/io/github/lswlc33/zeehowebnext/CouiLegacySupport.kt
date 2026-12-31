package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.basic.ButtonDefaults

/** Shared host helpers retained after the retired dashboard/page tree was removed. */
@Composable
internal fun ProfileAvatar(
    url: String,
    identity: Any,
    refreshSignal: Any,
    size: Dp = 64.dp,
    contentScale: ContentScale = ContentScale.Crop,
    clipToCircle: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var bitmap by remember(url, identity) { mutableStateOf(HomeVehicleImageCache.peekAvatar(url)) }
    LaunchedEffect(url, identity, refreshSignal, lifecycleOwner) {
        if (url.isBlank()) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            val loaded = CouiAvatarRecovery.load { HomeVehicleImageCache.loadAvatar(context, url) }
            if (loaded != null) bitmap = loaded
        }
    }
    Box(
        modifier = modifier.size(size)
            .then(if (clipToCircle) Modifier.clip(CircleShape) else Modifier)
            .background(COUITheme.colorScheme.container8),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(), contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.size(size)
                    .then(if (clipToCircle) Modifier.clip(CircleShape) else Modifier),
            )
        } else {
            io.github.suqi8.coui.kmp.basic.Icon(COUIIcons.Contacts, null, Modifier.size(size / 2), tint = COUITheme.colorScheme.labelSecondary)
        }
    }
}

@Composable
internal fun SmallSecondaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        minWidth = 0.dp,
        minHeight = 32.dp,
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { io.github.suqi8.coui.kmp.basic.Text(text, style = COUITheme.textStyles.bodyS) }
}
