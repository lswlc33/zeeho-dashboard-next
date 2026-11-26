@file:OptIn(ExperimentalScrollBarApi::class)

package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.TabRowWithContour
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.VerticalScrollBar
import io.github.suqi8.coui.kmp.basic.rememberScrollBarAdapter
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Reset
import io.github.suqi8.coui.kmp.icon.extended.Tune
import io.github.suqi8.coui.kmp.interfaces.ExperimentalScrollBarApi
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import io.github.suqi8.coui.kmp.basic.PullToRefresh
import io.github.suqi8.coui.kmp.icon.extended.Refresh

private data class WallRow(
    val id: String,
    val name: String,
    val raw: JSONObject,
    /** 是否为当前车机正在使用的壁纸（原版 useState/isUse/using）。 */
    val inUse: Boolean = false,
    /** 16:9 缩略图地址（thumbUrl 优先，官方 OSS 追加 resize 参数）。 */
    val thumb: String = "",
)
private typealias WallFrame = WallpaperIdentity
private data class WallAction(
    val kind: String, val frame: WallFrame, val row: WallRow? = null,
    val name: String = "", val main: CouiWallpaperUpload.Image? = null, val speed: CouiWallpaperUpload.Image? = null,
)
private data class WallPage(val rows: List<WallRow>, val complete: Boolean)

