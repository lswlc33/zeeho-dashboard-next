package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** 账号与车辆属主分别核对；相同 ID 更新 token/UID 也不能接受旧 state。 */
internal fun couiWidgetIdentityMatches(state: CouiState, session: NativeStore.Session): Boolean {
    val account = state.account ?: return false
    val vehicle = state.vehicle ?: return false
    val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return false
    return !state.demo && session.vehicleReady() && state.selectedVin == vehicle.vin && session.vin == vehicle.vin &&
        session.accountId == account.id && session.token == account.token && session.uid == account.userid &&
        session.vehicleAccountId == owner.id && session.vehicleToken == owner.token && session.vehicleUid == owner.userid
}

/** 后台任务仅保留应用 context；结束时释放仓库 provider，不持有页面。 */
internal class CouiWidgetProjectionGuard(
    context: Context,
    private val session: NativeStore.Session,
    private val choice: CouiVehicleStyle.Choice,
    private val local: java.io.File?,
    private val stamp: Pair<Long, Long>?,
    @Volatile private var identityCurrent: (() -> Boolean)?,
) : java.util.function.BooleanSupplier {
    private val app = context.applicationContext
    private val alive = AtomicBoolean(true)
    override fun getAsBoolean(): Boolean {
        return alive.get() && identityCurrent?.invoke() == true && NativeStore.sameVehicle(app, session) &&
            CouiVehicleStyle.read(app, session.vin) == choice &&
            local?.let { it.lastModified() to it.length() } == stamp
    }
    fun close() { alive.set(false); identityCurrent = null }
}

/** 将当前立绘（含 3D 的官方静态回退）投影成小组件缩略图；身份、仓库代次或选择变化立即废弃。 */
internal suspend fun syncCouiWidgetCar(
    context: Context,
    state: CouiState,
    // 两参入口兼容原有隔离 fixture；实际页面必须提供 repository 当前 state。
    stateProvider: () -> CouiState = { state },
) {
    val app = context.applicationContext
    val session = withContext(Dispatchers.IO) { NativeStore.snapshot(app) }
    if (!couiWidgetIdentityMatches(state, session)) return
    projectWidgetCar(app, session, CouiVehicleStyle.read(app, session.vin), state.obj("vehicle_home")) {
        val now = stateProvider()
        now.accountEpoch == state.accountEpoch && now.vehicleEpoch == state.vehicleEpoch &&
            couiWidgetIdentityMatches(now, session)
    }
}

internal suspend fun projectWidgetCar(
    app: Context,
    session: NativeStore.Session,
    choice: CouiVehicleStyle.Choice,
    home: JSONObject,
    presetPictureSaved: Boolean = false,
    identityCurrent: () -> Boolean,
) {
    val local = CouiVehicleArtStore.stream(app, session.vin, false)
    val stamp = local?.let { it.lastModified() to it.length() }
    val guard = CouiWidgetProjectionGuard(app, session, choice, local, stamp, identityCurrent)
    if (!guard.getAsBoolean()) { guard.close(); return }
    try {
        // 取到新图才写投影；取不到保留旧图。协程取消仍必须原样上抛，禁止写入。
        val data = try {
            val resolved = withContext(Dispatchers.IO) { CouiVehicleStyle.resolve(app, session.vin, home) }
            // 仅本次保存的 2D 预设有对应的本地副本，不能借用上一次自定义图片。
            val style = if (presetPictureSaved && !resolved.use3d && resolved.source == CouiVehicleStyle.Source.Repo)
                resolved.copy(localPicFile = local) else resolved
            // 3D 选择不能把用户的 2D 通道投进小组件：RemoteViews 只能承载 Bitmap，
            // 因此读取同一 Style 的官方静态回退图。自定义 2D 仍只读 picture 通道。
            // 用户要求「无论如何都要有图片显示」：取图失败时**保留上一张投影**，不再写空 dataUrl
            // 把已有图删掉（旧实现会把唯一那张图清掉，桌面就只剩空白）。
            // 官方 2D 也由前台同步；不能只依赖后台 Poller，否则缺缓存时会一直显示包内占位图。
            val shouldProject = style.use3d || style.source in setOf(
                CouiVehicleStyle.Source.Official, CouiVehicleStyle.Source.Custom, CouiVehicleStyle.Source.Repo,
            )
            if (shouldProject) {
                val image = if (!style.use3d && style.localPicFile != null) withContext(Dispatchers.IO) {
                    val file = style.localPicFile
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192 && bounds.outWidth.toLong() * bounds.outHeight <= 40_000_000)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
                    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                } else HomeVehicleImageCache.load(app, style.picUrl)
                if (image == null) null else withContext(Dispatchers.IO) {
                    try {
                        val scale = minOf(1f, 420f / image.width, 280f / image.height)
                        val resized = Bitmap.createScaledBitmap(image, maxOf(1, (image.width * scale).toInt()), maxOf(1, (image.height * scale).toInt()), true)
                        try {
                            val bytes = ByteArrayOutputStream()
                            check(resized.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                            require(bytes.size() <= 512 * 1024)
                            "data:image/png;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                        } finally { if (resized !== image) resized.recycle() }
                    } finally { if (!style.use3d && style.localPicFile != null) image.recycle() }
                }
            } else null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        if (!guard.getAsBoolean()) return
        // null 表示这次没拿到新图：保留既有投影，等下一次有图再覆盖。
        val dataUrl = data ?: return
        val nav = "coui-widget-car"
        val payload = JSONObject().put("navId", nav).put("vin", session.vin).put("frame", session.vehicleEpoch).put("dataUrl", dataUrl)
        val ticket = WidgetCar.beginCustom(app, payload.toString(), nav, guard, { WidgetProviders.updateAll(app) })
        if (ticket.isEmpty()) return
        withTimeoutOrNull(10_000) {
            while (guard.getAsBoolean()) {
                when (WidgetCar.pollCustom(ticket)) { "pending" -> delay(100); else -> return@withTimeoutOrNull }
            }
        }
    } finally { guard.close() }
}
