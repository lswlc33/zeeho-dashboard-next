// Runs the unchanged production cache with synthetic Android and shared-file-cache boundaries.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(folder, candidate))) {
      const file = path.join(folder, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const coroutine = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutine].join(path.delimiter);
const production = path.join(source, 'CouiVehicleImageCache.kt');
const code = readFileSync(production, 'utf8');
const avatarSheet = readFileSync(path.join(source, 'CouiAvatarSheet.kt'), 'utf8');
const legacySupport = readFileSync(path.join(source, 'CouiLegacySupport.kt'), 'utf8');
const profileAvatar = readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileAvatar.kt'), 'utf8');
const profileHost = readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileHost.kt'), 'utf8');
const mainActivity = readFileSync(path.join(source, 'CouiMainActivity.kt'), 'utf8');
assert.match(avatarSheet, /internal fun readOriginalAvatar\(context: Context, uri: Uri\): ByteArray\?/,'Avatar picker reads original bytes from the content URI');
assert.match(avatarSheet, /ContentResolver|contentResolver\.openInputStream/,'Avatar picker uses the content resolver');
assert.match(avatarSheet, /MAX_LOCAL_AVATAR_BYTES = 20 \* 1024 \* 1024/,'Local avatar retention has a bounded byte limit');
assert.match(avatarSheet, /saveLocalAvatar\(context, localAvatarBytes, localAvatarMimeType\)/,'Save action writes retained local bytes');
assert.match(avatarSheet, /contentScale = ContentScale\.Fit[\s\S]*?clipToCircle = false/,'Full-size avatar preview preserves the original aspect ratio without circular clipping');
assert.match(profileAvatar, /profileAvatarPolicy\(/, 'Shared profile avatar has an explicit request/display policy');
assert.match(profileAvatar, /shouldRequest = !hasImage && focused && identityCurrent && url\.isNotBlank\(\)/, 'Avatar requests require focus, current identity and a URL');
assert.match(profileAvatar, /AndroidMediaPublicCloud\(client, ::current\)/, 'Shared avatar uses the host media boundary');
assert.match(profileHost, /avatar = avatar \?: \{ avatarModifier -> ProfileRemoteAvatar\(/, 'Shared ProfileHost owns the avatar slot');
assert.match(mainActivity, /LocalMediaHostPort provides media/, 'Android host injects the media port');
assert.doesNotMatch(code, /\.recycle\(\)/, 'Cache never recycles shared bitmaps');
assert.doesNotMatch(code, /NetworkHttp|HttpURLConnection|URL\(/, 'Remote IO belongs to shared asset cache');
assert.match(code, /withContext\(Dispatchers\.Default\)/, 'Alpha scan runs in background');
for (const file of ['CouiCommonTopBar.kt', 'CouiSocialSheet.kt', 'CouiWallpaperMarket.kt', 'CouiWallpaperPage.kt', 'CouiWidgetCarProjection.kt', 'CouiLegacySupport.kt']) {
  assert.doesNotMatch(readFileSync(path.join(source, file), 'utf8'), /HomeVehicleImageCache\.load\([^,()]+\)/, file + ' must pass context');
}
const widget = readFileSync(path.join(source, 'CouiWidgetCarProjection.kt'), 'utf8');
assert.match(widget, /if \(!style\.use3d && style\.localPicFile != null\) image\.recycle\(\)/, 'Widget recycles independent local decode');
assert.match(widget, /else HomeVehicleImageCache\.load\(app, style\.picUrl\)/, 'Remote bitmap remains cache-owned');

const stubs = {
  "Context.kt": String.raw`package android.content
class Context { val applicationContext: Context get() = this }
`,
  "Clock.kt": String.raw`package android.os
object Build { object VERSION { var SDK_INT = 35 } }
object SystemClock { @Volatile var now = 100_000L; fun elapsedRealtime() = now }
`,
  "Graphics.kt": String.raw`package android.graphics
import java.io.File
import java.io.DataInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object GraphicsFixture {
    val pixels = ConcurrentHashMap<String, AtomicInteger>()
    val scanThreads = ConcurrentHashMap.newKeySet<String>()
    val recycled = AtomicInteger()
    @Volatile var beforeDecode: ((String) -> Unit)? = null
    @Volatile var beforeScan: ((Bitmap) -> Unit)? = null
    fun header(file: File): IntArray = DataInputStream(file.inputStream()).use { input -> IntArray(4) { input.readInt() } }
}
class Bitmap(val width: Int, val height: Int, val config: Config = Config.ARGB_8888, val alpha: Boolean = true) {
    enum class Config { ARGB_8888, HARDWARE }
    var isRecycled = false
    var generationId = 1
    var opaqueLeft = 0
    var opaqueTop = 0
    var opaqueRight = width
    var opaqueBottom = height
    var scans = 0
    val allocationByteCount: Int get() = width * height * 4
    fun hasAlpha() = alpha
    fun recycle() { isRecycled = true; GraphicsFixture.recycled.incrementAndGet() }
    override fun hashCode() = 7
    fun copy(target: Config, mutable: Boolean): Bitmap? = Bitmap(width, height, target, alpha).also {
        it.opaqueLeft = opaqueLeft; it.opaqueTop = opaqueTop; it.opaqueRight = opaqueRight; it.opaqueBottom = opaqueBottom
    }
    fun getPixels(row: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) {
        check(!isRecycled)
        scans++
        GraphicsFixture.beforeScan?.invoke(this)
        GraphicsFixture.scanThreads.add(Thread.currentThread().name)
        for (i in 0 until w) row[offset + i] =
            if (x + i in opaqueLeft until opaqueRight && y in opaqueTop until opaqueBottom) 0xff000000.toInt() else 0
    }
    companion object {
        fun createBitmap(source: Bitmap, left: Int, top: Int, width: Int, height: Int): Bitmap =
            if (left == 0 && top == 0 && width == source.width && height == source.height) source
            else Bitmap(width, height, source.config, source.alpha)
    }
}
object BitmapFactory {
    class Options {
        var inJustDecodeBounds = false
        var outWidth = -1
        var outHeight = -1
        var inSampleSize = 1
        var inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    fun decodeFile(path: String, options: Options): Bitmap? {
        val meta = GraphicsFixture.header(File(path))
        val valid = meta[0] == 0x53594e49
        if (options.inJustDecodeBounds) {
            options.outWidth = if (valid && meta[3] != 2) meta[1] else -1
            options.outHeight = if (valid && meta[3] != 2) meta[2] else -1
            return null
        }
        GraphicsFixture.pixels.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
        GraphicsFixture.beforeDecode?.invoke(path)
        if (!valid || meta[3] in 1..2) return null
        val sample = options.inSampleSize
        return Bitmap((meta[1] + sample - 1) / sample, (meta[2] + sample - 1) / sample)
    }
}
class ColorSpace {
    enum class Named { SRGB }
    companion object { fun get(name: Named) = ColorSpace() }
}
class ImageDecoder {
    var allocator = 0
    var sample = 1
    fun setTargetSampleSize(value: Int) { sample = value }
    fun setTargetColorSpace(colorSpace: ColorSpace) {}
    class Size(val width: Int, val height: Int)
    class Info(val size: Size)
    companion object {
        const val ALLOCATOR_SOFTWARE = 1
        fun createSource(file: File) = file
        fun decodeBitmap(file: File, listener: (ImageDecoder, Info, Any) -> Unit): Bitmap {
            val meta = GraphicsFixture.header(file)
            check(meta[0] == 0x53594e49)
            val decoder = ImageDecoder()
            listener(decoder, Info(Size(meta[1], meta[2])), Any())
            check(decoder.allocator == ALLOCATOR_SOFTWARE)
            return Bitmap((meta[1] + decoder.sample - 1) / decoder.sample, (meta[2] + decoder.sample - 1) / decoder.sample)
        }
    }
}
`,
  "Assets.kt": String.raw`package io.github.lswlc33.zeehowebnext
import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal object CouiVehicleAssetCache {
    enum class Kind { Image, Model, Resource }
    val requests = ConcurrentHashMap<String, AtomicInteger>()
    val invalidations = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile var provider: (String) -> File? = { null }
    fun file(context: Context, url: String, kind: Kind, identity: String = url): File? {
        check(kind == Kind.Image)
        requests.computeIfAbsent(url) { AtomicInteger() }.incrementAndGet()
        return provider(url)?.also { it.setLastModified(System.currentTimeMillis()) } // 真实磁盘缓存每次命中会刷新 LRU。
    }
    fun invalidate(context: Context, url: String, kind: Kind, expectedFile: File?, identity: String = url): Boolean {
        invalidations.computeIfAbsent(url) { AtomicInteger() }.incrementAndGet()
        return true
    }
    fun calls(url: String) = requests[url]?.get() ?: 0
}
`,
  "Contract.kt": String.raw`package io.github.lswlc33.zeehowebnext
import android.content.Context
import android.graphics.Bitmap
import android.graphics.GraphicsFixture
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private var checks = 0
private fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }
private fun image(dir: File, name: String, w: Int = 100, h: Int = 80, flags: Int = 0): File =
    File(dir, name).also { it.writeBytes(ByteBuffer.allocate(16).putInt(0x53594e49).putInt(w).putInt(h).putInt(flags).array()) }
private fun field(name: String): Any? =
    HomeVehicleImageCache.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(HomeVehicleImageCache)

fun main() = runBlocking {
    val dir = Files.createTempDirectory("coui-image-fixture-").toFile()
    val context = Context()
    val good = image(dir, "good")
    try {
        val avatar = "https://synthetic.invalid/avatar"
        val avatarFile = image(dir, "avatar", 83, 71)
        CouiVehicleAssetCache.provider = { avatarFile }
        val original = HomeVehicleImageCache.loadAvatar(context, avatar)
        verify(original?.width == 83, "avatar first read")
        verify(HomeVehicleImageCache.peekAvatar(avatar) === original, "fresh avatar memory reuse")
        SystemClock.now += HomeVehicleImageCache.AVATAR_MAX_AGE_MS
        verify(HomeVehicleImageCache.peekAvatar(avatar) == null, "same URL avatar expires at bounded memory age")
        val refreshed = image(dir, "avatar-fresh", 97, 79)
        check(avatarFile.setLastModified(System.currentTimeMillis() - HomeVehicleImageCache.AVATAR_MAX_AGE_MS - 10_000))
        CouiVehicleAssetCache.provider = { if ((CouiVehicleAssetCache.invalidations[avatar]?.get() ?: 0) < 2) avatarFile else refreshed }
        val replacement = HomeVehicleImageCache.loadAvatar(context, avatar)
        verify(replacement?.width == 97 && replacement !== original, "same URL avatar replaces expired disk and decode")
        verify(CouiVehicleAssetCache.calls(avatar) == 2 && CouiVehicleAssetCache.invalidations[avatar]?.get() == 2,
            "avatar refresh uses owner invalidation on cold read and expiry")
        verify(original?.isRecycled == false, "visible previous avatar is not recycled")
        verify(HomeVehicleImageCache.loadAvatar(context, avatar) === replacement && CouiVehicleAssetCache.calls(avatar) == 2,
            "fresh replacement does not immediately fetch again")

        val generic = "https://synthetic.invalid/generic-no-avatar-ttl"
        CouiVehicleAssetCache.provider = { good }
        val genericBitmap = HomeVehicleImageCache.load(context, generic)
        SystemClock.now += HomeVehicleImageCache.AVATAR_MAX_AGE_MS * 2
        verify(HomeVehicleImageCache.load(context, generic) === genericBitmap && CouiVehicleAssetCache.calls(generic) == 1,
            "avatar TTL does not change ordinary vehicle bitmap caching")

        val waits = mutableListOf<Long>()
        var retryCalls = 0
        val recovered = CouiAvatarRecovery.load(pause = { waits += it; SystemClock.now += it }) {
            retryCalls++; if (retryCalls < 2) null else "recovered"
        }
        verify(recovered == "recovered" && retryCalls == 2 && waits == listOf(2_000L), "transient image retry recovers after backoff")
        retryCalls = 0; waits.clear()
        verify(CouiAvatarRecovery.load<String>(pause = { waits += it }) { retryCalls++; null } == null &&
            retryCalls == 3 && waits == listOf(2_000L, 5_000L), "permanent failure stops after three image attempts")
        val retryEntered = CompletableDeferred<Unit>()
        val retryRelease = CompletableDeferred<Unit>()
        retryCalls = 0
        val cancelledRetry = async {
            CouiAvatarRecovery.load<String>(pause = { retryEntered.complete(Unit); retryRelease.await() }) { retryCalls++; null }
        }
        retryEntered.await(); cancelledRetry.cancelAndJoin()
        verify(retryCalls == 1, "hiding lifecycle cancels pending retries")
        retryCalls = 0
        val lateEntered = CompletableDeferred<Unit>()
        val lateRelease = CompletableDeferred<Unit>()
        var published = false
        val late = async {
            CouiAvatarRecovery.load {
                retryCalls++
                withContext(NonCancellable) { lateEntered.complete(Unit); lateRelease.await(); "old account" }
            }?.let { published = true }
        }
        lateEntered.await(); late.cancel(); lateRelease.complete(Unit); late.join()
        verify(!published && retryCalls == 1, "cancelled identity cannot publish uncooperative late image")
        val integratedUrl = "https://synthetic.invalid/avatar-network-recovery"
        CouiVehicleAssetCache.provider = { if (CouiVehicleAssetCache.calls(integratedUrl) == 1) null else good }
        val integrated = CouiAvatarRecovery.load(pause = { SystemClock.now += it }) { HomeVehicleImageCache.loadAvatar(context, integratedUrl) }
        verify(integrated != null && CouiVehicleAssetCache.calls(integratedUrl) == 2,
            "actual image-cache cooldown permits bounded avatar recovery")

        GraphicsFixture.pixels.clear() // 以下原有通用缓存用例使用独立解码计数。
        val same = "https://synthetic.invalid/same"
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        CouiVehicleAssetCache.provider = { if (it == same) { entered.countDown(); check(release.await(3, TimeUnit.SECONDS)) }; good }
        val first = async(Dispatchers.Default) { HomeVehicleImageCache.load(context, same) }
        check(entered.await(3, TimeUnit.SECONDS))
        val siblings = (0 until 16).map { async(Dispatchers.Default) { HomeVehicleImageCache.load(context, same) } }
        release.countDown()
        val shared = first.await()
        verify(shared != null, "shared decode succeeds")
        verify(siblings.awaitAll().all { it === shared }, "same URL returns one decoded identity")
        verify(CouiVehicleAssetCache.calls(same) == 1, "same URL fetch/decode is merged")
        verify(HomeVehicleImageCache.peek(same) === shared, "memory peek")
        verify(GraphicsFixture.pixels[good.path]?.get() == 1, "same URL pixel decode occurs once")

        val both = CountDownLatch(2)
        val parallelRelease = CountDownLatch(1)
        CouiVehicleAssetCache.provider = { both.countDown(); check(parallelRelease.await(3, TimeUnit.SECONDS)); good }
        val a = async(Dispatchers.Default) { HomeVehicleImageCache.load(context, "https://synthetic.invalid/parallel-a") }
        val b = async(Dispatchers.Default) { HomeVehicleImageCache.load(context, "https://synthetic.invalid/parallel-b") }
        val concurrent = both.await(2, TimeUnit.SECONDS)
        parallelRelease.countDown()
        a.await(); b.await()
        verify(concurrent, "different URL IO starts concurrently")

        val transient = "https://synthetic.invalid/transient"
        CouiVehicleAssetCache.provider = { null }
        verify(HomeVehicleImageCache.load(context, transient) == null, "failure returns null")
        verify(HomeVehicleImageCache.load(context, transient) == null && CouiVehicleAssetCache.calls(transient) == 1, "short failure cooldown suppresses retry storm")
        SystemClock.now += 1_501
        CouiVehicleAssetCache.provider = { good }
        verify(HomeVehicleImageCache.load(context, transient) != null && CouiVehicleAssetCache.calls(transient) == 2, "transient failure recovers after 1.5 seconds")

        val cancelUrl = "https://synthetic.invalid/cancel"
        val cancelledEntered = CountDownLatch(1)
        val cancelledRelease = CountDownLatch(1)
        CouiVehicleAssetCache.provider = { cancelledEntered.countDown(); check(cancelledRelease.await(3, TimeUnit.SECONDS)); null }
        val cancelled = async(Dispatchers.Default) { HomeVehicleImageCache.load(context, cancelUrl) }
        check(cancelledEntered.await(3, TimeUnit.SECONDS))
        cancelled.cancel(); cancelledRelease.countDown()
        var propagated = false
        try { cancelled.await() } catch (_: CancellationException) { propagated = true }
        CouiVehicleAssetCache.provider = { good }
        verify(propagated && HomeVehicleImageCache.load(context, cancelUrl) != null, "cancellation propagates without poisoning failure cooldown")

        val bad = File(dir, "bad").also { it.writeBytes(ByteArray(16)) }
        val attempts = AtomicInteger()
        CouiVehicleAssetCache.provider = { if (attempts.getAndIncrement() == 0) bad else good }
        val corrupt = "https://synthetic.invalid/corrupt"
        verify(HomeVehicleImageCache.load(context, corrupt) != null, "corrupt managed image is replaced")
        verify(CouiVehicleAssetCache.calls(corrupt) == 2 && CouiVehicleAssetCache.invalidations[corrupt]?.get() == 1, "decoder invalidates owned generation then fetches once")
        CouiVehicleAssetCache.provider = { bad }
        val invalid = "https://synthetic.invalid/invalid"
        verify(HomeVehicleImageCache.load(context, invalid) == null && CouiVehicleAssetCache.calls(invalid) == 2, "permanent corrupt endpoint stops after one replacement")

        val odd = image(dir, "odd", 2561, 100)
        CouiVehicleAssetCache.provider = { odd }
        val oddBitmap = HomeVehicleImageCache.load(context, "https://synthetic.invalid/odd")!!
        verify(oddBitmap.width <= 1280 && oddBitmap.height <= 1280, "odd dimension sample obeys 1280 cap")
        val huge = image(dir, "huge", 8193, 100)
        CouiVehicleAssetCache.provider = { huge }
        verify(HomeVehicleImageCache.load(context, "https://synthetic.invalid/huge") == null && GraphicsFixture.pixels[huge.path] == null, "8192 dimension guard precedes pixel allocation")
        val area = image(dir, "area", 8000, 6000)
        CouiVehicleAssetCache.provider = { area }
        verify(HomeVehicleImageCache.load(context, "https://synthetic.invalid/area") == null && GraphicsFixture.pixels[area.path] == null, "40MP guard precedes pixel allocation")
        val webp = image(dir, "webp", 2500, 1200, 1)
        CouiVehicleAssetCache.provider = { webp }
        verify(HomeVehicleImageCache.load(context, "https://synthetic.invalid/webp")!!.width <= 1280, "ImageDecoder software WebP fallback")
        val unknown = image(dir, "unknown", 1500, 700, 2)
        CouiVehicleAssetCache.provider = { unknown }
        verify(HomeVehicleImageCache.load(context, "https://synthetic.invalid/webp-unknown")!!.width <= 1280, "WebP fallback validates its own header when bounds unavailable")
        val fallbackBomb = image(dir, "fallback-bomb", 8193, 100, 2)
        CouiVehicleAssetCache.provider = { fallbackBomb }
        verify(HomeVehicleImageCache.load(context, "https://synthetic.invalid/fallback-bomb") == null, "fallback dimension defense")
        Build.VERSION.SDK_INT = 27
        CouiVehicleAssetCache.provider = { webp }
        verify(HomeVehicleImageCache.load(context, "https://synthetic.invalid/api27-webp") == null, "API27 skips unavailable ImageDecoder")
        Build.VERSION.SDK_INT = 35

        val local = image(dir, "local", 1024, 700)
        val localFirst = HomeVehicleImageCache.local(local)
        verify(localFirst != null && HomeVehicleImageCache.peekLocal(local) === localFirst, "local cache memory lookup")
        verify(HomeVehicleImageCache.local(local) === localFirst && GraphicsFixture.pixels[local.path]?.get() == 1, "local decode reused")
        image(dir, "local", 900, 700)
        local.setLastModified(local.lastModified() + 5_000)
        verify(HomeVehicleImageCache.peekLocal(local) == null && HomeVehicleImageCache.local(local) !== localFirst, "mtime invalidates local decode")
        local.appendBytes(byteArrayOf(0))
        verify(HomeVehicleImageCache.peekLocal(local) == null, "size invalidates local decode")
        val changing = image(dir, "changing")
        GraphicsFixture.beforeDecode = { path ->
            if (path == changing.path) { image(dir, "changing", 91, 80); changing.setLastModified(changing.lastModified() + 5_000) }
        }
        verify(HomeVehicleImageCache.local(changing) == null && HomeVehicleImageCache.peekLocal(changing) == null, "overwrite during decode never publishes stale file stamp")
        GraphicsFixture.beforeDecode = null
        verify(HomeVehicleImageCache.local(changing)?.width == 91, "changed file can immediately decode")
        val largeLocal = image(dir, "large-local").also { java.io.RandomAccessFile(it, "rw").use { output -> output.setLength(4L * 1024 * 1024) } }
        verify(HomeVehicleImageCache.local(largeLocal) != null, "local retains existing 8MiB import allowance")
        CouiVehicleAssetCache.provider = { largeLocal }
        verify(HomeVehicleImageCache.load(context, "https://synthetic.invalid/too-large") == null, "remote retains 3MiB bound")

        val alpha = Bitmap(100, 100).also { it.opaqueLeft = 20; it.opaqueTop = 10; it.opaqueRight = 80; it.opaqueBottom = 90 }
        verify(HomeVehicleImageCache.peekHero(alpha) == null, "alpha bitmap stays pending before framing")
        val heroes = (0 until 12).map { async { HomeVehicleImageCache.hero(alpha) } }.awaitAll()
        val framed = heroes.first()
        verify(framed.width == 62 && framed.height == 82 && heroes.all { it === framed }, "hero trims with 1 percent rim and merges source")
        verify(alpha.scans == 100 && HomeVehicleImageCache.peekHero(alpha) === framed, "hero alpha scan cached")
        verify(GraphicsFixture.scanThreads.none { it == "main" }, "alpha scan runs off main")
        val collision = Bitmap(100, 100).also { it.opaqueLeft = 40; it.opaqueTop = 40; it.opaqueRight = 60; it.opaqueBottom = 60 }
        verify(HomeVehicleImageCache.peekHero(collision) == null && HomeVehicleImageCache.hero(collision).width == 22, "source identity protects colliding bitmap hashes")
        alpha.generationId++
        verify(HomeVehicleImageCache.peekHero(alpha) == null, "mutated source generation invalidates crop")
        HomeVehicleImageCache.hero(alpha)
        val opaque = Bitmap(100, 100, alpha = false)
        verify(HomeVehicleImageCache.peekHero(opaque) === opaque && HomeVehicleImageCache.hero(opaque) === opaque && opaque.scans == 0, "opaque images skip alpha scan")
        val empty = Bitmap(100, 100).also { it.opaqueRight = 0; it.opaqueBottom = 0 }
        verify(HomeVehicleImageCache.hero(empty) === empty, "fully transparent source preserves original")
        val hardware = Bitmap(100, 100, Bitmap.Config.HARDWARE).also { it.opaqueLeft = 10; it.opaqueTop = 10; it.opaqueRight = 90; it.opaqueBottom = 90 }
        verify(HomeVehicleImageCache.hero(hardware).config == Bitmap.Config.ARGB_8888, "hardware hero uses readable software copy")

        val interrupted = Bitmap(100, 100).also { it.opaqueLeft = 40; it.opaqueRight = 60 }
        val scanEntered = CountDownLatch(1)
        val scanRelease = CountDownLatch(1)
        GraphicsFixture.beforeScan = { if (it === interrupted && it.scans == 1) { scanEntered.countDown(); check(scanRelease.await(3, TimeUnit.SECONDS)) } }
        val interruptedJob = async(Dispatchers.Default) { HomeVehicleImageCache.hero(interrupted) }
        check(scanEntered.await(3, TimeUnit.SECONDS))
        interruptedJob.cancel(); scanRelease.countDown()
        try { interruptedJob.await() } catch (_: CancellationException) {}
        GraphicsFixture.beforeScan = null
        verify(HomeVehicleImageCache.peekHero(interrupted) == null && HomeVehicleImageCache.hero(interrupted).width == 22, "cancelled alpha scan can retry without partial cache")
        val retained = HomeVehicleImageCache.peek(same)!!
        retained.recycle()
        verify(HomeVehicleImageCache.peek(same) == null, "defensive recycled remote lookup rejection")
        alpha.recycle()
        verify(HomeVehicleImageCache.peekHero(alpha) == null, "recycled source never returns cached crop")

        val recycledBefore = GraphicsFixture.recycled.get()
        val tinySources = List(140) { Bitmap(10, 10) }
        for (source in tinySources) HomeVehicleImageCache.hero(source)
        verify(tinySources.count { HomeVehicleImageCache.peekHero(it) != null } <= 128, "tiny bitmap cache entry count bounded")
        val largeSources = List(8) { Bitmap(1200, 1200).also { it.opaqueLeft = 590; it.opaqueTop = 590; it.opaqueRight = 610; it.opaqueBottom = 610 } }
        for (source in largeSources) HomeVehicleImageCache.hero(source)
        verify(largeSources.count { HomeVehicleImageCache.peekHero(it) != null } <= 4, "tiny crop cannot retain unlimited large originals")
        verify((field("memoryBytes") as Long) <= 24L * 1024 * 1024, "weighted cache memory limit")
        verify(GraphicsFixture.recycled.get() == recycledBefore, "eviction never recycles caller-held bitmap")
        verify((field("flights") as Map<*, *>).isEmpty(), "completed and cancelled flights release keyed state")
        println("Avatar + vehicle image cache: " + checks + " checks passed; unchanged production source with synthetic Android/file-cache fixtures")
    } finally { dir.deleteRecursively() }
}
`
};

const temp = mkdtempSync(path.join(tmpdir(), 'coui-avatar-cache-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
try {
  const sources = [production, path.join(source, 'CouiAvatarRecovery.kt')];
  for (const [name, content] of Object.entries(stubs)) {
    const file = path.join(temp, name);
    writeFileSync(file, content);
    sources.push(file);
  }
  const runtime = [classes, std, annotations, coroutine].join(path.delimiter);
  function run(args) {
    const result = spawnSync(java, args, { encoding: 'utf8', windowsHide: true, timeout: 90000, maxBuffer: 3 * 1024 * 1024 });
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Vehicle image cache contract failed');
  }
  run(['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', runtime, '-d', classes, ...sources]);
  run(['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-Xmx256m', '-cp', runtime, 'io.github.lswlc33.zeehowebnext.ContractKt']);
} finally {
  assert.equal(path.dirname(path.resolve(temp)), path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-avatar-cache-'));
  rmSync(temp, { recursive: true, force: true });
}
