package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.*
import kotlin.time.Clock
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

private object MarketTokenCache {
    private var accountId: String = ""
    private var token: String = ""
    private var atMs: Long = 0L
    fun get(id: String): String {
        val now = Clock.System.now().toEpochMilliseconds()
        return if (id.isNotBlank() && id == accountId && token.isNotBlank() && now - atMs < 25 * 60 * 1000L) token else ""
    }
    fun put(id: String, value: String) {
        accountId = id; token = value; atMs = Clock.System.now().toEpochMilliseconds()
    }
    fun clear() { token = ""; atMs = 0L }
}

internal val LocalMediaRepository = staticCompositionLocalOf<AppRepository?> { null }

/** A review belongs to this composition, identity, source generation and exact payload. */
internal class AndroidMediaReview(val title: String, val summary: String, val tickets: List<String>,
    val run: suspend () -> Boolean)

@Stable
internal class AndroidMediaSession(
    val repository: AppRepository?, val host: MediaHostPort, private val scope: CoroutineScope,
) {
    val identity = repository?.captureFeatureIdentity()
    val snackbar = SnackbarHostState()
    private var busyKeys by mutableStateOf<Set<String>>(emptySet())
    private fun isReadKey(key: String): Boolean = key == "read" || key.startsWith("read:")
    val busy: Boolean get() = busyKeys.isNotEmpty()
    val readBusy: Boolean get() = busyKeys.any(::isReadKey)
    val writing: Boolean get() = busyKeys.any { !isReadKey(it) }
    fun isBusy(key: String): Boolean = key in busyKeys
    suspend fun cancelOperation(key: String) { operations[key]?.cancelAndJoin() }
    var unconfirmed by mutableStateOf(false); private set
    private var confirmingReview = false
    var review by mutableStateOf<AndroidMediaReview?>(null); private set
    var records by mutableStateOf<Map<String, JsonElement?>>(emptyMap()); private set
    private var open = true
    private val sent = mutableSetOf<String>()
    private val operations = mutableMapOf<String, Job>()
    private val client = host.createResourceClient()
    val publicCloud = client?.let { AndroidMediaPublicCloud(it, ::current) }
    private val feedbackEvents = Channel<StringResource>(Channel.UNLIMITED)
    private var feedbackVersion = 0L
    // showSnackbar 会等待关闭，反馈队列与持有 busy 的操作分别运行。
    private val feedbackJob = scope.launch {
        try {
            for (resource in feedbackEvents) {
                requireCurrent()
                val message = getString(resource)
                requireCurrent()
                snackbar.showSnackbar(message)
            }
        } finally {
            // COUI 2.1 取消 showSnackbar 后仍保留可见条目，需显式关闭。
            withContext(NonCancellable) {
                while (true) (snackbar.newestSnackbarData() ?: break).dismiss()
            }
        }
    }
    private val identityJob = repository?.let { repo -> scope.launch {
        repo.state.first { !current() }
        close()
    } }
    fun feedback(resource: StringResource) {
        if (!current()) return
        feedbackVersion++
        feedbackEvents.trySend(resource)
    }
    private var marketSession = ""
    suspend fun marketToken(forceRefresh: Boolean = false): String {
        requireCurrent()
        val account = checkNotNull(repository?.state?.value?.account)
        if (!forceRefresh) {
            if (marketSession.isNotBlank()) return marketSession
            val cached = MarketTokenCache.get(account.id)
            if (cached.isNotBlank()) {
                marketSession = cached
                return cached
            }
        } else {
            marketSession = ""
            MarketTokenCache.clear()
        }
        val value = checkNotNull(publicCloud).json("/session", HttpMethod.Post, bearer = account.token) as? JsonObject ?: error("MARKET_SESSION")
        requireCurrent(); val result = value.text("token"); require(result.length in 20..1024 && result.all { it.code in 33..126 })
        marketSession = result
        MarketTokenCache.put(account.id, result)
        return result
    }
    fun current(): Boolean = open && (identity == null || repository?.featureIdentityCurrent(identity) == true)
    fun requireCurrent() { if (!current()) throw CancellationException("media_identity_changed") }
    fun launch(key: String = "global", block: suspend AndroidMediaSession.() -> Unit) {
        val read = isReadKey(key)
        if (!current() || key in busyKeys || (read && busy) || (!read && ((key == "global" && busy) || (key != "global" && ("global" in busyKeys || readBusy))))) return
        busyKeys = busyKeys + key
        val job = scope.launch {
            try { requireCurrent(); block(); requireCurrent() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback(Res.string.media_host_failed) }
        }
        operations[key] = job
        job.invokeOnCompletion { busyKeys = busyKeys - key; operations.remove(key) }
    }
    suspend fun read(id: String, params: Map<String, String> = emptyMap(), body: JsonObject? = null): AppReply {
        requireCurrent()
        val repo = repository ?: throw AppFailure("MEDIA_REPOSITORY_MISSING")
        val captured = identity ?: throw AppFailure("MEDIA_IDENTITY_MISSING")
        val reply = repo.callFeature(captured, id, params, body)
        requireCurrent()
        if (reply.ok) {
            if (!isAudioChoiceRequest(id, params)) records = records + (id to reply.data)
        } else if (!confirmingReview) feedback(Res.string.media_host_failed)
        return reply
    }
    fun rows(id: String): List<JsonObject> = androidMediaRows(records[id])
    fun obj(id: String): JsonObject = records[id] as? JsonObject ?: JsonObject(emptyMap())
    suspend fun ticket(id: String, params: Map<String, String> = emptyMap(), body: JsonObject? = null): AppFeatureWriteTicket {
        requireCurrent()
        return checkNotNull(repository).prepareFeatureWrite(checkNotNull(identity), id, params, body).also { requireCurrent() }
    }
    suspend fun uploadTicket(id: String, fields: Map<String, String>, files: List<AppFeatureUploadFile>): AppFeatureWriteTicket {
        requireCurrent()
        return checkNotNull(repository).prepareFeatureUpload(checkNotNull(identity), id, fields, files).also { requireCurrent() }
    }
    suspend fun send(ticket: AppFeatureWriteTicket): AppReply {
        requireCurrent()
        check(sent.add(ticket.id)) { "MEDIA_ALREADY_SENT" }
        val repo = checkNotNull(repository)
        return try { repo.confirmFeatureWrite(ticket.id).also { requireCurrent() } } finally { repo.cancelFeatureWrite(ticket.id) }
    }
    fun offer(title: String, summary: String, tickets: List<AppFeatureWriteTicket> = emptyList(), action: suspend () -> Boolean) {
        if (!current()) return
        dismissReview()
        review = AndroidMediaReview(title, summary, tickets.map { it.id }, action)
    }
    fun dismissReview() {
        review?.tickets?.forEach { repository?.cancelFeatureWrite(it) }
        review = null
    }
    fun confirmReview() {
        val captured = review ?: return
        review = null
        launch {
            val before = feedbackVersion
            confirmingReview = true
            // 回读失败由最终确认结果统一提示，不能抢掉“尚未确认”。
            val verified = try { captured.run() } finally { confirmingReview = false }
            requireCurrent()
            if (before == feedbackVersion) {
                // 其他操作或普通刷新不能证明这次写入结果，提示保留到当前会话结束。
                if (!verified) unconfirmed = true
                feedback(if (verified) Res.string.media_host_verified else Res.string.media_host_unconfirmed)
            }
        }
    }
    suspend fun offerWrite(title: String, summary: String, endpoint: String, params: Map<String,String> = emptyMap(),
        body: JsonObject? = null, verify: suspend (AppReply) -> Boolean) {
        val held = ticket(endpoint, params, body)
        offer(title, summary, listOf(held)) { val result = send(held); verify(result) }
    }
    fun close() {
        if (!open) return
        open = false
        unconfirmed = false
        feedbackEvents.cancel(); feedbackJob.cancel(); identityJob?.cancel()
        dismissReview(); operations.values.toList().forEach { it.cancel() }; operations.clear(); busyKeys = emptySet(); host.cancel(); client?.close()
    }
}

