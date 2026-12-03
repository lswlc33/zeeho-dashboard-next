package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Badge
import io.github.suqi8.coui.kmp.basic.BadgeBox
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.UploadCloud
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Download
import io.github.suqi8.coui.kmp.icon.extended.Favorites
import io.github.suqi8.coui.kmp.icon.extended.FavoritesFill
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Reply

import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.max
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.shape.CircleShape
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.basic.TabRowWithContour
import io.github.suqi8.coui.kmp.basic.ChipTabRow

/*
 * 壁纸市场：原版 dashboard/public/js/app/media.js 的 openMarket / openMarketDetail 的 COUI 原生复刻。
 *
 * 市场是独立服务，默认 base = https://zeeho.wintsa123.top（与 MarketRoute.HOST 同一个域名），
 * 可用 coui_ui 的 zeeho.wallmarket.url 覆盖（原版读 Store 的同名键）。只接受公网 HTTPS。
 *
 * 端点全部对照服务端实现 dashboard/services/wallpaper-market/worker.mjs + auth.mjs 核实：
 *   POST /session                              Authorization: Bearer <极核 token> → { token, expiresAt, admin }
 *   GET  /wallpapers?sort=hot|latest[&category=][&before=] → { items, next }
 *   GET  /me/favorites[?before=]               → { items, next }
 *   GET  /wallpapers/{id}                      → 详情（manifest / images / previews / 作者 / 计数 / owned）
 *   GET  /wallpapers/{id}/favorite             → { favorited, disliked, favorites_count, dislikes_count }
 *   PUT  /wallpapers/{id}/favorite|dislike     → 同上；DELETE 取消
 *   GET  /wallpapers/{id}/comments[?before= | ?root=&after=] → { items, next, reply_next }
 *   POST /wallpapers/{id}/comments             → { id, author_name, ... }（201）
 *   GET  /wallpapers/{id}/bundle?download=1    → { manifest, files: { 文件名: base64 } }（同时记一次下载）
 *   GET  /wallpapers/{id}/{asset}              → 图片字节（链接自带 ticket，图片加载器不需要额外头）
 *
 * 已确认但本页未提供入口（不伪造 UI）：发布作品 POST /wallpapers（multipart 包）、
 * 超管删除 DELETE /wallpapers/{id}、作者主页 /users/{id}·/me/profile·/users/{id}/follow、
 * 回复提醒 /me/replies、音效市场 /audio。
 *
 * 传输：MarketRoute 只接管 WebView 请求，原生页面直接 HttpURLConnection；只走 HTTPS、禁跳转、
 * 禁缓存。会话票据 30 分钟内按 (base, token) 复用，401 时丢弃并在只读请求上重新核验一次。
 */

/** 作者公开 ID：服务端 wallpaper_authors.public_id 的形态（32 位小写 hex）。 */
private const val MARKET_AUTHOR_ID = "[a-f0-9]{32}"

private const val MARKET_SESSION_TTL_MS = 30 * 60_000L
private const val MARKET_JSON_LIMIT = 512 * 1024
private const val MARKET_BUNDLE_LIMIT = 24 * 1024 * 1024
private const val MARKET_IMAGE_LIMIT = 8 * 1024 * 1024
private const val MARKET_ID = "[a-f0-9]{64}"
private const val MARKET_PUBLIC_ID = "[a-z0-9-]{1,32}"

/** 市场请求失败：status = 0 表示网络层失败（超时、断网、TLS）。 */
private class MarketError(val status: Int, override val message: String = "") : Exception(message)

/** 市场地址配置不可用，与网络失败分开提示。 */
private class MarketConfigError : Exception()

private class MarketHalt(val messageId: Int) : Exception()

private data class MarketManifest(
    val v: Int,
    val name: String,
    val canvasW: Int,
    val canvasH: Int,
    val boxW: Int,
    val boxH: Int,
    val boxLeft: Double,
    val boxTop: Double,
    val layers: List<MarketLayer>,
    val previews: Boolean,
)

private data class MarketLayer(
    val key: String,
    val source: String,
    val width: Int,
    val height: Int,
    val zoom: Double,
    val panX: Double,
    val panY: Double,
)

private data class MarketItem(
    val id: String,
    val name: String,
    val authorId: String,
    val authorName: String,
    val downloads: Long,
    val favorites: Long,
    val dislikes: Long,
    val favorited: Boolean,
    val disliked: Boolean,
    val thumbnail: String,
    val images: Map<String, String>,
    val previews: Map<String, String>,
    val preview: String,
    val manifest: MarketManifest?,
)

private data class MarketPage(val items: List<MarketItem>, val next: String?)

private data class MarketComment(
    val id: Long,
    val authorId: String,
    val authorName: String,
    val content: String,
    val createdAt: String,
    val rootId: Long?,
    val parentId: Long?,
)

private data class MarketFavorite(val favorited: Boolean, val disliked: Boolean, val favorites: Long, val dislikes: Long)

private data class MarketPending(val item: MarketItem, val apply: Boolean)
private data class MarketTransfer(val frame: WallpaperIdentity, val officialId: String)

/** 作者主页数据：GET /users/{publicId} 的字段（name/followers/likes/self/following）。 */
private data class MarketAuthor(
    val id: String,
    val name: String,
    val avatar: String,
    val followers: Long,
    val likes: Long,
    val self: Boolean,
    val following: Boolean,
)

private data class MarketPlan(val manifest: MarketManifest, val files: Map<String, String>)

/** 已捕获的「我的账号 + 车辆属主 + 车辆」三元组；上传只允许用属主凭据。 */
private typealias MarketFrame = WallpaperIdentity

// ---------------------------------------------------------------------------
// 市场客户端（阻塞实现；调用点自己切 Dispatchers.IO）
// ---------------------------------------------------------------------------

private class MarketApi(context: Context, private val requestScope: CouiFeatureRequestScope, private val isCurrent: () -> Boolean) {
    private fun checkMutation() {
        requestScope.checkCurrent()
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException("STALE_WALLPAPER_MARKET")
    }
    private val app = context.applicationContext
    private val responseCache = File(app.cacheDir, "wallpaper-market-api")
    private data class Session(val ticket: String, val expiresAt: Long, val admin: Boolean)
    private val sessions = LinkedHashMap<String, Session>()
    private val sessionRefresh = ReentrantLock()