/** Upload, review and application are separate explicit actions, all bound to the captured owner. */
@Composable
fun CouiWallpaperPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val lifecycleScope = rememberCoroutineScope()
    val nativeSession = rememberWallpaperSession(state)
    val canvas = couiWallpaperCanvas(state)
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val frameKey = listOf(state.demo, state.account, owner, state.selectedVin, state.accountEpoch, state.vehicleEpoch, nativeSession?.epoch, nativeSession?.vehicleEpoch)
    val scope = remember(frameKey) { CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job])) }
    DisposableEffect(scope) { onDispose { scope.cancel() } }
    var frame by remember(frameKey) { mutableStateOf<WallFrame?>(null) }
    var rows by remember(frameKey) { mutableStateOf(emptyList<WallRow>()) }
    var selected by remember(frameKey) { mutableStateOf<WallRow?>(null) }
    var feedback by remember(frameKey) { mutableStateOf(0) }
    var reason by remember(frameKey) { mutableStateOf("") }
    var loading by remember(frameKey) { mutableStateOf(false) }
    var busy by remember(frameKey) { mutableStateOf(false) }
    var refresh by remember(frameKey) { mutableIntStateOf(0) }
    var name by remember(frameKey) { mutableStateOf("") }
    var main by remember(frameKey) { mutableStateOf<CouiWallpaperUpload.Image?>(null) }
    var speed by remember(frameKey) { mutableStateOf<CouiWallpaperUpload.Image?>(null) }
    var target by remember(frameKey) { mutableStateOf("") }
    var imageBusy by remember(frameKey) { mutableStateOf(false) }
    var attempted by remember(frameKey) { mutableStateOf(false) }
    // 发布到车友商城：选中要发布的作品后弹人机验证面板（Turnstile），验证通过才提交。
    var publishTarget by remember(frameKey) { mutableStateOf<Pair<WallFrame, WallRow>?>(null) }
    var publishSiteKey by remember(frameKey) { mutableStateOf("") }
    var publishBusy by remember(frameKey) { mutableStateOf(false) }
    var publishFeedback by remember(frameKey) { mutableStateOf(0) }
    var publishMessage by remember(frameKey) { mutableStateOf("") }
    // 新建壁纸编辑器默认收起，点底部工具栏「新建壁纸」才展开（原版是二级 layer，这里内联）。
    var editorOpen by remember(frameKey) { mutableStateOf(false) }
    // 0 = 我的壁纸，1 = 壁纸商城（原 marketOpen 布尔量换成页签索引，行为仍是整页切换）。
    var tab by remember(frameKey) { mutableIntStateOf(0) }
    // 顶栏实验性壁纸入口：独立页面，返回时仍停在当前页签。
    var experimentalOpen by remember(frameKey) { mutableStateOf(false) }
    var pending by remember(frameKey) { mutableStateOf<WallAction?>(null) }
    var progress by remember(frameKey) { mutableStateOf<Float?>(null) }
    var operationJob by remember { mutableStateOf<Job?>(null) }
    val listState = rememberLazyListState()
    DisposableEffect(frameKey) { onDispose { operationJob?.cancel() } }

    LaunchedEffect(frameKey) {
        val account = state.account
        if (state.demo || account == null || owner == null || state.vehicle == null) return@LaunchedEffect
        val session = nativeSession ?: return@LaunchedEffect
        val captured = captureWallpaperIdentity(state, session) ?: return@LaunchedEffect
        if (wallCurrent(repository, captured)) frame = captured
    }
    fun localRows(list: List<WallRow>, cloud: Boolean = false): List<WallRow> {
        val session = nativeSession ?: return list
        if (cloud) CouiWallpaperReceipt.reconcile(session, list.filter { it.inUse }.map { it.id }.toSet())
        val id = CouiWallpaperReceipt.using(session) ?: return list
        return list.map { it.copy(inUse = it.id == id) }
    }
    var nativePending by remember { mutableStateOf<Pair<WallFrame, WallRow>?>(null) }
    val nativeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val action = nativePending; nativePending = null
        if (action != null && result.resultCode == android.app.Activity.RESULT_OK && wallCurrent(repository, action.first) &&
            CouiWallpaperReceipt.consume(result.data, action.first.session, action.second.id)) {
            // 先呈现车机确认的状态；云同步失败/刷回旧列表都不能撤销本地 VERIFIED。
            rows = localRows(rows)
            selected = selected?.let { it.copy(inUse = it.id == action.second.id) }
            operationJob = scope.launch {
                busy = true
                try {
                    val synced = syncVerifiedWallpaper(repository, action.first.session, action.second.id) { wallCurrent(repository, action.first) }
                    if (wallCurrent(repository, action.first)) feedback = if (synced || repository.state.value.vehicle?.raw?.optString("sharedFlag") in setOf("1", "true")) R.string.cwp_local_verified else R.string.cwp_cloud_pending
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { if (wallCurrent(repository, action.first)) feedback = R.string.cwp_cloud_pending }
                finally { busy = false }
                refresh++
            }
        }
    }
    LaunchedEffect(frame, refresh, state.demo) {
        if (state.vehicle == null) return@LaunchedEffect
        if (!state.demo && frame == null) return@LaunchedEffect
        loading = true
        try {
            val captured = frame
            val reply = repository.call("wallpaper_page", mapOf("pageNum" to "1", "pageSize" to "50"))
            if (!state.demo && (captured == null || !wallCurrent(repository, captured))) return@LaunchedEffect
            val page = if (reply.ok) wallPage(reply.data) else null
            if (page == null) feedback = R.string.cw_error else rows = localRows(page.rows, cloud = true)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = R.string.cw_error }
        finally { loading = false }
    }
    LaunchedEffect(selected?.id, frame) {
        val captured = frame ?: return@LaunchedEffect
        val item = selected ?: return@LaunchedEffect
        try {
            if (!wallCurrent(repository, captured)) return@LaunchedEffect
            val result = repository.call("wallpaper_detail", mapOf("wallpaperId" to item.id))
            if (result.ok && wallCurrent(repository, captured) && selected?.id == item.id) {
                val raw = wallDetail(result.data)
                if (raw != null && wallId(raw) == item.id) selected = item.copy(raw = raw)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = R.string.cw_error }
    }
    var pickedFrame by remember { mutableStateOf<Triple<WallFrame, WallpaperCanvas, String>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val picked = pickedFrame; pickedFrame = null
        val captured = picked?.first
        val area = picked?.third
        val size = picked?.second
        if (uri != null && captured != null && size != null && wallCurrent(repository, captured) && area in setOf("main", "speed")) {
            operationJob = scope.launch {
                imageBusy = true
                try {
                    val image = withTimeout(30_000) { CouiWallpaperUpload.cropLocal(context, uri,
                        if (area == "main") size.width else size.speed.pixelWidth,
                        if (area == "main") size.height else size.speed.pixelHeight, 1f, 0f, 0f,
                        isCurrent = { wallCurrent(repository, captured) }, png = false) }
                    if (!wallCurrent(repository, captured)) return@launch
                    if (area == "main") main = image else speed = image
                    if (name.isBlank()) name = context.getString(R.string.cw_name_default)
                    attempted = false
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { feedback = R.string.cw_size_error }
                finally { imageBusy = false }
            }
        }
    }

    fun choose(area: String) {
        val captured = frame ?: return
        val size = canvas ?: return
        if (!wallCurrent(repository, captured)) return
        pickedFrame = Triple(captured, size, area)
        picker.launch(arrayOf("image/*"))
    }

    suspend fun execute(action: WallAction) {
        val captured = action.frame
        fun checkCurrent() {
            check(wallCurrent(repository, captured)) { "STALE_WALLPAPER" }
            check(action.kind == "native" || repository.state.value.vehicle?.raw?.optString("sharedFlag") !in setOf("1", "true")) { "SHARED_WALLPAPER" }
        }
        busy = true; feedback = 0; reason = ""
        try {
            checkCurrent()
            when (action.kind) {
                "upload" -> {
                    val image = action.main ?: return
                    attempted = true
                    val material = image.bytes.sha256Hex() + "|" + action.speed?.bytes?.sha256Hex().orEmpty()
                    val ticket = (captured.owner.userid + "|" + captured.vin + "|" + material).toByteArray().sha256Hex()
                    val recorded = withContext(Dispatchers.IO) {
                        synchronized(NativeStore.LOCK) {
                            val store = context.getSharedPreferences("coui_wallpaper_upload_attempts", Context.MODE_PRIVATE)
                            wallCurrent(repository, captured) && !store.getBoolean(ticket, false) && store.edit().putBoolean(ticket, true).commit()
                        }
                    }
                    if (!recorded) { feedback = R.string.cw_upload_unknown; return }
                    val result = CouiWallpaperUpload.upload(captured.vin, captured.owner.token, action.name, image, action.speed, canvas ?: return) {
                        wallpaperCloudWritable(repository.state.value, captured)
                    }
                    checkCurrent()
                    if (result.unknown) { feedback = R.string.cw_upload_unknown; return }
                    if (!result.accepted) { feedback = R.string.cw_error; return }
                    feedback = R.string.cw_uploaded
                    val read = repository.call("wallpaper_detail", mapOf("wallpaperId" to result.wallpaperId))
                    checkCurrent()
                    val raw = if (read.ok) wallDetail(read.data) else null
                    if (raw != null && wallId(raw) == result.wallpaperId) {
                        selected = WallRow(result.wallpaperId, action.name, raw)
                        when (wallAudit(raw)) {
                            // 审核通过是正常态，不提示（用户要求：只提示失败）。
                            // 列表刷新后新壁纸自然出现在网格里，不需要额外一条「审核通过」文案。
                            1 -> feedback = 0
                            2 -> { feedback = R.string.cw_audit_rejected; reason = raw.optString("reason").takeUnless { it == "null" }.orEmpty() }
                            else -> feedback = R.string.cw_audit_unknown
                        }
                    } else feedback = R.string.cw_audit_unknown
                    refresh++
                }
                "delete" -> {
                    val item = action.row ?: return
                    val sent = repository.call("wallpaper_delete", mapOf("wallpaperId" to item.id), isCurrent = { wallpaperCloudWritable(repository.state.value, captured) })
                    checkCurrent()
                    if (!wallpaperMutationAccepted(sent)) { feedback = R.string.cw_delete_failed; return }
                    val reply = repository.call("wallpaper_page", mapOf("pageNum" to "1", "pageSize" to "50"))
                    checkCurrent()
                    val page = if (reply.ok) wallPage(reply.data) else null
                    if (page != null && page.complete && page.rows.none { it.id == item.id }) CouiWallpaperReceipt.deleted(captured.session, item.id)
                    if (page != null) rows = localRows(page.rows, cloud = true)
                    feedback = if (page != null && page.complete && page.rows.none { it.id == item.id }) R.string.cw_deleted else R.string.cw_delete_unconfirmed
                    selected = null
                }
                "restore" -> {
                    // 原版恢复默认就是同一条 wallpaper_use，wallpaperId 传字符串 "0"。
                    val sent = repository.call("wallpaper_use", body = JSONObject().put("wallpaperId", "0").put("vinNo", captured.vin), isCurrent = { wallpaperCloudWritable(repository.state.value, captured) })
                    checkCurrent()
                    feedback = if (wallpaperMutationAccepted(sent)) R.string.cw_restore_sent else R.string.cw_progress_unknown
                    if (wallpaperMutationAccepted(sent)) { CouiWallpaperReceipt.clear(captured.session); refresh++ }
                }
                "apply", "native" -> {
                    val item = action.row ?: return
                    val read = repository.call("wallpaper_detail", mapOf("wallpaperId" to item.id))
                    checkCurrent()
                    val raw = if (read.ok) wallDetail(read.data) else null
                    if (raw == null || wallId(raw) != item.id || wallAudit(raw) != 1) { feedback = R.string.cw_audit_unknown; return }
                    selected = item.copy(raw = raw)
                    if (action.kind == "native") {
                        val h = repository.call("vehicle_home")
                        checkCurrent()
                        if (!h.ok) { feedback = R.string.cw_native_metadata; return }
                        val spec = runCatching { WallpaperActivity.Spec.parse(couiWallpaperNativeSpec(raw, h.obj(), captured.vin)) }.getOrNull()
                        if (spec == null || spec.profile == null) { feedback = R.string.cw_native_metadata; return }
                        checkCurrent()
                        val manual = repository.state.value.vehicle?.raw?.optString("sharedFlag") in setOf("1", "true")
                        val intent = WallpaperActivity.entryIntent(context, captured.session, spec, item.id, manual)
                        nativePending = captured to item
                        try { nativeLauncher.launch(intent) }
                        catch (failed: Exception) { WallpaperActivity.discardEntry(intent); nativePending = null; feedback = R.string.cw_native_not_supported }
                    } else {
                        val sent = repository.call("wallpaper_use", body = JSONObject().put("wallpaperId", item.id).put("vinNo", captured.vin), isCurrent = { wallpaperCloudWritable(repository.state.value, captured) })
                        checkCurrent()
                        if (!wallpaperMutationAccepted(sent)) { feedback = R.string.cw_progress_unknown; return }
                        CouiWallpaperReceipt.clear(captured.session)
                        val record = when (val data = sent.data) {
                            is JSONObject -> data.opt("jobId") ?: data.opt("recordId") ?: data.opt("id")
                            else -> data
                        }?.toString().orEmpty()
                        if (!record.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) { feedback = R.string.cw_progress_unknown; return }
                        feedback = R.string.cw_apply_accepted
                        for (i in 0 until 20) {
                            delay(1500); checkCurrent()
                            val result = repository.call("wallpaper_progress", mapOf("recordId" to record))
                            checkCurrent()
                            if (!result.ok || result.data !is JSONObject) continue
                            val data = result.obj()
                            val percent = listOf("percent", "progress", "rate", "schedule").firstNotNullOfOrNull {
                                val rawValue = data.opt(it)
                                if (rawValue is Number) rawValue.toDouble().takeIf(Double::isFinite) else if (rawValue is String) rawValue.toDoubleOrNull()?.takeIf(Double::isFinite) else null
                            }
                            progress = percent?.coerceIn(0.0, 100.0)?.div(100)?.toFloat()
                            val status = data.optString("status").ifBlank { data.optString("state").ifBlank { data.optString("progressStatus") } }.lowercase()
                            val failed = data.opt("success") == false || data.opt("failed") == true || status in setOf("fail", "failed", "failure", "error", "cancel", "canceled", "cancelled")
                            val success = !failed && (data.opt("success") == true || data.opt("succeeded") == true || status in setOf("success", "succeed", "succeeded", "ok"))
                            if (failed || success) {
                                if (success) {
                                    CouiWallpaperReceipt.clear(captured.session)
                                    rows = rows.map { it.copy(inUse = it.id == item.id) }
                                    selected = selected?.let { it.copy(inUse = it.id == item.id) }
                                }
                                feedback = if (success) R.string.cw_progress_success else R.string.cw_progress_failed
                                return
                            }
                            if (data.opt("done") == true || data.opt("finish") == true || percent != null && percent >= 100) break
                        }
                        feedback = R.string.cw_progress_timeout
                    }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = if (wallCurrent(repository, captured)) R.string.cw_progress_unknown else R.string.cw_stale }
        finally { busy = false }
    }

    val localWritable = frame != null && !state.demo && !busy && !loading && !imageBusy
    val writable = localWritable && state.vehicle?.raw?.optString("sharedFlag") !in setOf("1", "true")

    // 实验性壁纸是独立页（原版整屏 sheet），先于页签判断，返回时回到原页签。
    if (experimentalOpen) {
        CouiWallpaperExperimentalPage(repository, onBack = { experimentalOpen = false }, modifier = modifier)
        return
    }
    // 壁纸商城是同一页的第二个页签（原版 bindPageTabs），不是独立页面：
    // 所以商城侧也画同一个标题与页签栏，切页签不换标题、不多一个返回箭头。
    if (tab == 1) {
        CouiWallpaperMarketTab(
            repository = repository,
            onSwitchTab = { tab = 0; rows = localRows(rows); refresh++ },
            onBack = onBack,
            modifier = modifier,
        )
        return
    }
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loading || busy) { refresh++ }
    CouiPageScaffold(
        title = stringResource(R.string.cw_title),
        onBack = onBack,
        modifier = modifier,
        actions = {
            // 刷新统一放顶栏（用户要求取消按钮式刷新）；「我的壁纸」页同时支持下拉刷新。
            if (tab == 0) IconButton(onClick = { refresh++ }, enabled = !loading) {
                Icon(COUIIcons.Refresh, stringResource(R.string.cw_refresh))
            }
            // COUI 图标库里没有 flask/实验类图标，按约定退回 Tune + 文案说明。
            IconButton(onClick = { experimentalOpen = true }) {
                Icon(COUIIcons.Tune, stringResource(R.string.cw_exp_entry))
            }
        },
        topBarBottomContent = {
            // 两个页签：我的壁纸 / 壁纸商城（COUI 轮廓页签，胶囊底 + 选中滑块）。
            TabRowWithContour(
                tabs = listOf(stringResource(R.string.cw_tab_mine), stringResource(R.string.cw_tab_market)),
                selectedTabIndex = tab,
                onTabSelected = { tab = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp),
            )
        },
        floatingToolbar = {
            // CouiPageScaffold 在 floatingToolbar 槽位已 provide LocalMaterialBackdrop（录的是页面内容，
            // 不含工具栏自己），所以 materialEffect = true 直接吃到页面毛玻璃；backgroundModifier 留默认，
            // 避免再拿 panelBlur 重复采样页面。
            FloatingEditToolbar(
                visible = true,
                materialEffect = true,
            ) {
                // FloatingEditToolbar 的胶囊自己按 item 数量测量排布（FloatingNavigationBar 那套
                // 固定等宽 + 间距的几何），所以每个 item 必须是胶囊的**直接子节点**。
                // 之前把两个 item 包进一个 Row，胶囊只看到一个子节点 → 按「单项宽度」排版，
                // 里面的两个 item 又各自按自身宽度摆放，结果互相挤压、越出胶囊。这里直接平铺。
                FloatingEditToolbarItem(
                    onClick = { frame?.let { pending = WallAction("restore", it) } },
                    icon = COUIIcons.Reset,
                    label = stringResource(R.string.cw_restore_default),
                    enabled = writable,
                )
                FloatingEditToolbarItem(
                    onClick = {
                        editorOpen = !editorOpen
                        // 编辑器在列表靠上位置；展开时回到顶部，避免用户以为没反应。
                        if (editorOpen) scope.launch { listState.animateScrollToItem(0) }
                    },
                    icon = COUIIcons.Add,
                    label = stringResource(R.string.cw_new),
                    enabled = writable,
                )
            }
        },
    ) { page ->
        Box(Modifier.fillMaxSize()) {
            // 与 CouiPage 同一套用法：内容区先按顶栏高度下移，指示器才出现在顶栏下方而不是背后；
            // 列表自己只留底部内边距（顶部留白已由外层 Box 让出），避免重复叠加。
            val cp = page.contentPadding
            val topInset = cp.calculateTopPadding()
            val listPadding = PaddingValues(bottom = cp.calculateBottomPadding())
            Box(Modifier.fillMaxSize().padding(top = topInset)) {
            CouiPullToRefresh(isRefreshing = pullRefreshing, onRefresh = onPullRefresh) {
            LazyColumn(
                state = listState,
                modifier = Modifier.couiPageScroll(page),
                contentPadding = listPadding,
                flingBehavior = rememberCOUIFlingBehavior(),
            ) {
                if (loading || feedback != 0 || progress != null || busy) item("refresh") {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // 刷新只走顶栏图标 + 下拉手势：这里不再放「点一下刷新」的按钮，
                            // 只留加载/进度/结果这类状态提示（页内多一个刷新入口就是重复）。
                            if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), progress = null)
                            if (feedback != 0) BasicComponent(summary = if (feedback == R.string.cw_audit_rejected) context.getString(feedback, reason) else stringResource(feedback))
                            if (progress != null || busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), progress = progress)
                        }
                    }
                }
                if (state.demo) item("demo") { EmptyState(title = stringResource(R.string.cw_demo_readonly)) }
                else if (state.vehicle == null) item("missing") { EmptyState(title = stringResource(R.string.cw_no_vehicle)) }
                // ---- 新建壁纸编辑器（只有点工具栏「新建壁纸」才出现；上一版这里与常驻卡片重名会崩）----
                if (editorOpen && writable) item("upload") {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        CardListGroup {
                            item { BasicComponent(title = stringResource(R.string.cw_upload), summary = stringResource(R.string.cw_area_hint)) }
                            item { InputPreference(value = name, onValueChange = { name = it.take(80) }, title = stringResource(R.string.cw_name), maxCount = 80, enabled = writable) }
                            item { ArrowPreference(title = stringResource(R.string.cw_pick_main), summary = stringResource(R.string.cw_main_area), enabled = writable && canvas != null, onClick = { choose("main") }) }
                            main?.let { image -> item { WallPreview(image, R.string.cw_main_area) } }
                            item { ArrowPreference(title = stringResource(R.string.cw_pick_speed), summary = stringResource(R.string.cw_speed_area), enabled = writable && canvas != null, onClick = { choose("speed") }) }
                            speed?.let { image -> item { WallPreview(image, R.string.cw_speed_area) } }
                            item { LoadingButton(text = stringResource(R.string.cw_upload_send), loadingText = stringResource(R.string.cw_uploading), isLoading = busy || imageBusy,
                                enabled = writable && main != null && name.isNotBlank() && !attempted, onClick = {
                                    frame?.let { pending = WallAction("upload", it, name = name.trim(), main = main, speed = speed) }
                                }, modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                        }
                    }
                }
                // ---- 壁纸网格：三列缩略图（16:9 + 名称 + 审核态），提高同屏展示效率 ----
                item("grid_head") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.cw_count, rows.size),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        if (loading) CompProgressIndicator(type = CompProgressIndicatorType.Small)
                    }
                }
                if (rows.isEmpty() && !loading) item("empty") { EmptyState(title = stringResource(R.string.cw_empty)) }
                item("grid") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // LazyColumn 里嵌 LazyVerticalGrid 会失去父级滚动权重；按 3 张一行分块，
                        // 每块 Row + weight(1f) 三等分，列宽必定一致（FlowRow 的 weight 会挤成一行）。
                        rows.sortedByDescending { it.inUse }.chunked(3).forEach { group ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                group.forEach { row ->
                                    WallCard(
                                        row = row,
                                        auditText = wallAuditText(context, row.raw),
                                        onClick = { selected = row },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(3 - group.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                // 悬浮工具栏会盖住底部内容，尾留白保证最后一行能滚出来。
                item(key = "coui_page_tail") { Spacer(Modifier.height(110.dp)) }
            }
            }
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                trackPadding = page.contentPadding,
            )
            // ---- 详情：原版是全屏 sheet，这里用底部面板承载（点三列网格的任意卡片即打开）----
            val active = selected
            CouiBottomSheet(
                show = active != null,
                title = active?.name?.ifBlank { context.getString(R.string.cw_unnamed) },
                onDismiss = { selected = null },
            ) {
                if (active != null) WallDetailCard(
                    row = active,
                    auditText = wallAuditText(context, active.raw),
                    mainUrl = wallAreaUrl(active.raw, 2).ifBlank { wallImageUrls(active.raw).firstOrNull().orEmpty() },
                    speedUrl = wallAreaUrl(active.raw, 1).ifBlank { wallImageUrls(active.raw).getOrNull(1).orEmpty() },
                    writable = writable && wallAudit(active.raw) == 1,
                    nativeWritable = localWritable && wallAudit(active.raw) == 1,
                    publishable = writable && wallAudit(active.raw) == 1,
                    // 发布面板与详情面板是两层底部面板：先关详情再开发布，
                    // 否则两个 sheet 叠在一起（双份遮罩、返回路径也错）。
                    onPublish = {
                        frame?.let { target ->
                            selected = null
                            publishTarget = target to active
                        }
                    },
                    onOpenImage = { openWallImage(context, it) },
                    onApply = { frame?.let { pending = WallAction("apply", it, active) } },
                    onNative = { frame?.let { pending = WallAction("native", it, active) } },
                    onDelete = { frame?.let { pending = WallAction("delete", it, active) } },
                )
            }
            // 对话框放在 Scaffold 内的列表旁（不能进 lazy item，否则滚走就消失）。
            // 发布面板：先取站点配置（siteKey），再用内嵌 Turnstile 控件拿 token，最后提交。
            // 面板只在用户主动点「发布到商城」后出现；取消不发任何请求。
            val publishNow = publishTarget
            CouiBottomSheet(
                show = publishNow != null,
                title = stringResource(R.string.cw_publish),
                onDismiss = { if (!publishBusy) { publishTarget = null; publishMessage = "" } },
            ) {
                val target = publishNow
                if (target != null) Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        context.getString(R.string.cw_publish_body, target.second.name.ifBlank { target.second.id }),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                    )
                    Text(
                        stringResource(R.string.cw_publish_audit_note),
                        style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary,
                    )
                    when {
                        publishBusy -> io.github.suqi8.coui.kmp.basic.CompProgressIndicator(
                            type = io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType.LargeWithTextVertical,
                            text = stringResource(R.string.cw_publishing),
                            modifier = Modifier.fillMaxWidth().height(84.dp),
                        )
                        publishSiteKey.isNotEmpty() -> MarketChallengeView(siteKey = publishSiteKey) { token, reason ->
                            if (token == null) {
                                publishMessage = when (reason) {
                                    "expired" -> context.getString(R.string.cw_publish_challenge_expired)
                                    "timeout" -> context.getString(R.string.cw_publish_challenge_timeout)
                                    else -> context.getString(R.string.cw_publish_challenge_failed)
                                }
                            } else {
                                val frame = target.first
                                val row = target.second
                                scope.launch {
                                    publishBusy = true
                                    publishMessage = ""
                                    try {
                                        // 发布前重新核对官方审核状态：审核只在提交那一刻有效，
                                        // 之后被拒的作品不能进商城。
                                        val read = repository.call("wallpaper_detail", mapOf("wallpaperId" to row.id))
                                        if (!wallCurrent(repository, frame)) {
                                            publishMessage = context.getString(R.string.cw_publish_stale)
                                            return@launch
                                        }
                                        val raw = if (read.ok) wallDetail(read.data) else null
                                        if (raw == null || wallAudit(raw) != 1) {
                                            publishMessage = context.getString(R.string.cw_publish_audit_note)
                                            return@launch
                                        }
                                        // 取图会发 HTTPS 请求并解码位图，必须离开主线程；
                                        // 在主线程做网络会抛 NetworkOnMainThreadException。
                                        val images = withContext(Dispatchers.IO) { wallPublishImages(context, row, raw, canvas ?: return@withContext null) }
                                        if (images == null) {
                                            publishMessage = context.getString(R.string.cw_publish_no_source)
                                            return@launch
                                        }
                                        val manifest = CouiWallpaperPublish.manifest(
                                            row.name.ifBlank { context.getString(R.string.cw_unnamed) },
                                            images.second != null,
                                            canvas ?: return@launch,
                                        )
                                        val marketBase = "https://" + MarketRoute.HOST
                                        val owner = frame.owner
                                        val publishingJob = currentCoroutineContext().job
                                        val outcome = CouiWallpaperPublish.publish(
                                                base = marketBase,
                                                accountToken = owner.token,
                                                manifest = manifest,
                                                challenge = token,
                                                author = owner.userid,
                                                officialId = row.id,
                                                createdDay = CouiWallpaperPublish.createdDay(),
                                                main = images.first,
                                                speed = images.second,
                                                guard = { publishingJob.ensureActive(); check(wallCurrent(repository, frame) && wallpaperCloudWritable(repository.state.value, frame)) { "STALE_WALLPAPER" } },
                                            )
                                        if (!wallCurrent(repository, frame)) {
                                            publishMessage = context.getString(R.string.cw_publish_stale)
                                            return@launch
                                        }
                                        publishMessage = when {
                                            outcome.ok && outcome.duplicate -> context.getString(R.string.cw_publish_duplicate)
                                            outcome.ok -> context.getString(R.string.cw_publish_ok)
                                            outcome.unknown -> context.getString(R.string.cw_publish_unknown)
                                            else -> context.getString(R.string.cw_publish_failed, outcome.message)
                                        }
                                        if (outcome.ok) {
                                            publishTarget = null
                                            publishFeedback = R.string.cw_publish_ok
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        publishMessage = context.getString(
                                            R.string.cw_publish_failed,
                                            failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName,
                                        )
                                    } finally {
                                        publishBusy = false
                                    }
                                }
                            }
                        }
                        else -> Text(
                            stringResource(R.string.cw_publish_unavailable),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    if (publishMessage.isNotBlank()) Text(
                        publishMessage, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                    Button(
                        onClick = { publishTarget = null; publishMessage = "" },
                        enabled = !publishBusy,
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp,
                        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(
                            color = COUITheme.colorScheme.secondaryButton,
                            contentColor = COUITheme.colorScheme.labelPrimary,
                        ),
                    ) { Text(stringResource(R.string.coui_cancel), style = COUITheme.textStyles.bodyM) }
                }
            }
            LaunchedEffect(publishNow != null) {
                if (publishNow == null) {
                    publishSiteKey = ""
                    return@LaunchedEffect
                }
                val config = withContext(Dispatchers.IO) {
                    CouiWallpaperPublish.config("https://" + MarketRoute.HOST)
                }
                val key = MarketChallenge.siteKey(config)
                publishSiteKey = key ?: ""
                if (key.isNullOrEmpty()) {
                    publishMessage = context.getString(R.string.cw_publish_unavailable)
                }
            }

            val action = pending
            CouiOverlayDialog(show = action != null, title = stringResource(when (action?.kind) {
                "restore" -> R.string.cw_restore_default
                "upload" -> R.string.cw_upload_confirm_title; "delete" -> R.string.cw_delete_confirm_title; "native" -> R.string.cw_native_confirm_title; else -> R.string.cw_apply_confirm_title
            }), summary = when (action?.kind) {
                "upload" -> context.getString(R.string.cw_upload_confirm_body, action.name, if (action.speed == null) "" else " · " + context.getString(R.string.cw_speed_area))
                "delete" -> context.getString(R.string.cw_delete_confirm_body, action.row?.id.orEmpty())
                "native" -> context.getString(R.string.cw_native_confirm_body)
                else -> context.getString(R.string.cw_apply_confirm_body)
            }, onDismissRequest = { pending = null }, customContent = {
                if (action?.kind == "upload") Column(Modifier.padding(horizontal = 24.dp)) {
                    action.main?.let { WallPreview(it, R.string.cw_main_area) }
                    action.speed?.let { WallPreview(it, R.string.cw_speed_area) }
                }
            }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.cw_cancel)) { pending = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cw_confirm), enabled = if (action?.kind == "native") localWritable else writable) {
                        val accepted = pending ?: return@DialogButtonBarAction
                        pending = null
                        operationJob = scope.launch { execute(accepted) }
                    })
            }
            }
        }
    }

