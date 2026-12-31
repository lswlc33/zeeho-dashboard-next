package io.github.lswlc33.zeehowebnext

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.io.ByteArrayOutputStream

private const val MAX_LOCAL_AVATAR_BYTES = 20 * 1024 * 1024

internal fun readOriginalAvatar(context: Context, uri: Uri): ByteArray? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            if (output.size() > MAX_LOCAL_AVATAR_BYTES) return@runCatching null
        }
        output.toByteArray()
    }
}.getOrNull()

@Composable
internal fun CouiAvatarSheet(
    show: Boolean,
    url: String,
    localAvatarBytes: ByteArray?,
    localAvatarMimeType: String?,
    identity: Any,
    refreshSignal: Any,
    onDismiss: () -> Unit,
    onPickNew: () -> Unit,
) {
    val context = LocalContext.current
    val localBitmap = remember(localAvatarBytes) {
        localAvatarBytes?.let { bytes -> android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
    }
    CouiBottomSheet(
        show = show,
        title = context.getString(R.string.profile_avatar_title),
        subtitle = context.getString(R.string.profile_avatar_original_hint),
        heightFraction = 0.72f,
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (localBitmap != null) {
                Image(
                    bitmap = localBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().size(240.dp),
                )
            } else {
                ProfileAvatar(
                    url = url,
                    identity = identity,
                    refreshSignal = refreshSignal,
                    size = 240.dp,
                    contentScale = ContentScale.Fit,
                    clipToCircle = false,
                    modifier = Modifier.fillMaxWidth().size(240.dp),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AvatarActionButton(
                    text = context.getString(R.string.profile_avatar_save),
                    enabled = localAvatarBytes != null || url.isNotBlank(),
                    onClick = {
                        if (localAvatarBytes != null) {
                            saveLocalAvatar(context, localAvatarBytes, localAvatarMimeType)
                        } else {
                            downloadAvatar(context, url)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                AvatarActionButton(
                    text = context.getString(R.string.profile_avatar_upload),
                    onClick = onPickNew,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun AvatarActionButton(
    text: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        minHeight = 44.dp,
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(text, style = COUITheme.textStyles.bodyM) }
}

private fun saveLocalAvatar(context: Context, bytes: ByteArray, mimeType: String?) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        Toast.makeText(context, R.string.profile_avatar_save_failed, Toast.LENGTH_SHORT).show()
        return
    }
    val safeMime = mimeType?.takeIf { it.startsWith("image/") } ?: "image/*"
    val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(safeMime) ?: "img"
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, "zeehodashboard-avatar-" + System.currentTimeMillis() + "." + extension)
        put(MediaStore.Downloads.MIME_TYPE, safeMime)
        put(MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/zeehodashboard")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val target = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }.getOrNull()
    if (target == null) {
        Toast.makeText(context, R.string.profile_avatar_save_failed, Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        resolver.openOutputStream(target)?.use { output -> output.write(bytes) } ?: error("avatar output unavailable")
        resolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        Toast.makeText(context, R.string.profile_avatar_save_started, Toast.LENGTH_SHORT).show()
    }.onFailure {
        resolver.delete(target, null, null)
        Toast.makeText(context, R.string.profile_avatar_save_failed, Toast.LENGTH_SHORT).show()
    }
}

private fun downloadAvatar(context: Context, url: String) {
    runCatching {
        val request = android.app.DownloadManager.Request(Uri.parse(url))
            .setTitle(context.getString(R.string.profile_avatar_save))
            .setDescription(context.getString(R.string.profile_avatar_original_hint))
            .setMimeType("image/*")
            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(
                android.os.Environment.DIRECTORY_DOWNLOADS,
                "zeehodashboard/avatar-" + System.currentTimeMillis() + ".jpg"
            )
        context.getSystemService(android.app.DownloadManager::class.java).enqueue(request)
        Toast.makeText(context, R.string.profile_avatar_save_started, Toast.LENGTH_SHORT).show()
    }.onFailure {
        Toast.makeText(context, R.string.profile_avatar_save_failed, Toast.LENGTH_SHORT).show()
    }
}
