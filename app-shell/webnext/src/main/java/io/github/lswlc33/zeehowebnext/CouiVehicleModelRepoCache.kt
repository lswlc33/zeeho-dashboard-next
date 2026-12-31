package io.github.lswlc33.zeehowebnext

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** 只缓存公开仓库清单，独立于既有选择、素材文件、旧版存储及渲染缓存。无 TTL。 */
internal class CouiVehicleModelRepoCache(private val directory: File) {
    data class Entry(val id: String, val name: String, val file: String, val size: Long, val origin: String)
    data class Key(val digest: String)
    data class Loaded(val items: List<Entry>?, val failed: Boolean = false, val cacheFailed: Boolean = false)

    companion object {
        // 各镜像提供同一仓库的同一分支；调整仓库/分支/解析语义时必须更换源身份。
        const val SOURCE = "lswlc33/zeeho-3d-models@main/models:v1"
        private const val MAGIC = 0x434d4c31
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_ITEMS = 4096
        fun key(identity: CouiModelIdentity, channel3d: Boolean, source: String = SOURCE): Key {
            val bytes = ByteArrayOutputStream().also { output ->
                DataOutputStream(output).use { data ->
                    (listOf(source, if (channel3d) "pic3d" else "pic") + identity.cacheParts()).forEach {
                        val part = it.toByteArray(Charsets.UTF_8)
                        data.writeInt(part.size)
                        data.write(part)
                    }
                }
            }.toByteArray()
            return Key(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        }
        private fun valid(items: List<Entry>): Boolean = items.size <= MAX_ITEMS &&
            items.map { it.id }.toSet().size == items.size && items.all {
                it.id.isNotBlank() && it.name.isNotBlank() && it.file.isNotBlank() && it.size >= 0 &&
                    listOf(it.id, it.name, it.file, it.origin).all { value ->
                        value.length <= 8192 && value.none { char -> char.isISOControl() }
                    } && (it.origin.isBlank() || it.origin.startsWith("https://"))
            }
    }

    /** 命中缓存绝不取网；手动刷新失败保留旧项。调用方同时检查页面身份与协程生命周期。 */
    fun load(key: Key, refresh: Boolean, isCurrent: () -> Boolean, fetch: () -> List<Entry>?): Loaded? {
        if (!isCurrent()) return null
        val cached = read(key)
        if (!isCurrent()) return null
        if (cached != null && !refresh) return Loaded(cached)
        val fetched = fetch()
        if (!isCurrent()) return null
        if (fetched == null || !valid(fetched)) return Loaded(cached, failed = true)
        val saved = write(key, fetched)
        if (!isCurrent()) return null
        return Loaded(fetched, cacheFailed = !saved)
    }

    @Synchronized fun read(key: Key): List<Entry>? = runCatching {
        val file = File(directory, key.digest + ".list")
        if (!file.isFile || file.length() !in 1L..MAX_BYTES.toLong()) return null
        DataInputStream(ByteArrayInputStream(file.readBytes())).use { input ->
            if (input.readInt() != MAGIC || input.readUTF() != key.digest) return null
            val count = input.readInt()
            if (count !in 0..MAX_ITEMS) return null
            val items = List(count) { Entry(input.readUTF(), input.readUTF(), input.readUTF(), input.readLong(), input.readUTF()) }
            if (input.read() != -1 || !valid(items)) null else items
        }
    }.getOrNull()

    /** 校验后同目录原子替换；失败保留旧清单。摘要同时放入内容，防止错文件复用。 */
    @Synchronized fun write(key: Key, items: List<Entry>): Boolean {
        if (!valid(items)) return false
        var temporary: File? = null
        return try {
            val output = ByteArrayOutputStream()
            DataOutputStream(output).use { data ->
                data.writeInt(MAGIC)
                data.writeUTF(key.digest)
                data.writeInt(items.size)
                items.forEach { row ->
                    data.writeUTF(row.id); data.writeUTF(row.name); data.writeUTF(row.file)
                    data.writeLong(row.size); data.writeUTF(row.origin)
                }
            }
            val bytes = output.toByteArray()
            if (bytes.size > MAX_BYTES) return false
            directory.mkdirs()
            temporary = File.createTempFile("list-", ".tmp", directory)
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            Files.move(temporary.toPath(), File(directory, key.digest + ".list").toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: Exception) {
            false
        } finally {
            temporary?.delete()
        }
    }
}
