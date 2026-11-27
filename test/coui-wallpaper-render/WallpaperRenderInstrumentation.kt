package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** 使用实际 ContentResolver / Bitmap / JPEG 编解码器；测试不创建账号、不访问网络。 */
class WallpaperRenderInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val report = Bundle()
        val result = runCatching {
            check(targetContext.packageName.endsWith(".wallpaperprobe"))
            val file = File.createTempFile("wall-grid-", ".png", targetContext.cacheDir)
            try {
                val w = 1600; val h = 900
                val pattern = Bitmap.createBitmap(IntArray(w * h) { i ->
                    val x = i % w; val y = i / w
                    Color.rgb(x * 255 / (w - 1), y * 255 / (h - 1), (x + 2 * y) * 255 / (w + 2 * h - 3))
                }, w, h, Bitmap.Config.ARGB_8888)
                file.outputStream().use { check(pattern.compress(Bitmap.CompressFormat.PNG, 100, it)) }; pattern.recycle()
                val uri = Uri.fromFile(file); var count = 0; var maximum = 0
                fun compare(one: Int, two: Int, tolerance: Int) {
                    val error = maxOf(abs(Color.red(one) - Color.red(two)), abs(Color.green(one) - Color.green(two)), abs(Color.blue(one) - Color.blue(two)))
                    maximum = maxOf(maximum, error); check(error <= tolerance) { "pixel error=$error > $tolerance" }; count++
                }
                runBlocking {
                    for ((canvas, compensation) in listOf(WallpaperCanvas(1024,600,"AE7") to 1.01, WallpaperCanvas(800,480,"AE3PRO") to 1.0)) {
                        val full = WallpaperFraming(canvas, WallpaperLayer.MAIN, WallpaperTransform(2.2,53.0,-28.0))
                        val card = WallpaperFraming(canvas, WallpaperLayer.SPEED, full.alignSpeed(WallpaperSourceSize(w,h)))
                        val slot = canvas.speed
                        suspend fun decode(f: WallpaperFraming, png: Boolean): Bitmap {
                            val image = if (png) CouiWallpaperUpload.renderEditorPng(targetContext, uri, f) { true }
                                else CouiWallpaperUpload.renderEditorJpeg(targetContext, uri, f) { true }
                            val prefix = if (png) byteArrayOf(0x89.toByte(),0x50,0x4e,0x47) else byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte())
                            check(image.bytes.copyOf(prefix.size).contentEquals(prefix))
                            return BitmapFactory.decodeByteArray(image.bytes,0,image.bytes.size).also { check(it.width == f.pixelWidth && it.height == f.pixelHeight) }
                        }
                        val main = decode(full, false); val speed = decode(card, false); val local = decode(card, true)
                        try {
                            for (i in 1..5) for (j in 1..5) {
                                val x = speed.width * i / 6; val y = speed.height * j / 6
                                val mx = (slot.left + slot.width / 2 + (x + 0.5 - slot.width / 2) / compensation - 0.5).roundToInt()
                                val my = (slot.top + slot.height / 2 + (y + 0.5 - slot.height / 2) / compensation - 0.5).roundToInt()
                                compare(speed.getPixel(x,y), main.getPixel(mx,my), 5)
                                compare(speed.getPixel(x,y), local.getPixel(x,y), 5)
                                // 已知渐变给出绝对原图坐标，防止常量颜色或两层一起错位仍然通过。
                                val fit = full.fit(WallpaperSourceSize(w,h)); val sx = (mx + 0.5 - fit.left) / fit.scale; val sy = (my + 0.5 - fit.top) / fit.scale
                                compare(main.getPixel(mx,my), Color.rgb((sx*255/(w-1)).toInt(),(sy*255/(h-1)).toInt(),((sx+2*sy)*255/(w+2*h-3)).toInt()), 5)
                            }
                        } finally { main.recycle(); speed.recycle(); local.recycle() }
                    }
                }
                report.putString("result", "$count pixel comparisons passed; max channel difference=$maximum/255")
            } finally { file.delete() }
        }
        result.exceptionOrNull()?.let { report.putString("error", it.stackTraceToString()) }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }
}
