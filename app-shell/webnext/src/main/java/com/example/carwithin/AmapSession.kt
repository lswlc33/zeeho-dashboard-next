package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.media.ImageReader
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import io.github.lswlc33.zeehowebnext.R
import java.nio.ByteBuffer

/** The renderer and touch mapping must use the same letterbox rectangle. */
internal fun amapBounds(width: Int, height: Int): RectF {
    val scale = minOf(width.toFloat() / AMAP_WIDTH, height.toFloat() / AMAP_HEIGHT)
    val x = (width - AMAP_WIDTH * scale) / 2f
    val y = (height - AMAP_HEIGHT * scale) / 2f
    return RectF(x, y, width - x, height - y)
}

internal class AmapSession(
    context: Context,
    val access: AmapAccess,
    private val ready: (AmapSession) -> Unit,
    private val failed: (AmapSession, Int) -> Unit,
) {
    val preview = VideoPreview()
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("amap-frames").apply { start() }
    private val worker = Handler(thread.looper)
    private val connection = AmapConnection(context, access, ::connected, ::fail)
    private val owner = Binder()
    private var endpoint: IBinder? = null
    private var reader: ImageReader? = null
    private var surface: Surface? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bitmap = Bitmap.createBitmap(AMAP_WIDTH, AMAP_HEIGHT, Bitmap.Config.ARGB_8888)
    private val pixels = ByteBuffer.allocate(AMAP_WIDTH * AMAP_HEIGHT * 4)
    private var firstPicture = false
    private var targetVisible = false
    private var announced = false
    private var nextFrameAt = 0L
    private var framePending = false
    @Volatile private var closed = false

    fun start() = connection.start()

    private fun connected(remote: IBinder) {
        endpoint = remote
        worker.post {
            if (closed) return@post
            try {
                val images = ImageReader.newInstance(AMAP_WIDTH, AMAP_HEIGHT, PixelFormat.RGBA_8888, 3)
                reader = images
                // Throttle before acquisition so the last frame of a pan is never discarded.
                images.setOnImageAvailableListener({ source ->
                    if (!framePending) {
                        framePending = true
                        worker.postAtTime({ onImage(source) }, nextFrameAt)
                    }
                }, worker)
                val started = remote.amapCall(OPEN) {
                    writeStrongBinder(owner)
                    images.surface.writeToParcel(this, 0)
                }
                if (!started) {
                    fail(R.string.cl_amap_display)
                    return@post
                }
                checkTarget()
                worker.postDelayed({
                    if (!announced) fail(if (targetVisible) R.string.cl_amap_frame else R.string.cl_amap_target)
                }, 15_000)
            } catch (_: Exception) {
                fail(R.string.cl_amap_display)
            }
        }
    }

    private fun checkTarget() {
        if (closed) return
        val visible = try {
            endpoint?.amapCall(VISIBLE) == true
        } catch (_: Exception) {
            fail(R.string.cl_amap_disconnected)
            return
        }
        if (targetVisible && !visible) {
            fail(R.string.cl_amap_target)
            return
        }
        if (visible && !targetVisible) {
            targetVisible = true
            if (firstPicture) publish()
        }
        worker.postDelayed(::checkTarget, if (visible) 750L else 200L)
    }

    private fun onImage(images: ImageReader) {
        framePending = false
        if (closed) return
        images.acquireLatestImage()?.use { image ->
            nextFrameAt = SystemClock.uptimeMillis() + 33L
            val plane = image.planes[0]
            val crop = image.cropRect
            if (!LocalScreenFrame.copy(plane.buffer, plane.pixelStride, plane.rowStride, image.width, image.height,
                    crop.left, crop.top, crop.right, crop.bottom, AMAP_WIDTH, AMAP_HEIGHT, pixels.array())) return
            pixels.rewind()
            bitmap.copyPixelsFromBuffer(pixels)
        } ?: return
        if (!firstPicture) {
            // A newly created display may initially produce only a black or solid buffer.
            val background = bitmap.getPixel(0, 0)
            firstPicture = (24 until AMAP_HEIGHT step 48).any { y ->
                (24 until AMAP_WIDTH step 48).any { x -> bitmap.getPixel(x, y) != background }
            }
        }
        if (firstPicture && targetVisible) publish()
    }

    private fun publish() {
        preview.update(bitmap)
        if (!announced) {
            announced = true
            main.post { if (!closed) ready(this) }
        }
        draw()
    }

    fun attach(target: Surface?) {
        worker.post {
            surface = target
            if (announced) draw()
        }
    }

    private fun draw() {
        val target = surface ?: return
        if (closed || !target.isValid) return
        // SurfaceView may be destroyed while moving between the card and full screen.
        try {
            val canvas = target.lockCanvas(null)
            try {
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(bitmap, null, amapBounds(canvas.width, canvas.height), paint)
            } finally {
                target.unlockCanvasAndPost(canvas)
            }
        } catch (_: IllegalArgumentException) {
            surface = null
        } catch (_: IllegalStateException) {
            surface = null
        }
    }

    fun touch(action: Int, x: Float, y: Float): Boolean = worker.post {
        if (closed) return@post
        val accepted = runCatching {
            endpoint?.amapCall(TOUCH) { writeInt(action); writeFloat(x); writeFloat(y) } == true
        }.getOrDefault(false)
        if (!accepted) fail(R.string.cl_amap_touch)
    }

    private fun fail(message: Int) {
        main.post { if (!closed) failed(this, message) }
    }

    fun close() {
        closed = true
        worker.removeCallbacksAndMessages(null)
        worker.post {
            reader?.close()
            surface = null
            preview.clear()
            bitmap.recycle()
            runCatching { endpoint?.amapCall(CLOSE) }
            thread.quitSafely()
        }
        connection.close()
    }
}
