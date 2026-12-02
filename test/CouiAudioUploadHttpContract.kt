package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.security.MessageDigest

// Entirely synthetic: every HTTPS connection terminates in this in-memory fixture.
internal fun ByteArray.sha256Hex(): String = MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }
private val syntheticBytes = byteArrayOf(0, 1, 2, 13, 10, 127, -1)
private const val syntheticName = "Synthetic 音效"
private val syntheticPicked = CouiAudioUpload.Picked(syntheticBytes, "untrusted\"\r\nInjected: yes.wav", "audio/wav", syntheticBytes.sha256Hex())
private fun receipt(): JSONObject = JSONObject()
    .put("id", "synthetic-receipt").put("showName", syntheticName)
    .put("audioMd5", MessageDigest.getInstance("MD5").digest(syntheticBytes).joinToString("") { "%02x".format(it) })
    .put("audioUrl", "https://synthetic.invalid/sound.mp3").put("audioType", "1")
    .put("audioNo", "synthetic-number").put("createDate", "2026-01-01 00:00:00").put("source", "1")
private fun response(data: Any? = receipt()): String = JSONObject().put("code", 10000).put("data", data).toString()
private class UploadFixture(
    val response: String = response(),
    val status: Int = 200,
    val failOnOutput: Boolean = false,
    val failOnRead: Boolean = false,
    val onOutputOpen: () -> Unit = {},
    val onHeaders: () -> Unit = {},
    val onRead: () -> Unit = {},
) {
    var opened = 0
    var disconnected = 0
    var outputClosed = 0
    var inputClosed = 0
    var readBytes = 0
    var url: URL? = null
    var method = ""
    var headers: Map<String, List<String>> = emptyMap()
    var followsRedirects = true
    var fixedLength = -1
    val sent = ByteArrayOutputStream()
}
private lateinit var fixture: UploadFixture
private var connections = 0
private var checks = 0
private val failures = mutableListOf<String>()
private fun verify(value: Boolean, label: String) { checks++; if (!value) failures += label }
private fun send(f: UploadFixture = UploadFixture(), scope: CouiFeatureRequestScope? = null, current: (() -> Boolean)? = null): CouiAudioUpload.Outcome {
    fixture = f
    val before = connections
    val result = CouiAudioUpload.upload("SYNTHETIC-VEHICLE", "synthetic-bearer", syntheticName, syntheticPicked, scope, current)
    verify(connections <= before + 1, "upload never automatically retries")
    if (connections > before) verify(f.disconnected == 1, "connection disconnects exactly once")
    return result
}
fun main() {
    URL.setURLStreamHandlerFactory { scheme ->
        if (scheme != "https") null else object : URLStreamHandler() {
            override fun openConnection(url: URL): URLConnection {
                connections++
                val f = fixture
                f.url = url
                return object : HttpURLConnection(url) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() { f.disconnected++ }
                    override fun getOutputStream(): OutputStream {
                        f.opened++
                        f.method = requestMethod
                        f.headers = requestProperties
                        f.followsRedirects = instanceFollowRedirects
                        f.fixedLength = fixedContentLength
                        f.onOutputOpen()
                        if (f.failOnOutput) throw IOException("synthetic output failure")
                        return object : OutputStream() {
                            override fun write(value: Int) { f.sent.write(value) }
                            override fun write(bytes: ByteArray, offset: Int, length: Int) { f.sent.write(bytes, offset, length) }
                            override fun close() { f.outputClosed++ }
                        }
                    }
                    override fun getResponseCode(): Int { f.onHeaders(); return f.status }
                    override fun getInputStream(): InputStream {
                        val input = ByteArrayInputStream(f.response.toByteArray(Charsets.UTF_8))
                        return object : InputStream() {
                            override fun read(): Int {
                                if (f.failOnRead) throw IOException("synthetic read failure")
                                f.onRead(); val n = input.read(); if (n >= 0) f.readBytes++; return n
                            }
                            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                                if (f.failOnRead) throw IOException("synthetic read failure")
                                f.onRead(); val n = input.read(bytes, offset, length); if (n > 0) f.readBytes += n; return n
                            }
                            override fun close() { f.inputClosed++; input.close() }
                        }
                    }
                    override fun getErrorStream(): InputStream = inputStream
                }
            }
        }
    }
    val valid = UploadFixture()
    val accepted = send(valid, CouiFeatureRequestScope())
    verify(accepted.accepted && !accepted.unknown && accepted.receiptId == "synthetic-receipt", "matching complete receipt is accepted")
    verify(valid.url?.path == "/v1.0/app/cfmotoserverapp/vehicleSet/customAudio/add" && valid.url?.query == null, "captured endpoint has no query")
    verify(valid.method == "POST" && !valid.followsRedirects, "upload is POST with redirects disabled")
    val headers = valid.headers.mapKeys { it.key.lowercase() }
    verify(headers["authorization"] == listOf("Bearer synthetic-bearer") && headers["accept-language"] == listOf("zh-CN"), "only captured authentication and language are supplied")
    verify(headers.keys.none { it.startsWith("cfmoto-") || it == "interfaceversion" }, "upload has no app signing headers")
    val boundary = headers["content-type"]?.single()?.substringAfter("boundary=").orEmpty()
    verify(boundary.isNotBlank(), "multipart declares its boundary")
    val nameBytes = syntheticName.toByteArray(Charsets.UTF_8)
    val expected = ByteArrayOutputStream().apply {
        write(("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"soundEffect.mp3\"\r\n" +
            "Content-Type: multipart/form-data\r\nContent-Length: "+syntheticBytes.size+"\r\n\r\n").toByteArray())
        write(syntheticBytes); write("\r\n".toByteArray())
        for ((key, bytes) in listOf("vinNo" to "SYNTHETIC-VEHICLE".toByteArray(), "name" to nameBytes)) {
            write(("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n" +
                "Content-Transfer-Encoding: binary\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "+bytes.size+"\r\n\r\n").toByteArray())
            write(bytes); write("\r\n".toByteArray())
        }
        write("--$boundary--\r\n".toByteArray())
    }.toByteArray()
    verify(valid.sent.toByteArray().contentEquals(expected), "multipart matches fixed filename, part types, order, UTF-8 byte lengths and binary bytes")
    verify(valid.fixedLength == expected.size && valid.outputClosed == 1 && valid.inputClosed == 1, "request length is exact and streams close")
    for (bad in listOf("{\"code\":10000}", response(JSONObject.NULL), response(false), response(true), response("ok"), response(org.json.JSONArray()), "{}", "not json")) {
        val result = send(UploadFixture(bad))
        verify(!result.accepted && result.unknown, "missing, null, boolean or non-object receipt is never accepted")
    }
    for (field in listOf("id", "showName", "audioMd5", "audioUrl", "audioType", "audioNo", "createDate", "source")) {
        for (badValue in listOf<Any>(JSONObject.NULL, "", "null", false, 1)) {
            val result = send(UploadFixture(response(receipt().put(field, badValue))))
            verify(!result.accepted && result.unknown, "receipt rejects invalid $field type or blank value")
        }
        val missing = receipt().also { it.remove(field) }
        verify(!send(UploadFixture(response(missing))).accepted, "receipt requires $field")
    }
    for ((key, value) in listOf("showName" to "other-name", "audioMd5" to "00000000000000000000000000000000", "audioUrl" to "http://synthetic.invalid/a", "audioUrl" to "https://user:pass@synthetic.invalid/a", "audioUrl" to "https://synthetic.invalid/a#fragment")) {
        verify(!send(UploadFixture(response(receipt().put(key, value)))).accepted, "receipt binds request and rejects unsafe URL")
    }
    val denied = send(UploadFixture("{\"code\":10001,\"msg\":\"synthetic server detail\",\"data\":false}"))
    verify(!denied.accepted && !denied.unknown && denied.message.isBlank(), "explicit business rejection is known without echoing server payload")
    for (status in listOf(302, 400, 503)) verify(send(UploadFixture(status = status)).let { !it.accepted && it.unknown }, "non-success HTTP remains uncertain")
    for (failed in listOf(UploadFixture(failOnOutput = true), UploadFixture(failOnRead = true))) {
        val result = send(failed)
        verify(!result.accepted && result.unknown && result.message.isBlank(), "network failure is uncertain and does not expose exception details")
    }
    val large = UploadFixture(" ".repeat(512 * 1024 + 16384))
    verify(send(large).unknown && large.readBytes <= 512 * 1024 + 8192 && large.inputClosed == 1, "response cap bounds reads and closes stream")
    val closed = CouiFeatureRequestScope().also { it.close() }
    val before = connections
    verify(send(scope = closed).let { !it.accepted && !it.unknown } && connections == before, "closed page opens no connection")
    verify(send(current = { false }).let { !it.accepted && !it.unknown } && connections == before, "stale identity opens no connection")
    var guardCalls = 0
    val beforeOutput = UploadFixture()
    verify(send(beforeOutput, current = { ++guardCalls < 2 }).let { !it.accepted && !it.unknown } && beforeOutput.opened == 0, "send-time identity change opens no output stream")
    for (phase in listOf("output", "headers", "read")) {
        val lease = CouiFeatureRequestScope()
        val f = UploadFixture(onOutputOpen = { if (phase == "output") lease.close() }, onHeaders = { if (phase == "headers") lease.close() }, onRead = { if (phase == "read") lease.close() })
        verify(send(f, lease).let { !it.accepted && it.unknown }, "in-flight cancellation remains uncertain")
        verify(f.disconnected == 1, "tracked cancellation closes once")
        if (phase == "output") verify(f.sent.size() == 0, "close after output acquisition prevents body write")
    }
    val limitBytes = ByteArray(200_000) { (it % 251).toByte() }
    val limitReceipt = receipt().put("audioMd5", MessageDigest.getInstance("MD5").digest(limitBytes).joinToString("") { "%02x".format(it) })
    val atLimit = UploadFixture(response(limitReceipt))
    fixture = atLimit
    val limitOutcome = CouiAudioUpload.upload("SYNTHETIC-VEHICLE", "synthetic-bearer", syntheticName, syntheticPicked.copy(bytes = limitBytes))
    verify(limitOutcome.accepted && atLimit.sent.size() > 200_000, "200000-byte file boundary is allowed with complete multipart overhead")
    verify(atLimit.disconnected == 1, "at-limit upload closes its connection")
    val trailingBefore = connections
    val trailingOutcome = CouiAudioUpload.upload("SYNTHETIC-VEHICLE", "synthetic-bearer", syntheticName, syntheticPicked) { false }
    verify(!trailingOutcome.accepted && connections == trailingBefore, "existing four-argument plus trailing guard call stays source compatible")
    val context = Context()
    verify(CouiAudioUpload.claimAttempt(context, "SYNTHETIC-VEHICLE", syntheticPicked, syntheticName), "first synthetic attempt is persisted")
    verify(!CouiAudioUpload.claimAttempt(context, "SYNTHETIC-VEHICLE", syntheticPicked, syntheticName), "uncertain attempt cannot be automatically repeated")
    for ((vin, token, name, bytes) in listOf(
        listOf("", "synthetic", syntheticName, "valid"), listOf("synthetic", "", syntheticName, "valid"),
        listOf("synthetic", "synthetic", "", "valid"), listOf("synthetic", "synthetic", "x".repeat(31), "valid"),
        listOf("synthetic", "synthetic", syntheticName, "empty"), listOf("synthetic", "synthetic", syntheticName, "oversize"),
    )) {
        val count = connections
        val data = when (bytes) { "empty" -> byteArrayOf(); "oversize" -> ByteArray(200_001); else -> syntheticBytes }
        val failed = runCatching { CouiAudioUpload.upload(vin, token, name, syntheticPicked.copy(bytes = data)) }.isFailure
        verify(failed && connections == count, "invalid credentials, names or 200000-byte limits fail before network")
    }
    check(failures.isEmpty()) { failures.joinToString("\n") }
    println("Audio upload HTTP contract: $checks checks passed (synthetic JVM; no real network/account/vehicle)")
    runAudioSelectionContract()
}
