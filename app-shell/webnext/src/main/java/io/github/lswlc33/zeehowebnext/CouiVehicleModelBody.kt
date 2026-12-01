package io.github.lswlc33.zeehowebnext

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A derived artifact only: never rewrites the verified source or its cache metadata. */
internal object CouiVehicleModelBody {
    private const val VERSION = "body-v1"
    private const val MAX_JSON = 8 * 1024 * 1024
    private val locks = Array(16) { ReentrantLock() }
    private val attachments = setOf("C-Plug", "C-Plug2", "C-LightPoint")
    private val bodyName = Regex("ZEEHO(?:[_. -].*)?", RegexOption.IGNORE_CASE)
    internal data class Number(val text: String)
    internal data class Document(val root: MutableMap<String, Any?>, val binary: Boolean, val tail: Long)

    internal fun document(file: File, binary: Boolean): Document {
        require(file.length() in 1..60L * 1024 * 1024)
        val text: String
        val tail: Long
        RandomAccessFile(file, "r").use { input ->
            val count = if (binary) {
                val header = ByteArray(20); input.readFully(header)
                val words = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                require(words.int == 0x46546c67 && words.int == 2 && words.int.toLong() == file.length())
                val length = words.int; require(words.int == 0x4e4f534a)
                require(length in 4..MAX_JSON && length % 4 == 0 && length + 20L <= file.length())
                tail = length + 20L
                length
            } else { require(file.length() <= MAX_JSON); tail = file.length(); file.length().toInt() }
            val bytes = ByteArray(count); input.readFully(bytes)
            text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            if (binary && tail != file.length()) {
                require(file.length() - tail >= 8)
                val chunk = ByteArray(8); input.readFully(chunk)
                val words = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
                val length = words.int
                require(length >= 0 && length % 4 == 0 && words.int == 0x004e4942 && tail + 8 + length == file.length())
            }
        }
        var budget = 500_000
        fun value(reader: JsonReader, depth: Int): Any? {
            require(depth <= 64 && --budget >= 0 && !Thread.currentThread().isInterrupted)
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> linkedMapOf<String, Any?>().also { result ->
                    reader.beginObject()
                    while (reader.hasNext()) { val key = reader.nextName(); require(!result.containsKey(key)); result[key] = value(reader, depth + 1) }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> mutableListOf<Any?>().also { result ->
                    reader.beginArray(); while (reader.hasNext()) result.add(value(reader, depth + 1)); reader.endArray()
                }
                JsonToken.STRING -> reader.nextString()
                JsonToken.NUMBER -> Number(reader.nextString())
                JsonToken.BOOLEAN -> reader.nextBoolean()
                JsonToken.NULL -> { reader.nextNull(); null }
                else -> error("model_json")
            }
        }
        JsonReader(StringReader(text)).use { reader ->
            reader.isLenient = false
            @Suppress("UNCHECKED_CAST")
            val root = value(reader, 0) as? MutableMap<String, Any?> ?: error("model_object")
            require(reader.peek() == JsonToken.END_DOCUMENT)
            val asset = root["asset"] as? Map<*, *> ?: error("model_asset")
            require(asset["version"] == "2.0" && (asset["minVersion"] == null || asset["minVersion"] == "2.0"))
            return Document(root, binary, tail)
        }
    }