    /** 市场地址：内置默认值，可用 coui_ui 的 zeeho.wallmarket.url 覆盖。 */
    fun base(): String {
        val raw = runCatching {
            app.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).getString("zeeho.wallmarket.url", "")
        }.getOrNull().orEmpty().trim()
        val url = try { URL(raw.ifEmpty { "https://" + MarketRoute.HOST }) } catch (_: Exception) { throw MarketConfigError() }
        val host = url.host.orEmpty()
        val safe = url.protocol == "https" && url.userInfo == null && (url.port == -1 || url.port == 443) &&
            host.contains('.') && host != "localhost" && !host.matches(Regex("[0-9.]+|\\[?[0-9a-fA-F:.]+]?"))
        if (!safe) throw MarketConfigError()
        return "https://" + host + url.path.orEmpty().trimEnd('/')
    }

    /** 公开只读的 /config：siteKey 用于 Turnstile，localTest 用于本地放行。 */
    fun config(base: String): JSONObject {
        val reply = send(base, "/config", "GET", null, 64 * 1024, null, null)
        if (reply.status !in 200..299) throw MarketError(reply.status, marketServerError(reply.body))
        return runCatching { JSONObject(marketText(reply.body)) }.getOrElse { throw MarketError(reply.status) }
    }

    fun image(url: String): ByteArray? {
        val reply = send(url, "", "GET", null, 3 * 1024 * 1024, null, null)
        return reply.body.takeIf { reply.status == 200 && it.isNotEmpty() }
    }

    /**
     * 发布作品：multipart/form-data，字段顺序与网页版 FormData 一致
     * （manifest → challenge → author_name → author_avatar? → official_id → created_day → 各图片文件）。
     * 与其它写操作一样先用 401 判票据；发布是写操作，绝不重放。
     */
    fun publish(base: String, token: String, manifest: String, challenge: String, author: String,
                avatar: String, officialId: String, createdDay: String,
                files: List<Triple<String, ByteArray, String>>): JSONObject {
        val boundary = "----CouiMarket" + java.util.UUID.randomUUID().toString().replace("-", "")
        val body = marketMultipart(boundary, listOf(
            "manifest" to manifest,
            "challenge" to challenge,
            "author_name" to author,
        ) + listOfNotNull(avatar.takeIf { it.isNotBlank() }?.let { "author_avatar" to it }) + listOf(
            "official_id" to officialId,
            "created_day" to createdDay,
        ), files)
        // 整套壁纸（含预览）上限 16MB，服务端 MAX_BODY；留 64KB 给表单头。
        require(body.size <= 16 * 1024 * 1024 - 65536) { "整套壁纸超出 16MB 限制" }
        val reply = sendMultipart(base, "/wallpapers", body, boundary, token)
        if (reply.status !in 200..299) throw MarketError(reply.status, marketServerError(reply.body))
        checkMutation()
        val json = runCatching { JSONObject(marketText(reply.body)) }.getOrElse { throw MarketError(reply.status) }
        if (json.opt("data") == false || json.opt("ok") == false) throw MarketError(reply.status, marketServerError(reply.body))
        return json
    }

    fun list(base: String, token: String, filter: String, cursor: String?, refresh: Boolean = false): MarketPage {
        val path = when (filter) {
            "favorites" -> "/me/favorites"
            "latest" -> "/wallpapers"
            "hot" -> "/wallpapers?sort=hot"
            else -> "/wallpapers?sort=hot&category=" + URLEncoder.encode(filter, "UTF-8")
        }
        val target = if (cursor.isNullOrEmpty()) path
            else path + (if (path.contains('?')) "&" else "?") + "before=" + URLEncoder.encode(cursor, "UTF-8")
        val root = request(base, target, "GET", null, MARKET_JSON_LIMIT, token, bypassCache = refresh)
        val array = root.optJSONArray("items") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { index -> marketItem(array.optJSONObject(index)) }
            .distinctBy(MarketItem::id)
        val next = root.optString("next").takeIf { it.length in 1..64 && it.matches(Regex("[0-9:]+")) }
        return MarketPage(items, next)
    }

    fun detail(base: String, token: String, id: String): JSONObject =
        request(base, "/wallpapers/" + checkId(id), "GET", null, MARKET_JSON_LIMIT, token)

    fun comments(base: String, token: String, id: String, before: String?, root: String?, after: String?): JSONObject {
        val query = buildString {
            if (before != null) append("?before=").append(URLEncoder.encode(before, "UTF-8"))
            if (root != null && after != null) {
                append(if (isEmpty()) "?" else "&").append("root=").append(URLEncoder.encode(root, "UTF-8"))
                append("&after=").append(URLEncoder.encode(after, "UTF-8"))
            }
        }
        return request(base, "/wallpapers/" + checkId(id) + "/comments" + query, "GET", null, MARKET_JSON_LIMIT, token)
    }

    fun comment(base: String, token: String, id: String, content: String, author: String, parent: Long?): JSONObject {
        val body = JSONObject().put("content", content).put("author_name", author)
        if (parent != null) body.put("parent_id", parent)
        return request(base, "/wallpapers/" + checkId(id) + "/comments", "POST",
            body.toString().toByteArray(StandardCharsets.UTF_8), MARKET_JSON_LIMIT, token)
    }

    /** dislike=true 走 /dislike，否则 /favorite；target 表示按下后应为「已收藏 / 已差评」。 */
    fun favorite(base: String, token: String, id: String, dislike: Boolean, target: Boolean): JSONObject =
        request(base, "/wallpapers/" + checkId(id) + (if (dislike) "/dislike" else "/favorite"),
            if (target) "PUT" else "DELETE", null, MARKET_JSON_LIMIT, token)

    /** 方案包（原图 base64）。download=1 让服务端记一次下载，与原版 bundle 请求一致。 */
    fun bundle(base: String, token: String, id: String): JSONObject =
        request(base, "/wallpapers/" + checkId(id) + "/bundle?download=1", "GET", null, MARKET_BUNDLE_LIMIT, token)

    /**
     * 作者主页：GET /users/{publicId} → { name, avatar_url, followers, likes, self, following }。
     * publicId 是 32 位 hex，服务端按它反查 owner_hash；格式不对直接拒绝，不发请求。
     */
    fun authorProfile(base: String, token: String, publicId: String): JSONObject {
        require(publicId.matches(Regex(MARKET_AUTHOR_ID))) { "作者 ID 格式无效" }
        return request(base, "/users/$publicId", "GET", null, MARKET_JSON_LIMIT, token)
    }

    /** 关注 / 取关作者：PUT|DELETE /users/{publicId}/follow → { following }。 */
    fun followAuthor(base: String, token: String, publicId: String, follow: Boolean): JSONObject {
        require(publicId.matches(Regex(MARKET_AUTHOR_ID))) { "作者 ID 格式无效" }
        return request(base, "/users/$publicId/follow", if (follow) "PUT" else "DELETE",
            null, MARKET_JSON_LIMIT, token)
    }

    /** 作者发布/收藏的作品列表：GET /users/{publicId}/wallpapers?type=published|liked。 */
    fun authorWallpapers(base: String, token: String, publicId: String, liked: Boolean): JSONObject {
        require(publicId.matches(Regex(MARKET_AUTHOR_ID))) { "作者 ID 格式无效" }
        return request(base, "/users/$publicId/wallpapers?type=" + (if (liked) "liked" else "published"),
            "GET", null, MARKET_JSON_LIMIT, token)
    }

    /** 回复提醒：GET /me/replies → { items, unread }。 */
    fun replies(base: String, token: String): JSONObject =
        request(base, "/me/replies", "GET", null, MARKET_JSON_LIMIT, token)

    /** 标记一条回复提醒已读：POST /me/replies/read { id }。 */
    fun markReplyRead(base: String, token: String, id: Long): JSONObject {
        require(id >= 1) { "消息位置无效" }
        return request(base, "/me/replies/read", "POST",
            JSONObject().put("id", id).toString().toByteArray(StandardCharsets.UTF_8), MARKET_JSON_LIMIT, token)
    }

    /** 超管删除：不可恢复，服务端只落一条记录，所有用户下次加载都看不到。 */
    fun adminDelete(base: String, token: String, id: String): JSONObject =
        request(base, "/wallpapers/" + checkId(id), "DELETE", null, MARKET_JSON_LIMIT, token)

    /** 当前 (base, token) 是否为超管（决定要不要画删除入口）。 */
    fun isAdmin(base: String, token: String): Boolean {
        val key = base + "\n" + token
        return synchronized(sessions) { sessions[key]?.let { it.expiresAt > System.currentTimeMillis() && it.admin } == true }
    }

    private fun checkId(id: String): String = id.takeIf { it.matches(Regex(MARKET_ID)) } ?: throw MarketHalt(R.string.mk_err_request)

    private fun request(base: String, path: String, method: String, body: ByteArray?, limit: Int, token: String,
                        bypassCache: Boolean = false): JSONObject {
        checkMutation()
        val cacheable = method == "GET" && !path.contains("/bundle") && limit <= MARKET_JSON_LIMIT
        val cacheFile = if (cacheable) responseFile(base, path, token) else null
        if (cacheFile != null && !bypassCache) {
            val cached = runCatching {
                if (System.currentTimeMillis() - cacheFile.lastModified() in 0..60_000L &&
                    cacheFile.length() in 1..limit.toLong()) JSONObject(cacheFile.readText(StandardCharsets.UTF_8)) else null
            }.getOrNull()
            if (cached != null) { checkMutation(); return cached }
        }
        val ticket = session(base, token)
        val reply = send(base, path, method, body, limit, ticket, null)
        // 401 = 服务端作废票据；只读请求重新核验一次，写操作绝不重放。
        var answered = reply
        if (reply.status == 401 && method == "GET") {
            checkMutation()
            forget(base, token, ticket)
            val renewed = session(base, token)
            answered = send(base, path, method, body, limit, renewed, null)
            if (answered.status == 401) forget(base, token, renewed)
        }
        if (answered.status !in 200..299) throw MarketError(answered.status, marketServerError(answered.body))
        val json = runCatching { JSONObject(marketText(answered.body)) }.getOrElse { throw MarketError(answered.status) }
        if (method != "GET") {
            checkMutation()
            if (json.opt("data") == false || json.opt("ok") == false) throw MarketError(answered.status, marketServerError(answered.body))
        }
        checkMutation()
        if (cacheable) runCatching {
            responseCache.mkdirs()
            val temp = File.createTempFile("market-", ".part", responseCache)
            try {
                temp.writeBytes(answered.body)
                checkMutation()
                val target = cacheFile ?: return@runCatching
                if (!temp.renameTo(target)) target.writeBytes(answered.body)
                responseCache.listFiles()?.filter { it.extension == "json" }
                    ?.sortedByDescending(File::lastModified)?.drop(64)?.forEach(File::delete)
            } finally { temp.delete() }
        } else if (method != "GET") runCatching { responseCache.listFiles()?.forEach(File::delete) }
        return json
    }

    /** 会话票据不足 30 秒时重新核验，同一市场页面的并发请求共享核验结果。 */
    private fun session(base: String, token: String): String {
        val key = base + "\n" + token
        try {
            sessionRefresh.lockInterruptibly()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("STALE_WALLPAPER_MARKET")
        }
        try {
            checkMutation()
            synchronized(sessions) {
                val hit = sessions[key]
                if (hit != null && hit.expiresAt > System.currentTimeMillis() + 30_000L) return hit.ticket
            }
            val reply = send(base, "/session", "POST", null, 64 * 1024, null, token)
            if (reply.status !in 200..299) throw MarketError(reply.status, marketServerError(reply.body))
            val json = runCatching { JSONObject(marketText(reply.body)) }.getOrNull()
                ?: throw MarketError(reply.status)
            val ticket = json.optString("token")
            if (ticket.length !in 20..1024 || ticket.any { it.code < 33 || it.code > 126 }) throw MarketError(reply.status)
            val expires = json.optLong("expiresAt", 0L).takeIf { it > System.currentTimeMillis() + 30_000L }
                ?: (System.currentTimeMillis() + MARKET_SESSION_TTL_MS)
            synchronized(sessions) {
                checkMutation()
                if (sessions.size >= 8) sessions.remove(sessions.keys.first())
                sessions[key] = Session(ticket, expires, json.optBoolean("admin", false))
            }
            return ticket
        } finally {
            sessionRefresh.unlock()
        }
    }

    private fun forget(base: String, token: String, rejected: String) {
        val key = base + "\n" + token
        synchronized(sessions) {
            if (sessions[key]?.ticket == rejected) sessions.remove(key)
        }
    }

    private class Reply(val status: Int, val body: ByteArray)

    private fun responseFile(base: String, path: String, token: String): File = File(
        responseCache,
        MessageDigest.getInstance("SHA-256").digest("$base\n$path\n$token".toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it) } + ".json",
    )

    /** multipart 表单编码：文本字段按顺序在前，文件字段各自带 filename 与 Content-Type。 */
    private fun marketMultipart(boundary: String, fields: List<Pair<String, String>>,
                                files: List<Triple<String, ByteArray, String>>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val crlf = "\r\n"
        for ((key, value) in fields) {
            out.write(("--" + boundary + crlf + "Content-Disposition: form-data; name=\"" + key + "\"" + crlf + crlf).toByteArray(Charsets.UTF_8))
            out.write(value.toByteArray(Charsets.UTF_8))
            out.write(crlf.toByteArray(Charsets.UTF_8))
        }
        for ((name, bytes, type) in files) {
            require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))) { "图片字段名无效" }
            out.write(("--" + boundary + crlf + "Content-Disposition: form-data; name=\"" + name +
                "\"; filename=\"" + name + "\"" + crlf + "Content-Type: " + type + crlf + crlf).toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.write(crlf.toByteArray(Charsets.UTF_8))
        }
        out.write(("--" + boundary + "--" + crlf).toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun sendMultipart(base: String, path: String, body: ByteArray, boundary: String, token: String): Reply {
        checkMutation()
        val ticket = session(base, token)
        checkMutation()
        val url = try { URL(base + path) } catch (_: Exception) { throw MarketConfigError() }
        if (url.protocol != "https" || url.userInfo != null || (url.port != -1 && url.port != 443) || !url.host.orEmpty().contains('.'))
            throw MarketConfigError()
        var connection: HttpURLConnection? = null
        try {
            checkMutation()
            connection = NetworkHttp.open(url, "wallpaper_market")
            requestScope.attach(connection)
            connection.apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 60000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Market-Token", ticket)
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                doOutput = true
                setFixedLengthStreamingMode(body.size)
            }
            checkMutation()
            connection.outputStream.use { output ->
                var offset = 0
                while (offset < body.size) {
                    checkMutation()
                    val count = minOf(32768, body.size - offset)
                    output.write(body, offset, count); offset += count
                }
            }
            checkMutation()
            val status = connection.responseCode
            checkMutation()
            val output = java.io.ByteArrayOutputStream()
            (if (status >= 400) connection.errorStream else connection.inputStream)?.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    checkMutation()
                    val count = input.read(buffer)
                    checkMutation()
                    if (count < 0) break
                    if (output.size() + count > MARKET_JSON_LIMIT) throw MarketError(status)
                    output.write(buffer, 0, count)
                }
            }
            if (status == 401) forget(base, token, ticket)
            checkMutation()
            return Reply(status, output.toByteArray())
        } catch (failure: MarketError) {
            throw failure
        } catch (_: java.io.IOException) {
            checkMutation()
            throw MarketError(0, "")
        } finally {
            connection?.let(requestScope::release)
        }
    }

    private fun send(
        base: String,
        path: String,
        method: String,
        body: ByteArray?,
        limit: Int,
        ticket: String?,
        bearer: String?,
    ): Reply {
        checkMutation()
        val url = try { URL(base + path) } catch (_: Exception) { throw MarketConfigError() }
        if (url.protocol != "https" || url.userInfo != null || (url.port != -1 && url.port != 443) || !url.host.orEmpty().contains('.'))
            throw MarketConfigError()
        var connection: HttpURLConnection? = null
        try {
            checkMutation()
            connection = NetworkHttp.open(url, "wallpaper_market")
            requestScope.attach(connection)
            connection.apply {
                requestMethod = method
                connectTimeout = 8000
                readTimeout = 16000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json")
            }
            if (ticket != null) connection.setRequestProperty("X-Market-Token", ticket)
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer " + bearer)
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            checkMutation()
            checkMutation()
            val status = connection.responseCode
            checkMutation()
            val output = ByteArrayOutputStream()
            (if (status >= 400) connection.errorStream else connection.inputStream)?.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    checkMutation()
                    val count = input.read(buffer)
                    checkMutation()
                    if (count < 0) break
                    if (output.size() + count > limit) throw MarketError(status)
                    output.write(buffer, 0, count)
                }
            }
            checkMutation()
            return Reply(status, output.toByteArray())
        } catch (failure: MarketError) {
            throw failure
        } catch (_: IOException) {
            checkMutation()
            throw MarketError(0, "")
        } finally {
            connection?.let(requestScope::release)
        }
    }

    /** 服务端错误体 { error } 只取短文本，控制字符一律丢弃。 */
    private fun marketServerError(body: ByteArray): String {
        val json = runCatching { JSONObject(marketText(body)) }.getOrNull() ?: return ""
        val text = json.optString("error").replace(Regex("[\\u0000-\\u001f\\u007f]"), "").trim()
        return if (text.length in 1..160) text else ""
    }
}

