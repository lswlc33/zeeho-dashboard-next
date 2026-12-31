package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class RidePosterProvider : FileProvider()

internal suspend fun Activity.shareRidePoster(image: ImageBitmap): Boolean {
    val uri = withContext(Dispatchers.IO) {
        val directory = File(cacheDir, "ride-posters").apply { mkdirs() }
        // Keep in-flight grants valid; never replace an earlier share with another trip.
        val cutoff = System.currentTimeMillis() - 86_400_000L
        directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val file = File.createTempFile("ride-", ".png", directory)
        val encoded = file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!encoded) {
            file.delete()
            return@withContext null
        }
        FileProvider.getUriForFile(this@shareRidePoster, "$packageName.rideposter", file)
    } ?: return false
    if (isFinishing || isDestroyed) return false
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(contentResolver, "Ride", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(send, null))
    return true
}
