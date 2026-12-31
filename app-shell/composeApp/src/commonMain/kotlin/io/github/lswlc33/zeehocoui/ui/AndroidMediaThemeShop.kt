package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Reset
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * 门控包装：主判据是仪表代际（新仪表 gen3 才显示），themeShopFlag 只作辅助（明确为 "0" 也隐藏）。
 * 代际取 meterInductiveGeneration（只看感应解锁 3.0 能力字段），与壁纸/设备页同一口径。
 */
internal fun androidThemeShopEnabled(state: AppState, home: JsonObject = androidMediaVehicleHome(state)): Boolean =
    androidThemeShopGate(meterInductiveGeneration(home, state.vehicle?.raw), home.text("themeShopFlag"), state.vehicle != null)

/** 入口是否显示（功能目录/车辆设置共用）：与页面同一判据，避免出现点了才知道不支持。 */
internal fun androidThemeEntryVisible(state: AppState): Boolean = androidThemeShopEnabled(state)

/** 功能目录过滤：只管主题入口，其它入口保持原判据。 */
internal fun androidThemeCatalogEntryVisible(id: String, state: AppState): Boolean =
    if (id == "themes") androidThemeEntryVisible(state) else true

@Composable
internal fun AndroidMediaThemePage(
    state: AppState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier,
) {
    val session = rememberAndroidMediaSession()
    var tab by remember { mutableIntStateOf(0) }
    val home = session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val enabled = androidThemeShopEnabled(state, home)
    var mineLoaded by remember(session) { mutableStateOf(false) }
    var marketLoaded by remember(session) { mutableStateOf(false) }
    var mineRows by remember(session) { mutableStateOf(emptyList<JsonObject>()) }
    var marketRows by remember(session) { mutableStateOf(emptyList<JsonObject>()) }
    var banners by remember(session) { mutableStateOf(emptyList<JsonObject>()) }
    var marketPage by remember(session) { mutableIntStateOf(1) }
    var marketCount by remember(session) { mutableIntStateOf(0) }
    var stage by remember(session) { mutableStateOf(ThemeApplyStage.Idle) }
    var percent by remember(session) { mutableIntStateOf(-1) }

    suspend fun loadMine() {
        val reply = session.read("theme_shop_page", mapOf("pageNum" to "1", "pageSize" to "50", "purchaseFlag" to "1"))
        if (!reply.ok) return
        // purchaseFlag 由服务端过滤；仍按 purchased 复核，服务端忽略该参数时不会混入未购主题。
        mineRows = androidThemeRows(reply.data).filter(::androidThemePurchased)
            .sortedByDescending { androidThemeUseFlag(it) }
        mineLoaded = true
    }
    suspend fun loadMarket(page: Int, append: Boolean) {
        val reply = session.read("theme_shop_page", mapOf("pageNum" to page.toString(), "pageSize" to "20"))
        if (!reply.ok) return
        val rows = androidThemeRows(reply.data)
        marketRows = if (append) (marketRows + rows).distinctBy { androidThemeId(it) } else rows
        marketCount = androidThemeCount(reply.obj())
        marketPage = page
        marketLoaded = true
    }
    suspend fun loadBanners() {
        val reply = session.read("theme_shop_banners")
        if (!reply.ok) return
        banners = androidMediaRows(reply.data).filter { androidThemeHttpsUrl(it.text("picUrl")) != null }.take(5)
    }
    fun refresh() {
        session.launch("read") {
            try {
                session.read("vehicle_home")
                if (!androidThemeShopEnabled(state, session.obj("vehicle_home").ifEmpty { home })) return@launch
                loadBanners()
                loadMarket(1, false)
                loadMine()
            } finally {
                mineLoaded = true
                marketLoaded = true
            }
        }
    }
    LaunchedEffect(session) { if (state.vehicle != null) refresh() }

    suspend fun restoreDefault() {
        val title = getString(Res.string.tshop_restore_title)
        val summary = getString(Res.string.tshop_restore_body)
        session.applyDashboardTheme(THEME_DEFAULT_ID, title, summary,
            onStage = { next, value -> stage = next; percent = value },
            refresh = { loadMine() })
    }

    AndroidMediaFloatingPage(
        title = stringResource(Res.string.tshop_title),
        modifier = modifier,
        onBack = onBack,
        actions = {
            IconButton(onClick = ::refresh, enabled = !session.busy) {
                Icon(COUIIcons.Refresh, stringResource(Res.string.tshop_refresh))
            }
        },
        topBarBottomContent = {
            SegmentButton(
                items = listOf(stringResource(Res.string.tshop_tab_mine), stringResource(Res.string.tshop_tab_shop)),
                selectedIndex = tab,
                onSelectedIndexChange = { tab = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp),
            )
        },
        floatingToolbarScrim = tab == 0 && enabled && state.vehicle?.shared == false,
        floatingToolbar = {
            if (tab == 0 && enabled && state.vehicle?.shared == false) {
                FloatingEditToolbar(visible = true, materialEffect = true, defaultWindowInsetsPadding = false) {
                        FloatingEditToolbarItem(
                            onClick = { session.launch { restoreDefault() } },
                            icon = COUIIcons.Reset,
                            label = stringResource(Res.string.tshop_restore_default),
                            enabled = !session.busy,
                        )
                    }
            }
        },
        overlays = { AndroidMediaSessionOverlays(session) },
        snackbarHostState = session.snackbar,
    ) {
        if (!enabled) {
            item("unsupported") {
                EmptyState(
                    title = stringResource(Res.string.tshop_unsupported_title),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
                AndroidMediaNote(stringResource(Res.string.tshop_unsupported_body))
            }
            return@AndroidMediaFloatingPage
        }
        if (state.vehicle == null) item("missing") { AndroidMediaNote(stringResource(Res.string.tshop_need_vehicle)) }
        if (stage != ThemeApplyStage.Idle) item("apply_state") { AndroidThemeApplyState(stage, percent) }
        if (tab == 0) {
            if (mineRows.isEmpty() && (!mineLoaded || session.readBusy)) {
                item("loading") { LoadingPlaceholder(height = 160.dp) }
            } else if (mineRows.isEmpty()) {
                item("empty") { EmptyState(title = stringResource(Res.string.tshop_empty_mine), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
            } else {
                item("count") { AndroidMediaNote(stringResource(Res.string.tshop_count, mineRows.size)) }
                items(count = (mineRows.size + 1) / 2, key = { index -> "theme-mine:" + (mineRows.getOrNull(index * 2)?.let(::androidThemeId) ?: index) },
                    contentType = { "theme-mine-row" }) { index ->
                    val group = mineRows.subList(index * 2, minOf(index * 2 + 2, mineRows.size))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        group.forEach { row ->
                            // 我的主题只展示基本信息（名称/状态/使用中），价格留在商城里看。
                            AndroidThemeTile(session, row, Modifier.weight(1f), { onOpen("theme_detail/" + androidThemeId(row) + "/2") }, showPrice = false)
                        }
                        if (group.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        } else {
            if (banners.isNotEmpty()) item("banners") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    banners.forEach { banner ->
                        val pic = androidThemeHttpsUrl(banner.text("picUrl"))
                        if (pic != null) {
                            Card(Modifier.weight(1f), insideMargin = PaddingValues(0.dp), onClick = null) {
                                Box(Modifier.fillMaxWidth().aspectRatio(2f)) {
                                    AndroidMediaRemoteImage(session, pic, "banner", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                            }
                        }
                    }
                }
            }
            if (marketRows.isEmpty() && (!marketLoaded || session.readBusy)) {
                item("loading") { LoadingPlaceholder(height = 160.dp) }
            } else if (marketRows.isEmpty()) {
                item("empty") { EmptyState(title = stringResource(Res.string.tshop_empty_shop), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
            } else {
                item("count") { AndroidMediaNote(stringResource(Res.string.tshop_count, marketRows.size)) }
                items(count = (marketRows.size + 1) / 2, key = { index -> "theme-market:" + (marketRows.getOrNull(index * 2)?.let(::androidThemeId) ?: index) },
                    contentType = { "theme-market-row" }) { index ->
                    val group = marketRows.subList(index * 2, minOf(index * 2 + 2, marketRows.size))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        group.forEach { row ->
                            AndroidThemeTile(session, row, Modifier.weight(1f), { onOpen("theme_detail/" + androidThemeId(row) + "/1") }, showPrice = true)
                        }
                        if (group.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (marketCount > marketRows.size || (marketRows.size > 0 && marketRows.size % 20 == 0)) {
                    item("more") {
                        AndroidMediaAction(stringResource(Res.string.tshop_load_more), onClick = {
                            session.launch("read") { loadMarket(marketPage + 1, true) }
                        }, enabled = !session.busy)
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidThemeApplyState(stage: ThemeApplyStage, percent: Int) {
    AndroidMediaCard {
        item {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (stage) {
                    ThemeApplyStage.Sending -> {
                        val text = stringResource(Res.string.tshop_progress, if (percent >= 0) percent else 0) + "%"
                        Text(text, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), progress = if (percent >= 0) percent / 100f else null)
                    }
                    ThemeApplyStage.Verifying -> {
                        Text(stringResource(Res.string.tshop_verifying), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), progress = null)
                    }
                    ThemeApplyStage.Done -> Text(stringResource(Res.string.tshop_done), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    ThemeApplyStage.Unconfirmed -> Text(stringResource(Res.string.tshop_unconfirmed),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    ThemeApplyStage.Failed -> Text(stringResource(Res.string.tshop_failed),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.error)
                    ThemeApplyStage.Idle -> Unit
                }
            }
        }
    }
}

/** 单个主题卡：仪表侧列表图 + 名称 + 价格/状态角标。 */
@Composable
private fun AndroidThemeTile(session: AndroidMediaSession, row: JsonObject, modifier: Modifier, onClick: () -> Unit, showPrice: Boolean) {
    val name = row.text("themeName").ifBlank { "—" }
    val image = androidThemeHttpsUrl(row.text("listImageUrl"))
    val price = androidThemePrice(row)
    Card(modifier = modifier, insideMargin = PaddingValues(0.dp), onClick = onClick) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                AndroidMediaRemoteImage(session, image.orEmpty(), name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (androidThemeUseFlag(row)) AndroidThemeBadge(stringResource(Res.string.tshop_badge_in_use))
                    if (androidThemeNewFlag(row)) AndroidThemeBadge(stringResource(Res.string.tshop_badge_new))
                    else if (androidThemePurchased(row)) AndroidThemeBadge(stringResource(Res.string.tshop_badge_purchased))
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = COUITheme.textStyles.bodyM, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (showPrice) {
                    val priceText = when {
                        androidThemeFree(row) -> stringResource(Res.string.tshop_free)
                        price != null -> stringResource(Res.string.tshop_price, androidThemePriceText(price))
                        else -> ""
                    }
                    if (priceText.isNotEmpty()) Text(priceText, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun AndroidThemeBadge(text: String) {
    TagView(text = text, shape = RoundedCornerShape(6.dp), insideMargin = PaddingValues(horizontal = 6.dp, vertical = 2.dp))
}

@Composable
private fun AndroidThemeInfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.weight(1f))
        Text(value, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun AndroidMediaThemeDetailPage(
    themeId: String,
    source: String,
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val session = rememberAndroidMediaSession()
    val id = themeId.trim().toLongOrNull()
    val sourceCode = source.trim().takeIf { it in setOf("1", "2") } ?: "1"
    var detail by remember(session, themeId, source) { mutableStateOf<JsonObject?>(null) }
    var loaded by remember(session, themeId, source) { mutableStateOf(false) }
    var stage by remember(session) { mutableStateOf(ThemeApplyStage.Idle) }
    var percent by remember(session) { mutableIntStateOf(-1) }
    val home = session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val enabled = androidThemeShopEnabled(state, home)
    LaunchedEffect(session, themeId, source) {
        session.launch("read") {
            try {
                session.read("vehicle_home")
                if (!androidThemeShopEnabled(state, session.obj("vehicle_home").ifEmpty { home })) return@launch
                if (state.vehicle != null && id != null) {
                    val reply = session.read("theme_shop_detail", mapOf("themeId" to id.toString(), "source" to sourceCode))
                    if (reply.ok) androidMediaDetailOrSelf(reply.data)?.takeIf { androidThemeId(it) == id }?.let { detail = it }
                }
            } finally { loaded = true }
        }
    }
    val row = detail
    AndroidMediaFloatingPage(
        title = stringResource(Res.string.tshop_detail_title),
        modifier = modifier,
        onBack = onBack,
        overlays = { AndroidMediaSessionOverlays(session) },
        snackbarHostState = session.snackbar,
    ) {
        if (row == null) {
            item("loading") {
                if (!loaded || session.readBusy) LoadingPlaceholder(height = 200.dp)
                else AndroidMediaCard { item { BasicComponent(title = stringResource(Res.string.tshop_detail_missing), onClick = onBack) } }
            }
            return@AndroidMediaFloatingPage
        }
        val name = row.text("themeName").ifBlank { "—" }
        val images = androidThemeImages(row)
        val cover = androidThemeVideoCover(row)
        val video = androidThemeVideoUrl(row)
        val intro = androidThemeIntro(row)
        val ratings = androidThemeRatings(row)
        val sales = androidThemeSales(row)
        val applicable = androidThemeApplicable(row)
        val inUse = androidThemeUseFlag(row)
        val shared = state.vehicle?.shared == true
        if (stage != ThemeApplyStage.Idle) item("apply_state") { AndroidThemeApplyState(stage, percent) }
        item("preview") {
            if (images.isEmpty() && cover == null) {
                AndroidMediaNote(stringResource(Res.string.tshop_no_preview))
            } else {
                val main = images.firstOrNull() ?: cover
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), insideMargin = PaddingValues(0.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                        AndroidMediaRemoteImage(session, main.orEmpty(), name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
            }
        }
        if (cover != null && video != null) item("video") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), insideMargin = PaddingValues(0.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                        AndroidMediaRemoteImage(session, cover, stringResource(Res.string.tshop_video_cover), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        AndroidThemeBadge2(stringResource(Res.string.tshop_preview), Modifier.align(Alignment.Center))
                    }
                    Text(stringResource(Res.string.tshop_video_note), Modifier.padding(12.dp), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                }
            }
        }
        item("meta") {
            val original = androidThemeOriginalPrice(row)
            val price = androidThemePrice(row)
            val status = when {
                inUse -> stringResource(Res.string.tshop_badge_in_use)
                androidThemePurchased(row) -> stringResource(Res.string.tshop_badge_purchased)
                androidThemeNewFlag(row) -> stringResource(Res.string.tshop_badge_new)
                else -> ""
            }
            AndroidMediaCard {
                item { AndroidThemeInfoRow(name, androidThemeScopeLabel(row)) }
                if (status.isNotBlank()) item { AndroidThemeInfoRow(status, "") }
                if (androidThemeFree(row)) item { AndroidThemeInfoRow(stringResource(Res.string.tshop_free), "") }
                else if (price != null) item { AndroidThemeInfoRow(stringResource(Res.string.tshop_price, androidThemePriceText(price)), "") }
                if (original != null && price != null && original > price) item {
                    AndroidThemeInfoRow(stringResource(Res.string.tshop_original_price, androidThemePriceText(original)),
                        stringResource(Res.string.tshop_activity_price, androidThemePriceText(price)))
                }
                androidThemeDiscount(row)?.let { item { AndroidThemeInfoRow(stringResource(Res.string.tshop_discount, androidThemePriceText(it)), "") } }
                val activity = row.text("activityName")
                if (activity.isNotBlank()) item { AndroidThemeInfoRow(stringResource(Res.string.tshop_activity_name, activity), "") }
                val ends = row.text("activityEndTime")
                if (ends.isNotBlank()) item { AndroidThemeInfoRow(stringResource(Res.string.tshop_activity_ends, ends), "") }
                sales?.let { item { AndroidThemeInfoRow(stringResource(Res.string.tshop_sales, it), "") } }
            }
            AndroidMediaNote(stringResource(Res.string.tshop_price_note))
        }
        if (ratings.isNotEmpty()) item("ratings") {
            PreferenceCategory(title = stringResource(Res.string.tshop_rating_title))
            AndroidMediaCard {
                ratings.forEach { rating -> item(key = "rating:" + rating.code + ":" + rating.name) { AndroidThemeInfoRow(rating.name, rating.grade) } }
            }
        }
        if (intro.isNotBlank()) item("intro") {
            PreferenceCategory(title = stringResource(Res.string.tshop_intro))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Text(intro, Modifier.fillMaxWidth().padding(16.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            }
        }
        if (images.size > 1) item("images_head") {
            PreferenceCategory(title = stringResource(Res.string.tshop_preview_images))
        }
        val imageGroups = images.drop(1).chunked(2)
        items(count = imageGroups.size, key = { index -> "theme-image:" + imageGroups[index].first() }) { index ->
            val group = imageGroups[index]
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEach { url ->
                    Card(Modifier.weight(1f), insideMargin = PaddingValues(0.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                            AndroidMediaRemoteImage(session, url, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                    }
                }
                if (group.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item("apply") {
            if (!enabled) {
                AndroidMediaNote(stringResource(Res.string.tshop_unsupported_body))
            } else if (shared) {
                AndroidMediaNote(stringResource(Res.string.tshop_shared_vehicle))
            } else {
                if (!applicable) AndroidMediaNote(stringResource(Res.string.tshop_unpurchased))
                AndroidMediaAction(
                    text = stringResource(if (inUse) Res.string.tshop_reapply else Res.string.tshop_apply),
                    onClick = {
                        session.launch {
                            val title = getString(Res.string.tshop_apply_title)
                            val summary = getString(Res.string.tshop_apply_body, name)
                            session.applyDashboardTheme(androidThemeId(row) ?: THEME_DEFAULT_ID, title, summary,
                                onStage = { next, value -> stage = next; percent = value },
                                refresh = {
                                    if (id != null) {
                                        val back = session.read("theme_shop_detail", mapOf("themeId" to id.toString(), "source" to sourceCode))
                                        if (back.ok) androidMediaDetailOrSelf(back.data)?.takeIf { androidThemeId(it) == id }?.let { detail = it }
                                    }
                                    session.read("theme_shop_page", mapOf("pageNum" to "1", "pageSize" to "50", "purchaseFlag" to "1"))
                                })
                        }
                    },
                    enabled = !session.busy && applicable,
                )
            }
        }
    }
}

@Composable
private fun AndroidThemeBadge2(text: String, modifier: Modifier) {
    TagView(text = text, modifier = modifier, shape = RoundedCornerShape(8.dp),
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp))
}

@Composable
private fun androidThemeScopeLabel(row: JsonObject): String = when (androidThemeScope(row)) {
    THEME_SCOPE_DUAL -> stringResource(Res.string.tshop_scope_dual)
    THEME_SCOPE_APP -> ""
    else -> stringResource(Res.string.tshop_scope_dash)
}

/**
 * 应用仪表主题：先走确认票据（不确认不发请求），确认后 useTheme（useScope 固定 1）→
 * 按 1.5s 节拍轮询 useThemeProgress → 回读 vehicle_home 与「我的主题」列表核对。
 * 服务端拒绝就如实返回失败：不静默降级、不改用 useScope=3 重试、不做订单/支付。
 */
internal suspend fun AndroidMediaSession.applyDashboardTheme(
    themeId: Long,
    title: String,
    summary: String,
    onStage: (ThemeApplyStage, Int) -> Unit,
    refresh: suspend () -> Unit,
) {
    val captured = identity ?: throw AppFailure("MEDIA_IDENTITY_MISSING")
    offer(title, summary) {
        onStage(ThemeApplyStage.Sending, -1)
        requireCurrent()
        val held = ticket("theme_use", body = mediaJson(
            "themeId" to themeId,
            "useScope" to THEME_USE_SCOPE_DASH,
            "vinNo" to captured.vin,
        ))
        val sent = send(held)
        val record = (sent.data as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()
            .ifBlank { sent.obj().text("jobId", "recordId", "id") }
        if (!mediaMutationAccepted(sent) || !record.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            onStage(ThemeApplyStage.Failed, -1)
            return@offer false
        }
        var completed = false
        for (attempt in 0 until THEME_APPLY_MAX_TICKS) {
            requireCurrent()
            val reply = read("theme_use_progress", mapOf("id" to record))
            val progress = if (reply.ok) androidThemeProgress(reply.data) else null
            if (progress != null) {
                onStage(ThemeApplyStage.Sending, progress.first)
                if (progress.first >= 100) { completed = true; break }
            }
            if (attempt < THEME_APPLY_MAX_TICKS - 1) delay(THEME_APPLY_TICK_MS)
        }
        onStage(ThemeApplyStage.Verifying, 100)
        val home = read("vehicle_home").obj()
        val mine = read("theme_shop_page", mapOf("pageNum" to "1", "pageSize" to "50", "purchaseFlag" to "1"))
        val verified = completed && androidThemeApplied(home, androidThemeRows(mine.data), themeId)
        refresh()
        // 未走完进度 = 下发失败；走完但回读没确认 = 结果未确认（都不当成成功）。
        onStage(
            when {
                verified -> ThemeApplyStage.Done
                completed -> ThemeApplyStage.Unconfirmed
                else -> ThemeApplyStage.Failed
            },
            if (verified) 100 else -1,
        )
        verified
    }
}
