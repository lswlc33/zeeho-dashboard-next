package io.github.lswlc33.zeehowebnext

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.EmptyStateSizeType
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.TabRowWithContour
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Copy
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Link
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 车辆立绘 / 3D 模型页（原版 `dashboard/public/js/app/vehicle-style.js` 的原生复刻）。
 *
 * 页面顺序照用户要求：
 * 1. **官方车辆信息的支持状态**：静态立绘 / 3D 模型各写「支持 / 未提供」；同卡两颗按钮
 *    复制信息（原版 `act === 'copy'` 的 JSON）与反馈问卷（原版 `act === 'submit'` 的链接）。
 * 2. **样式类型**（静态立绘在前、3D 模型在后）与**资源来源**（官方 / 仓库资源 / 自定义资源），
 *    各用一条 `TabRowWithContour`：这是两个互相独立的轴（用哪个通道 × 去哪取资源），
 *    塞进同一个 TabRow 会退化成「四选一」，语义就错了，所以分成两条分段控件，各带分类标题。
 * 3. 与当前来源对应的内容区（仓库清单 / 本机文件）与页尾说明。
 *
 * 不做预览窗口（用户明确要求）：这一页只负责**做选择**，真正的展示在主页 hero 上。
 * 「该显示什么」由 [CouiVehicleStyle.resolve] 统一给出，渲染交给 [CouiVehicleArtStage]——
 * 两边同一份口径，避免「设置页能转、主页白屏」。
 *
 * 依赖：选择持久化与解析 [CouiVehicleStyle]；本机文件落盘与校验 [CouiVehicleArtStore]；
 * 仓库清单与候选地址探测 [CouiVehicleRepo]。
 */