@Composable
private fun WallPreview(image: CouiWallpaperUpload.Image, description: Int) {
    // 性能：大图解码不能放主线程（remember{} 里 decode 会在组合期同步解码 → 掉帧）。
    // 改成 IO 解码后回填状态，未解码前先占位。
    var bitmap by remember(image) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(image) {
        bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { BitmapFactory.decodeByteArray(image.bytes, 0, image.bytes.size) }.getOrNull()
        }
    }
    val bmp = bitmap
    if (bmp != null) Image(bitmap = bmp.asImageBitmap(), contentDescription = stringResource(description),
        modifier = Modifier.fillMaxWidth().padding(16.dp), contentScale = ContentScale.FillWidth)
    else Spacer(Modifier.fillMaxWidth().height(180.dp))
}
internal fun ByteArray.sha256Hex(): String = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { byte -> "%02x".format(java.util.Locale.ROOT, byte.toInt() and 255) }

private fun wallCurrent(repository: CouiRepository, frame: WallFrame): Boolean =
    wallpaperIdentityCurrent(repository.state.value, frame)
private fun wallId(raw: JSONObject): String = (raw.opt("id") ?: raw.opt("wallpaperId"))?.toString().orEmpty()
    .takeIf { it.matches(Regex("[0-9]+")) }.orEmpty()
