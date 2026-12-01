// Appended unchanged after the production network helpers so private functions remain file-private.
private class AudioHttpFixture(
    val body: ByteArray = "{\"ids\":[]}".toByteArray(),
    val status: Int = 200,
    val type: String = "audio/mpeg",
    val declaredLength: Long = body.size.toLong(),
    val failOnRead: Boolean = false,
    val onHeaders: () -> Unit = {},
    val onRead: () -> Unit = {},
) {
    var disconnected = 0
    var closed = 0
    var opened = 0
    var read = 0
    var followsRedirects: Boolean? = null
}

private lateinit var audioHttpFixture: AudioHttpFixture
private var audioHttpChecks = 0
private var audioHttpConnections = 0
private fun audioCancelled(action: () -> Unit) = try { action(); false } catch (_: CancellationException) { true }
private val audioHttpFailures = mutableListOf<String>()
private fun audioHttpCheck(value: Boolean, label: String) {
    audioHttpChecks++
    if (!value) audioHttpFailures += label
}
private fun audioHttpLifecycle(before: Int, alias: String, readFailed: Boolean) {
    audioHttpCheck(AppLog.networkRequests.size == before + 1, "one fixed-alias request is created")
    val log = AppLog.networkRequests.last()
    audioHttpCheck(log.alias == alias && log.method == "GET", "only the fixed endpoint alias and method reach the journal")
    audioHttpCheck(log.terminalCount == 1 && log.phase == if (readFailed) "failed" else "complete", "one lifecycle terminal survives close and disconnect")
    audioHttpCheck(!log.adopted && (readFailed || log.businessUnknown), "transport completion does not claim business adoption")
}
private fun audioHttpHidden(fixture: AudioHttpFixture): Set<String>? {
    audioHttpFixture = fixture
    val before = AppLog.networkRequests.size
    val result = fetchAudioHidden(CouiFeatureRequestScope())
    audioHttpLifecycle(before, "audio_market_hidden", fixture.failOnRead)
    audioHttpCheck(fixture.disconnected == 1, "hidden connection closes exactly once")
    return result
}
private fun audioHttpDownload(fixture: AudioHttpFixture, url: String = "https://synthetic.invalid/tone.mp3"): MarketAudioDownloader.Download {
    audioHttpFixture = fixture
    val before = AppLog.networkRequests.size
    val result = MarketAudioDownloader.download(Context(), JSONObject().put("url", url), CouiFeatureRequestScope())
    audioHttpLifecycle(before, "audio_market", fixture.failOnRead)
    audioHttpCheck(fixture.disconnected == 1, "download connection closes exactly once")
    return result
}

