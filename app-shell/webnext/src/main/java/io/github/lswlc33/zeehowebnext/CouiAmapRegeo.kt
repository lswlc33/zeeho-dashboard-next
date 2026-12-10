package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 高德逆地理编码（原网页 `dashboard/public/js/amap-address.js` 的原生复刻）。
 *
 * 为什么需要：极核车况接口只给经纬度，没有地址。地图页与首页预览卡都要显示「车停在哪」，
 * 只能自己拿坐标去高德换一句 `formatted_address`。车辆坐标是 GCJ-02，高德逆地理直接吃
 * （`coordsys=autonavi`），不用转换、也不会偏。
 *
 * 签名口径（官方 Search SDK 的 scode，与 amap-address.js 逐字节同构）：
 *  - query 各参数按 Java `URLEncoder` 语义编码（空格→`+`，保留 `A-Za-z0-9.-_*`，其余 UTF-8 `%XX` 大写）
 *  - ts = 当前毫秒串把**倒数第二位**换成 `1`
 *  - canonical = query 按 `&` 拆段 → `+` 换空格后 URLDecode → 升序 → 再用 `&` 连接
 *  - scode = MD5(identity + ":" + ts.dropLast(3) + ":" + canonical) 的小写 hex
 *  - ts / scode 不进 canonical，也不参与排序
 *
 * 安全纪律（改代码时别破坏）：key 与 identity 只在内存里参与哈希和拼 URL，
 * 不打印、不进日志、不进任何持久化文件；失败只静默返回 null，由调用方回退坐标文案。
 *
 * 公共入口：[address]（可被 CouiHomePage / CouiBigMapPage 直接调用）、[staticMap]（地图源
 * 「高德地图 2」的底图）与 [clear]。
 */
object CouiAmapRegeo {

    /** 成功结果保留 30 分钟：同一地点不必反复消耗额度。 */
    private const val TTL_MS = 30 * 60 * 1000L

    /** 失败节流 5 分钟：避免车况轮询把失败请求打成风暴。 */
    private const val FAIL_MS = 5 * 60 * 1000L

    /** 只留最近 20 条：够放当前车与附近几个停车点，再远的不值得占内存。 */
    private const val MAX_ENTRIES = 20

    private const val ENDPOINT = "https://dualstack-arestapi.amap.com/v3/geocode/regeo"

    /** 静态地图（地图源「高德地图 2」用）：自带地名、官方渲染，比拼瓦片清晰。 */
    private const val STATIC_ENDPOINT = "https://restapi.amap.com/v3/staticmap"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val MAX_RESPONSE_BYTES = 512 * 1024

    private val HEX = "0123456789ABCDEF".toCharArray()

    /** 缓存项：[address] 非空 = 成功未过期；[failedAt] > 0 = 该时刻失败，节流期内不重发。 */
    private class Entry(val address: String?, val at: Long, val failedAt: Long)