@Composable
internal fun rememberAndroidMediaSession(repository: AppRepository? = LocalMediaRepository.current): AndroidMediaSession {
    val host = LocalMediaHostPort.current
    val scope = rememberCoroutineScope()
    val identity = repository?.captureFeatureIdentity()
    val session = remember(repository, host, identity) { AndroidMediaSession(repository, host, scope) }
    DisposableEffect(session) { onDispose { session.close() } }
    return session
}

@Composable
internal fun AndroidMediaSessionOverlays(session: AndroidMediaSession) {
    val held = session.review
    CouiOverlayDialog(show = held != null, title = held?.title.orEmpty(), summary = held?.summary,
        onDismissRequest = session::dismissReview) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(Res.string.media_cm_cancel)) { session.dismissReview() },
            positive = DialogButtonBarAction(stringResource(Res.string.media_cm_confirm), recommended = true) { session.confirmReview() },
        )
    }
}

internal fun mediaJson(vararg values: Pair<String, Any?>): JsonObject = buildJsonObject {
    values.forEach { (key, value) -> put(key, when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }) }
}
internal fun mediaId(row: JsonObject) = row.text("id", "uuid", "wallpaperId", "audioId", "productId", "orderId")
internal fun mediaName(row: JsonObject) = row.text("showName", "wallpaperName", "audioName", "productName", "name", "title")
internal fun mediaMutationAccepted(reply: AppReply): Boolean = reply.ok && reply.data != JsonPrimitive(false)
internal fun mediaDetail(value: JsonElement?): JsonObject = (value as? JsonObject)?.let {
    it["wallpaper"] as? JsonObject ?: it["detail"] as? JsonObject ?: it
} ?: JsonObject(emptyMap())