private fun wallPage(data: Any?): WallPage? {
    val root = data as? JSONObject
    val array = if (data is JSONArray) data else root?.optJSONArray("list") ?: root?.optJSONArray("records") ?: root?.optJSONArray("rows") ?: return null
    val result = (0 until array.length()).mapNotNull(array::optJSONObject).mapNotNull { raw ->
        wallId(raw).takeIf(String::isNotEmpty)?.let { id ->
            val inUse = listOf("useState", "isUse", "using", "inUse").any { key ->
                val v = raw.opt(key)
                when (v) { is Boolean -> v; is Number -> v.toDouble() == 1.0; is String -> v.lowercase() in setOf("1", "true") ; else -> false }
            }
            WallRow(id, raw.optString("wallpaperName").ifBlank { raw.optString("name") }, raw, inUse, wallThumb(raw))
        }
    }.distinctBy(WallRow::id)
    val total = root?.optInt("total", -1) ?: -1
    return WallPage(result, if (total >= 0) total <= array.length() else array.length() < 50)
}
private fun wallDetail(data: Any?): JSONObject? = (data as? JSONObject)?.let { it.optJSONObject("wallpaper") ?: it.optJSONObject("detail") ?: it }
private fun wallAudit(raw: JSONObject): Int? {
    val value = raw.opt("state") ?: raw.opt("auditState") ?: raw.opt("reviewState") ?: raw.opt("status")
    return when (value) { is Number -> value.toDouble().takeIf { it == 1.0 || it == 2.0 }?.toInt(); is String -> value.toIntOrNull()?.takeIf { it in 1..2 }; else -> null }
}
/**
 * 列表/详情里只展示「审核未通过」这一种状态，并且一定带上官方给出的原因。
 *
 * 为什么不再显示「审核通过 / 状态未知」：审核通过是正常态，用户看自己的壁纸时只要知道名称就够，
 * 再加一行「审核通过」纯属噪音；状态未确认也只是「暂时不能操作」，不是用户需要处理的错误。
 * 只有审核失败才必须解释「为什么这张图不能用」，所以其余情况返回空串表示不占位。
 */