private fun marketText(body: ByteArray): String = String(body, StandardCharsets.UTF_8)

/** 仅暴露收件箱所需的窄边界，不将市场的车辆上传类型或会话暴露出去。 */
internal fun couiMarketInboxBase(context: Context): String = MarketApi(context, CouiFeatureRequestScope { false }) { false }.base()

internal fun couiMarketInboxTransport(
    context: Context,
    base: String,
    token: String,
    isCurrent: () -> Boolean,
    requestScope: CouiFeatureRequestScope,
): CouiMarketInboxTransport {
    val api = MarketApi(context, requestScope, isCurrent)
    fun checkCurrent() {
        requestScope.checkCurrent()
        if (!isCurrent()) throw CancellationException("STALE_MARKET_INBOX")
    }
    return object : CouiMarketInboxTransport {
        override suspend fun load(): CouiMarketInboxSnapshot = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
            checkCurrent()
            val raw = api.replies(base, token)
            checkCurrent()
            val unread = raw.opt("unread")?.toString()?.toLongOrNull()
            require(unread != null && unread in 0..Int.MAX_VALUE.toLong())
            val rows = raw.optJSONArray("items") ?: throw IllegalArgumentException("INVALID_MARKET_INBOX")
            val replies = (0 until rows.length()).map { index ->
                val row = rows.optJSONObject(index) ?: throw IllegalArgumentException("INVALID_MARKET_REPLY")
                val id = row.opt("id")?.toString()?.toLongOrNull()
                require(id != null && id > 0 && row.has("read_at"))
                CouiMarketReply(id, !row.isNull("read_at"), row.optString("wallpaper_id"),
                    row.optString("author_name"), row.optString("content"))
            }
            CouiMarketInboxSnapshot(replies, unread.toInt())
        }
        override suspend fun markRead(id: Long) {
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                checkCurrent()
                api.markReplyRead(base, token, id)
                checkCurrent()
            }
        }
    }
}

// ---------------------------------------------------------------------------
// JSON 解析
// ---------------------------------------------------------------------------

private fun marketItem(raw: JSONObject?): MarketItem? {
    if (raw == null) return null
    val id = raw.optString("id")
    if (!id.matches(Regex(MARKET_ID))) return null
    val name = raw.optString("name").trim().takeIf { it.isNotEmpty() } ?: return null
    return MarketItem(
        id = id,
        name = name.take(24),
        authorId = raw.optString("author_id").takeIf { it.matches(Regex(MARKET_PUBLIC_ID)) }.orEmpty(),
        authorName = raw.optString("author_name").trim().take(80),
        downloads = marketLong(raw, "downloads"),
        favorites = marketLong(raw, "favorites_count"),
        dislikes = marketLong(raw, "dislikes_count"),
        favorited = raw.optBoolean("favorited", false),
        disliked = raw.optBoolean("disliked", false),
        thumbnail = marketUrl(raw.optString("thumbnail")),
        images = marketUrlMap(raw.optJSONObject("images")),
        previews = marketUrlMap(raw.optJSONObject("previews")),
        preview = marketUrl(raw.optString("preview")),
        manifest = marketManifest(raw.optJSONObject("manifest")),
    )
}

/** 详情把清单、图片、作者与计数覆盖进已有列表项。 */
private fun marketMerge(listed: MarketItem, detail: JSONObject): MarketItem {
    val extra = marketItem(detail) ?: return listed
    return listed.copy(
        name = extra.name.ifBlank { listed.name },
        authorId = extra.authorId.ifBlank { listed.authorId },
        authorName = extra.authorName.ifBlank { listed.authorName },
        downloads = max(extra.downloads, listed.downloads),
        favorites = if (detail.has("favorites_count")) extra.favorites else listed.favorites,
        dislikes = if (detail.has("dislikes_count")) extra.dislikes else listed.dislikes,
        thumbnail = extra.thumbnail.ifBlank { listed.thumbnail },
        images = listed.images + extra.images,
        previews = listed.previews + extra.previews,
        preview = extra.preview.ifBlank { listed.preview },
        manifest = extra.manifest ?: listed.manifest,
    )
}

private fun marketLong(raw: JSONObject, key: String): Long {
    val value = raw.opt(key)
    val number = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull()
        else -> null
    } ?: 0L
    return number.coerceIn(0L, 9_999_999_999L)
}

private fun marketUrl(value: String): String {
    if (value.length !in 1..8192) return ""
    val url = runCatching { URL(value) }.getOrNull() ?: return ""
    val safe = url.protocol == "https" && url.userInfo == null &&
        url.host.orEmpty().contains('.') && url.host != "localhost"
    return if (safe) value else ""
}

private fun marketUrlMap(raw: JSONObject?): Map<String, String> {
    if (raw == null) return emptyMap()
    val keys = raw.keys()
    val out = LinkedHashMap<String, String>()
    while (keys.hasNext() && out.size < 4) {
        val key = keys.next()
        if (key != "main" && key != "speed") continue
        marketUrl(raw.optString(key)).takeIf { it.isNotEmpty() }?.let { out[key] = it }
    }
    return out
}

/** 清单校验口径对齐原版 WALLMARKET.validate（v1 没有 source，按层 key 兜底）。 */
private fun marketManifest(raw: JSONObject?): MarketManifest? {
    if (raw == null) return null
    val v = raw.optInt("v", 0)
    if (v !in 1..3) return null
    val name = raw.optString("name")
    if (name.isBlank() || name.length > 24 || name.any { it.code < 32 }) return null
    val canvas = raw.optJSONObject("canvas") ?: return null
    val box = raw.optJSONObject("speedBox") ?: return null
    val canvasW = marketSize(canvas.optDouble("w", 0.0)) ?: return null
    val canvasH = marketSize(canvas.optDouble("h", 0.0)) ?: return null
    val boxW = marketSize(box.optDouble("w", 0.0)) ?: return null
    val boxH = marketSize(box.optDouble("h", 0.0)) ?: return null
    val left = box.optDouble("left", Double.NaN)
    val top = box.optDouble("top", Double.NaN)
    if (!left.isFinite() || !top.isFinite() || left !in -4096.0..4096.0 || top !in -4096.0..4096.0) return null
    val array = raw.optJSONArray("layers") ?: return null
    if (array.length() !in 1..2) return null
    val keys = listOf("main", "speed")
    val layers = (0 until array.length()).mapNotNull { index ->
        val layer = array.optJSONObject(index) ?: return null
        val expected = keys[index]
        if (layer.optString("key") != expected) return null
        val width = marketSize(layer.optDouble("width", 0.0)) ?: return null
        val height = marketSize(layer.optDouble("height", 0.0)) ?: return null
        val zoom = layer.optDouble("zoom", Double.NaN).takeIf { it.isFinite() && it in 1.0..128.0 } ?: return null
        val panX = layer.optDouble("panX", Double.NaN).takeIf { it.isFinite() && it in -1e6..1e6 } ?: return null
        val panY = layer.optDouble("panY", Double.NaN).takeIf { it.isFinite() && it in -1e6..1e6 } ?: return null
        val source = layer.optString("source").ifBlank { expected }
        if (v >= 2 && source != expected && !(expected == "speed" && source == "main")) return null
        MarketLayer(expected, source, width, height, zoom, panX, panY)
    }
    if (layers.size != array.length()) return null
    // speed 层复用 main 源图时必须与整屏同尺寸，否则渲染会变形。
    if (layers.size == 2 && layers[1].source == "main" &&
        (layers[1].width != layers[0].width || layers[1].height != layers[0].height)) return null
    return MarketManifest(v, name, canvasW, canvasH, boxW, boxH, left, top, layers, raw.optString("previews") == "webp")
}

private fun marketSize(value: Double): Int? =
    if (value.isFinite() && value > 0 && value <= 4096) kotlin.math.round(value).toInt().coerceAtLeast(1) else null

private fun marketAudit(raw: JSONObject?): Int? {
    if (raw == null) return null
    val value = raw.opt("state") ?: raw.opt("auditState") ?: raw.opt("reviewState") ?: raw.opt("status")
    return when (value) {
        is Number -> value.toDouble().takeIf { it == 1.0 || it == 2.0 }?.toInt()
        is String -> value.toIntOrNull()?.takeIf { it in 1..2 }
        else -> null
    }
}

/** 官方详情数据可能包在 wallpaper / detail 里（与原版 wallDetail 同口径）。 */
private fun marketRecord(data: Any?): JSONObject? = (data as? JSONObject)?.let {
    it.optJSONObject("wallpaper") ?: it.optJSONObject("detail") ?: it
}

// ---------------------------------------------------------------------------
// 方案合成（原版 renderMarketImage / resizeMarketFile 的等价实现）
// ---------------------------------------------------------------------------

/** 把源图按 cover × zoom 画进 boxW×boxH（黑底、居中、pan 夹在可平移范围内）。 */
private fun marketDraw(source: Bitmap, boxW: Int, boxH: Int, zoom: Double, panX: Double, panY: Double): Bitmap {
    val output = Bitmap.createBitmap(boxW, boxH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)
    canvas.drawColor(Color.BLACK)
    val scale = max(boxW.toDouble() / source.width, boxH.toDouble() / source.height) * zoom.coerceIn(1.0, 128.0)
    val drawW = source.width * scale
    val drawH = source.height * scale
    val maxPanX = max(0.0, (drawW - boxW) / 2)
    val maxPanY = max(0.0, (drawH - boxH) / 2)
    val left = ((boxW - drawW) / 2 + panX.coerceIn(-maxPanX, maxPanX)).toFloat()
    val top = ((boxH - drawH) / 2 + panY.coerceIn(-maxPanY, maxPanY)).toFloat()
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    canvas.drawBitmap(source, null, RectF(left, top, left + drawW.toFloat(), top + drawH.toFloat()), paint)
    return output
}

/** 尺寸不一致时重新居中裁切（原版 resizeMarketFile 的等价物）。 */
private fun marketCover(source: Bitmap, width: Int, height: Int): Bitmap = marketDraw(source, width, height, 1.0, 0.0, 0.0)

private fun marketBase64(text: String?): ByteArray? {
    if (text == null || text.length !in 8..(MARKET_IMAGE_LIMIT / 3 + 1) * 4) return null
    return runCatching { Base64.decode(text, Base64.DEFAULT) }.getOrNull()
        ?.takeIf { it.size in 1..MARKET_IMAGE_LIMIT }
}

private fun marketDecode(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return null
    if (bounds.outWidth.toLong() * bounds.outHeight > 16_000_000L) return null
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
    }.getOrNull()
}

/**
 * 清单先合成，再按共享车辆画布策略重采样；本地传输用 PNG，官方上传用 JPEG。
 */