/** Only registered service routes and URLs supplied by a verified catalog/official response are accepted.
 * No cookies, redirects or app bearer token are forwarded to media asset hosts. */
internal class AndroidMediaPublicCloud(private val client: HttpClient, private val current: () -> Boolean) {
    companion object { const val MARKET = "https://wallmarket-eo.wintsa123.top" }
    private val authorizedAssets = mutableSetOf<String>()
    private fun guard() { if (!current()) throw CancellationException("media_resource_stale") }
    fun authorize(raw: String): String? {
        val url = runCatching { Url(raw) }.getOrNull() ?: return null
        if (url.protocol != URLProtocol.HTTPS || url.port != 443 || !url.user.isNullOrEmpty() || !url.password.isNullOrEmpty() || url.fragment.isNotEmpty()) return null
        val host = url.host.lowercase()
        if (!host.contains('.') || host == "localhost" || host.endsWith(".local") || host.all { it.isDigit() || it == '.' } || ':' in host) return null
        guard(); authorizedAssets += raw; return raw
    }
    suspend fun asset(
        raw: String,
        limit: Int,
        fallbackTotal: Long? = null,
        onProgress: ((downloaded: Long, total: Long?) -> Unit)? = null,
    ): ByteArray {
        require(raw in authorizedAssets && limit in 1..(24 * 1024 * 1024)); guard()
        return bytes(raw, limit, fallbackTotal = fallbackTotal, onProgress = onProgress)
    }
    suspend fun audioHidden(): Set<String> {
        val root = json("/audio/hidden") as? JsonObject ?: error("HIDDEN_MALFORMED")
        val values = root["ids"] as? JsonArray ?: error("HIDDEN_MALFORMED")
        return values.mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
    }
    suspend fun modelList(channel3d: Boolean): List<JsonObject> {
        val file = if (channel3d) "pic3d" else "pic"
        val bases = listOf("https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/", "https://lswlc33.github.io/zeeho-3d-models/", "https://cdn.jsdelivr.net/gh/lswlc33/zeeho-3d-models@main/")
        for (base in bases) {
            guard()
            val value = try { Json.parseToJsonElement(bytes(base + "models/" + file + ".json", 1024 * 1024).decodeToString()) }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { continue }
            val rows = ((value as? JsonObject)?.get("items") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            if (rows.isNotEmpty()) return rows
        }
        error("MODEL_LIST_FAILED")
    }
    fun modelCandidates(row: JsonObject, channel3d: Boolean): List<String> {
        val file = row.text("file"); require(file.matches(Regex("[A-Za-z0-9_.% +()-]+")) && !file.contains(".."))
        val dir = if (channel3d) "pic3d" else "pic"
        return (listOf(row.text("origin")) + listOf("https://cdn.jsdelivr.net/gh/lswlc33/zeeho-3d-models@main/", "https://lswlc33.github.io/zeeho-3d-models/", "https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/")
            .map { it + "models/" + dir + "/" + file }).mapNotNull(::authorize)
    }
    suspend fun json(path: String, method: HttpMethod = HttpMethod.Get, body: JsonObject? = null, marketToken: String = "", bearer: String = ""): JsonElement {
        require(path == "/audio/hidden" || path == "/session" || path == "/config" || path == "/me/favorites" || path == "/me/replies" || path == "/me/replies/read" || path.matches(Regex("/wallpapers(?:/[a-f0-9]{64})?(?:/(?:comments|favorite|dislike|bundle))?(?:[?][A-Za-z0-9%=&_+.-]*)?")) || path.matches(Regex("/inbox(?:/[0-9]+/read)?(?:[?][A-Za-z0-9%=&_+.-]*)?")))
        guard()
        val raw = bytes(MARKET + path, if (path.endsWith("/bundle?download=1")) 24 * 1024 * 1024 else 2 * 1024 * 1024, method, body, marketToken, bearer)
        guard(); return Json.parseToJsonElement(raw.decodeToString())
    }
    suspend fun publish(fields:Map<String,String>,files:List<AppFeatureUploadFile>,token:String):JsonObject {
        require(fields.keys.all { it in setOf("manifest","challenge","author_name","author_avatar","official_id","created_day") })
        require(files.size in 1..2 && files.sumOf { it.bytes.size }<=16*1024*1024-65536)
        guard()
        val form=MultiPartFormDataContent(formData {
            fields.forEach { (key,value) -> append(key,value) }
            files.forEach { file -> require(file.fieldName.matches(Regex("[a-z-]+[.](?:jpg|png)")));append(file.fieldName,file.bytes,Headers.build { append(HttpHeaders.ContentType,file.mime);append(HttpHeaders.ContentDisposition,"filename="+file.fileName) }) }
        })
        return withTimeout(65_000) {
            client.preparePost(MARKET+"/wallpapers") { header("X-Market-Token",token);setBody(form) }.execute { response ->
                guard();require(response.status.value in 200..299)
                val channel=response.bodyAsChannel();val buffer=ByteArray(8192);val chunks=mutableListOf<ByteArray>();var total=0
                while(true) { guard();val n=channel.readAvailable(buffer,0,buffer.size);if(n<0) break;if(n==0) { yield();continue };require(total+n<=256*1024);chunks+=buffer.copyOf(n);total+=n }
                val bytes=ByteArray(total);var offset=0;chunks.forEach { it.copyInto(bytes,offset);offset+=it.size };guard();Json.parseToJsonElement(bytes.decodeToString()).jsonObject
            }
        }
    }
    private suspend fun bytes(url: String, limit: Int, method: HttpMethod = HttpMethod.Get, body: JsonObject? = null,
        marketToken: String = "", bearer: String = "",
        fallbackTotal: Long? = null,
        onProgress: ((downloaded: Long, total: Long?) -> Unit)? = null): ByteArray = withTimeout(60_000) {
        guard()
        client.prepareRequest(url) {
            this.method = method
            if (body != null) { contentType(ContentType.Application.Json); setBody(body.toString()) }
            if (marketToken.isNotBlank()) header("X-Market-Token", marketToken)
            if (bearer.isNotBlank()) { require(url == MARKET + "/session"); header(HttpHeaders.Authorization, "Bearer " + bearer) }
        }.execute { response ->
            guard()
            if (response.status.value == 401 && url.startsWith(MARKET)) MarketTokenCache.clear()
            require(response.status.value in 200..299)
            val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            require(contentLength?.let { it <= limit } != false)
            val expectedTotal = contentLength?.takeIf { it > 0L } ?: fallbackTotal?.takeIf { it > 0L }
            onProgress?.invoke(0L, expectedTotal)
            val channel = response.bodyAsChannel(); val chunks = mutableListOf<ByteArray>(); var total = 0
            var lastReported = 0
            val buffer = ByteArray(16 * 1024)
            while (true) {
                guard(); val n = channel.readAvailable(buffer, 0, buffer.size); guard()
                if (n < 0) break
                if (n == 0) { yield(); continue }
                require(total + n <= limit); total += n; chunks += buffer.copyOf(n)
                if (onProgress != null && (total - lastReported >= 32 * 1024 || (expectedTotal != null && total >= expectedTotal))) {
                    lastReported = total
                    onProgress(total.toLong(), expectedTotal)
                }
            }
            onProgress?.invoke(total.toLong(), expectedTotal ?: total.toLong())
            guard(); val result = ByteArray(total); var offset = 0
            chunks.forEach { it.copyInto(result, offset); offset += it.size }; result
        }
    }
}