private fun wallAuditText(context: Context, raw: JSONObject): String = when (wallAudit(raw)) {
    2 -> context.getString(
        R.string.cw_audit_rejected,
        // optString 对 JSON null 会返回字面量 "null"，不能让它出现在原因里。
        raw.optString("reason").takeUnless { it == "null" }.orEmpty().ifBlank { context.getString(R.string.cw_audit_wait) },
    )
    else -> ""
}
/** 取 16:9 缩略图：thumbUrl 优先；官方 OSS 域名追加 resize 参数（与原版一致）。 */
private fun wallThumb(raw: JSONObject): String {
    val direct = listOf("thumbUrl", "thumbnailUrl", "coverUrl", "imageUrl").firstNotNullOfOrNull { raw.optString(it).takeIf(String::isNotBlank) }
    val url = direct ?: wallImageUrls(raw).firstOrNull().orEmpty()
    if (url.isBlank()) return ""
    val safe = runCatching { URI(url).let { it.scheme == "https" && it.host != null && it.userInfo == null } }.getOrDefault(false)
    if (!safe) return ""
    val host = runCatching { URI(url).host }.getOrNull().orEmpty()
    return if (host.contains("aliyuncs.com") && !url.contains("x-oss-process")) {
        if (url.contains('?')) "$url&x-oss-process=image/resize,w_320" else "$url?x-oss-process=image/resize,w_320"
    } else url
}

