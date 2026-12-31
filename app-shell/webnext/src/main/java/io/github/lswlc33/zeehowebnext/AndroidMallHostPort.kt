package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.lswlc33.zeehocoui.platform.MallHostPort
import io.github.lswlc33.zeehocoui.platform.MallRegion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Inject beside the media host; the shared mall uses AppRepository's signed service transport. */
@Composable
fun rememberAndroidMallHostPort(): MallHostPort {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidMallHostPort(context) }
}

private class AndroidMallHostPort(context: Context) : MallHostPort {
    private val app = context.applicationContext
    // Share native's existing durable tombstones so switching UI cannot replay an uncertain order.
    private val journal = mallWriteJournal(app)
    override val durableWrites = true
    override suspend fun pending(owner: String, slot: String): String? = withContext(Dispatchers.IO) { journal.pending(owner, slot) }
    override suspend fun reserve(owner: String, slot: String, expected: String): Boolean = withContext(Dispatchers.IO) {
        require(slot in setOf("cart", "address", "order"))
        journal.begin(owner, slot, expected)
    }
    override suspend fun clear(owner: String, slot: String): Boolean = withContext(Dispatchers.IO) { journal.clear(owner, slot) }
    override suspend fun regions(): List<MallRegion> = withContext(Dispatchers.IO) {
        fun shared(node: CouiMallRegion): MallRegion = MallRegion(node.code, node.name, node.children.map(::shared))
        CouiMallRegions.all(app).map(::shared)
    }
    override suspend fun image(url: String): ImageBitmap? = CouiMallImageLoader.load(url)?.asImageBitmap()
}
