package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

internal enum class InstrumentModel(val title: String, val profile: StreamProfile) {
    ZEEHO("极核 6.2 寸（1024×480）", StreamProfile.zeeho62()),
    ZEEHO_AE5I("极核 AE5i Pro 6.2 寸（1024×600）", StreamProfile.zeehoAe5i()),
    ZEEHO_AE4I("极核 AE4i Pro+ 6.2 寸（2048×968）", StreamProfile.zeehoAe4i()),
    ZEEHO_AE6("极核 AE6 系列 6.2 寸（2048×968）", StreamProfile.zeehoAe4i()),
    ZEEHO_AE3("极核 AE3 / AE3i 5 寸（1600×770）", StreamProfile.zeehoAe3()),
    ZEEHO_SEPLUS("极核 SE+ 5/5.5 寸（800×480）", StreamProfile.zeehoSePlus()),
    ZEEHO_AE2("极核 AE2 Pro 5 寸（1024×480）", StreamProfile.zeehoAe2());

    fun matches(name: String?) = DeviceCatalog.zeehoCandidate(name)
}

/** The decoder owns its input bitmap. Copy once only for an active instrument output. */
internal class VideoPreview(private val onConfigured: ((StreamProfile, DisplayArea) -> Unit)? = null) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var serial = 0L

    @Synchronized
    fun update(frame: Bitmap) {
        val previous = bitmap
        val target = if (previous?.width == frame.width && previous.height == frame.height) {
            previous
        } else {
            previous?.recycle()
            Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
        }
        Canvas(target).drawBitmap(frame, 0f, 0f, paint)
        serial++
    }

    @Synchronized
    fun clear() {
        bitmap?.recycle()
        bitmap = null
        serial++
    }

    /**
     * Copies the latest frame into a caller-owned preview buffer under the same lock the
     * engine writes with, releasing it to the caller only when [serial] changed. Returns the
     * (possibly reused) buffer and its serial; a null bitmap means no new frame.
     */
    @Synchronized
    fun copyForPreview(serial: Long, target: Bitmap?): Pair<Long, Bitmap?> {
        val frame = bitmap ?: return this.serial to null
        if (frame.isRecycled || serial == this.serial) return this.serial to null
        val destination = if (target != null && !target.isRecycled && target.width == frame.width && target.height == frame.height) {
            target
        } else {
            target?.recycle()
            Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
        }
        Canvas(destination).drawBitmap(frame, 0f, 0f, paint)
        return this.serial to destination
    }

    fun source(profile: StreamProfile, margins: DisplayArea, preserveSourceAspect: Boolean = false): MirrorSession.FrameSource = object : MirrorSession.FrameSource {
        private var outputProfile = profile
        override fun configure(profile: StreamProfile) {
            outputProfile = profile
            drawn = -1L
            onConfigured?.invoke(profile, margins)
        }
        private var drawn = -1L
        private var fresh = false
        private var updates = 0L
        private val area = RectF()

        override fun draw(canvas: Canvas, paint: Paint, frame: Int): Boolean = synchronized(this@VideoPreview) {
            val picture = bitmap ?: return@synchronized false
            if (drawn != serial) {
                val profile = outputProfile
                val margins = margins.takeIf { it.validFor(profile.width(), profile.height()) } ?: DisplayArea.FULL
                val bounds = if (preserveSourceAspect) {
                    // Phone mirroring keeps the captured orientation instead of being stretched
                    // into the landscape instrument profile.
                    profile.rect(picture.width, picture.height, margins, StreamProfile.Scale.FIT)
                } else {
                    profile.rect(picture.width, picture.height, margins)
                }
                area.set(bounds[0], bounds[1], bounds[2], bounds[3])
                canvas.drawColor(Color.BLACK)
                canvas.save()
                canvas.clipRect(margins.left(), margins.top(), profile.width() - margins.right(), profile.height() - margins.bottom())
                canvas.drawBitmap(picture, null, area, this@VideoPreview.paint)
                canvas.restore()
                drawn = serial
                fresh = true
                updates++
            }
            true
        }

        override fun hasFreshFrame(): Boolean = synchronized(this@VideoPreview) {
            bitmap != null && (drawn != serial || fresh)
        }
        override fun freshFrame() = fresh
        override fun freshFrames() = updates
        override fun submitted() { fresh = false }
    }
}

internal class InstrumentOutput(
    context: Context,
    route: P2pController.Route,
    profile: StreamProfile,
    margins: DisplayArea,
    preview: VideoPreview?,
    requestedFps: Int,
    displayMode: String,
    onKey: (Int, Int) -> Unit,
    onHighRate: (Boolean) -> Unit,
    onStatus: (String) -> Unit,
    onLog: (String) -> Unit,
    onFailure: (String) -> Unit,
    onFinished: () -> Unit,
    onFirstFrame: () -> Unit = {},
    preserveSourceAspect: Boolean = false,
) {
    private val frameSource = preview?.source(profile, margins, preserveSourceAspect) ?: object : MirrorSession.FrameSource {
        private var outputProfile = profile
        override fun configure(profile: StreamProfile) { outputProfile = profile }
        override fun draw(canvas: Canvas, paint: Paint, frame: Int): Boolean {
            val profile = outputProfile
            val area = margins.takeIf { it.validFor(profile.width(), profile.height()) } ?: DisplayArea.FULL
            canvas.drawColor(Color.BLACK)
            canvas.save()
            canvas.clipRect(area.left(), area.top(), profile.width() - area.right(), profile.height() - area.bottom())
            canvas.translate(area.left().toFloat(), area.top().toFloat())
            canvas.scale((profile.width() - area.left() - area.right()).toFloat() / TestPattern.WIDTH,
                (profile.height() - area.top() - area.bottom()).toFloat() / TestPattern.HEIGHT)
            TestPattern.draw(canvas, paint, frame, profile.fps())
            canvas.restore()
            return true
        }
    }
    private val session = MirrorSession(context, route, null, false, profile, frameSource, object : MirrorSession.Listener {
        override fun log(message: String) {
            if (!message.startsWith("FPS：") && !message.startsWith("手机耗时") &&
                !message.startsWith("新来源帧") && !message.startsWith("封包/发送") &&
                !message.startsWith("节奏：") && !message.startsWith("RTCP #") &&
                !message.startsWith("KCP待确认")) onLog(message)
        }
        override fun stats(message: String) = onStatus(message)
        override fun failed(reason: Int) = onFailure(context.getString(reason))
        override fun finished() = onFinished()
        override fun highRateSupported(supported: Boolean) = onHighRate(supported)
        override fun requestedFps() = requestedFps
        override fun displayMode() = displayMode
        override fun key(code: Int, type: Int) = onKey(code, type)
        override fun frameSent(totalFrames: Long) { if (totalFrames == 1L) onFirstFrame() }
    })

    fun run() = session.run()
    fun stop() = session.stop()

    companion object {
        const val WIDTH = 848
        const val HEIGHT = 480
        const val FPS = 20
    }
}