/** 按 type 分区域：1=速度卡，2=整屏（原版 parseWallpaperAreas 口径）。 */
private fun wallAreaUrl(raw: JSONObject, type: Int): String {
    val value = raw.opt("wallpaperContent")
    val content = when (value) { is JSONArray -> value; is String -> runCatching { JSONArray(value) }.getOrNull(); else -> null } ?: return ""
    return (0 until content.length()).mapNotNull(content::optJSONObject).firstOrNull { row ->
        (row.opt("type")?.toString()?.toIntOrNull() ?: row.opt("areaType")?.toString()?.toIntOrNull()) == type
    }?.let { row -> row.optString("url").ifBlank { row.optString("subjectUrl") } }.orEmpty()
}

private fun wallImageUrls(raw: JSONObject): List<String> {
    val value = raw.opt("wallpaperContent")
    val content = when (value) { is JSONArray -> value; is String -> runCatching { JSONArray(value) }.getOrNull(); else -> null }
    return content?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject).mapNotNull {
        (it.optString("url").ifBlank { it.optString("subjectUrl") }).takeIf { url -> runCatching { URI(url).let { u -> u.scheme == "https" && u.host != null && u.userInfo == null } }.getOrDefault(false) }
    } }.orEmpty().take(2)
}
private fun openWallImage(context: Context, url: String) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) } }
internal fun couiWallpaperNativeSpec(detail: JSONObject, home: JSONObject, vin: String): String {
    require(home.optString("vinNo") == vin && wallAudit(detail) == 1)
    val original = detail.opt("wallpaperContentZip")
    val decoded = if (original is String) runCatching { org.json.JSONTokener(original).nextValue() }.getOrNull() ?: original else original
    val zip = when (decoded) {
        is JSONArray -> { require(decoded.length() == 1); decoded.getJSONObject(0) }
        is JSONObject -> decoded
        is String -> JSONObject().put("url", decoded)
        null, JSONObject.NULL -> detail
        else -> error("PACKAGE_METADATA")
    }
    val url = zip.optString("url").ifBlank { zip.optString("fileUrl") }
    val parsed = URI(url)
    require(parsed.scheme == "https" && parsed.host in setOf("oss-cfmoto-private.zeehoev.com", "zeeho-user.oss-cn-hangzhou.aliyuncs.com") &&
        parsed.path.lowercase().endsWith(".zip") && parsed.userInfo == null && parsed.fragment == null && parsed.port in setOf(-1, 443))
    val num = (zip.opt("wallpaperNum") ?: detail.opt("wallpaperNum") ?: detail.opt("wallpaperNo"))?.toString().orEmpty()
    val display = (zip.opt("displayWallpaperSet") ?: detail.opt("displayWallpaperSet"))?.toString().orEmpty()
    val pairing = home.opt("wifiAddress") as? String ?: error("PAIRING_METADATA")
    require(num.isNotBlank() && num != "null" && display.isNotBlank() && display != "null" && pairing.isNotBlank())
    val spec = JSONObject().put("url", url).put("wallpaperNum", num).put("displayWallpaperSet", display).put("wifiAddress", pairing)
    for (key in listOf("fileName", "md5")) if (zip.has(key) && !zip.isNull(key)) spec.put(key, zip.getString(key))
    if (zip.has("fileSize") && !zip.isNull("fileSize")) spec.put("fileSize", zip.getString("fileSize").toLong())
    val ip = home.opt("mmiWifiIp")
    if (ip != null && ip != JSONObject.NULL) { require(ip is String); spec.put("carIp", ip) }
    return spec.toString()
}