private fun marketCompose(plan: MarketPlan, canvas: WallpaperCanvas, png: Boolean = false): Pair<CouiWallpaperUpload.Image, CouiWallpaperUpload.Image?>? {
    val manifest = plan.manifest
    fun encode(bitmap: Bitmap): ByteArray? {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, output)) return null
        return output.toByteArray().takeIf { it.size in 1..4 * 1024 * 1024 }
    }
    fun layerSource(layer: MarketLayer, legacy: String): Bitmap? {
        val name = if (manifest.v >= 2) marketSourceFile(layer.source, manifest.v) else legacy
        val bytes = marketBase64(plan.files[name]) ?: return null
        val bitmap = marketDecode(bytes) ?: return null
        return if (manifest.v >= 2 && (bitmap.width != layer.width || bitmap.height != layer.height)) null else bitmap
    }
    val mainLayer = manifest.layers.first()
    val mainSource = layerSource(mainLayer, "main.jpg") ?: return null
    val mainDrawn = marketDraw(mainSource, manifest.canvasW, manifest.canvasH,
        mainLayer.zoom, mainLayer.panX, mainLayer.panY)
    val mainFit = if (manifest.canvasW == canvas.width && manifest.canvasH == canvas.height) mainDrawn
        else marketCover(mainDrawn, canvas.width, canvas.height)
    val mainBytes = encode(mainFit) ?: return null

    var speedBytes: ByteArray? = null
    if (manifest.layers.size == 2) {
        val layer = manifest.layers[1]
        val source = layerSource(layer, "speed.jpg") ?: return null
        val drawn = marketDraw(source, manifest.boxW, manifest.boxH, layer.zoom, layer.panX, layer.panY)
        val card = if (manifest.boxW == canvas.speed.pixelWidth && manifest.boxH == canvas.speed.pixelHeight) drawn else marketCover(drawn, canvas.speed.pixelWidth, canvas.speed.pixelHeight)
        speedBytes = encode(card) ?: return null
    }
    val main = CouiWallpaperUpload.Image(if (png) "wallpaper-main.png" else "wallpaper-main.jpg", mainBytes, canvas.width, canvas.height)
    val speed = speedBytes?.let { CouiWallpaperUpload.Image(if (png) "wallpaper-speed.png" else "wallpaper-speed.jpg", it, canvas.speed.pixelWidth, canvas.speed.pixelHeight) }
    return main to speed
}

/** 原版 WALLMARKET.sourceFile：v3 用 png，v2 用 jpg。 */
private fun marketSourceFile(source: String, v: Int): String = source + "-source." + (if (v >= 3) "png" else "jpg")

private fun marketFiles(root: JSONObject): Map<String, String> {
    val files = root.optJSONObject("files") ?: return emptyMap()
    val keys = files.keys()
    val out = HashMap<String, String>()
    while (keys.hasNext() && out.size < 8) {
        val key = keys.next()
        if (!key.matches(Regex("[a-z-]{1,24}\\.(?:png|jpg|webp)"))) continue
        val value = files.optString(key)
        if (value.length in 8..(MARKET_IMAGE_LIMIT / 3 + 1) * 4) out[key] = value
    }
    return out
}

// ---------------------------------------------------------------------------
// 会话帧 / 上传票据 / 文案
// ---------------------------------------------------------------------------

private fun marketCaptureFrame(context: Context, repository: CouiRepository): MarketFrame? {
    val session = NativeStore.receiptSnapshot() ?: return null
    return captureWallpaperIdentity(repository.state.value, session)
}

private fun marketFrameCurrent(repository: CouiRepository, frame: MarketFrame): Boolean =
    wallpaperIdentityCurrent(repository.state.value, frame)

private fun marketSha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

/** 上传只发一次：发送前落一条不可撤销的尝试记录，网络结果未知时不允许重发。 */
private fun marketUploadTicket(frame: MarketFrame, main: ByteArray, speed: ByteArray?): String {
    val material = marketSha256(main) + "|" + (speed?.let { marketSha256(it) }.orEmpty())
    return marketSha256((frame.owner.userid + "|" + frame.vin + "|" + material).toByteArray(StandardCharsets.UTF_8))
}

private fun marketErrorText(context: Context, failure: Throwable): String = when {
    failure is MarketHalt -> context.getString(failure.messageId)
    failure is MarketConfigError -> context.getString(R.string.mk_base_invalid)
    failure is MarketError && failure.status == 401 -> context.getString(R.string.mk_err_session)
    failure is MarketError && failure.status == 429 -> context.getString(R.string.mk_err_busy)
    failure is MarketError && failure.status in 500..599 -> context.getString(R.string.mk_err_server)
    failure is MarketError && failure.status == 0 -> context.getString(R.string.mk_err_network)
    else -> context.getString(R.string.mk_err_request)
}

private fun marketCountText(context: Context, value: Long): String {
    val safe = value.coerceAtLeast(0)
    return when {
        safe >= 100_000_000L -> marketDecimal(safe / 100_000_000.0) + context.getString(R.string.mk_count_hundred_m)
        safe >= 10_000L -> marketDecimal(safe / 10_000.0) + context.getString(R.string.mk_count_ten_k)
        else -> safe.toString()
    }
}

private fun marketDecimal(value: Double): String {
    val text = String.format(Locale.ROOT, "%.1f", value)
    return if (text.endsWith(".0")) text.dropLast(2) else text
}

private fun marketComment(raw: JSONObject?): MarketComment? {
    if (raw == null) return null
    val id = raw.optLong("id", 0L)
    if (id !in 1L..2_147_483_647L) return null
    val content = raw.optString("content").trim()
    if (content.isEmpty() || content.length > 500) return null
    return MarketComment(
        id = id,
        authorId = raw.optString("author_id").takeIf { it.matches(Regex(MARKET_PUBLIC_ID)) }.orEmpty(),
        authorName = raw.optString("author_name").trim().take(80),
        content = content,
        createdAt = raw.optString("created_at"),
        rootId = raw.optLong("root_id", 0L).takeIf { it in 1L..2_147_483_647L },
        parentId = raw.optLong("parent_id", 0L).takeIf { it in 1L..2_147_483_647L },
    )
}

/** ISO 时间只展示「月-日 时:分」；解析失败原样返回（字段异常时不伪造时间）。 */
private fun marketCommentTime(value: String): String {
    if (value.length !in 10..40) return ""
    return runCatching {
        val local = java.time.LocalDateTime.ofInstant(java.time.Instant.parse(value), java.time.ZoneId.systemDefault())
        String.format(Locale.ROOT, "%02d-%02d %02d:%02d", local.monthValue, local.dayOfMonth, local.hour, local.minute)
    }.getOrElse { value }
}

private fun marketFilterIds(): List<String> =
    listOf("hot", "latest", "animals", "cars", "motorcycles", "anime", "scenery", "technology", "abstract", "other", "favorites")

private fun marketFilterLabel(filter: String): Int = when (filter) {
    "latest" -> R.string.mk_filter_latest
    "animals" -> R.string.mk_filter_animals
    "cars" -> R.string.mk_filter_cars
    "motorcycles" -> R.string.mk_filter_motorcycles
    "anime" -> R.string.mk_filter_anime
    "scenery" -> R.string.mk_filter_scenery
    "technology" -> R.string.mk_filter_technology
    "abstract" -> R.string.mk_filter_abstract
    "other" -> R.string.mk_filter_other
    "favorites" -> R.string.mk_filter_favorites
    else -> R.string.mk_filter_hot
}

// ---------------------------------------------------------------------------
// 页面状态
// ---------------------------------------------------------------------------

private class MarketUi {
    var filter by mutableStateOf("hot")
    var items by mutableStateOf<List<MarketItem>>(emptyList())
    var next by mutableStateOf<String?>(null)
    var loaded by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var error by mutableStateOf("")
    var reload by mutableIntStateOf(0)
    var handledReload = 0

    var selected by mutableStateOf<MarketItem?>(null)
    var detail by mutableStateOf<MarketItem?>(null)
    var detailLoading by mutableStateOf(false)
    var detailError by mutableStateOf("")
    var detailReload by mutableIntStateOf(0)

    var comments by mutableStateOf<List<MarketComment>>(emptyList())
    var commentsNext by mutableStateOf<String?>(null)
    /** 是否已取过第 1 页评论：区分「还没取」和「取完没有下一页」。 */
    var loadedComments by mutableStateOf(false)
    var replyNext by mutableStateOf<Map<String, String>>(emptyMap())
    var commentsLoading by mutableStateOf(false)
    var commentVersion by mutableStateOf(0L)
    var commentsError by mutableStateOf("")
    var draft by mutableStateOf("")
    var replyTo by mutableStateOf<MarketComment?>(null)

    var favorites by mutableStateOf<Map<String, MarketFavorite>>(emptyMap())
    var favoriteVersions by mutableStateOf<Map<String, Long>>(emptyMap())
    var favoritePending by mutableStateOf<Set<String>>(emptySet())
    var menu by mutableStateOf<MarketItem?>(null)
    var preview by mutableStateOf<MarketItem?>(null)
    var pending by mutableStateOf<MarketPending?>(null)
    var pendingDelete by mutableStateOf<MarketItem?>(null)
    var author by mutableStateOf<MarketAuthor?>(null)
    /** 作者作品列表：0=发布的作品 1=收藏的作品（原版 /users/{id}/wallpapers?type=）。 */
    var authorTab by mutableIntStateOf(0)
    var authorWorks by mutableStateOf<List<MarketItem>>(emptyList())
    var authorWorksLoading by mutableStateOf(false)
    var authorWorksError by mutableStateOf("")

    var saving by mutableStateOf(false)
    var stage by mutableStateOf("")
    var progress by mutableStateOf<Float?>(null)
    var message by mutableStateOf("")

    /** 服务端刚返回的收藏/差评状态覆盖列表里的旧值。 */
    fun effective(item: MarketItem): MarketItem {
        val override = favorites[item.id] ?: return item
        return item.copy(favorited = override.favorited, disliked = override.disliked,
            favorites = override.favorites, dislikes = override.dislikes)
    }

    fun rememberFavorite(id: String, raw: JSONObject) {
        favorites = favorites + (id to MarketFavorite(
            favorited = raw.optBoolean("favorited", false),
            disliked = raw.optBoolean("disliked", false),
            favorites = marketLong(raw, "favorites_count"),
            dislikes = marketLong(raw, "dislikes_count"),
        ))
    }

    fun beginFavorite(item: MarketItem, dislike: Boolean): Long? {
        if (item.id in favoritePending) return null
        val current = effective(item)
        val target = if (dislike) !current.disliked else !current.favorited
        val nextFavorited = if (target && dislike) false else if (!dislike) target else current.favorited
        val nextDisliked = if (target && !dislike) false else if (dislike) target else current.disliked
        favorites = favorites + (item.id to MarketFavorite(
            nextFavorited,
            nextDisliked,
            (current.favorites + (if (nextFavorited) 1 else 0) - (if (current.favorited) 1 else 0)).coerceAtLeast(0),
            (current.dislikes + (if (nextDisliked) 1 else 0) - (if (current.disliked) 1 else 0)).coerceAtLeast(0),
        ))
        val version = (favoriteVersions[item.id] ?: 0L) + 1L
        favoriteVersions = favoriteVersions + (item.id to version)
        favoritePending = favoritePending + item.id
        return version
    }

    fun finishFavorite(id: String, version: Long, result: JSONObject?) {
        if (favoriteVersions[id] != version) return
        if (result != null) rememberFavorite(id, result)
        favoritePending = favoritePending - id
    }
}

// ---------------------------------------------------------------------------
// 页面
// ---------------------------------------------------------------------------

/**
 * 壁纸商城的页签内容：筛选条 + 缩略图网格 + 详情面板（大图 / 作者 / 评论 / 收藏 / 保存方案）。
 * 长按卡片弹出预览 / 应用 / 收藏；「应用」= 保存方案后立刻下发到车机。
 *
 * 原版 `openWallpapers` 是**同一个整屏 sheet 里的两个页签**（`bindPageTabs(root,'walls',wallpaperNavigation,{switchSection:openMarket})`），
 * 商城不是独立页面；所以这里只输出内容，顶栏与页签由 `CouiWallpaperPage` 统一持有。
 */