@Composable
fun CouiVehicleModelPage(
    state: CouiState, onBack: () -> Unit, modifier: Modifier = Modifier,
    widgetStateProvider: (() -> CouiState)? = null,
) {
    val context = LocalContext.current
    val home = state.obj("vehicle_home")
    val vehicle = state.vehicle
    val vin = vehicle?.vin.orEmpty()
    val identity = state.modelIdentity()
    val latestState by rememberUpdatedState(state)
    val latestStateProvider by rememberUpdatedState(widgetStateProvider)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    // 官方三个字段是本页唯一依赖 vehicle_home 的输入，取一次就够（resolve 也只读这三个）。
    val officialPic = remember(home) { CouiVehicleStyle.officialPicUrl(home) }
    val officialModel = remember(home) { CouiVehicleStyle.officialModelUrl(home) }
    val officialTypeName = remember(home) { CouiVehicleStyle.officialTypeName(home) }
    // 接口真下发了 3D 地址但形态不对：支持状态仍写「未提供」，但要说明是地址不可用，
    // 否则用户对着一个有值的字段看到「未提供」会以为界面坏了。
    val hasOfficial3dField = remember(home) { CouiVehicleStyle.officialModelRaw(home).isNotBlank() }

    var choice by remember(identity) { mutableStateOf(CouiVehicleStyle.read(context, vin)) }
    var saveFailed by remember(identity) { mutableStateOf(false) }

    /**
     * 当前「想用哪个通道」。Auto（还没表态）按官方能力定：有 3D 用 3D，否则静态立绘。
     * 它同时决定 tab 高亮、仓库拉哪份清单、本机文件存哪个通道。
     */
    val want3d = when (choice.channel) {
        CouiVehicleStyle.Channel.Pic -> false
        CouiVehicleStyle.Channel.Model3d -> true
        CouiVehicleStyle.Channel.Auto -> officialModel.isNotBlank()
    }
    val selectionScope = CouiModelSelectionScope(identity, want3d, choice.kind.wire)
    val latestSelectionScope by rememberUpdatedState(selectionScope)
    val selectionPolicy = remember { CouiVehicleModelSelectionPolicy(selectionScope) }
    selectionPolicy.update(selectionScope)
    val selectionTicket = selectionPolicy.capture()
    DisposableEffect(selectionPolicy) { onDispose { selectionPolicy.retire() } }

    fun isCurrent(ticket: CouiVehicleModelSelectionPolicy.Ticket): Boolean {
        val liveState = latestStateProvider?.invoke() ?: latestState
        return selectionPolicy.accepts(ticket, latestSelectionScope.copy(identity = liveState.modelIdentity()))
    }

    // 保存成功才更新界面，并退休先前的探测；既有 VIN 选择存档格式保持原样。
    fun commit(next: CouiVehicleStyle.Choice, ticket: CouiVehicleModelSelectionPolicy.Ticket = selectionTicket) {
        if (!isCurrent(ticket)) return
        val ok = CouiVehicleStyle.write(context, ticket.scope.identity.vin, next)
        saveFailed = !ok
        if (ok) { selectionPolicy.saved(); choice = next }
    }

    // 换一份内容相同但字节不同的素材时，choice 的字段可能完全没变（同名文件重选），
    // 单靠 choice 做键就不会重新解析；用这个自增把它也算进去。
    var styleEpoch by remember(identity) { mutableIntStateOf(0) }
    val style = remember(choice, styleEpoch, vin, officialPic, officialModel, officialTypeName) {
        CouiVehicleStyle.resolve(context, vin, home)
    }

    LaunchedEffect(state.accountEpoch, state.vehicleEpoch, vin, choice, styleEpoch) {
        try { widgetStateProvider?.let { syncCouiWidgetCar(context, state, it) } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* 组件投影失败不撤回用户已经保存的立绘选择。 */ }
    }

    // ---- 仓库清单：持久缓存优先；只有无缓存或用户下拉时请求网络。----
    val repoStore = remember(context) {
        CouiVehicleModelRepoCache(java.io.File(context.cacheDir, "coui_vehicle_model_lists"))
    }
    val repoKey = remember(identity, want3d) { CouiVehicleModelRepoCache.key(identity, want3d) }
    var repoItems by remember(identity, repoKey) { mutableStateOf<List<CouiVehicleRepo.Item>?>(null) }
    var repoFailed by remember(identity, repoKey) { mutableStateOf(false) }
    var repoLoading by remember(identity, repoKey) { mutableStateOf(false) }
    var repoCacheFailed by remember(identity, repoKey) { mutableStateOf(false) }
    var repoReload by remember(identity, repoKey) { mutableIntStateOf(0) }
    var repoRefreshHandled by remember(identity, repoKey) { mutableIntStateOf(0) }
    // 下拉在切账号/车辆/来源/通道时结束，排队手势不能转而刷新新的身份。
    val (repoPulling, onRepoPullRefresh) = key(selectionScope) {
        rememberCouiPullRefresh(repoLoading) { repoReload++ }
    }

    LaunchedEffect(identity, choice.kind, want3d, repoReload) {
        if (choice.kind != CouiVehicleStyle.Kind.Preset) return@LaunchedEffect
        val manualRefresh = repoReload != repoRefreshHandled
        repoRefreshHandled = repoReload
        val capturedScope = selectionScope
        val requestContext = currentCoroutineContext()
        // 列表不依赖某一项的选择代次；取消或切身份/来源/通道后禁止旧请求发布。
        fun listIsCurrent(): Boolean = requestContext.isActive && latestSelectionScope == capturedScope &&
            (latestStateProvider?.invoke() ?: latestState).modelIdentity() == identity
        repoLoading = true
        repoFailed = false
        repoCacheFailed = false
        try {
            val loaded = withContext(Dispatchers.IO) {
                repoStore.load(repoKey, manualRefresh, ::listIsCurrent) {
                    CouiVehicleRepo.list(want3d)?.map { it.toModelCacheEntry() }
                }
            }
            if (!listIsCurrent() || loaded == null) return@LaunchedEffect
            repoItems = loaded.items?.map { it.toRepoItem() }
            repoFailed = loaded.failed
            repoCacheFailed = loaded.cacheFailed
        } finally {
            repoLoading = false
        }
    }

    // 预设地址失效时自动重探一次（用户不必手动再点一遍）：
    // 仓库换线 / 旧地址过期后，落盘的 presetUrl 会探测失败并回退官方，
    // 只要还记着 presetFile 就能用当前线路重新算候选地址。
    // 用 probedStale 去重，避免失败后无限重试；换车/换通道时随 remember 键重置。
    var staleReprobed by remember(identity, want3d, choice.presetFile) { mutableStateOf(false) }
    LaunchedEffect(identity, choice.kind, style.fallback, choice.presetFile, want3d) {
        if (choice.kind != CouiVehicleStyle.Kind.Preset) return@LaunchedEffect
        if (style.fallback != CouiVehicleStyle.Fallback.PresetUnresolved) return@LaunchedEffect
        if (choice.presetFile.isBlank() || staleReprobed) return@LaunchedEffect
        staleReprobed = true
        val ticket = selectionTicket
        val entry = repoItems.orEmpty().firstOrNull {
            it.id == choice.presetId || it.file == choice.presetFile
        } ?: CouiVehicleRepo.Item(choice.presetId, choice.presetName, choice.presetFile, 0L, "")
        val requestContext = currentCoroutineContext()
        val url = withContext(Dispatchers.IO) {
            CouiVehicleRepo.prepare(context, entry, want3d, isCurrent = {
                requestContext.isActive && isCurrent(ticket)
            })
        }
        if (url.isNotBlank() && url != choice.presetUrl) commit(choice.copy(presetUrl = url), ticket)
    }

    // 点选预设：逐个完整下载并校验候选（官方源优先、失败再镜像），拿到完整素材才落盘。
    // 只做请求头探测会把截断模型当成功，主页 hero 才失败；3D 还会同步准备本地车身缓存。
    var probingId by remember(selectionScope) { mutableStateOf("") }
    var probeFailed by remember(selectionScope) { mutableStateOf(false) }

    // ---- 本机自定义素材 ----
    // 文件名要靠 CouiVehicleArtStore.read 读旁挂的 .name 文件，是磁盘 IO，
    // 所以放 LaunchedEffect 里按 vin + 通道加载，不在组合期同步读。
    var customBusy by remember(selectionScope) { mutableStateOf(false) }
    var customRejected by remember(selectionScope) { mutableStateOf(false) }
    var customName3d by remember(identity) { mutableStateOf("") }
    var customNamePic by remember(identity) { mutableStateOf("") }
    var customEpoch by remember(identity) { mutableIntStateOf(0) }
    LaunchedEffect(identity, want3d, choice.kind, customEpoch) {
        if (vin.isBlank()) return@LaunchedEffect
        val (name3d, namePic) = withContext(Dispatchers.IO) {
            CouiVehicleArtStore.read(context, vin, channel3d = true)?.fileName.orEmpty() to
                CouiVehicleArtStore.read(context, vin, channel3d = false)?.fileName.orEmpty()
        }
        customName3d = name3d
        customNamePic = namePic
    }
    val customSavedName = if (want3d) customName3d else customNamePic

    // 文件选择：统一用 */* 交给系统，选完再由 CouiVehicleArtStore 做语义校验
    //（3D 必须是 GLB 容器 + glTF 2.0，图片只认 PNG/JPEG/WebP，各自有体积上限）。
    var pendingPicker by remember { mutableStateOf<CouiVehicleModelSelectionPolicy.Ticket?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ticket = pendingPicker
        pendingPicker = null
        if (uri == null || ticket == null || !isCurrent(ticket)) return@rememberLauncherForActivityResult
        val targetVin = ticket.scope.identity.vin
        val channel3d = ticket.scope.channel3d
        scope.launch {
            if (!isCurrent(ticket)) return@launch
            customBusy = true
            customRejected = false
            try {
                val display = runCatching { queryDisplayName(context, uri) }.getOrNull().orEmpty()
                val saved = withContext(Dispatchers.IO) {
                    CouiVehicleArtStore.save(context, targetVin, channel3d, uri, display)
                }
                if (!isCurrent(ticket)) return@launch
                if (saved == null) customRejected = true else {
                    customEpoch += 1
                    styleEpoch += 1
                    commit(choice.copy(
                        channel = if (channel3d) CouiVehicleStyle.Channel.Model3d else CouiVehicleStyle.Channel.Pic,
                        kind = CouiVehicleStyle.Kind.Custom,
                        customName = saved.fileName,
                    ), ticket)
                }
            } finally {
                customBusy = false
            }
        }
    }

    CouiPage(
        title = stringResource(R.string.vm_title),
        subtitle = stringResource(R.string.vm_subtitle),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        refreshing = repoPulling,
        onRefresh = if (choice.kind == CouiVehicleStyle.Kind.Preset) onRepoPullRefresh else null,
    ) {
        if (vehicle == null || home.length() == 0) {
            item(key = "no_vehicle") {
                EmptyState(
                    title = stringResource(R.string.vm_no_vehicle),
                    subtitle = stringResource(R.string.vm_no_vehicle_hint),
                    sizeType = EmptyStateSizeType.Medium,
                    modifier = Modifier.fillMaxWidth().height(240.dp).padding(horizontal = 20.dp),
                    illustration = {
                        Icon(COUIIcons.Info, null, Modifier.size(64.dp), tint = COUITheme.colorScheme.primary)
                    },
                )
            }
            item(key = "note") { ModelNote() }
            return@CouiPage
        }

        // ---- ① 官方车辆信息：支持状态 + 复制 / 反馈 ----
        item(key = "official") {
            PreferenceCategory(title = stringResource(R.string.vm_official))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.vm_official_type),
                            summary = officialTypeName.ifBlank { stringResource(R.string.vm_type_unknown) },
                        )
                    }
                    // 「支持」的判据是**能用**，不是「字段非空」：静态立绘要过 https 公网校验，
                    // 3D 还要过 glb/gltf 形态校验（与 resolve 同一套判据）。
                    item {
                        BasicComponent(
                            title = stringResource(R.string.vm_style_pic),
                            summary = stringResource(
                                if (officialPic.isNotBlank()) R.string.vm_support else R.string.vm_missing,
                            ),
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(R.string.vm_style_3d),
                            summary = stringResource(
                                when {
                                    officialModel.isNotBlank() -> R.string.vm_support
                                    hasOfficial3dField -> R.string.vm_missing_bad_url
                                    else -> R.string.vm_missing
                                },
                            ),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(top = 4.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            val payload = CouiVehicleStyle.copyPayload(home)
                            val copied = runCatching {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("vehicle", payload))
                            }.isSuccess
                            scope.launch {
                                snackbar.showSnackbar(
                                    context.getString(if (copied) R.string.vm_copied else R.string.vm_copy_failed),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        minWidth = 0.dp,
                        minHeight = 44.dp,
                    ) {
                        Icon(COUIIcons.Copy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vm_copy_info), style = COUITheme.textStyles.bodyM)
                    }
                    Button(
                        onClick = {
                            val opened = runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(CouiVehicleStyle.QUESTION_URL))
                                        .addCategory(Intent.CATEGORY_BROWSABLE),
                                )
                            }.isSuccess
                            if (!opened) scope.launch {
                                snackbar.showSnackbar(context.getString(R.string.vm_feedback_failed))
                            }
                        },
                        modifier = Modifier.weight(1f),
                        minWidth = 0.dp,
                        minHeight = 44.dp,
                    ) {
                        Icon(COUIIcons.Link, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vm_feedback), style = COUITheme.textStyles.bodyM)
                    }
                }
            }
            Text(
                text = stringResource(R.string.vm_copy_hint),
                style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
            )
        }

        // ---- ② 样式类型（静态立绘在前、3D 模型在后）----
        item(key = "channel") {
            PreferenceCategory(title = stringResource(R.string.vm_style_title))
            TabRowWithContour(
                tabs = listOf(stringResource(R.string.vm_style_pic), stringResource(R.string.vm_style_3d)),
                selectedTabIndex = if (want3d) 1 else 0,
                onTabSelected = { index ->
                    val next = if (index == 1) CouiVehicleStyle.Channel.Model3d else CouiVehicleStyle.Channel.Pic
                    if (next != choice.channel) {
                        // 换通道时把来源一起退回「官方」并清掉预设/自定义指针：
                        // ① 仓库清单按通道分成两份文件，旧 id 在新通道里不存在；
                        // ② 否则会出现「来源仍高亮仓库资源，但 hero 已回退官方」的自相矛盾状态。
                        commit(
                            CouiVehicleStyle.Choice(
                                channel = next,
                                kind = CouiVehicleStyle.Kind.Default,
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }

        // ---- ③ 资源来源（官方 / 仓库资源 / 自定义资源）----
        item(key = "kind") {
            PreferenceCategory(title = stringResource(R.string.vm_source_title))
            TabRowWithContour(
                tabs = listOf(
                    stringResource(R.string.vm_source_official),
                    stringResource(R.string.vm_source_repo),
                    stringResource(R.string.vm_source_custom),
                ),
                selectedTabIndex = when (choice.kind) {
                    CouiVehicleStyle.Kind.Default -> 0
                    CouiVehicleStyle.Kind.Preset -> 1
                    CouiVehicleStyle.Kind.Custom -> 2
                },
                onTabSelected = { index ->
                    val next = when (index) {
                        1 -> CouiVehicleStyle.Kind.Preset
                        2 -> CouiVehicleStyle.Kind.Custom
                        else -> CouiVehicleStyle.Kind.Default
                    }
                    if (next != choice.kind) {
                        probeFailed = false
                        customRejected = false
                        commit(choice.copy(kind = next))
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }

        // ---- 当前生效状态：回退原因必须写出来，不能静默换掉用户的选择 ----
        item(key = "current") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup(showDividers = false) {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.vm_repo_current),
                            summary = styleStatusText(style),
                        )
                    }
                }
            }
            if (saveFailed) Text(
                text = stringResource(R.string.vm_style_save_failed),
                style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
            )
        }

        // ---- 仓库资源 ----
        if (choice.kind == CouiVehicleStyle.Kind.Preset) {
            item(key = "repo") {
                PreferenceCategory(title = stringResource(R.string.vm_repo_title))
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    CardListGroup {
                        if (repoLoading) item(key = "repo-loading") {
                            BasicComponent(title = stringResource(R.string.vm_repo_loading))
                        }
                        if (repoFailed) item(key = "repo-failed") {
                            BasicComponent(summary = stringResource(
                                if (repoItems != null) R.string.vmp_repo_refresh_failed else R.string.vmp_repo_load_failed,
                            ))
                        }
                        if (repoCacheFailed) item(key = "repo-cache-failed") {
                            BasicComponent(summary = stringResource(R.string.vmp_repo_cache_failed))
                        }
                        if (!repoLoading && !repoFailed && repoItems?.isEmpty() == true) item(key = "repo-empty") {
                            BasicComponent(title = stringResource(R.string.vm_repo_empty))
                        }
                        // 全部条目均可选，避免已保存项落在前 24 项之外而没有选中标记。
                        repoItems.orEmpty().forEach { entry ->
                            item(key = "repo-${entry.id}") {
                                val busy = probingId == entry.id
                                RadioButtonPreference(
                                    title = entry.name,
                                    summary = when {
                                        busy -> stringResource(R.string.vm_repo_probing)
                                        entry.size > 0 -> formatRepoSize(entry.size)
                                        else -> ""
                                    },
                                    selected = choice.presetId == entry.id &&
                                        (choice.presetFile.isBlank() || choice.presetFile == entry.file),
                                    enabled = probingId.isBlank(),
                                    onClick = {
                                        if (probingId.isBlank()) {
                                            val ticket = selectionTicket
                                            if (isCurrent(ticket)) {
                                                probingId = entry.id
                                                probeFailed = false
                                                scope.launch {
                                                    try {
                                                        val requestContext = currentCoroutineContext()
                                                        val url = withContext(Dispatchers.IO) {
                                                            CouiVehicleRepo.prepare(
                                                                context, entry, ticket.scope.channel3d,
                                                                isCurrent = { requestContext.isActive && isCurrent(ticket) },
                                                            )
                                                        }
                                                        if (!isCurrent(ticket)) return@launch
                                                        if (url.isBlank()) probeFailed = true else commit(choice.copy(
                                                            channel = if (ticket.scope.channel3d) CouiVehicleStyle.Channel.Model3d
                                                                else CouiVehicleStyle.Channel.Pic,
                                                            kind = CouiVehicleStyle.Kind.Preset,
                                                            presetId = entry.id,
                                                            presetName = entry.name,
                                                            presetFile = entry.file,
                                                            presetUrl = url,
                                                        ), ticket)
                                                    } finally {
                                                        probingId = ""
                                                    }
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                if (probeFailed) Text(
                    text = stringResource(R.string.vm_repo_probe_failed),
                    style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
                )
                Text(
                    text = stringResource(R.string.vmp_repo_hint),
                    style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
                )
            }
        }

        // ---- 自定义资源（本机文件）----
        if (choice.kind == CouiVehicleStyle.Kind.Custom) {
            item(key = "custom") {
                PreferenceCategory(title = stringResource(R.string.vm_custom_title))
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    CardListGroup {
                        item(key = "custom-pick") {
                            BasicComponent(
                                title = stringResource(
                                    if (customSavedName.isNotBlank()) R.string.vm_custom_repick
                                    else R.string.vm_custom_pick,
                                ),
                                summary = customSavedName.ifBlank { stringResource(R.string.vm_custom_none) },
                                enabled = !customBusy && vin.isNotBlank(),
                                onClick = {
                                    if (!customBusy && vin.isNotBlank()) {
                                        pendingPicker = selectionTicket
                                        picker.launch(arrayOf("*/*"))
                                    }
                                },
                            )
                        }
                        if (customSavedName.isNotBlank()) item(key = "custom-clear") {
                            BasicComponent(
                                title = stringResource(R.string.vm_custom_clear),
                                enabled = !customBusy,
                                onClick = {
                                    val ticket = selectionTicket
                                    if (isCurrent(ticket)) {
                                        customBusy = true
                                        scope.launch {
                                            try {
                                                if (!isCurrent(ticket)) return@launch
                                                withContext(Dispatchers.IO) {
                                                    CouiVehicleArtStore.clear(context, ticket.scope.identity.vin, ticket.scope.channel3d)
                                                }
                                                if (!isCurrent(ticket)) return@launch
                                                customEpoch += 1
                                                styleEpoch += 1
                                                if (ticket.scope.channel3d) customName3d = "" else customNamePic = ""
                                                commit(choice.copy(kind = CouiVehicleStyle.Kind.Default, customName = ""), ticket)
                                            } finally { customBusy = false }
                                        }
                                    }
                                },
                            )
                        }
                        if (customBusy) item(key = "custom-busy") {
                            BasicComponent(title = stringResource(R.string.vm_custom_saving))
                        }
                        if (customRejected) item(key = "custom-rejected") {
                            BasicComponent(
                                title = stringResource(R.string.vm_custom_pick_failed),
                                summary = stringResource(R.string.vm_custom_invalid),
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(if (want3d) R.string.vm_custom_hint_3d else R.string.vm_custom_hint_pic),
                    style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
                )
            }
        }

        item(key = "note") { ModelNote() }
    }
}

/** 页尾说明：只在本面板内生效 + 数据落在本机，不把没做的说成已做。 */
@Composable
private fun ModelNote() {
    Text(
        text = stringResource(R.string.vm_note),
        style = COUITheme.textStyles.bodyXS,
        color = COUITheme.colorScheme.labelTertiary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
    )
}

/** 取用户所选文件的展示名（System 的 DISPLAY_NAME），拿不到就回退空串。 */
private fun queryDisplayName(context: Context, uri: Uri): String {
    val cursor = context.contentResolver.query(
        uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null,
    )
    cursor?.use {
        if (it.moveToFirst()) {
            val index = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (index >= 0) return it.getString(index).orEmpty()
        }
    }
    return ""
}

/** 仓库条目体积：MB 保留一位，KB 取整。 */
private fun formatRepoSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> (bytes / 1024L).toString() + " KB"
    else -> bytes.toString() + " B"
}
