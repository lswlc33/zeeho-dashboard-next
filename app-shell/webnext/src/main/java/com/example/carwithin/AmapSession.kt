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
import io.github.lswlc33.zeehocoui.projection.AmapAccess
import io.github.lswlc33.zeehowebnext.R
import java.nio.ByteBuffer

private class AmapFrames(val size: AmapSize) {
    val reader = ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 3)
    val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    val pixels = ByteBuffer.allocate(size.width * size.height * 4)
    var framePending = false
    var firstPicture = false
    var announced = false

    fun close() {
        reader.close()
        bitmap.recycle()
    }
}

internal class AmapSession(
    context: Context,
    val target: AmapTarget,
    val access: AmapAccess,
    private val initialSize: AmapSize,
    private val ready: (AmapSession, AmapSize) -> Unit,
    private val failed: (AmapSession, Int) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("amap-frames").apply { start() }
    private val worker = Handler(thread.looper)
    private val connection = AmapConnection(context, access, ::connected, ::fail)
    private val owner = Binder()
    private var endpoint: IBinder? = null
    private var frames: AmapFrames? = null
    private var surface: Surface? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var targetVisible = false
    private var nextFrameAt = 0L
    @Volatile private var closed = false

    val preview = VideoPreview { profile, margins ->
        val next = AmapSize.forProfile(profile, margins)
        worker.post { if (!closed && frames?.size != next) configure(next) }
    }

    fun start() = connection.start()

    private fun connected(remote: IBinder) {
        endpoint = remote
        worker.post { if (!closed) configure(initialSize) }
    }

    private fun configure(size: AmapSize) {
        val previous = frames
        try {
            if (previous != null) preview.clear()
            val next = AmapFrames(size)
            frames = next
            // Ignore queued frames from the old reader after the instrument negotiates a new size.
            next.reader.setOnImageAvailableListener({
                if (!next.framePending) {
                    next.framePending = true
                    worker.postAtTime({ if (frames === next) next.onImage() }, nextFrameAt)
                }
            }, worker)
            val started = endpoint?.amapCall(if (previous == null) OPEN else RESIZE) {
                if (previous == null) {
                    writeStrongBinder(owner)
                    writeString(target.protocol)
                }
                writeInt(size.width)
                writeInt(size.height)
                next.reader.surface.writeToParcel(this, 0)
            }
            if (started != true) {
                fail(R.string.cl_amap_display)
                return
            }
            if (previous == null) checkTarget()
            worker.postDelayed({
                if (frames === next && !next.announced) fail(if (targetVisible) R.string.cl_amap_frame else R.string.cl_amap_target)
            }, 15_000)
        } catch (_: Exception) {
            fail(R.string.cl_amap_display)
        } finally {
            previous?.close()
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
            frames?.let { if (it.firstPicture) it.publish() }
        }
        worker.postDelayed(::checkTarget, if (visible) 750L else 200L)
    }

    private fun AmapFrames.onImage() {
        framePending = false
        if (closed) return
        reader.acquireLatestImage()?.use { image ->
            nextFrameAt = SystemClock.uptimeMillis() + 33L
            val plane = image.planes[0]
            val crop = image.cropRect
            if (!LocalScreenFrame.copy(plane.buffer, plane.pixelStride, plane.rowStride, image.width, image.height,
                    crop.left, crop.top, crop.right, crop.bottom, size.width, size.height, pixels.array())) return
            pixels.rewind()
            bitmap.copyPixelsFromBuffer(pixels)
        } ?: return
        if (!firstPicture) {
            // A newly created display may initially produce only a black or solid buffer.
            val background = bitmap.getPixel(0, 0)
            firstPicture = (24 until size.height step 48).any { y ->
                (24 until size.width step 48).any { x -> bitmap.getPixel(x, y) != background }
            }
        }
        if (firstPicture && targetVisible) publish()
    }

    private fun AmapFrames.publish() {
        preview.update(bitmap)
        if (!announced) {
            announced = true
            main.post { if (!closed) ready(this@AmapSession, size) }
        }
        draw()
    }

    fun attach(target: Surface?) {
        worker.post {
            surface = target
            frames?.let { if (it.announced) it.draw() }
        }
    }

    private fun AmapFrames.draw() {
        val target = surface ?: return
        if (closed || !target.isValid) return
        // SurfaceView may be destroyed while moving between the card and full screen.
        try {
            val canvas = target.lockCanvas(null)
            try {
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(bitmap, null, size.fit(canvas.width, canvas.height, ::RectF), paint)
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
            frames?.close()
            frames = null
            surface = null
            preview.clear()
            runCatching { endpoint?.amapCall(CLOSE) }
            thread.quitSafely()
        }
        connection.close()
    }
}