    /** Known official signatures only; unknown third-party node names are intentionally untouched. */
    private fun strip(root: MutableMap<String, Any?>): Boolean {
        val nodes = root["nodes"] as? List<*> ?: return false
        val meshes = root["meshes"] as? List<*> ?: return false
        val materials = root["materials"] as? List<*> ?: return false
        fun refs(value: Any?): List<Int> = (value as? List<*>)?.map {
            (it as? Number)?.text?.toIntOrNull()?.also { n -> require(n in nodes.indices) } ?: error("model_node")
        }.orEmpty()
        fun children(index: Int) = refs((nodes[index] as? Map<*, *>)?.get("children"))
        fun descendants(index: Int, omitted: Set<Int>): Set<Int> {
            val seen = linkedSetOf<Int>(); val pending = java.util.ArrayDeque<Int>(); pending.add(index)
            while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                if (next in omitted || !seen.add(next)) continue
                children(next).forEach(pending::add)
            }
            return seen
        }
        fun signature(index: Int, omitted: Set<Int>): Boolean {
            if (children(index).count { it !in omitted } < 2) return false
            val tree = descendants(index, omitted)
            if (tree.size < 3) return false
            val names = tree.flatMap { n ->
                val mesh = ((nodes[n] as? Map<*, *>)?.get("mesh") as? Number)?.text?.toIntOrNull()
                val primitives = (meshes.getOrNull(mesh ?: -1) as? Map<*, *>)?.get("primitives") as? List<*>
                primitives.orEmpty().mapNotNull { primitive ->
                    val material = ((primitive as? Map<*, *>)?.get("material") as? Number)?.text?.toIntOrNull()
                    (materials.getOrNull(material ?: -1) as? Map<*, *>)?.get("name") as? String
                }
            }
            return listOf("A-Paint", "A-Metal", "A-ABS").all { prefix -> names.any { it.startsWith(prefix, true) } }
        }
        val bodies = nodes.indices.filter { i ->
            val name = (nodes[i] as? Map<*, *>)?.get("name") as? String
            name != null && bodyName.matches(name) && signature(i, emptySet())
        }.toSet()
        if (bodies.isEmpty()) return false
        val omit = nodes.indices.filter { i ->
            (nodes[i] as? Map<*, *>)?.get("name") in attachments && descendants(i, emptySet()).none { it in bodies }
        }.toSet()
        if (omit.isEmpty() || bodies.any { !signature(it, omit) }) return false
        var changed = false
        fun removeRefs(value: Any?) {
            @Suppress("UNCHECKED_CAST")
            val row = value as? MutableMap<String, Any?> ?: return
            val key = if (row.containsKey("nodes")) "nodes" else "children"
            if (!row.containsKey(key)) return
            val old = refs(row[key]); val kept = old.filterNot { it in omit }
            if (old != kept) { row[key] = kept.map { Number(it.toString()) }.toMutableList(); changed = true }
        }
        (root["scenes"] as? List<*>)?.forEach(::removeRefs)
        nodes.forEach(::removeRefs)
        return changed
    }

    private fun encode(value: Any?): String = when (value) {
        null -> "null"
        is Number -> value.text
        is Boolean -> value.toString()
        is String -> buildString {
            append('"')
            value.forEach { c -> when (c.code) {
                34, 92 -> { append(92.toChar()); append(c) }
                in 0..31 -> { append(92.toChar()); append('u'); append(c.code.toString(16).padStart(4, '0')) }
                else -> append(c)
            } }
            append('"')
        }
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { encode(it.key) + ":" + encode(it.value) }
        is List<*> -> value.joinToString(",", "[", "]") { encode(it) }
        else -> error("model_json_value")
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) {
            check(!Thread.currentThread().isInterrupted)
            val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count)
        } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun prepare(raw: File, binary: Boolean, directory: File): File? = try {
        val sourceHash = hash(raw)
        locks[(sourceHash.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            val dir = File(directory, VERSION).apply { mkdirs() }
            val output = File(dir, sourceHash + if (binary) ".glb" else ".gltf")
            val metadata = File(dir, sourceHash + ".meta")
            val marker = runCatching { metadata.readLines() }.getOrNull()
            if (output.isFile && marker?.size == 3 && marker[0] == VERSION && marker[1] == sourceHash && marker[2] == hash(output)) {
                return@withLock output
            }
            val doc = document(raw, binary)
            if (!strip(doc.root)) return@withLock raw
            val json = encode(doc.root).toByteArray(Charsets.UTF_8)
            require(json.size <= MAX_JSON)
            val padded = json + ByteArray((4 - json.size % 4) % 4) { 32 }
            val temporary = File.createTempFile("body-", ".part", dir)
            val metaPart = File.createTempFile("body-", ".meta.part", dir)
            try {
                temporary.outputStream().use { target ->
                    if (binary) {
                        val length = 20L + padded.size + raw.length() - doc.tail
                        require(length <= 60L * 1024 * 1024)
                        val header = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(0x46546c67).putInt(2).putInt(length.toInt()).putInt(padded.size).putInt(0x4e4f534a)
                        target.write(header.array()); target.write(padded)
                        raw.inputStream().use { input ->
                            var left = doc.tail
                            while (left > 0) { val n = input.skip(left); require(n > 0); left -= n }
                            input.copyTo(target)
                        }
                    } else target.write(json)
                }
                check(!Thread.currentThread().isInterrupted && hash(raw) == sourceHash)
                document(temporary, binary)
                metaPart.writeText(listOf(VERSION, sourceHash, hash(temporary), "").joinToString("\n"))
                require(temporary.renameTo(output)); require(metaPart.renameTo(metadata))
                output
            } finally { temporary.delete(); metaPart.delete() }
        }
    } catch (_: Exception) { null }
}
