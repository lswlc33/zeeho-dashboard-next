package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * 本机自定义车模素材（原版 `vehicle-style.js` 的「自定义 / 本机文件」）。
 *
 * 与原版一致的取舍：
 * - 3D 通道只收 GLB（原版 `readGlb` 要求 glTF 容器），图片通道收 PNG/JPG/WebP；
 * - 体积上限按原版：3D 60MB（上传/导入上限）、图片 8MB；
 * - **按 VIN 保存**，每辆车各留一份；不写进车辆固件、不上传任何服务器。
 *
 * 与原版的差异（有理由）：原版靠 IndexedDB 存 Blob，并在切换车辆时只保留「当前使用」的那份
 * 字节（其余转存为按 baseId 的记录）。这里直接落到应用私有目录，文件名里带 VIN，切车互不影响，
 * 也不会因为清理缓存以外的原因丢字节。
 */
internal object CouiVehicleArtStore {
    const val LIMIT_3D = 60L * 1024 * 1024
    const val LIMIT_PIC = 8L * 1024 * 1024

    private const val DIR = "vehicle-art"

    /** 一份已保存的自定义素材。fileName 保留原始文件名，用于界面展示。 */
    data class Saved(val vin: String, val channel3d: Boolean, val fileName: String, val size: Long) {
        /** 给 WebView 用的本地 URL：由宿主拦截后从私有目录读流，不走 file:// 也不转 base64。 */
        val localUrl: String get() = localUrlFor(vin, channel3d)
    }

    /** 虚拟主机名：WebView 的 `shouldInterceptRequest` 见到它就返回本地文件。 */
    const val LOCAL_HOST = "coui-vehicle-art.local"
    private const val LOCAL_PREFIX = "https://$LOCAL_HOST/"

    fun isLocalUrl(url: String): Boolean = url.startsWith(LOCAL_PREFIX)

    /**
     * 只推导虚拟地址，不碰磁盘。给 [CouiVehicleStyle.resolve] 用：
     * 那里已经用 [stream] 确认过文件存在，只差一个交给 WebView 的 URL，
     * 再走 [Saved.localUrl] 会多读一次 `.name` 旁挂文件（没必要，且会把 resolve 变成读 IO）。
     */
    fun localUrlFor(vin: String, channel3d: Boolean): String =
        LOCAL_PREFIX + (if (channel3d) "3d" else "pic") + "/" + safeVin(vin)

    /**
     * 只拼路径，**不建目录**。这是有意为之：`read` / `stream` / `clear` 会被
     * [CouiVehicleStyle.resolve] 在组合期调用，那里不能有写盘副作用（mkdirs 也是写）。
     * 目录不存在时这些读操作自然返回「没有」，正是想要的结果；只有 [save] 才负责建目录。
     */
    private fun dir(context: Context): File = File(context.filesDir, DIR)

    private fun file(context: Context, vin: String, channel3d: Boolean): File =
        File(dir(context), (if (channel3d) "3d-" else "pic-") + safeVin(vin.removePrefix("scope:")) + ".bin")

    /** VIN 只允许字母数字与下划线/短横，避免拼出越界路径。 */
    private fun safeVin(vin: String): String = vin.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(64)

    fun read(context: Context, vin: String, channel3d: Boolean): Saved? {
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return null
        if (safeVin(vin).isEmpty()) return null
        val target = file(context, key, channel3d)
        if (!target.isFile || target.length() <= 0L) return null
        val name = File(dir(context), target.name + ".name")
        val shown = runCatching { name.readText().trim() }.getOrNull().orEmpty()
        return Saved(vin, channel3d, shown.ifEmpty { target.name }, target.length())
    }

    /** 把用户选的文件复制进私有目录；失败返回 null，并在失败时保持原有文件不动。 */
    fun save(context: Context, vin: String, channel3d: Boolean, uri: Uri, displayName: String): Saved? {
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return null
        if (safeVin(vin).isEmpty()) return null
        val limit = if (channel3d) LIMIT_3D else LIMIT_PIC
        val folder = dir(context)
        // 只有这里建目录：读路径（read / stream / clear）刻意不在组合期产生 mkdirs 副作用。
        if (!folder.exists() && !folder.mkdirs()) return null
        val temp = File(folder, "tmp-" + System.nanoTime() + ".bin")
        val copied = runCatching {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { source ->
                temp.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        total += read
                        // 先比上限再落盘：60MB 的车模文件不该被整块写进来才发现超限。
                        require(total <= limit) { "文件超过上限" }
                        sink.write(buffer, 0, read)
                    }
                    require(total > 0L) { "文件为空" }
                }
            }
            temp
        }.getOrNull()
        if (copied == null) {
            runCatching { temp.delete() }
            return null
        }
        val valid = runCatching { if (channel3d) isGlb(copied) else isImage(copied) }.getOrDefault(false)
        if (!valid) {
            runCatching { copied.delete() }
            return null
        }
        if (CouiAccountRetention.vehicleKey(context, vin) != key) { copied.delete(); return null }
        val target = file(context, key, channel3d)
        // 先删旧文件再改名：renameTo 覆盖行为在不同文件系统上不一致，不能赌。
        runCatching { if (target.exists()) target.delete() }
        if (!copied.renameTo(target)) {
            runCatching { copied.delete() }
            return null
        }
        runCatching { File(dir(context), target.name + ".name").writeText(displayName.take(120)) }
        return Saved(vin, channel3d, displayName.ifBlank { target.name }, target.length())
    }

    fun clear(context: Context, vin: String, channel3d: Boolean): Boolean {
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return false
        val target = file(context, key, channel3d)
        val name = File(dir(context), target.name + ".name")
        val removed = runCatching { target.delete() }.getOrDefault(false)
        runCatching { name.delete() }
        return removed || !target.exists()
    }

    /** 语义校验：不是只看扩展名。3D 必须是 glTF 二进制容器（魔数 glTF + 版本 2）。 */
    private fun isGlb(target: File): Boolean = target.inputStream().use { input ->
        val head = ByteArray(12)
        if (input.read(head) < 12) return false
        head[0] == 0x67.toByte() && head[1] == 0x6c.toByte() && head[2] == 0x54.toByte() && head[3] == 0x46.toByte() &&
            head[4].toInt() == 2 && head[5].toInt() == 0 && head[6].toInt() == 0 && head[7].toInt() == 0
    }

    /** 图片只认 PNG / JPEG / WebP 三种头，原版也只收这三种。 */
    private fun isImage(target: File): Boolean = target.inputStream().use { input ->
        val head = ByteArray(12)
        val read = input.read(head)
        if (read < 4) return false
        val png = head[0] == 0x89.toByte() && head[1] == 0x50.toByte() && head[2] == 0x4e.toByte() && head[3] == 0x47.toByte()
        val jpeg = head[0] == 0xff.toByte() && head[1] == 0xd8.toByte()
        val webp = head[0] == 0x52.toByte() && head[1] == 0x49.toByte() &&
            head[2] == 0x46.toByte() && head[3] == 0x46.toByte() && read >= 12 &&
            head[8] == 0x57.toByte() && head[9] == 0x45.toByte() && head[10] == 0x42.toByte() && head[11] == 0x50.toByte()
        png || jpeg || webp
    }

    /** 取本地文件给 WebView 拦截器用；找不到返回 null。 */
    fun stream(context: Context, vin: String, channel3d: Boolean): File? {
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return null
        val target = file(context, key, channel3d)
        return target.takeIf { it.isFile && it.length() > 0L }
    }
}