fun main() {
    URL.setURLStreamHandlerFactory { scheme ->
        if (scheme != "https") null else object : java.net.URLStreamHandler() {
            override fun openConnection(url: URL): java.net.URLConnection {
                audioHttpConnections++
                val fixture = audioHttpFixture
                return object : HttpURLConnection(url) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() { fixture.disconnected++ }
                    override fun getResponseCode(): Int {
                        fixture.onHeaders()
                        fixture.followsRedirects = instanceFollowRedirects
                        return fixture.status
                    }
                    override fun getContentType() = fixture.type
                    override fun getContentLengthLong() = fixture.declaredLength
                    override fun getInputStream(): java.io.InputStream {
                        fixture.opened++
                        val stream = java.io.ByteArrayInputStream(fixture.body)
                        return object : java.io.InputStream() {
                            override fun read(): Int {
                                if (fixture.failOnRead) throw java.io.IOException("synthetic read failure")
                                fixture.onRead()
                                val value = stream.read()
                                if (value >= 0) fixture.read++
                                return value
                            }
                            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                                if (fixture.failOnRead) throw java.io.IOException("synthetic read failure")
                                fixture.onRead()
                                val count = stream.read(bytes, offset, length)
                                if (count > 0) fixture.read += count
                                return count
                            }
                            override fun close() { fixture.closed++; stream.close() }
                        }
                    }
                }
            }
        }
    }
    val valid = AudioHttpFixture("{\"ids\":[\"synthetic-hidden\"]}".toByteArray())
    audioHttpCheck(audioHttpHidden(valid) == setOf("synthetic-hidden"), "valid moderation list is preserved")
    audioHttpCheck(valid.closed == 1 && valid.followsRedirects == false, "moderation stream closes and redirect following is disabled")
    audioHttpCheck(audioHttpHidden(AudioHttpFixture()) == emptySet<String>(), "a confirmed empty moderation list stays usable")
    for (status in listOf(302, 404, 503)) {
        val fixture = AudioHttpFixture(status = status)
        audioHttpCheck(audioHttpHidden(fixture) == null && fixture.opened == 0, "HTTP $status is rejected before body parsing")
    }
    for (body in listOf("invalid", "{}", "{\"ids\":{}}")) {
        audioHttpCheck(audioHttpHidden(AudioHttpFixture(body.toByteArray())) == null, "malformed moderation data remains unavailable")
    }
    audioHttpCheck(audioHttpHidden(AudioHttpFixture(failOnRead = true)) == null, "read failure remains unavailable")
    val jsonLimit = 512 * 1024
    val oversizedHeader = AudioHttpFixture(declaredLength = jsonLimit + 1L)
    audioHttpCheck(audioHttpHidden(oversizedHeader) == null && oversizedHeader.opened == 0, "oversized moderation Content-Length is rejected")
    val oversizedBody = AudioHttpFixture(("{\"ids\":[]}" + " ".repeat(jsonLimit + 3 * 8192)).toByteArray(), declaredLength = -1)
    audioHttpCheck(audioHttpHidden(oversizedBody) == null && oversizedBody.read <= jsonLimit + 8192 && oversizedBody.closed == 1,
        "chunked moderation body is capped and closed")
    val atLimit = ("{\"ids\":[]}" + " ".repeat(jsonLimit - 10)).toByteArray()
    audioHttpCheck(atLimit.size == jsonLimit, "limit fixture is exactly 512 KiB")
    audioHttpCheck(audioHttpHidden(AudioHttpFixture(atLimit)) == emptySet<String>(), "moderation body at limit is accepted")

    val small = AudioHttpFixture(byteArrayOf(1, 2, 3))
    val downloaded = audioHttpDownload(small)
    audioHttpCheck(downloaded is MarketAudioDownloader.Download.Ok && downloaded.picked.bytes.contentEquals(small.body), "small audio bytes are preserved")
    audioHttpCheck(small.closed == 1 && small.followsRedirects == false, "audio stream closes and redirects remain disabled")
    val httpFailure = AudioHttpFixture(status = 503)
    audioHttpCheck(audioHttpDownload(httpFailure) == MarketAudioDownloader.Download.Failed && httpFailure.opened == 0, "audio HTTP rejection opens no stream")
    val wrongType = AudioHttpFixture(type = "application/json")
    audioHttpCheck(audioHttpDownload(wrongType, "https://synthetic.invalid/not-audio") == MarketAudioDownloader.Download.Failed && wrongType.opened == 0,
        "audio type rejection opens no stream")
    val downloadLimit = 8 * 1024 * 1024
    val largeHeader = AudioHttpFixture(declaredLength = downloadLimit + 1L)
    audioHttpCheck(audioHttpDownload(largeHeader) == MarketAudioDownloader.Download.TooLarge && largeHeader.opened == 0, "audio header cap is preserved")
    val largeBody = AudioHttpFixture(ByteArray(downloadLimit + 8192), declaredLength = -1)
    audioHttpCheck(audioHttpDownload(largeBody) == MarketAudioDownloader.Download.TooLarge && largeBody.closed == 1, "audio streaming cap closes its stream")
    val empty = AudioHttpFixture(ByteArray(0))
    audioHttpCheck(audioHttpDownload(empty) == MarketAudioDownloader.Download.Failed && empty.closed == 1, "empty audio remains a failure")
    val unreadable = AudioHttpFixture(failOnRead = true)
    audioHttpCheck(audioHttpDownload(unreadable) == MarketAudioDownloader.Download.Failed && unreadable.closed == 1, "audio read failure closes its stream")
    val transcode = AudioHttpFixture(ByteArray(CouiAudioUpload.MAX_BYTES + 1))
    audioHttpCheck(audioHttpDownload(transcode) is MarketAudioDownloader.Download.Ok && transcode.closed == 1, "transcoding path still closes the source")
    // The production transport must reject stale pages before open, not return failure/empty data.
    val stale = CouiFeatureRequestScope().also { it.close() }
    val openBefore = audioHttpConnections
    audioHttpCheck(audioCancelled { fetchAudioHidden(stale) }, "closed hidden lease propagates cancellation")
    audioHttpCheck(audioCancelled { MarketAudioDownloader.download(Context(), JSONObject().put("url", "https://synthetic.invalid/tone.mp3"), stale) }, "closed audio lease propagates cancellation")
    audioHttpCheck(audioHttpConnections == openBefore, "closed pages open no HTTP connection")
    for (duringRead in listOf(false, true)) {
        val hiddenLease = CouiFeatureRequestScope()
        val hiddenFixture = AudioHttpFixture(
            onHeaders = { if (!duringRead) hiddenLease.close() },
            onRead = { if (duringRead) hiddenLease.close() },
        )
        audioHttpFixture = hiddenFixture
        audioHttpCheck(audioCancelled { fetchAudioHidden(hiddenLease) }, "hidden in-flight close is not swallowed")
        audioHttpCheck(hiddenFixture.disconnected == 1, "hidden close disconnects exactly once")
        val audioLease = CouiFeatureRequestScope()
        val audioFixture = AudioHttpFixture(
            onHeaders = { if (!duringRead) audioLease.close() },
            onRead = { if (duringRead) audioLease.close() },
        )
        audioHttpFixture = audioFixture
        audioHttpCheck(audioCancelled { MarketAudioDownloader.download(Context(), JSONObject().put("url", "https://synthetic.invalid/tone.mp3"), audioLease) }, "audio in-flight close is not reported as download failure")
        audioHttpCheck(audioFixture.disconnected == 1, "audio close disconnects exactly once")
    }
    val original = AudioHttpFixture(ByteArray(CouiAudioUpload.MAX_BYTES + 1))
    audioHttpFixture = original
    val originalResult = MarketAudioDownloader.download(Context(), JSONObject().put("url", "https://synthetic.invalid/tone.mp3"), CouiFeatureRequestScope(), preserveOriginal = true)
    audioHttpCheck(originalResult is MarketAudioDownloader.Download.Ok && originalResult.picked.bytes.size == original.body.size, "preview keeps source quality within bounded download")
    val beforePreview = AppLog.networkRequests.size
    AppLog.platformEvents.clear()
    val previewScope = AppLog.application(null, "synthetic-preview")
    val preview = MarketAudioPreviewLog(previewScope)
    preview.ready(); preview.ready(); preview.stop(); preview.stop(); preview.error(); preview.ready()
    audioHttpCheck(AppLog.platformEvents.map { it.stage } == listOf("start", "ready", "stop"),
        "prepared playback emits one ready and terminal platform stop")
    AppLog.platformEvents.clear()
    val failedPreview = MarketAudioPreviewLog(previewScope)
    failedPreview.error(); failedPreview.error(); failedPreview.stop(); failedPreview.ready()
    audioHttpCheck(AppLog.platformEvents.map { it.stage } == listOf("start", "error"),
        "setup or player error ends platform session once without later ready or stop")
    AppLog.platformEvents.clear()
    val stoppedPreview = MarketAudioPreviewLog(previewScope)
    stoppedPreview.stop(); stoppedPreview.ready(); stoppedPreview.error()
    audioHttpCheck(AppLog.platformEvents.map { it.stage } == listOf("start", "stop"),
        "leaving or replacing a preparing player records stop without claiming readiness")
    AppLog.platformEvents.clear()
    val previousPreview = MarketAudioPreviewLog(previewScope)
    val currentPreview = MarketAudioPreviewLog(previewScope)
    previousPreview.stop(); previousPreview.ready(); currentPreview.ready(); currentPreview.stop()
    audioHttpCheck(AppLog.platformEvents.map { it.stage } == listOf("start", "start", "stop", "ready", "stop"),
        "independent preview sessions retain their own terminal state")
    audioHttpCheck(AppLog.platformEvents.all { it.alias == "audio_market_preview" },
        "preview metadata uses only its fixed platform alias")
    audioHttpCheck(AppLog.networkRequests.size == beforePreview,
        "platform playback does not synthesize HTTP lifecycle requests")
    check(audioHttpFailures.isEmpty()) { audioHttpFailures.joinToString("\n") }
    println("PASS audio market HTTP/platform: $audioHttpChecks checks; synthetic HTTPS, journal and codec boundaries only")
}
