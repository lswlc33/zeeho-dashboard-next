package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehowebnext.WallpaperWire
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.*
import java.security.MessageDigest
import java.util.zip.*
import javax.imageio.ImageIO
import kotlin.random.Random

// Synthetic pictures and receipts. Compare actual outgoing frames to Android's WallpaperWire.
fun main() = runBlocking {
    val pairing = "action=9&modelid=TEST&ssid=Synthetic&pwd=sample-only"
    check(CastPairing.parse(pairing) == null)
    check(CastPairing.parseForWallpaper(pairing)?.p2pMac == "")
    check(CastPairing.parseForWallpaper("$pairing&mac=bad") == null)
    val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB)
    val random = Random(42)
    for (x in 0..199) for (y in 0..199) image.setRGB(x, y, random.nextInt())
    val png = ByteArrayOutputStream().apply { check(ImageIO.write(image, "png", this)) }.toByteArray()
    val zip = iosWallpaperZip(png, png)
    val slots = mutableListOf<String>()
    zip.checkIosWallpaperZip { name, data -> slots += name; check(data.contentEquals(png)) }
    check(slots == listOf("2.png", "1.png"))
    ZipInputStream(iosWallpaperZip(null, png).inputStream()).use {
        check(it.nextEntry.name == "1.png" && it.readBytes().contentEquals(png) && it.nextEntry == null)
    }
    fun deflated(vararg names: String) = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { out ->
            for (name in names) { out.putNextEntry(ZipEntry(name)); out.write(png); out.closeEntry() }
        }
    }.toByteArray()
    deflated("2.png").checkIosWallpaperZip { _, bytes -> check(png.contentEquals(bytes)) }
    val corrupt = zip.copyOf().apply { this[50] = (this[50].toInt() xor 1).toByte() }
    for (invalid in listOf(corrupt, zip.dropLast(1).toByteArray(), deflated("../2.png"), deflated("1.png", "1.jpg"),
        iosWallpaperZip(byteArrayOf(1), null))) {
        check(runCatching { invalid.checkIosWallpaperZip { _, _ -> } }.isFailure)
    }
    fun ack(id: Int, code: String = "\"1\"", control: Int = 2): ByteArray = ByteArrayOutputStream().apply {
        val body = "{\"code\":$code}".encodeToByteArray()
        DataOutputStream(this).apply { writeByte(1); writeByte(control); writeInt(id); writeInt(body.size); write(body) }
    }.toByteArray()
    val info = ack(0x80000043.toInt())
    val complete = ack(0x80000045.toInt())
    val verify = ack(0x10000046)
    val good = info + complete + verify
    val digest = MessageDigest.getInstance("MD5").digest(zip).joinToString("") { "%02x".format(it) }
    val pack = IosWallpaperPackage("local-wallpaper.zip", zip, digest, "1", "1")
    suspend fun exchange(receipts: ByteArray): ByteArray {
        val input = DataInputStream(receipts.inputStream())
        val sent = ByteArrayOutputStream()
        pack.transferWallpaper({ sent.write(it) }, { ByteArray(it).also(input::readFully) }) { _, _ -> }
        return sent.toByteArray()
    }
    val temp = kotlin.io.path.createTempDirectory().toFile()
    try {
        val file = File(temp, pack.name).apply { writeBytes(zip) }
        val reference = ByteArrayOutputStream()
        WallpaperWire(good.inputStream(), reference).transfer(file, "1", "1", null)
        check(reference.toByteArray().contentEquals(exchange(good)))
    } finally { temp.deleteRecursively() }
    for (bad in listOf(byteArrayOf(), info + complete, info + verify + complete, info + complete + ack(0x10000046, "1"),
        info + complete + ack(0x10000046, "\"0\",\"code\":\"1\""), info + complete + ack(0x10000046, control = 1),
        info + complete + ack(0x10000046, "\"1\",\"extra\":invalid"), good.copyOf(good.size - 1))) check(runCatching { exchange(bad) }.isFailure)
    println("iOS wallpaper offline ZIP validation and Android byte-for-byte wire parity passed; no device/network.")
}