/** 壁纸网格卡（原版 .wall-item）：16:9 缩略图 + 名称 + 未通过原因；三列布局用紧凑内边距。 */
@Composable
private fun WallCard(
    row: WallRow,
    auditText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 用 COUI 的 Card（带 onClick 的按压反馈版本）而不是自己 clip + background：
    // 表面色、圆角、按压反馈全部由主题提供，不会出现和别的页面不一样的「自造卡片」。
    Card(
        modifier = modifier,
        insideMargin = PaddingValues(6.dp),
        onClick = onClick,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(COUITheme.colorScheme.backgroundWithCard),
            contentAlignment = Alignment.Center,
        ) {
            WallThumb(url = row.thumb)
            if (row.inUse) {
                TagView(
                    text = stringResource(R.string.cw_in_use),
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                    insideMargin = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(row.name.ifBlank { stringResource(R.string.cw_unnamed) }, style = COUITheme.textStyles.bodyS,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        // 只有审核未通过才有第二行（原因）；审核通过 / 未知都不占位，卡片只显示壁纸名称。
        if (auditText.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(auditText, style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 缩略图：复用车辆图缓存（HTTPS-only、限 3MiB、禁跳转），失败留空不炸布局。 */
@Composable
private fun WallThumb(url: String) {
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    LaunchedEffect(url) {
        if (url.isNotBlank() && bitmap == null) bitmap = runCatching { HomeVehicleImageCache.load(url) }.getOrNull()
    }
    val image = bitmap?.asImageBitmap()
    if (image != null) {
        androidx.compose.foundation.Image(
            bitmap = image,
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(2.dp),
        )
    }
}

/** 壁纸详情卡：整屏 + 速度卡预览，底部「应用到车机 / 删除壁纸」。 */
@Composable
private fun WallDetailCard(
    row: WallRow,
    auditText: String,
    mainUrl: String,
    speedUrl: String,
    writable: Boolean,
    nativeWritable: Boolean,
    publishable: Boolean = false,
    onPublish: () -> Unit = {},
    onOpenImage: (String) -> Unit,
    onApply: () -> Unit,
    onNative: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(row.name.ifBlank { stringResource(R.string.cw_unnamed) },
                    style = COUITheme.textStyles.headlineS, modifier = Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                if (row.inUse) {
                    TagView(
                        text = stringResource(R.string.cw_in_use),
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            // 审核未通过时这一行已经带着官方原因（cw_audit_rejected），不再额外重复一段 reason。
            // 审核通过 / 状态未知不显示任何审核文案。
            if (auditText.isNotBlank()) Text(auditText, style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary)
            // 整屏与速度卡预览（原版整屏原图 + 速度卡拼合）。
            if (mainUrl.isNotBlank()) {
                Text(stringResource(R.string.cw_main_area), style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary)
                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(1024f / 600f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(COUITheme.colorScheme.container8)
                        .clickable { onOpenImage(mainUrl) },
                    contentAlignment = Alignment.Center,
                ) { WallThumb(url = mainUrl) }
            }
            if (speedUrl.isNotBlank()) {
                Text(stringResource(R.string.cw_speed_area), style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary)
                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(307f / 460f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(COUITheme.colorScheme.container8)
                        .clickable { onOpenImage(speedUrl) },
                    contentAlignment = Alignment.Center,
                ) { WallThumb(url = speedUrl) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WallActionButton(
                    text = stringResource(if (row.inUse) R.string.cw_reapply else R.string.cw_apply),
                    enabled = writable,
                    onClick = onApply,
                    modifier = Modifier.weight(1f),
                )
                WallActionButton(
                    text = stringResource(R.string.cw_delete),
                    enabled = writable,
                    onClick = onDelete,
                    modifier = Modifier.weight(1f),
                    secondary = true,
                )
            }
            if (nativeWritable) {
                WallActionButton(
                    text = stringResource(R.string.cw_native),
                    enabled = true,
                    onClick = onNative,
                    modifier = Modifier.fillMaxWidth(),
                    secondary = true,
                )
            }
            // 发布到车友商城：只有审核通过、且可写的作品才出现（商城不允许绕过官方审核）。
            if (publishable) {
                WallActionButton(
                    text = stringResource(R.string.cw_publish),
                    enabled = true,
                    onClick = onPublish,
                    modifier = Modifier.fillMaxWidth(),
                    secondary = true,
                )
            }
        }
    }
}

/**
 * 取发布用的两张图（车辆整屏与对应速度卡），从作品自身的区域图重新编码成 JPEG。
 *
 * 为什么重新编码：市场 v2 方案要求源图就是最终图（zoom 1 / pan 0），尺寸必须严格等于
 * canvas / speedBox；接口下发的原图尺寸不定，所以这里按 cover 裁切到目标尺寸再压 JPEG。
 * 任一步失败返回 null —— 发布不做「尺寸凑合也能传」的妥协。
 */
private fun wallPublishImages(context: Context, row: WallRow, raw: JSONObject, canvas: WallpaperCanvas): Pair<CouiWallpaperUpload.Image, CouiWallpaperUpload.Image?>? {
    fun fetch(url: String): android.graphics.Bitmap? {
        if (url.isBlank()) return null
        return runCatching {
            val target = java.net.URI(url)
            if (target.scheme != "https" || target.host.isNullOrBlank() || target.userInfo != null) return null
            val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "okhttp/4.9.2")
            }
            connection.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }

    fun encode(source: android.graphics.Bitmap?, width: Int, height: Int): CouiWallpaperUpload.Image? {
        if (source == null) return null
        // cover：按较大缩放比铺满目标框，再居中裁切，保持比例不变形。
        val scale = maxOf(width.toFloat() / source.width, height.toFloat() / source.height)
        val scaledW = (source.width * scale).toInt().coerceAtLeast(width)
        val scaledH = (source.height * scale).toInt().coerceAtLeast(height)
        val scaled = android.graphics.Bitmap.createScaledBitmap(source, scaledW, scaledH, true)
        val left = ((scaledW - width) / 2).coerceAtLeast(0)
        val top = ((scaledH - height) / 2).coerceAtLeast(0)
        val cropped = android.graphics.Bitmap.createBitmap(scaled, left, top, width, height)
        val out = java.io.ByteArrayOutputStream()
        val pressed = runCatching { cropped.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, out) }.getOrDefault(false)
        if (scaled !== source) scaled.recycle()
        cropped.recycle()
        if (!pressed) return null
        val bytes = out.toByteArray()
        if (bytes.isEmpty() || bytes.size > 4 * 1024 * 1024) return null
        return CouiWallpaperUpload.Image(
            fileName = "wallpaper-${width}x$height.jpg",
            bytes = bytes, width = width, height = height,
        )
    }

    val mainUrl = wallAreaUrl(raw, 2).ifBlank { wallImageUrls(raw).firstOrNull().orEmpty() }
    val speedUrl = wallAreaUrl(raw, 1).ifBlank { wallImageUrls(raw).getOrNull(1).orEmpty() }
    val main = encode(fetch(mainUrl), canvas.width, canvas.height) ?: return null
    val speed = if (speedUrl.isBlank()) null else encode(fetch(speedUrl), canvas.speed.pixelWidth, canvas.speed.pixelHeight) ?: return null
    return main to speed
}

/** 底部操作条按钮（主色实心 / 次要灰底）。 */
@Composable
private fun WallActionButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondary: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        minHeight = 44.dp,
        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(
            color = if (secondary) COUITheme.colorScheme.secondaryButton else COUITheme.colorScheme.primary,
            contentColor = if (secondary) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.onPrimary,
        ),
    ) { Text(text, style = COUITheme.textStyles.bodyM) }
}