    // accessOrder=true 就是 LRU：get 会把命中的项移到队尾，淘汰时从头删。
    // 这个 map 同时兼任锁对象（synchronized(cache)），所以对它的一切读写都要在同一把锁里。
    private val cache = object : LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true) {}

    /** 同坐标并发只发一次请求；后来者 await 同一个 Deferred。 */
    private val inflight = HashMap<String, Deferred<String?>>()

    // 任务量由调用方坐标变化驱动，量很小；用独立 scope 是为了不让某个页面取消时把
    // 另一个页面正在等的请求一起取消。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 每次 [clear] 自增：在途回执回来时用它判断是否已经换车，旧结果直接丢弃。 */
    private var generation = 0

    /**
     * 查询坐标对应的地址。
     *
     * @return 高德 `regeocode.formatted_address`；坐标非法、身份不可用、网络/业务失败一律 null。
     *         调用方拿 null 时应该回退坐标文案，而不是显示「地址获取失败」。
     *
     * 内部切 [Dispatchers.IO]，可从主线程（Compose 的 LaunchedEffect）直接调用。
     */
    suspend fun address(lat: Double, lng: Double): String? {
        if (locationText(lng, lat).isEmpty()) return null
        val key = cacheKey(lng, lat)
        var cached: String? = null
        var throttled = false
        var request: Deferred<String?>? = null
        synchronized(cache) {
            val now = System.currentTimeMillis()
            val hit = cache[key]
            when {
                hit?.address != null && now - hit.at in 0 until TTL_MS -> cached = hit.address
                hit != null && hit.failedAt > 0 && now - hit.failedAt in 0 until FAIL_MS -> throttled = true
                else -> {
                    val pending = inflight[key]
                    if (pending != null) {
                        request = pending
                    } else {
                        val epoch = generation
                        val created = scope.async { fetch(lat, lng, key, epoch) }
                        inflight[key] = created
                        created.invokeOnCompletion {
                            synchronized(cache) { if (inflight[key] === created) inflight.remove(key) }
                        }
                        request = created
                    }
                }
            }
        }
        if (cached != null) return cached
        if (throttled) return null
        return request?.let { awaitQuietly(it) }
    }

    internal enum class AddressFailure { InactiveSession, InvalidCoordinates, BuildIdentityUnavailable, ProviderFailure }
    internal class SessionAddressResult(val address: String?, val failure: AddressFailure? = null) {
        override fun toString(): String = "SessionAddressResult(failure=$failure,redacted)"
    }

    /** The shared host owns its identity-scoped cache and the request's visible lifetime. */
    internal suspend fun addressForSession(lat: Double, lng: Double, isCurrent: () -> Boolean): SessionAddressResult {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return SessionAddressResult(null, AddressFailure.InactiveSession)
        if (locationText(lng, lat).isEmpty()) return SessionAddressResult(null, AddressFailure.InvalidCoordinates)
        val who = readIdentity() ?: return SessionAddressResult(null, AddressFailure.BuildIdentityUnavailable)
        val json = withContext(Dispatchers.IO) {
            suspendCancellableCoroutine<JSONObject?> { continuation ->
                val result = request(buildUrl(lng, lat, who), { continuation.isActive && isCurrent() }) { connection ->
                    continuation.invokeOnCancellation { runCatching { connection.disconnect() } }
                }
                if (continuation.isActive) continuation.resume(result)
            }
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return SessionAddressResult(null, AddressFailure.InactiveSession)
        val address = json?.optJSONObject("regeocode")?.optString("formatted_address")?.trim()?.takeIf { it.isNotEmpty() }?.take(512)
        return SessionAddressResult(address, if (address == null) AddressFailure.ProviderFailure else null)
    }

    /** 换车/换账号时调用：旧地址与旧身份都不能带到新车上，在途回执也不再写回缓存。 */
    fun clear() {
        synchronized(cache) {
            generation++
            cache.clear()
            inflight.clear()
        }
    }

    // -----------------------------------------------------------------------
    // 取数
    // -----------------------------------------------------------------------

    private suspend fun fetch(lat: Double, lng: Double, key: String, epoch: Int): String? {
        val who = readIdentity()
        if (who == null) {
            rememberFailure(key, epoch)
            return null
        }
        val json = withContext(Dispatchers.IO) { request(buildUrl(lng, lat, who)) }
        val address = json?.optJSONObject("regeocode")?.optString("formatted_address")?.trim().orEmpty()
        if (address.isNotEmpty()) {
            rememberSuccess(key, address, epoch)
            return address
        }
        rememberFailure(key, epoch)
        return null
    }

    /** 只接受编译期身份；[AmapIdentity.read] 回来的是 JSON 串，解析失败就当不可用。 */
    private class Identity(val key: String, val identity: String)

    private fun readIdentity(): Identity? = try {
        val json = JSONObject(AmapIdentity.read())
        val key = json.optString("key").trim()
        val identity = json.optString("identity").trim()
        if (json.optBoolean("ok") && key.isNotEmpty() && identity.isNotEmpty()) Identity(key, identity) else null
    } catch (_: Exception) {
        null
    }

    /** 高德要「经度,纬度」6 位小数。NaN/越界/0,0 一律不查，绝不拿原点兜底。 */
    private fun locationText(lng: Double, lat: Double): String {
        if (!lng.isFinite() || !lat.isFinite()) return ""
        if (abs(lng) > 180.0 || abs(lat) > 85.05112878) return ""
        if (lng == 0.0 && lat == 0.0) return ""
        // Locale.ROOT：部分地区的默认 Locale 会把小数点写成逗号，直接破坏 form 编码。
        return String.format(Locale.ROOT, "%.6f,%.6f", lng, lat)
    }

    /** 构造带 ts/scode 的完整 URL；坐标非法返回 null。 */
    private fun buildUrl(lng: Double, lat: Double, who: Identity, now: Long = System.currentTimeMillis()): String? {
        val location = locationText(lng, lat)
        if (location.isEmpty()) return null
        return signedUrl(
            ENDPOINT,
            listOf(
                "output=json",
                "location=" + formEncode(location),
                "mode=distance",
                "extensions=base",
                "radius=200",
                "coordsys=autonavi",
                "key=" + formEncode(who.key),
                "language=zh-CN",
            ),
            who,
            now,
        )
    }

    /**
     * 通用签名：query 拼好后按同一口径算 ts/scode 再拼到 URL 上。
     *
     * 为什么抽出来：逆地理与静态地图必须用**同一份**编码/排序/哈希，任何一处偏差都会变成
     * `INVALID_USER_SCODE`。ts/scode 不进 canonical（那是高德约定）。
     */
    private fun signedUrl(endpoint: String, params: List<String>, who: Identity, now: Long): String {
        val query = params.joinToString("&")
        val ts = amapTs(now)
        val scode = md5Hex(who.identity + ":" + ts.dropLast(3) + ":" + canonicalOf(query))
        return "$endpoint?$query&ts=$ts&scode=$scode"
    }

    /**
     * 取一张静态地图位图（已是最终渲染，深色化由调用方按需做）。
     *
     * 为什么复用本文件的签名：静态地图同样是高德 REST 接口，key-only 会 10009 平台不匹配，
     * 必须带 scode；这套 formEncode/canonicalOf/amapTs/md5Hex 已经实测能出图。
     *
     * @param widthPx 请求的 `size` 宽（像素，按控件尺寸折算），内部封顶 1024（接口上限）
     * @param heightPx 同理
     * @return 成功返回位图；身份不可用/坐标非法/网络或业务失败一律 null（调用方回退瓦片）。
     */
    suspend fun staticMap(lat: Double, lng: Double, zoom: Int, widthPx: Int, heightPx: Int): Bitmap? {
        val who = readIdentity() ?: return null
        val location = locationText(lng, lat)
        if (location.isEmpty()) return null
        val width = widthPx.coerceIn(1, 1024)
        val height = heightPx.coerceIn(1, 1024)
        val size = "$width*$height"
        val url = signedUrl(
            STATIC_ENDPOINT,
            listOf(
                "location=" + formEncode(location),
                // 静态地图只支持到 17 级；再高的层级由调用方指定，这里兜住。
                "zoom=" + zoom.coerceIn(3, 17),
                "size=" + formEncode(size),
                // scale=2：返回两倍像素，正好抵掉「请求层级比展示层级低一级」的拉伸，做到 1:1 清晰。
                "scale=2",
                "key=" + formEncode(who.key),
            ),
            who,
            System.currentTimeMillis(),
        )
        // An IO result can be discarded by prompt cancellation on the return dispatch.
        var undelivered: Bitmap? = null
        try {
            val result = withContext(Dispatchers.IO) {
                requestImage(url, width * 2, height * 2).also { undelivered = it }
            }
            undelivered = null
            return result
        } finally { undelivered?.recycle() }
    }

    /**
     * 与 Java `URLEncoder.encode(value, "UTF-8")` 同口径的 form 编码：
     * 空格 → `+`，保留 `A-Za-z0-9.-_*`，其余按 UTF-8 字节写成大写 `%XX`。
     *
     * 为什么手写而不是用 `URLEncoder`：签名与真正发出的 URL 必须用**同一份编码**，
     * 只要差 1 个字节 scode 就对不上。手写一份能保证行为不随 API 版本变化。
     */
    private fun formEncode(value: String): String {
        val builder = StringBuilder(value.length * 3)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            when {
                code == 0x20 -> builder.append('+')
                code in 0x30..0x39 || code in 0x41..0x5A || code in 0x61..0x7A ->
                    builder.append(code.toChar())
                code == 0x2D || code == 0x2E || code == 0x5F || code == 0x2A ->
                    builder.append(code.toChar())
                else -> builder.append('%').append(HEX[code shr 4]).append(HEX[code and 0x0F])
            }
        }
        return builder.toString()
    }

    /**
     * canonical：按 `&` 拆成完整 `k=v` 片段，先按**编码后的片段**字典序升序，
     * 再逐段 `+`→空格 + URLDecode，最后用 `&` 连接。与 JS `split('&').sort()` 一致。
     */
    private fun canonicalOf(query: String): String =
        query.split('&')
            .filter { it.isNotEmpty() }
            .sorted()
            .joinToString("&") { decodeQuietly(it.replace("+", " ")) }

    /** URLDecode；坏百分号原样保留（对应 JS 的 try/catch）。 */
    private fun decodeQuietly(value: String): String = try {
        java.net.URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    /** 毫秒字符串把倒数第二位换成 `1`（最后一位原样保留）。 */
    private fun amapTs(now: Long): String {
        val text = now.toString()
        if (text.length < 2) return text
        return text.substring(0, text.length - 2) + "1" + text.substring(text.length - 1)
    }

    /** 小写 hex MD5（高德要求小写，大写会被判签名错误）。 */
    private fun md5Hex(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        val builder = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val code = byte.toInt() and 0xFF
            builder.append(HEX[code shr 4]).append(HEX[code and 0x0F])
        }
        return builder.toString().lowercase(Locale.ROOT)
    }

    /**
     * 发 GET 并解析。
     *
     * 返回 null 表示网络/HTTP/业务任一层失败。这里绝不把异常原文（含 URL 里的 key/scode）
     * 抛给上层或写日志，失败就静默——地图页回退坐标即可。
     */
    private fun request(address: String?, isCurrent: () -> Boolean = { true },
        onConnection: (HttpURLConnection) -> Unit = {}): JSONObject? {
        if (address == null || !isCurrent()) return null
        return try {
            val connection = NetworkHttp.open(URL(address), "map_regeo").apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "okhttp/4.9.2")
            }
            try {
                onConnection(connection)
                if (!isCurrent()) return null
                if (connection.responseCode != HttpURLConnection.HTTP_OK || connection.contentLengthLong > MAX_RESPONSE_BYTES) {
                    null
                } else {
                    val bytes = java.io.ByteArrayOutputStream()
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            if (!isCurrent()) return null
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (bytes.size() + count > MAX_RESPONSE_BYTES) return null
                            bytes.write(buffer, 0, count)
                        }
                    }
                    val text = bytes.toString(Charsets.UTF_8.name())
                    val json = JSONObject(text)
                    // status=1 + infocode=10000 才是业务成功；Key 过期/超额/签名错都落到这里。
                    if (isCurrent() && json.optString("status") == "1" && json.optString("infocode") == "10000") json else null
                }
            } finally {
                runCatching { connection.disconnect() }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 静态地图取 PNG。与 [request] 一样：不把异常原文（含 URL 里的 key/scode）抛出去，
     * 失败只返回 null——上层看到 null 就回退瓦片。
     */
    private fun requestImage(address: String, expectedWidth: Int, expectedHeight: Int): Bitmap? = try {
        val connection = NetworkHttp.open(URL(address), "map_tiles")
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "okhttp/4.9.2")
            // JSON errors and images with an unexpected scale/extent fail before pixel allocation.
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                null
            } else {
                couiReadMapImage(connection, expectedWidth, expectedHeight)
            }
        } finally {
            runCatching { connection.disconnect() }
        }
    } catch (_: Exception) {
        null
    }

    // -----------------------------------------------------------------------
    // 缓存
    // -----------------------------------------------------------------------

    /** 约 11 米一格（0.0001° 纬度 ≈ 11.1m）：停车抖动不该触发新请求，跨街区才重查。 */
    private fun cacheKey(lng: Double, lat: Double): String =
        (lng * 1e4).roundToLong().toString() + "|" + (lat * 1e4).roundToLong()

    private fun rememberSuccess(key: String, address: String, epoch: Int) {
        synchronized(cache) {
            // clear() 之后回来的旧回执不能写进新车的缓存。
            if (epoch != generation) return
            cache[key] = Entry(address = address, at = System.currentTimeMillis(), failedAt = 0L)
            trimLocked()
        }
    }

    private fun rememberFailure(key: String, epoch: Int) {
        synchronized(cache) {
            if (epoch != generation) return
            cache[key] = Entry(address = null, at = 0L, failedAt = System.currentTimeMillis())
            trimLocked()
        }
    }

    /** accessOrder=true 已把访问项移到队尾；超限时从队首淘汰。 */
    private fun trimLocked() {
        while (cache.size > MAX_ENTRIES) {
            val iterator = cache.entries.iterator()
            if (!iterator.hasNext()) return
            iterator.next()
            iterator.remove()
        }
    }

    /** await 但吞掉取消以外的异常：逆地理失败绝不能把页面带崩。 */
    private suspend fun <T> awaitQuietly(task: Deferred<T>): T? = try {
        task.await()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
