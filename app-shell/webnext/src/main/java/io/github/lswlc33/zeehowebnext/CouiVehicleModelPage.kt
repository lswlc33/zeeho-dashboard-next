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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import io.github.suqi8.coui.kmp.basic.Chip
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
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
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
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    // 官方三个字段是本页唯一依赖 vehicle_home 的输入，取一次就够（resolve 也只读这三个）。
    val officialPic = remember(home) { CouiVehicleStyle.officialPicUrl(home) }
    val officialModel = remember(home) { CouiVehicleStyle.officialModelUrl(home) }
    val officialTypeName = remember(home) { CouiVehicleStyle.officialTypeName(home) }
    // 接口真下发了 3D 地址但形态不对：支持状态仍写「未提供」，但要说明是地址不可用，
    // 否则用户对着一个有值的字段看到「未提供」会以为界面坏了。
    val hasOfficial3dField = remember(home) { CouiVehicleStyle.officialModelRaw(home).isNotBlank() }

    var choice by remember(vin) { mutableStateOf(CouiVehicleStyle.read(context, vin)) }
    var saveFailed by remember(vin) { mutableStateOf(false) }

    // 写盘失败时**不回写界面状态**：resolve 读的是已落盘的选择，界面跟着它走，
    // 才不会出现「界面显示已选中、主页 hero 还是旧的」这种自相矛盾。
    fun commit(next: CouiVehicleStyle.Choice) {
        val ok = CouiVehicleStyle.write(context, vin, next)
        saveFailed = !ok
        if (ok) choice = next
    }

    /**
     * 当前「想用哪个通道」。Auto（还没表态）按官方能力定：有 3D 用 3D，否则静态立绘。
     * 它同时决定 tab 高亮、仓库拉哪份清单、本机文件存哪个通道。
     */
    val want3d = when (choice.channel) {
        CouiVehicleStyle.Channel.Pic -> false
        CouiVehicleStyle.Channel.Model3d -> true
        CouiVehicleStyle.Channel.Auto -> officialModel.isNotBlank()
    }
    // 换一份内容相同但字节不同的素材时，choice 的字段可能完全没变（同名文件重选），
    // 单靠 choice 做键就不会重新解析；用这个自增把它也算进去。
    var styleEpoch by remember(vin) { mutableIntStateOf(0) }
    val style = remember(choice, styleEpoch, vin, officialPic, officialModel, officialTypeName) {
        CouiVehicleStyle.resolve(context, vin, home)
    }

    LaunchedEffect(state.accountEpoch, state.vehicleEpoch, vin, choice, styleEpoch) {
        try { widgetStateProvider?.let { syncCouiWidgetCar(context, state, it) } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* 组件投影失败不撤回用户已经保存的立绘选择。 */ }
    }

    // ---- 仓库清单（原版 models/pic3d.json / models/pic.json）----
    var repoCache by remember { mutableStateOf<Map<Boolean, List<CouiVehicleRepo.Item>>>(emptyMap()) }
    var repoFailed by remember { mutableStateOf<Set<Boolean>>(emptySet()) }
    // 加载状态按通道分别记：共用一个布尔时，切通道那一刻若上一次还没结束，
    // 新通道的 effect 会被直接挡掉，界面永远停在「正在读取仓库清单…」。
    var repoLoading by remember { mutableStateOf<Set<Boolean>>(emptySet()) }
    // 重试靠自增：单靠布尔值无法重新触发同一个 effect。
    var repoReload by remember { mutableIntStateOf(0) }
    val repoItems = repoCache[want3d].orEmpty()

    fun reloadRepo() {
        repoCache = repoCache - want3d
        repoFailed = repoFailed - want3d
        repoReload += 1
    }

    LaunchedEffect(choice.kind, want3d, repoReload) {
        if (choice.kind != CouiVehicleStyle.Kind.Preset) return@LaunchedEffect
        if (repoCache.containsKey(want3d) || want3d in repoFailed || want3d in repoLoading) return@LaunchedEffect
        repoLoading = repoLoading + want3d
        val loaded = withContext(Dispatchers.IO) { CouiVehicleRepo.list(want3d) }
        repoLoading = repoLoading - want3d
        if (loaded == null) repoFailed = repoFailed + want3d else repoCache = repoCache + (want3d to loaded)
    }

    // 预设地址失效时自动重探一次（用户不必手动再点一遍）：
    // 仓库换线 / 旧地址过期后，落盘的 presetUrl 会探测失败并回退官方，
    // 只要还记着 presetFile 就能用当前线路重新算候选地址。
    // 用 probedStale 去重，避免失败后无限重试；换车/换通道时随 remember 键重置。
    var staleReprobed by remember(vin, want3d) { mutableStateOf(false) }
    LaunchedEffect(choice.kind, style.fallback, choice.presetFile, vin, want3d) {
        if (choice.kind != CouiVehicleStyle.Kind.Preset) return@LaunchedEffect
        if (style.fallback != CouiVehicleStyle.Fallback.PresetUnresolved) return@LaunchedEffect
        if (choice.presetFile.isBlank() || staleReprobed) return@LaunchedEffect
        staleReprobed = true
        val entry = CouiVehicleRepo.Item(choice.presetId, choice.presetName, choice.presetFile, 0L, "")
        val url = withContext(Dispatchers.IO) {
            CouiVehicleRepo.candidates(entry, want3d).firstOrNull { CouiVehicleRepo.reachable(it, want3d) }.orEmpty()
        }
        if (url.isNotBlank() && url != choice.presetUrl) commit(choice.copy(presetUrl = url))
    }

    // 点选预设：逐个探测候选地址（镜像优先、官方源兜底），拿到第一个真能取到字节的再落盘。
    // 不探测就存地址的话，主页 hero 会在打开时才失败，用户根本不知道是哪一步错了。
    var probingId by remember(want3d) { mutableStateOf("") }
    var probeFailed by remember(want3d) { mutableStateOf(false) }

    // ---- 本机自定义素材 ----
    // 文件名要靠 CouiVehicleArtStore.read 读旁挂的 .name 文件，是磁盘 IO，
    // 所以放 LaunchedEffect 里按 vin + 通道加载，不在组合期同步读。
    var customBusy by remember(want3d) { mutableStateOf(false) }
    var customRejected by remember(want3d) { mutableStateOf(false) }
    var customName3d by remember(vin) { mutableStateOf("") }
    var customNamePic by remember(vin) { mutableStateOf("") }
    var customEpoch by remember(vin) { mutableIntStateOf(0) }
    LaunchedEffect(vin, want3d, choice.kind, customEpoch) {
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
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val targetVin = vin
        if (targetVin.isBlank()) return@rememberLauncherForActivityResult
        val channel3d = want3d
        scope.launch {
            customBusy = true
            customRejected = false
            val display = runCatching { queryDisplayName(context, uri) }.getOrNull().orEmpty()
            val saved = withContext(Dispatchers.IO) {
                CouiVehicleArtStore.save(context, targetVin, channel3d, uri, display)
            }
            customBusy = false
            // 期间换了车/换了通道：迟到的文件不能覆盖当前选择（原版同样用 epoch 丢弃迟到结果）。
            if (targetVin != vin || channel3d != want3d) return@launch
            if (saved == null) {
                customRejected = true
            } else {
                customEpoch += 1
                styleEpoch += 1
                commit(
                    choice.copy(
                        channel = if (channel3d) CouiVehicleStyle.Channel.Model3d else CouiVehicleStyle.Channel.Pic,
                        kind = CouiVehicleStyle.Kind.Custom,
                        customName = saved.fileName,
                    ),
                )
            }
        }
    }

    CouiPage(
        title = stringResource(R.string.vm_title),
        subtitle = stringResource(R.string.vm_subtitle),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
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
                        when {
                            want3d in repoLoading -> item(key = "repo-loading") {
                                BasicComponent(title = stringResource(R.string.vm_repo_loading))
                            }

                            want3d in repoFailed -> item(key = "repo-failed") {
                                BasicComponent(
                                    title = stringResource(R.string.vm_repo_unavailable),
                                    // 行本身可点（整行兜底），右侧再给一颗明确的「重试」，两种手感都照顾到。
                                    onClick = { reloadRepo() },
                                    endActions = {
                                        Chip(
                                            selected = false,
                                            onClick = { reloadRepo() },
                                            label = stringResource(R.string.vm_retry),
                                        )
                                    },
                                )
                            }

                            repoItems.isEmpty() -> item(key = "repo-empty") {
                                BasicComponent(title = stringResource(R.string.vm_repo_empty))
                            }

                            else -> {
                                // 仓库立绘多为白底 PNG，深色主题下与官方透明立绘观感不同，先说明再让用户选。
                                item(key = "repo-bg-note") {
                                    BasicComponent(summary = stringResource(R.string.vm_repo_bg_note))
                                }
                                // 只列前 24 个：清单很长，全部铺开会把页面撑成无底洞。
                                repoItems.take(24).forEach { entry ->
                                    item(key = "repo-${entry.id}") {
                                        val busy = probingId == entry.id
                                        BasicComponent(
                                            title = entry.name,
                                            summary = when {
                                                busy -> stringResource(R.string.vm_repo_probing)
                                                entry.size > 0 -> formatRepoSize(entry.size)
                                                else -> ""
                                            },
                                            selected = choice.presetId == entry.id,
                                            // 一次只允许一个探测：两个并发写在落盘那一刻会互相覆盖，
                                            // 最终存下的地址与界面高亮的条目可能不是同一个。
                                            enabled = probingId.isBlank(),
                                            onClick = {
                                                if (probingId.isBlank()) {
                                                    probeFailed = false
                                                    scope.launch {
                                                        probingId = entry.id
                                                        val url = withContext(Dispatchers.IO) {
                                                            CouiVehicleRepo.candidates(entry, want3d)
                                                                .firstOrNull { CouiVehicleRepo.reachable(it, want3d) }
                                                                .orEmpty()
                                                        }
                                                        probingId = ""
                                                        if (url.isBlank()) {
                                                            probeFailed = true
                                                        } else {
                                                            commit(
                                                                choice.copy(
                                                                    channel = if (want3d) {
                                                                        CouiVehicleStyle.Channel.Model3d
                                                                    } else {
                                                                        CouiVehicleStyle.Channel.Pic
                                                                    },
                                                                    kind = CouiVehicleStyle.Kind.Preset,
                                                                    presetId = entry.id,
                                                                    presetName = entry.name,
                                                                    presetFile = entry.file,
                                                                    presetUrl = url,
                                                                ),
                                                            )
                                                        }
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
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
                    text = stringResource(R.string.vm_repo_hint),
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
                                onClick = { if (!customBusy && vin.isNotBlank()) picker.launch(arrayOf("*/*")) },
                            )
                        }
                        if (customSavedName.isNotBlank()) item(key = "custom-clear") {
                            BasicComponent(
                                title = stringResource(R.string.vm_custom_clear),
                                enabled = !customBusy,
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            CouiVehicleArtStore.clear(context, vin, want3d)
                                        }
                                        customEpoch += 1
                                        styleEpoch += 1
                                        if (want3d) customName3d = "" else customNamePic = ""
                                        // 只清通道文件还不够：选择还指着它，不清就会一直显示「素材已缺失」。
                                        commit(choice.copy(kind = CouiVehicleStyle.Kind.Default, customName = ""))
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
