package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/** True server auth rejection only. Snapshot strings never contain a reusable verification flag.
 * Disk/credential digest work happens before MonitorIdentity.GATE; gate reads are immutable lookups. */
internal object AndroidKmpNativeAuth {
    const val KEY = "android.rejected-credentials.v1"
    private const val LIMIT = 128 * 1024
    private val published = ConcurrentHashMap<String, Set<String>>()
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "coui_kmp_rejected_credentials_v1.json"))

    fun raw(context: Context): String? {
        val file = file(context)
        check(!Files.isSymbolicLink(file.baseFile.toPath())) { "NATIVE_AUTH_PATH" }
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        return file.openRead().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val bytes = ByteArray(4096)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                check(out.size() + count <= LIMIT) { "NATIVE_AUTH_SIZE" }
                out.write(bytes, 0, count)
            }
            StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()
        }.also(::rows)
    }
    private fun rows(text: String?): JSONArray {
        if (text == null) return JSONArray()
        AccountBackupCodec.parseStrict(text, LIMIT)
        val root = JSONObject(text)
        check(root.length() == 2 && root.optInt("v", -1) == 1) { "NATIVE_AUTH_FIELDS" }
        val rows = root.getJSONArray("accounts")
        check(rows.length() <= CouiAccountStorage.MAX_ACCOUNTS) { "NATIVE_AUTH_FIELDS" }
        val ids = HashSet<String>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            check(row.length() == 3 && row.getString("id").matches(Regex("[A-Za-z0-9_-]{1,80}")) &&
                ids.add(row.getString("id")) && row.getString("uidDigest").matches(Regex("[0-9a-f]{64}")) &&
                row.getString("credentialDigest").matches(Regex("[0-9a-f]{64}"))) { "NATIVE_AUTH_FIELDS" }
        }
        return rows
    }
    private fun matches(row: JSONObject, account: CouiAccount): Boolean {
        val proof = CouiAccountRetention.verified(account, emptyList())
        return row.optString("id") == account.id && row.optString("uidDigest") == proof.uidDigest &&
            row.optString("credentialDigest") == proof.credentialDigest
    }
    fun prepare(context: Context, accounts: List<CouiAccount>, verified: Set<String>, rejected: Set<String>): JSONArray {
        val previous = rows(raw(context))
        val kept = (0 until previous.length()).map { previous.getJSONObject(it) }.filter { row ->
            row.getString("id") !in verified && row.getString("id") !in rejected && accounts.any { matches(row, it) }
        }.toMutableList()
        for (id in rejected) {
            val account = accounts.first { it.id == id }
            val proof = CouiAccountRetention.verified(account, emptyList())
            kept += JSONObject().put("id", id).put("uidDigest", proof.uidDigest).put("credentialDigest", proof.credentialDigest)
        }
        return JSONArray(kept)
    }
    /** Called before canonical publication, outside GATE. A corrupt registry closes authority. */
    fun rejectedAccountIds(context: Context, snapshot: CouiAccountStorage.Snapshot): Set<String> {
        val rows = rows(raw(context))
        return snapshot.accounts.filter { account -> (0 until rows.length()).any { matches(rows.getJSONObject(it), account) } }
            .map { it.id }.toSet()
    }
    fun publish(context: Context, rejected: Set<String>) { published[context.filesDir.absolutePath] = rejected.toSet() }
    fun allowed(context: Context, id: String): Boolean = published[context.filesDir.absolutePath]?.let { id !in it } == true

    fun write(context: Context, values: JSONArray) = restore(context, JSONObject().put("v", 1).put("accounts", values).toString())
    fun restore(context: Context, text: String?) {
        rows(text)
        val atomic = file(context)
        if (text == null) {
            atomic.delete()
            check(!atomic.baseFile.exists()) { "NATIVE_AUTH_ROLLBACK" }
            return
        }
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        check(bytes.size <= LIMIT && !Files.isSymbolicLink(atomic.baseFile.toPath())) { "NATIVE_AUTH_PATH" }
        var output: java.io.FileOutputStream? = null
        try {
            output = atomic.startWrite()
            output.write(bytes); output.flush(); output.fd.sync()
            atomic.finishWrite(output); output = null
            check(raw(context) == text) { "NATIVE_AUTH_READBACK" }
        } catch (failure: Exception) {
            if (output != null) atomic.failWrite(output)
            throw failure
        }
    }
}