@Composable
internal fun CouiWallpaperMarketTab(
    repository: CouiRepository,
    requestScope: CouiFeatureRequestScope,
    onSwitchTab: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenExperimental: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val pageRequests = remember(requestScope) { requestScope.child() }
    androidx.compose.runtime.DisposableEffect(pageRequests) { onDispose { pageRequests.close() } }
    val state by repository.state.collectAsState()
    val replyInbox = LocalCouiMarketInbox.current
    var repliesOpen by remember(state.account?.id, state.accountEpoch) { mutableStateOf(false) }
    val nativeSession = rememberWallpaperSession(state)
    val vehicleIdentity = listOf(state.account, state.vehicle?.ownerAccountId, state.selectedVin, state.accountEpoch, state.vehicleEpoch, nativeSession?.epoch, nativeSession?.vehicleEpoch)
    val ui = remember(vehicleIdentity, pageRequests) { MarketUi() }
    val parentScope = rememberCoroutineScope()
    val scope = remember(vehicleIdentity, pageRequests) { kotlinx.coroutines.CoroutineScope(parentScope.coroutineContext + kotlinx.coroutines.SupervisorJob(parentScope.coroutineContext[kotlinx.coroutines.Job])) }
    androidx.compose.runtime.DisposableEffect(scope) { onDispose { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() } }
    val api = remember(vehicleIdentity, state.accountEpoch, state.vehicleEpoch, pageRequests) {
        val captured = state
        MarketApi(context.applicationContext, pageRequests) {
            val now = repository.state.value
            scope.coroutineContext[kotlinx.coroutines.Job]?.isActive == true && pageRequests.isActive &&
                !now.demo && now.account != null && now.account == captured.account &&
                now.selectedVin == captured.selectedVin && now.vehicle?.ownerAccountId == captured.vehicle?.ownerAccountId &&
                now.accountEpoch == captured.accountEpoch && now.vehicleEpoch == captured.vehicleEpoch &&
                (nativeSession?.let { NativeStore.receiptState(it) == 1 } ?: (now.vehicle == null))
        }
    }
    val account = state.account
    val token = account?.token.orEmpty()
    val identity = if (state.demo) "" else account?.let { "${it.id}|${it.userid}|${it.token}" }.orEmpty()
    val marketHost = runCatching { URL(api.base()).host }.getOrNull()
    val thumbnailAccount = remember(identity) {
        identity.takeIf(String::isNotBlank)?.let {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { byte -> "%02x".format(Locale.ROOT, byte) }
        }
    }

    var nativePending by remember { mutableStateOf<MarketTransfer?>(null) }
    val localSlot = remember(vehicleIdentity) { (java.security.SecureRandom().nextInt(10) + 1).toString() }
    val nativeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val transfer = nativePending; nativePending = null
        if (transfer != null && result.resultCode == android.app.Activity.RESULT_OK &&
            marketFrameCurrent(repository, transfer.frame) &&
            CouiWallpaperReceipt.consume(result.data, transfer.frame.session, transfer.officialId)) {
            ui.message = context.getString(R.string.cwp_local_verified)
            if (transfer.officialId.isNotEmpty()) scope.launch {
                ui.saving = true
                try {
                    val synced = syncVerifiedWallpaper(repository, transfer.frame.session, transfer.officialId) {
                        marketFrameCurrent(repository, transfer.frame)
                    }
                    if (marketFrameCurrent(repository, transfer.frame)) ui.message = context.getString(
                        if (synced) R.string.cwp_local_verified else R.string.cwp_cloud_pending)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { if (marketFrameCurrent(repository, transfer.frame)) ui.message = context.getString(R.string.cwp_cloud_pending) }
                finally { ui.saving = false }
            }
        }
    }

    fun halt(text: String) { ui.message = text }

    fun loadMoreItems() {
        val cursor = ui.next ?: return
        if (ui.loading || ui.loadingMore) return
        val filter = ui.filter
        scope.launch {
            ui.loadingMore = true
            try {
                val page = withContext(Dispatchers.IO) { api.list(api.base(), token, filter, cursor) }
                ui.items = (ui.items + page.items).distinctBy(MarketItem::id)
                ui.next = page.next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ui.error = marketErrorText(context, failure)
            } finally {
                ui.loadingMore = false
            }
        }
    }

    fun loadMoreComments(root: MarketComment? = null) {
        val item = ui.selected ?: return
        if (ui.commentsLoading || identity.isEmpty()) return
        // 首次进入时 commentsNext 还是 null，此时仍要取第 1 页；「更多」才依赖游标。
        val before = if (root == null) ui.commentsNext else null
        val after = if (root == null) null else ui.replyNext[root.id.toString()]
        if (root != null && after == null) return
        val firstPage = root == null && !ui.loadedComments
        if (root == null && before == null && !firstPage) return
        scope.launch {
            ui.commentsLoading = true
            try {
                val result = withContext(Dispatchers.IO) {
                    api.comments(api.base(), token, item.id, before, root?.id?.toString(), after)
                }
                val array = result.optJSONArray("items") ?: JSONArray()
                val rows = (0 until array.length()).mapNotNull { index -> marketComment(array.optJSONObject(index)) }
                ui.comments = (ui.comments + rows).distinctBy(MarketComment::id)
                if (root == null) {
                    ui.loadedComments = true
                    ui.commentsNext = result.optString("next").takeIf { it.length in 1..12 && it.matches(Regex("[0-9]+")) }
                }
                val replies = result.optJSONObject("reply_next")
                if (replies != null) {
                    val merged = HashMap(ui.replyNext)
                    val keys = replies.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = replies.optString(key)
                        if (value.isNotBlank()) merged[key] = value else merged.remove(key)
                    }
                    ui.replyNext = merged
                }
                ui.commentsError = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ui.commentsError = context.getString(R.string.mk_comments_failed, marketErrorText(context, failure))
            } finally {
                ui.commentsLoading = false
            }
        }
    }

    fun toggleFavorite(item: MarketItem, dislike: Boolean) {
        if (identity.isEmpty() || ui.saving) return
        val current = ui.effective(item)
        val target = if (dislike) !current.disliked else !current.favorited
        val version = ui.beginFavorite(item, dislike) ?: return
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { api.favorite(api.base(), token, item.id, dislike, target) }
                ui.finishFavorite(item.id, version, result)
            } catch (cancelled: CancellationException) {
                ui.finishFavorite(item.id, version, JSONObject().put("favorited", current.favorited)
                    .put("disliked", current.disliked).put("favorites_count", current.favorites)
                    .put("dislikes_count", current.dislikes))
                throw cancelled
            } catch (failure: Exception) {
                halt(context.getString(R.string.mk_favorite_failed, marketErrorText(context, failure)))
                // 请求可能已写入但响应丢失：回读服务端状态再校正。
                val read = runCatching { withContext(Dispatchers.IO) { api.detail(api.base(), token, item.id) } }.getOrNull()
                ui.finishFavorite(item.id, version, read ?: JSONObject().put("favorited", current.favorited)
                    .put("disliked", current.disliked).put("favorites_count", current.favorites)
                    .put("dislikes_count", current.dislikes))
            }
        }
    }

    fun sendComment() {
        val item = ui.selected ?: return
        if (identity.isEmpty() || ui.commentsLoading) return
        val text = ui.draft.trim()
        if (text.isEmpty()) return
        if (text.length > 500) { halt(context.getString(R.string.mk_comment_too_long)); return }
        val reply = ui.replyTo
        val version = ui.commentVersion
        scope.launch {
            ui.commentsLoading = true
            try {
                val author = account?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.mk_anonymous)
                val raw = withContext(Dispatchers.IO) { api.comment(api.base(), token, item.id, text, author, reply?.id) }
                if (ui.commentVersion == version && ui.selected?.id == item.id) {
                    marketComment(raw)?.let { ui.comments = listOf(it) + ui.comments }
                    ui.draft = ""; ui.replyTo = null
                    halt(context.getString(R.string.mk_comment_sent))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (ui.commentVersion == version && ui.selected?.id == item.id) {
                    halt(context.getString(R.string.mk_comment_failed, marketErrorText(context, failure)))
                }
            } finally {
                if (ui.commentVersion == version) ui.commentsLoading = false
            }
        }
    }

    /** 加载作者的作品列表；失败在面板里说明原因，不显示空列表冒充「没有作品」。 */
    fun loadAuthorWorks(liked: Boolean) {
        val target = ui.author ?: return
        ui.authorTab = if (liked) 1 else 0
        scope.launch {
            ui.authorWorksLoading = true
            ui.authorWorksError = ""
            try {
                val frame = marketCaptureFrame(context, repository)
                    ?: throw MarketHalt(R.string.mk_need_vehicle)
                val raw = withContext(Dispatchers.IO) {
                    api.authorWallpapers(api.base(), frame.account.token, target.id, liked)
                }
                val array = raw.optJSONArray("items") ?: JSONArray()
                ui.authorWorks = (0 until array.length()).mapNotNull { index -> marketItem(array.optJSONObject(index)) }
                    .distinctBy(MarketItem::id)
            } catch (failure: MarketHalt) {
                ui.authorWorksError = marketErrorText(context, failure)
            } catch (failure: Exception) {
                ui.authorWorksError = marketErrorText(context, failure)
            } finally {
                ui.authorWorksLoading = false
            }
        }
    }

    /** 打开作者主页：读 /users/{publicId}，失败在面板里说明原因，不伪造数字。 */
    fun openAuthor(publicId: String) {
        if (ui.saving) return
        scope.launch {
            ui.saving = true
            try {
                val frame = marketCaptureFrame(context, repository)
                    ?: throw MarketHalt(R.string.mk_need_vehicle)
                val raw = withContext(Dispatchers.IO) { api.authorProfile(api.base(), frame.account.token, publicId) }
                ui.author = MarketAuthor(
                    id = publicId,
                    name = raw.optString("name"),
                    avatar = marketUrl(raw.optString("avatar_url")),
                    followers = raw.optLong("followers", 0L),
                    likes = raw.optLong("likes", 0L),
                    self = raw.optBoolean("self", false),
                    following = raw.optBoolean("following", false),
                )
                // 打开主页顺手拉一页「发布的作品」，和原版一样先给出内容再允许切到收藏。
                loadAuthorWorks(liked = false)
            } catch (failure: MarketHalt) {
                halt(marketErrorText(context, failure))
            } catch (failure: Exception) {
                halt(context.getString(R.string.mk_author_failed, marketErrorText(context, failure)))
            } finally {
                ui.saving = false
            }
        }
    }


    /** 关注/取关：写操作，服务端回 { following }；用返回值更新界面，不本地猜测。 */
    fun toggleFollow() {
        val target = ui.author ?: return
        if (target.self || ui.saving) return
        scope.launch {
            ui.saving = true
            try {
                val frame = marketCaptureFrame(context, repository)
                    ?: throw MarketHalt(R.string.mk_need_vehicle)
                val want = !target.following
                val raw = withContext(Dispatchers.IO) {
                    api.followAuthor(api.base(), frame.account.token, target.id, want)
                }
                val now = raw.optBoolean("following", want)
                ui.author = target.copy(following = now)
                halt(context.getString(if (now) R.string.mk_followed else R.string.mk_unfollowed))
            } catch (failure: MarketHalt) {
                halt(marketErrorText(context, failure))
            } catch (failure: Exception) {
                halt(context.getString(R.string.mk_author_failed, marketErrorText(context, failure)))
            } finally {
                ui.saving = false
            }
        }
    }

    /** 超管删除：不可恢复，删完立即刷新列表。普通用户不应看到入口。 */
    fun adminRemove(item: MarketItem) {
        if (ui.saving) return
        scope.launch {
            ui.saving = true; ui.message = ""
            try {
                val frame = marketCaptureFrame(context, repository)
                    ?: throw MarketHalt(R.string.mk_need_vehicle)
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                if (!api.isAdmin(api.base(), frame.account.token))
                    throw MarketHalt(R.string.mk_admin_only)
                withContext(Dispatchers.IO) { api.adminDelete(api.base(), frame.account.token, item.id) }
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                // 写后回读：刷新一次列表，确认这条已不在结果里。
                ui.selected = null; ui.detail = null
                ui.reload++
                halt(context.getString(R.string.mk_admin_deleted))
            } catch (failure: MarketHalt) {
                halt(marketErrorText(context, failure))
            } catch (failure: Exception) {
                halt(context.getString(R.string.mk_admin_delete_failed, marketErrorText(context, failure)))
            } finally {
                ui.saving = false
            }
        }
    }

    /** 车主保存/审核后原生直传；共享车只本机打包，两个分支都等待真实 VERIFY。 */
    fun execute(action: MarketPending) {
        if (ui.saving || nativePending != null) return
        scope.launch {
            ui.saving = true; ui.message = ""; ui.progress = null; ui.stage = ""
            val frame = try {
                marketCaptureFrame(context, repository) ?: throw MarketHalt(R.string.mk_need_vehicle)
            } catch (failure: MarketHalt) {
                halt(marketErrorText(context, failure)); ui.saving = false; ui.pending = null; return@launch
            }
            try {
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                val shared = repository.state.value.vehicle?.raw?.optString("sharedFlag") in setOf("1", "true")
                ui.stage = context.getString(R.string.mk_downloading)
                val bundle = withContext(Dispatchers.IO) { api.bundle(api.base(), frame.account.token, action.item.id) }
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                val manifest = marketManifest(bundle.optJSONObject("manifest")) ?: action.item.manifest
                    ?: throw MarketHalt(R.string.mk_plan_invalid)
                val canvas = couiWallpaperCanvas(repository.state.value) ?: throw MarketHalt(R.string.cwp_canvas_unknown)
                val images = withContext(Dispatchers.IO) { marketCompose(MarketPlan(manifest, marketFiles(bundle)), canvas, png = shared) }
                    ?: throw MarketHalt(R.string.mk_plan_invalid)
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                if (shared) {
                    // 共享车辆仅用市场源图本机打包，不调用官方 save/use/report。
                    val home = repository.call("vehicle_home", isCurrent = { marketFrameCurrent(repository, frame) })
                    if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                    if (!home.ok) throw MarketHalt(R.string.cwp_connection_missing)
                    var intent: Intent? = null
                    try {
                        intent = couiWallpaperLocalIntent(context, frame, canvas, home.obj(), localSlot, images.first, images.second, manual = true)
                        nativePending = MarketTransfer(frame, "")
                        nativeLauncher.launch(intent)
                    } catch (failure: Exception) {
                        intent?.let(WallpaperActivity::discardEntry); nativePending = null
                        throw MarketHalt(R.string.cw_exp_launch_failed)
                    }
                    return@launch
                }
                // 上传只发一次：先落不可撤销的尝试记录，网络结果未知时不能重发。
                val ticket = marketUploadTicket(frame, images.first.bytes, images.second?.bytes)
                val recorded = withContext(Dispatchers.IO) {
                    synchronized(NativeStore.LOCK) {
                        val store = context.getSharedPreferences("coui_wallpaper_upload_attempts", Context.MODE_PRIVATE)
                        marketFrameCurrent(repository, frame) && !store.getBoolean(ticket, false) &&
                            store.edit().putBoolean(ticket, true).commit()
                    }
                }
                if (!recorded) throw MarketHalt(R.string.mk_upload_unknown)
                ui.stage = context.getString(R.string.mk_uploading)
                val outcome = CouiWallpaperUpload.upload(frame.vin, frame.owner.token, manifest.name,
                    images.first, images.second, canvas) { wallpaperCloudWritable(repository.state.value, frame) }
                if (outcome.unknown) throw MarketHalt(R.string.mk_upload_unknown)
                if (!outcome.accepted) throw MarketHalt(R.string.mk_upload_failed)
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                val read = repository.call("wallpaper_detail", mapOf("wallpaperId" to outcome.wallpaperId))
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                val record = if (read.ok) marketRecord(read.data) else null
                ui.stage = ""
                when (marketAudit(record)) {
                    2 -> throw MarketHalt(R.string.mk_audit_rejected)
                    1 -> Unit
                    else -> throw MarketHalt(R.string.mk_audit_unknown)
                }
                if (!action.apply) {
                    halt(context.getString(R.string.mk_saved))
                    ui.selected = null; ui.detail = null; ui.reload++
                    return@launch
                }
                // 车主作品已通过审核：仍交原生 Wi-Fi，只有真实 VERIFY 后才 use→report。
                val home = repository.call("vehicle_home", isCurrent = { marketFrameCurrent(repository, frame) })
                if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                if (!home.ok || record == null) throw MarketHalt(R.string.cwp_connection_missing)
                val spec = WallpaperActivity.Spec.parse(couiWallpaperNativeSpec(record, home.obj(), frame.vin))
                if (spec.profile == null) throw MarketHalt(R.string.cwp_connection_missing)
                val intent = WallpaperActivity.entryIntent(context, frame.session, spec, outcome.wallpaperId)
                try {
                    if (!marketFrameCurrent(repository, frame)) throw MarketHalt(R.string.mk_stale)
                    nativePending = MarketTransfer(frame, outcome.wallpaperId)
                    nativeLauncher.launch(intent)
                } catch (failure: Exception) {
                    WallpaperActivity.discardEntry(intent); nativePending = null; throw failure
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: MarketHalt) {
                halt(marketErrorText(context, failure))
            } catch (failure: Exception) {
                halt(marketErrorText(context, failure))
            } finally {
                ui.saving = false; ui.stage = ""; ui.pending = null
            }
        }
    }

    // ---- 取数 ----
    // 列表：身份 / 筛选变化时重取；翻页由 loadMoreItems 追加。
    val listReload = ui.reload
    LaunchedEffect(identity, vehicleIdentity, pageRequests, ui.filter, listReload) {
        val filter = ui.filter
        if (identity.isEmpty()) {
            ui.items = emptyList(); ui.next = null; ui.loaded = false; ui.loading = false
            return@LaunchedEffect
        }
        ui.loading = true; ui.error = ""; ui.loaded = ui.items.isNotEmpty()
        val refresh = listReload != ui.handledReload
        ui.handledReload = listReload
        try {
            val page = withContext(Dispatchers.IO) { api.list(api.base(), token, filter, null, refresh = refresh) }
            ui.items = page.items
            ui.next = page.next
            ui.loaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            ui.error = marketErrorText(context, failure)
        } finally {
            ui.loading = false
        }
    }

    // 详情 + 首页评论：打开卡片或手动重试时触发；评论的「更多」由 loadMoreComments 追加。
    LaunchedEffect(identity, vehicleIdentity, pageRequests, ui.selected?.id, ui.detailReload) {
        ui.commentVersion++
        ui.commentsLoading = false
        val item = ui.selected ?: return@LaunchedEffect
        if (identity.isEmpty()) return@LaunchedEffect
        ui.detailLoading = true; ui.detailError = ""; ui.detail = item
        ui.comments = emptyList(); ui.commentsNext = null; ui.loadedComments = false
        ui.replyNext = emptyMap(); ui.commentsError = ""
        ui.draft = ""; ui.replyTo = null; ui.message = ""
        try {
            val raw = withContext(Dispatchers.IO) { api.detail(api.base(), token, item.id) }
            ui.detail = marketMerge(item, raw)
            if (raw.has("favorited") || raw.has("favorites_count")) ui.rememberFavorite(item.id, raw)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            ui.detailError = if (failure is MarketError && failure.status == 404)
                context.getString(R.string.mk_detail_missing) else marketErrorText(context, failure)
        } finally {
            ui.detailLoading = false
        }
        if (ui.detailError.isNotEmpty()) return@LaunchedEffect
        loadMoreComments()
    }

    // ---- UI ----
    val visible = ui.items.map { ui.effective(it) }
        .filter { item -> ui.filter != "favorites" || item.favorited }
    val currentDetail = (ui.detail ?: ui.selected)?.let { ui.effective(it) }

    // 下拉刷新令牌：isRefreshing 一定能翻转，不会把页面卡在 Refreshing。
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(ui.loading || ui.loadingMore || ui.saving) { ui.reload++ }

    CouiPage(
        // 标题与页签跟「我的壁纸」共用：原版两张页签在同一个整屏 sheet 里，
        // 切页签不该换标题、更不该多出一个返回箭头。
        title = stringResource(R.string.cw_title),
        onBack = onBack,
        modifier = modifier,
        topBarBottomContent = {
            TabRowWithContour(
                tabs = listOf(stringResource(R.string.cw_tab_mine), stringResource(R.string.cw_tab_market)),
                selectedTabIndex = 1,
                onTabSelected = { if (it == 0) onSwitchTab() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp),
            )
        },
        actions = {
            if (onOpenExperimental != null) IconButton(onClick = onOpenExperimental) {
                Icon(COUIIcons.UploadCloud, stringResource(R.string.cw_exp_entry))
            }
            if (identity.isNotEmpty()) {
                // 回复提醒入口：有未读时带角标，点开拉一次列表（原版 /me/replies）。
                IconButton(onClick = { repliesOpen = true; replyInbox?.refresh() }) {
                    BadgeBox(badge = { Badge(visible = (replyInbox?.unreadCount ?: 0) > 0) }) {
                        Icon(COUIIcons.Email, stringResource(R.string.mk_replies))
                    }
                }
                IconButton(onClick = { ui.reload++ }) {
                    Icon(COUIIcons.Refresh, stringResource(R.string.mk_refresh))
                }
            }
        },
        // 壁纸市场也支持下拉刷新（重拉第 1 页）。加载更多/保存中不放开，避免与分页打架。
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            val deleteTarget = ui.pendingDelete
            CouiOverlayDialog(
                show = deleteTarget != null,
                title = stringResource(R.string.cui_polish_market_delete_title),
                summary = deleteTarget?.let { stringResource(R.string.cui_polish_market_delete_body, it.name) },
                onDismissRequest = { ui.pendingDelete = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.mk_cancel)) { ui.pendingDelete = null },
                    positive = DialogButtonBarAction(stringResource(R.string.coui_delete), recommended = true, enabled = !ui.saving) {
                        val target = ui.pendingDelete
                        ui.pendingDelete = null
                        if (target != null) adminRemove(target)
                    },
                )
            }
            // 长按菜单：预览 / 应用 / 收藏
            val menu = ui.menu
            CouiOverlayDialog(
                show = menu != null,
                title = menu?.name,
                onDismissRequest = { ui.menu = null },
                customContent = {
                    if (menu != null) Column(
                        Modifier.padding(horizontal = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MarketMenuButton(stringResource(R.string.mk_menu_preview)) {
                            ui.preview = menu; ui.menu = null
                        }
                        MarketMenuButton(stringResource(R.string.mk_menu_apply), enabled = !ui.saving) {
                            ui.menu = null
                            ui.selected = menu
                            ui.detail = menu
                            ui.pending = MarketPending(menu, apply = true)
                        }
                        MarketMenuButton(
                            text = stringResource(
                                if (ui.effective(menu).favorited) R.string.mk_unfavorite else R.string.mk_favorite
                            ),
                            enabled = identity.isNotEmpty() && menu.id !in ui.favoritePending,
                        ) {
                            ui.menu = null
                            toggleFavorite(menu, dislike = false)
                        }
                    }
                },
            ) {
                DialogButtonBar(negative = null,
                    positive = DialogButtonBarAction(stringResource(R.string.mk_close)) { ui.menu = null })
            }
            // 大图预览
            val preview = ui.preview
            CouiOverlayDialog(
                show = preview != null,
                title = preview?.name,
                onDismissRequest = { ui.preview = null },
                customContent = {
                    if (preview != null) MarketZoomable {
                        MarketInstrumentPreview(preview, pageRequests, Modifier.padding(horizontal = 16.dp))
                    }
                },
            ) {
                DialogButtonBar(negative = null,
                    positive = DialogButtonBarAction(stringResource(R.string.mk_close)) { ui.preview = null })
            }
            // 保存 / 应用确认：上传只发一次，必须先确认目标。
            val pending = ui.pending
            CouiOverlayDialog(
                show = pending != null && !ui.saving,
                title = stringResource(
                    if (pending?.apply == true) R.string.mk_apply_confirm_title else R.string.mk_save_confirm_title
                ),
                summary = pending?.let {
                    stringResource(if (it.apply) R.string.mk_apply_confirm_body else R.string.mk_save_confirm_body, it.item.name)
                },
                onDismissRequest = { ui.pending = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.mk_cancel)) { ui.pending = null },
                    positive = DialogButtonBarAction(stringResource(R.string.mk_confirm), recommended = true) {
                        ui.pending?.let { execute(it) }
                    },
                )
            }
            // 作者主页面板：关注/取关 + 关注者/获赞数（都是服务端返回值，不本地推算）。
            val authorNow = ui.author
            CouiBottomSheet(
                show = authorNow != null,
                title = stringResource(R.string.mk_author_title),
                onDismiss = { ui.author = null },
            ) {
                if (authorNow != null) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            MarketAvatar(authorNow.avatar, 56.dp)
                            Text(authorNow.name.ifBlank { stringResource(R.string.mk_anonymous) },
                                style = COUITheme.textStyles.headlineS)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            Column { Text(stringResource(R.string.mk_author_followers), style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelSecondary)
                                Text(authorNow.followers.toString(), style = COUITheme.textStyles.headlineM) }
                            Column { Text(stringResource(R.string.mk_author_likes), style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelSecondary)
                                Text(authorNow.likes.toString(), style = COUITheme.textStyles.headlineM) }
                        }
                        if (!authorNow.self) {
                            Button(
                                onClick = { toggleFollow() },
                                enabled = !ui.saving,
                                modifier = Modifier.fillMaxWidth(),
                                minHeight = 44.dp,
                                colors = ButtonDefaults.buttonColors(
                                    color = if (authorNow.following) COUITheme.colorScheme.secondaryButton
                                    else COUITheme.colorScheme.primary,
                                    contentColor = if (authorNow.following) COUITheme.colorScheme.labelPrimary
                                    else COUITheme.colorScheme.onPrimary,
                                ),
                            ) {
                                Text(stringResource(if (authorNow.following) R.string.mk_unfollow else R.string.mk_follow),
                                    style = COUITheme.textStyles.bodyM)
                            }
                        }
                        if (ui.message.isNotBlank()) Text(ui.message, style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                        // ---- 作者作品列表（原版 /users/{id}/wallpapers） ----
                        TabRowWithContour(
                            tabs = listOf(stringResource(R.string.mk_author_published),
                                stringResource(R.string.mk_author_liked)),
                            selectedTabIndex = ui.authorTab,
                            onTabSelected = { loadAuthorWorks(liked = it == 1) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        when {
                            ui.authorWorksLoading -> Text(stringResource(R.string.mk_author_loading),
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            ui.authorWorksError.isNotBlank() -> Text(
                                stringResource(R.string.mk_author_works_failed, ui.authorWorksError),
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            ui.authorWorks.isEmpty() -> Text(
                                stringResource(if (ui.authorTab == 1) R.string.mk_author_no_liked
                                else R.string.mk_author_no_published),
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            else -> Card(Modifier.fillMaxWidth()) {
                                CardListGroup {
                                    ui.authorWorks.forEach { work ->
                                        item(key = "author-${work.id}") {
                                            BasicComponent(
                                                title = work.name.ifBlank { stringResource(R.string.mk_anonymous_work) },
                                                summary = stringResource(R.string.mk_author_work_meta,
                                                    work.downloads, work.favorites),
                                                startAction = { MarketAvatar(work.thumbnail.ifBlank { work.preview }, 48.dp) },
                                                onClick = { ui.selected = work; ui.author = null },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // 与全局信封共享账号收件箱；逐条已读失败时保留面板和明确状态。
            CouiBottomSheet(
                show = repliesOpen,
                title = stringResource(R.string.mk_replies)
                    + if ((replyInbox?.unreadCount ?: 0) > 0) " · " +
                        stringResource(R.string.mk_replies_unread, replyInbox?.unreadCount ?: 0) else "",
                onDismiss = { repliesOpen = false },
            ) { CouiWallpaperRepliesSection() }
            // 详情面板（原版全屏 sheet）
            CouiBottomSheet(
                show = currentDetail != null,
                title = currentDetail?.name,
                onDismiss = { ui.selected = null; ui.detail = null; ui.message = "" },
            ) {
                if (currentDetail != null) MarketDetailContent(
                    requestScope = pageRequests,
                    item = currentDetail,
                    detailLoading = ui.detailLoading,
                    detailError = ui.detailError,
                    message = ui.message,
                    stage = ui.stage,
                    progress = ui.progress,
                    saving = ui.saving,
                    favoritePending = currentDetail.id in ui.favoritePending,
                    comments = ui.comments,
                    commentsNext = ui.commentsNext,
                    replyNext = ui.replyNext,
                    commentsLoading = ui.commentsLoading,
                    commentsError = ui.commentsError,
                    draft = ui.draft,
                    onDraft = { ui.draft = it.take(500) },
                    replyTo = ui.replyTo,
                    onReply = { ui.replyTo = it },
                    onCancelReply = { ui.replyTo = null },
                    onSend = { sendComment() },
                    onMoreComments = { loadMoreComments() },
                    onMoreReplies = { loadMoreComments(it) },
                    onFavorite = { toggleFavorite(currentDetail, dislike = false) },
                    onDislike = { toggleFavorite(currentDetail, dislike = true) },
                    onSave = { ui.pending = MarketPending(currentDetail, apply = false) },
                    onApply = { ui.pending = MarketPending(currentDetail, apply = true) },
                    onPreview = { ui.preview = currentDetail },
                    onReload = { ui.detailReload++ },
                    canDelete = currentDetail != null && api.isAdmin(api.base(), account?.token.orEmpty()),
                    onDelete = { ui.pendingDelete = currentDetail },
                    onAuthor = currentDetail?.authorId?.takeIf { it.isNotBlank() }?.let { id -> { openAuthor(id) } },
                )
            }
        },
    ) {
        if (state.demo) {
            item("demo") { EmptyState(title = stringResource(R.string.mk_demo_readonly)) }
        } else if (account == null || token.isBlank()) {
            item("login") { EmptyState(title = stringResource(R.string.mk_need_login)) }
        } else {
            item("filters") {
                // 用户要求：商城的分类用胶囊标签栏（只一行横向滚动，不换行堆两三排）。
                val filters = marketFilterIds()
                ChipTabRow(
                    tabs = filters.map { stringResource(marketFilterLabel(it)) },
                    selectedTabIndex = filters.indexOf(ui.filter).coerceAtLeast(0),
                    onTabSelected = { index -> filters.getOrNull(index)?.let { ui.filter = it } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp),
                )
            }
            item("status") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = when {
                                ui.loading -> stringResource(R.string.mk_loading)
                                ui.error.isNotBlank() -> ui.error
                                else -> if (visible.isEmpty()) "" else visible.size.toString()
                            },
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelTertiary,
                            modifier = Modifier.weight(1f),
                        )
                        if (ui.loading) CompProgressIndicator(type = CompProgressIndicatorType.Small)
                    }
                    if (ui.message.isNotBlank() && currentDetail == null) {
                        Text(ui.message, style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            if (visible.isEmpty() && ui.loaded && !ui.loading && ui.error.isBlank()) {
                item("empty") {
                    EmptyState(title = stringResource(when (ui.filter) {
                        "favorites" -> R.string.mk_empty_favorites
                        "hot", "latest" -> R.string.mk_empty_shared
                        else -> R.string.mk_empty_category
                    }))
                }
            }
            // 每一行独立懒加载，离屏缩略图随行退出组合，三列仍共用父列表滚动。
            items(
                count = (visible.size + 2) / 3,
                key = { rowIndex -> "grid:${visible[rowIndex * 3].id}" },
                contentType = { "market_row" },
            ) { rowIndex ->
                val trio = visible.subList(rowIndex * 3, minOf(rowIndex * 3 + 3, visible.size))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .padding(top = if (rowIndex == 0) 0.dp else 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    trio.forEach { entry ->
                        MarketCard(
                            requestScope = pageRequests,
                            item = entry,
                            thumbnailKey = marketThumbnailKey(entry.thumbnail, marketHost, thumbnailAccount),
                            downloads = marketCountText(context, entry.downloads),
                            favorites = marketCountText(context, entry.favorites),
                            dislikes = marketCountText(context, entry.dislikes),
                            onClick = { ui.selected = entry; ui.detail = entry },
                            onLongPress = { ui.menu = entry },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // 末行不足三张补位，保持列宽一致。
                    repeat(3 - trio.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (ui.next != null) {
                item("more") {
                    LoadingButton(
                        text = stringResource(R.string.mk_load_more),
                        loadingText = stringResource(R.string.mk_loading_more),
                        isLoading = ui.loadingMore,
                        enabled = !ui.loading && !ui.saving,
                        onClick = { loadMoreItems() },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MarketMenuButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        minHeight = 44.dp,
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(text, style = COUITheme.textStyles.bodyM) }
}

/** 网格卡片：16:9 缩略图 + 名称 + 下载 / 收藏 / 差评计数（点=详情，长按=菜单）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MarketCard(
    item: MarketItem,
    thumbnailKey: String,
    requestScope: CouiFeatureRequestScope,
    downloads: String,
    favorites: String,
    dislikes: String,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.clip(RoundedCornerShape(14.dp))
            .background(COUITheme.colorScheme.container8)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.mk_open_details),
                onLongClickLabel = stringResource(R.string.mk_open_menu),
                onClick = onClick,
                onLongClick = onLongPress,
            )
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(1024f / 600f)
                .clip(RoundedCornerShape(10.dp))
                .background(COUITheme.colorScheme.backgroundWithCard),
            contentAlignment = Alignment.Center,
        ) { MarketThumb(url = item.thumbnail, requestScope = requestScope, modifier = Modifier.fillMaxSize(), cacheKey = thumbnailKey) }
        Text(item.name, style = COUITheme.textStyles.bodyS, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MarketStat(COUIIcons.Download, downloads)
            MarketStat(if (item.favorited) COUIIcons.FavoritesFill else COUIIcons.Favorites, favorites,
                tint = if (item.favorited) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary)
            MarketStat(COUIIcons.Close, dislikes,
                tint = if (item.disliked) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelTertiary)
        }
    }
}

@Composable
private fun MarketStat(
    icon: ImageVector,
    text: String,
    tint: ComposeColor = COUITheme.colorScheme.labelTertiary,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Icon(icon, null, Modifier.size(13.dp), tint = tint)
        Text(text, style = COUITheme.textStyles.bodyXS, color = tint, maxLines = 1)
    }
}

@Composable
private fun MarketInstrumentPreview(item: MarketItem, requestScope: CouiFeatureRequestScope, modifier: Modifier = Modifier) {
    val mainUrl = item.previews["main"].orEmpty().ifEmpty { item.images["main"].orEmpty() }
    val speedUrl = item.previews["speed"].orEmpty().ifEmpty { item.images["speed"].orEmpty() }
    val canvas = item.manifest?.let { WallpaperCanvas(it.canvasW, it.canvasH) }
    val box = item.manifest?.let {
        WallpaperSpeedBox(it.boxW.toDouble(), it.boxH.toDouble(), it.boxLeft, it.boxTop)
            .takeIf { b -> b.left >= 0 && b.top >= 0 && b.left + b.width <= it.canvasW && b.top + b.height <= it.canvasH }
    }
    // 旧记录只有拼合图时原样显示，不再重复叠一次速度卡。
    val showSpeed = speedUrl.isNotBlank() && (mainUrl.isNotBlank() || item.preview.isBlank())
    WallpaperInstrumentPreview(canvas, showSpeed, modifier, speedBox = box,
        main = { slot ->
            if (mainUrl.isNotBlank() || !showSpeed) MarketThumb(mainUrl.ifEmpty { item.preview }.ifEmpty { item.thumbnail }, slot,
                description = stringResource(R.string.cw_main_area), requestScope = requestScope)
        },
        speed = { slot -> MarketThumb(speedUrl, slot, description = stringResource(R.string.cw_speed_area), requestScope = requestScope) })
}

private val marketThumbnailPath = Regex("/wallpapers/[a-f0-9]{64}/thumb\\.webp")
private val marketThumbnailQuery = Regex("ticket=[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]{43}&v=([a-f0-9]{64})")

private fun marketThumbnailKey(url: String, host: String?, account: String?): String {
    if (host == null || account == null) return url
    val source = VehicleAssetUrls.parse(url) ?: return url
    if (!source.host.equals(host, ignoreCase = true) || !marketThumbnailPath.matches(source.rawPath)) return url
    val version = marketThumbnailQuery.matchEntire(source.rawQuery.orEmpty())?.groupValues?.get(1) ?: return url
    return "wallpaper-thumb\n$account\n${host.lowercase(Locale.ROOT)}\n${source.rawPath}\n$version"
}

/** 缩略图与预览共用应用级图片缓存。 */
@Composable
private fun MarketThumb(
    url: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    requestScope: CouiFeatureRequestScope,
    cacheKey: String = url,
) {
    val context = LocalContext.current
    var bitmap by remember(cacheKey) { mutableStateOf(HomeVehicleImageCache.peek(url, cacheKey)) }
    var failed by remember(url, cacheKey) { mutableStateOf(false) }
    LaunchedEffect(url, cacheKey, requestScope) {
        if (url.isBlank()) { failed = true; return@LaunchedEffect }
        if (bitmap == null) {
            val loaded = try {
                withContext(Dispatchers.IO) {
                    requestScope.checkCurrent()
                    HomeVehicleImageCache.load(context, url, cacheKey).also { requestScope.checkCurrent() }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { requestScope.checkCurrent(); null }
            bitmap = loaded
            failed = loaded == null
        }
    }
    val image = bitmap?.asImageBitmap()
    if (image != null) {
        Image(bitmap = image, contentDescription = description, contentScale = ContentScale.Crop, modifier = modifier)
    } else if (failed) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.mk_image_failed), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun MarketAvatar(url: String, size: androidx.compose.ui.unit.Dp) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    LaunchedEffect(url) {
        if (url.isNotBlank() && bitmap == null) bitmap = HomeVehicleImageCache.load(context, url)
    }
    Box(Modifier.size(size).clip(CircleShape).background(COUITheme.colorScheme.container8),
        contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
private fun MarketZoomable(content: @Composable () -> Unit) {
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }
    Box(
        Modifier.fillMaxWidth().heightIn(max = 520.dp).pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                scale = nextScale
                if (nextScale == 1f) {
                    offsetX = 0f
                    offsetY = 0f
                } else {
                    offsetX = (offsetX + pan.x).coerceIn(-size.width * (nextScale - 1f) / 2f,
                        size.width * (nextScale - 1f) / 2f)
                    offsetY = (offsetY + pan.y).coerceIn(-size.height * (nextScale - 1f) / 2f,
                        size.height * (nextScale - 1f) / 2f)
                }
            }
        }.graphicsLayer(scaleX = scale, scaleY = scale, translationX = offsetX, translationY = offsetY),
    ) { content() }
}

/** 详情面板：大图 + 作者 + 计数 + 保存/应用/收藏/差评 + 评论列表与输入框。 */
@Composable
private fun MarketDetailContent(
    item: MarketItem,
    requestScope: CouiFeatureRequestScope,
    detailLoading: Boolean,
    detailError: String,
    message: String,
    stage: String,
    progress: Float?,
    saving: Boolean,
    favoritePending: Boolean,
    comments: List<MarketComment>,
    commentsNext: String?,
    replyNext: Map<String, String>,
    commentsLoading: Boolean,
    commentsError: String,
    draft: String,
    onDraft: (String) -> Unit,
    replyTo: MarketComment?,
    onReply: (MarketComment?) -> Unit,
    onCancelReply: () -> Unit,
    onSend: () -> Unit,
    onMoreComments: () -> Unit,
    onMoreReplies: (MarketComment) -> Unit,
    onFavorite: () -> Unit,
    onDislike: () -> Unit,
    onSave: () -> Unit,
    onApply: () -> Unit,
    onPreview: () -> Unit,
    onReload: () -> Unit,
    canDelete: Boolean = false,
    onDelete: () -> Unit = {},
    onAuthor: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (detailLoading) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.mk_detail_loading), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.weight(1f))
                CompProgressIndicator(type = CompProgressIndicatorType.Small)
            }
        }
        if (detailError.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(detailError, style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.weight(1f))
                Button(onClick = onReload, minHeight = 34.dp) { Text(stringResource(R.string.mk_refresh)) }
            }
        }
        if (message.isNotBlank()) {
            Text(message, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
        }
        if (stage.isNotBlank() || progress != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (stage.isNotBlank()) Text(stage, style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary)
                if (progress != null) Text(
                    text = stringResource(R.string.mk_progress, (progress * 100).toInt().coerceIn(0, 100)),
                    style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary,
                )
                if (progress != null || saving) LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(), progress = progress)
            }
        }
        MarketInstrumentPreview(item, requestScope, Modifier.padding(horizontal = 16.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.mk_author,
                    item.authorName.ifBlank { stringResource(R.string.mk_anonymous) }),
                style = COUITheme.textStyles.bodyS,
                color = if (onAuthor != null) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.weight(1f).then(if (onAuthor != null) Modifier.clickable(onClick = onAuthor) else Modifier),
            )
            Button(onClick = onPreview, minHeight = 34.dp) { Text(stringResource(R.string.mk_menu_preview)) }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MarketStat(COUIIcons.Download, marketCountText(context, item.downloads))
            MarketStat(if (item.favorited) COUIIcons.FavoritesFill else COUIIcons.Favorites,
                marketCountText(context, item.favorites),
                tint = if (item.favorited) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary)
            MarketStat(COUIIcons.Close, marketCountText(context, item.dislikes),
                tint = if (item.disliked) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelTertiary)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onFavorite,
                enabled = !saving && !favoritePending,
                modifier = Modifier.weight(1f),
                minHeight = 44.dp,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(stringResource(if (item.favorited) R.string.mk_unfavorite else R.string.mk_favorite),
                    style = COUITheme.textStyles.bodyM)
            }
            Button(
                onClick = onSave,
                enabled = !saving,
                modifier = Modifier.weight(1f),
                minHeight = 44.dp,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) { Text(stringResource(R.string.mk_save_plan), style = COUITheme.textStyles.bodyM) }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onDislike,
                enabled = !saving && !favoritePending,
                modifier = Modifier.weight(1f),
                minHeight = 44.dp,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(stringResource(if (item.disliked) R.string.mk_undislike else R.string.mk_dislike),
                    style = COUITheme.textStyles.bodyM)
            }
            Button(
                onClick = onApply,
                enabled = !saving,
                modifier = Modifier.weight(1f),
                minHeight = 44.dp,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) { Text(stringResource(R.string.mk_apply_to_car), style = COUITheme.textStyles.bodyM) }
        }
        if (canDelete) {
            // 超管专属：不可恢复删除。普通用户看不到这一行（服务端 admin 由 VIN 判定）。
            Button(
                onClick = onDelete,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                minHeight = 44.dp,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) { Text(stringResource(R.string.mk_admin_delete), style = COUITheme.textStyles.bodyM) }
        }
        // ---- 评论 ----
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stringResource(R.string.mk_comments_title), style = COUITheme.textStyles.headlineS)
            Text(stringResource(R.string.mk_comments_hint), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary)
        }
        val roots = comments.filter { it.rootId == null }
        if (roots.isEmpty() && !commentsLoading && commentsError.isBlank()) {
            Text(stringResource(R.string.mk_comments_empty), style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelTertiary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
        }
        roots.forEach { root ->
            MarketCommentRow(root, target = null, onReply = onReply)
            comments.filter { it.rootId == root.id }.sortedBy(MarketComment::id).forEach { reply ->
                val target = comments.firstOrNull { it.id == reply.parentId }?.takeIf { it.id != root.id }
                MarketCommentRow(reply, target = target, onReply = onReply, indented = true)
            }
            if (replyNext[root.id.toString()] != null) {
                SmallButton(stringResource(R.string.mk_comment_replies_more), !commentsLoading) { onMoreReplies(root) }
            }
        }
        if (commentsNext != null) {
            SmallButton(stringResource(R.string.mk_comment_more), !commentsLoading) { onMoreComments() }
        }
        if (commentsLoading) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.mk_comments_loading), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelTertiary, modifier = Modifier.weight(1f))
                CompProgressIndicator(type = CompProgressIndicatorType.Small)
            }
        }
        if (commentsError.isNotBlank()) {
            Text(commentsError, style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
        }
        // 输入区：回复目标 + 内容 + 字数 + 发送
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            CardListGroup {
                if (replyTo != null) {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.mk_comment_reply_to,
                                replyTo.authorName.ifBlank { stringResource(R.string.mk_anonymous) }),
                            endActions = {
                                IconButton(onClick = onCancelReply) {
                                    Icon(COUIIcons.Close, stringResource(R.string.mk_cancel))
                                }
                            },
                        )
                    }
                }
                item {
                    InputPreference(
                        value = draft,
                        onValueChange = onDraft,
                        title = stringResource(R.string.mk_comment_write),
                        hint = stringResource(R.string.mk_comment_placeholder),
                        maxCount = 500,
                        enabled = !commentsLoading,
                    )
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.mk_comment_count, draft.length),
                            style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelTertiary,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = onSend,
                            enabled = !commentsLoading && draft.trim().isNotEmpty(),
                            minHeight = 38.dp,
                            colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.primary,
                                contentColor = COUITheme.colorScheme.onPrimary),
                        ) { Text(stringResource(R.string.mk_comment_send), style = COUITheme.textStyles.bodyS) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        minHeight = 38.dp,
        colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary),
    ) { Text(text, style = COUITheme.textStyles.bodyS) }
}

/** 单条评论；indented 表示它是楼中楼回复，target 是它回复的那条。 */
@Composable
private fun MarketCommentRow(
    comment: MarketComment,
    target: MarketComment?,
    onReply: (MarketComment) -> Unit,
    indented: Boolean = false,
) {
    Column(
        Modifier.fillMaxWidth()
            .padding(start = if (indented) 34.dp else 20.dp, end = 20.dp)
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = comment.authorName.ifBlank { stringResource(R.string.mk_anonymous) },
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(marketCommentTime(comment.createdAt), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary, maxLines = 1)
        }
        val prefix = if (target != null) stringResource(R.string.mk_comment_reply_to,
            target.authorName.ifBlank { stringResource(R.string.mk_anonymous) }) + " " else ""
        Text(prefix + comment.content, style = COUITheme.textStyles.bodyM)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(
                onClick = { onReply(comment) },
                minHeight = 28.dp,
                colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton,
                    contentColor = COUITheme.colorScheme.labelSecondary),
            ) {
                Icon(COUIIcons.Reply, null, Modifier.size(13.dp))
                Text(stringResource(R.string.mk_comment_reply), style = COUITheme.textStyles.bodyXS)
            }
        }
    }
}
