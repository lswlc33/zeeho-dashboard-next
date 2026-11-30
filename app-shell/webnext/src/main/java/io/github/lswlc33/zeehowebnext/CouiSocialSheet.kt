package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.LocalCardListPosition
import io.github.suqi8.coui.kmp.basic.cardListPositionOf
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.IdentityHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「我的」页统计格的明细弹层（原版 `socialSheet`）。
 *
 * 原版每个统计格点开就是自己那一组的**半高底部弹层**，看完关掉；2026-10-24 用户明确
 * 「不要聚合在一起，点开一个是一个」，所以这里也一格一层，不做跨组切换；
 * 也不再为这些内容单开整页——内容量撑不满一页，跳页反而多一次返回。
 *
 * 2026-11-24 改版（用户反馈）：
 *   · 粉丝/关注行做成正规卡片行：圆形头像 + 昵称 + 次级信息 + 行尾互关标记，并支持分页；
 *   · 有用户的地方一律显示头像（积分明细行、弹层顶部的本人条）；
 *   · 签到月历卡片化并补了当月统计与五态图例；碳贡献同样卡片化；
 *   · 「我的文章」每行加缩略图与删除按钮（删除前二次确认、走 post_delete）。
 *
 * 内容流使用固定高度弹层和独立懒列表，离屏头像与缩略图随组合释放。
 * 签到与碳贡献保留原有内容滚动。
 */
@Composable
fun CouiSocialSheet(
    repository: CouiRepository,
    kind: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by repository.state.collectAsState()
    val account = state.account
    val parentScope = rememberCoroutineScope()
    val accountId = account?.id.orEmpty()
    val accountEpoch = state.accountEpoch
    var sheetShown by remember(kind) { mutableStateOf(true) }
    val scope = remember(accountId, accountEpoch, kind, sheetShown) {
        CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    }
    DisposableEffect(scope) { onDispose { scope.cancel() } }
    val context = LocalContext.current
    val title = when (kind) {
        "signin" -> R.string.cp_signin
        "green" -> R.string.cp_green
        "integral" -> R.string.cp_integral
        "posts" -> R.string.cp_posts
        "likes" -> R.string.cp_likes
        "fans" -> R.string.cp_fans
        "follows" -> R.string.cp_follows
        else -> R.string.cp_profile
    }
    var rows by remember(accountId, accountEpoch, kind) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var note by remember(accountId, accountEpoch, kind) { mutableStateOf("") }
    var loading by remember(accountId, accountEpoch, kind) { mutableStateOf(true) }
    var refresh by remember(accountId, accountEpoch, kind) { mutableIntStateOf(0) }
    // 分页：page 给粉丝/关注用，cursor 给「我的文章」用（服务端按最后一条的日期取更旧的）
    var page by remember(accountId, accountEpoch, kind) { mutableIntStateOf(1) }
    var cursor by remember(accountId, accountEpoch, kind) { mutableStateOf("") }
    var more by remember(accountId, accountEpoch, kind) { mutableStateOf(false) }
    var loadingMore by remember(accountId, accountEpoch, kind) { mutableStateOf(false) }
    var moreNote by remember(accountId, accountEpoch, kind) { mutableStateOf("") }
    // 删帖：确认框、正在删的那条、结果提示
    var confirmRow by remember(accountId, accountEpoch, kind) { mutableStateOf<JSONObject?>(null) }
    var deletingId by remember(accountId, accountEpoch, kind) { mutableStateOf("") }
    var deleteNote by remember(accountId, accountEpoch, kind) { mutableStateOf("") }
    // 图片放大预览
    var previewUrl by remember(accountId, accountEpoch, kind) { mutableStateOf<String?>(null) }
    val rowKeys = remember(accountId, accountEpoch, kind) { SocialRowKeyRegistry() }
    val listState = remember(accountId, accountEpoch, kind) { LazyListState() }
    val requestRefresh = refresh
    val isCurrent = {
        scope.isActive && sheetShown && socialSessionMatches(repository.state.value, accountId, accountEpoch) && refresh == requestRefresh
    }

    // 碳贡献本机已有（车况接口里就带着），不打接口；
    // 签到月历不在默认刷新批次里（默认只拉 signin_count），进弹层时按当月补拉一次。
    val local = kind == "green"
    LaunchedEffect(accountId, accountEpoch, kind, refresh, sheetShown) {
        if (!sheetShown) return@LaunchedEffect
        if (local) { loading = false; return@LaunchedEffect }
        if (account == null) { loading = false; return@LaunchedEffect }
        loading = true
        loadingMore = false
        note = ""
        moreNote = ""
        deleteNote = ""
        page = 1
        cursor = ""
        val result = try {
            socialLoad(repository, kind, 1, "", isCurrent)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (!isCurrent()) return@LaunchedEffect
        loading = false
        if (result == null) { note = context.getString(R.string.cp_error); return@LaunchedEffect }
        if (!result.ok) { note = result.message; return@LaunchedEffect }
        val first = result.page ?: return@LaunchedEffect
        rowKeys.clear()
        rows = socialAppendRows(emptyList(), first.rows)
        cursor = first.cursor
        more = first.more
    }

    val subtitle = when {
        loading -> stringResource(R.string.cp_loading)
        note.isNotBlank() -> note
        // 积分明细接口只回最新一批、不支持下翻，其它组照实报条数。
        rows.isNotEmpty() && kind == "integral" -> stringResource(R.string.cp_row_count, rows.size) +
            " · " + stringResource(R.string.cp_integral_gained, integralGained(rows))
        rows.isNotEmpty() -> stringResource(R.string.cp_row_count, rows.size)
        else -> null
    }

    // 半屏弹层的「高度稳定」策略（用户反馈：弹出时先是个只有标题的空壳、数据回来再抽高）。
    // 每种分组给一个与最终列表相近的最小高度，加载中画同样高度的骨架行；内容比它矮就补足，
    // 比它高（正常满页列表）时 heightIn 不起作用，于是弹层高度从头到尾基本不跳。
    val stableHeight = when (kind) {
        "signin" -> 560.dp
        "green" -> 240.dp
        "posts", "likes" -> 400.dp
        else -> 380.dp
    }

    SocialBottomSheet(
        show = sheetShown,
        kind = kind,
        title = stringResource(title),
        subtitle = subtitle,
        // 先把 show 置为 false，由库播放收起动画；动画结束后才让调用方移除组合。
        onDismissRequest = { sheetShown = false },
        onDismissFinished = onDismiss,
    ) {
        if (account == null) {
            Text(stringResource(R.string.cp_no_account), Modifier.fillMaxWidth().padding(20.dp),
                style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyM)
            return@SocialBottomSheet
        }
        when {
            kind == "signin" -> SigninSection(state, stableHeight)
            kind == "green" -> GreenSection(state, stableHeight)
            else -> {
                // LazyListScope 可晚于本次组合执行；行和 key 必须捕获同一份快照。
                val feedRows = rows
                val keys = remember(feedRows, rowKeys) { rowKeys.keysFor(feedRows) }
                LazyColumn(
                    modifier = modifier.fillMaxWidth().fillMaxHeight(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    when {
                        loading -> item(key = "loading") { SocialSkeleton(stableHeight) }
                        feedRows.isEmpty() -> item(key = "empty") {
                            Text(
                                stringResource(R.string.cp_no_data),
                                Modifier.fillMaxWidth().padding(20.dp),
                                style = COUITheme.textStyles.bodyM,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                        }
                        else -> {
                            if (kind == "likes") item(key = "account") { SocialAccountCard(state) }
                            itemsIndexed(feedRows, key = { index, _ -> keys[index] }) { index, row ->
                                SocialFeedRow(index, feedRows.size) {
                                    when (kind) {
                                        "integral" -> IntegralRow(row, myAvatar(state))
                                        "posts" -> PostRow(
                                            row = row,
                                            deletable = true,
                                            deleting = deletingId.isNotBlank() || loadingMore,
                                            onDelete = { if (!loadingMore && deletingId.isBlank() && isCurrent()) confirmRow = row },
                                            onPreview = { if (isCurrent()) previewUrl = it },
                                        )
                                        "likes" -> PostRow(
                                            row = row,
                                            deletable = false,
                                            deleting = false,
                                            onDelete = {},
                                            onPreview = { if (isCurrent()) previewUrl = it },
                                        )
                                        "fans", "follows" -> PersonRow(row)
                                        else -> BasicComponent(
                                            title = row.couiText("nickName", "name", fallback = stringResource(R.string.cp_no_data)),
                                            summary = row.couiText("signature", fallback = "").takeIf { it.isNotBlank() && it != "\u2014" },
                                            startAction = { SocialAvatar(socialAvatar(row), 44.dp) },
                                        )
                                    }
                                }
                            }
                            if (kind == "integral") item(key = "recent") { HintText(stringResource(R.string.cp_recent_only)) }
                            if (kind == "posts") item(key = "posts_hint") { HintText(stringResource(R.string.cp_posts_hint)) }
                            if (more) {
                                item(key = "pagination") {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp)) {
                                        SmallSecondaryButton(
                                            text = if (kind == "posts") stringResource(R.string.cp_load_more)
                                                else stringResource(R.string.cp_load_more_people),
                                            enabled = !loadingMore && deletingId.isBlank() && isCurrent(),
                                            onClick = {
                                                if (loadingMore || deletingId.isNotBlank() || !isCurrent()) return@SmallSecondaryButton
                                                loadingMore = true
                                                moreNote = ""
                                                val nextPage = page + 1
                                                val nextCursor = cursor
                                                scope.launch {
                                                    val result = try {
                                                        socialLoad(repository, kind, nextPage, nextCursor, isCurrent)
                                                    } catch (cancelled: CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        null
                                                    }
                                                    if (!isCurrent()) return@launch
                                                    loadingMore = false
                                                    if (result == null || !result.ok) {
                                                        moreNote = context.getString(R.string.cp_more_failed, result?.message.orEmpty())
                                                        return@launch
                                                    }
                                                    val next = result.page ?: return@launch
                                                    rows = socialAppendRows(rows, next.rows)
                                                    page = nextPage
                                                    cursor = next.cursor
                                                    more = next.more
                                                }
                                            },
                                        )
                                        if (loadingMore) Text(
                                            stringResource(R.string.cp_loading),
                                            Modifier.padding(top = 6.dp),
                                            style = COUITheme.textStyles.bodyXS,
                                            color = COUITheme.colorScheme.labelTertiary,
                                        )
                                    }
                                }
                            } else item(key = "end") { HintText(stringResource(R.string.cp_end_of_list)) }
                        }
                    }
                    if (moreNote.isNotBlank()) item(key = "more_note") { HintText(moreNote) }
                    if (deleteNote.isNotBlank()) item(key = "delete_note") { HintText(deleteNote) }
                }
            }
        }
    }

    // 删帖确认：与弹层同层再压一个对话框（不要塞进弹层内容里，否则会跟着弹层的布局走）。
    // 服务端不可逆，所以必须二次确认。
    val pending = confirmRow
    CouiOverlayDialog(
        show = pending != null,
        title = stringResource(R.string.cp_post_delete_title),
        summary = pending?.let { stringResource(R.string.cp_post_delete_body, socialPostTitle(it)) },
        onDismissRequest = { confirmRow = null },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.coui_cancel)) { confirmRow = null },
            positive = DialogButtonBarAction(stringResource(R.string.cp_post_delete_confirm), recommended = true,
                enabled = deletingId.isBlank() && !loadingMore && isCurrent()) {
                if (loadingMore || deletingId.isNotBlank() || !isCurrent()) return@DialogButtonBarAction
                val target = pending ?: return@DialogButtonBarAction
                confirmRow = null
                val id = socialId(target)
                if (id.isBlank()) {
                    deleteNote = context.getString(R.string.cp_missing_id)
                    return@DialogButtonBarAction
                }
                deletingId = id
                deleteNote = ""
                scope.launch {
                    val reply = try {
                        repository.call("post_delete", mapOf("postId" to id), isCurrent = isCurrent)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (!isCurrent()) return@launch
                    deletingId = ""
                    if (reply == null || !reply.ok) {
                        deleteNote = context.getString(R.string.cp_post_delete_failed,
                            reply?.message?.ifBlank { reply.code }.orEmpty())
                    } else {
                        // 实测服务端缓存约 5 秒内仍会返回这条帖子，所以本机列表**立刻**移除；
                        // 重新打开弹层时若它又出现，就照实画出来（不硬压）。
                        rows = rows.filterNot { socialId(it) == id }
                        deleteNote = context.getString(R.string.cp_post_deleted)
                    }
                }
            },
        )
    }

    // 图片放大：帖子里的缩略图只负责「看个大概」，点开在这里看原图。
    CouiOverlayDialog(
        show = previewUrl != null,
        title = stringResource(R.string.cp_post_image),
        onDismissRequest = { previewUrl = null },
        customContent = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                previewUrl?.let { url ->
                    key(accountId, accountEpoch, kind, url) { SocialPreviewImage(url) }
                }
            }
        },
    ) {
        DialogButtonBar(
            negative = null,
            positive = DialogButtonBarAction(stringResource(R.string.cp_close)) { previewUrl = null },
        )
    }
}

/* ------------------------------- 请求与解析 ------------------------------- */

/** 每页条数与接口一致（mine_fans / mine_follows / mine_article 都是 20 一页）。 */
private const val SOCIAL_PAGE_SIZE = 20

internal fun socialSessionMatches(state: CouiState, accountId: String, accountEpoch: Long): Boolean =
    accountId.isNotBlank() && state.currentAccountId == accountId &&
        state.account?.id == accountId && state.accountEpoch == accountEpoch

internal fun socialAppendRows(current: List<JSONObject>, next: List<JSONObject>): List<JSONObject> {
    val seen = HashSet<String>()
    current.forEach { row -> socialId(row).takeIf { it.isNotBlank() }?.let(seen::add) }
    val out = ArrayList<JSONObject>(current.size + next.size)
    out.addAll(current)
    next.forEach { row ->
        val id = socialId(row)
        if (id.isBlank() || seen.add(id)) out.add(row)
    }
    return out
}

internal class SocialRowKeyRegistry {
    private val keysByRow = IdentityHashMap<JSONObject, MutableList<Long>>()
    private val keysById = HashMap<String, MutableList<Long>>()
    private var nextKey = 0L

    fun keysFor(rows: List<JSONObject>): List<Long> {
        val anonymousOccurrences = IdentityHashMap<JSONObject, Int>()
        val idOccurrences = HashMap<String, Int>()
        val presentRows = IdentityHashMap<JSONObject, Boolean>()
        val presentIds = HashSet<String>()
        val result = ArrayList<Long>(rows.size)
        rows.forEach { row ->
            val id = socialId(row)
            val occurrence: Int
            val keys: MutableList<Long>
            if (id.isNotBlank()) {
                presentIds.add(id)
                occurrence = idOccurrences[id] ?: 0
                idOccurrences[id] = occurrence + 1
                keys = keysById.getOrPut(id) { mutableListOf() }
            } else {
                presentRows[row] = true
                occurrence = anonymousOccurrences[row] ?: 0
                anonymousOccurrences[row] = occurrence + 1
                keys = keysByRow.getOrPut(row) { mutableListOf() }
            }
            while (keys.size <= occurrence) {
                check(nextKey != Long.MAX_VALUE) { "Social row key space exhausted" }
                keys.add(nextKey++)
            }
            result.add(keys[occurrence])
        }
        val iterator = keysByRow.keys.iterator()
        while (iterator.hasNext()) if (!presentRows.containsKey(iterator.next())) iterator.remove()
        keysById.keys.retainAll(presentIds)
        return result
    }

    fun clear() {
        keysByRow.clear()
        keysById.clear()
    }
}

/** 骨架行数：与一页列表的视觉高度对齐，加载态与加载完的弹层高度基本一致。 */
private const val SOCIAL_SKELETON_ROWS = 5

/** 一页的结果：rows 是本页数据，more 是「还有下一页吗」，cursor 是文章翻页游标。 */
private data class SocialPage(
    val rows: List<JSONObject>,
    val more: Boolean,
    val cursor: String,
)

private data class SocialResult(
    val ok: Boolean,
    val message: String,
    val page: SocialPage?,
)

/**
 * 拉一页明细。签名沿用仓库里 [CouiRepository.call]：
 *   · 粉丝/关注真的有 page/pageSize（接口表里声明了这两个参数）；
 *   · 「我的文章」第一页用 `mine_article`，之后用 `mine_article_more` + createDate 游标；
 *   · 积分明细的 page 是假的（只有 pageSize 生效），所以固定只取最新一批；
 *   · 点赞接口 data 不是数组（见 [socialRows]）。
 */
private suspend fun socialLoad(
    repository: CouiRepository,
    kind: String,
    page: Int,
    cursor: String,
    isCurrent: () -> Boolean,
): SocialResult {
    val size = SOCIAL_PAGE_SIZE.toString()
    val reply = when (kind) {
        "signin" -> repository.call("signin_info", isCurrent = isCurrent)
        "fans" -> repository.call("mine_fans", mapOf("page" to page.toString(), "pageSize" to size), isCurrent = isCurrent)
        "follows" -> repository.call("mine_follows", mapOf("page" to page.toString(), "pageSize" to size), isCurrent = isCurrent)
        "likes" -> repository.call("mine_like", isCurrent = isCurrent)
        "posts" -> if (cursor.isBlank()) repository.call("mine_article", isCurrent = isCurrent)
        else repository.call("mine_article_more", mapOf("cursor" to cursor), isCurrent = isCurrent)
        "integral" -> {
            // integralId = totalIntegral 的 uuid。拿不到就交给仓库自己从 responses 里补，
            // 显式传空串会让参数模板解析失败（MISSING_PARAMETER）。
            val id = repository.state.value.responses["integral_total"]
                ?.takeIf { it.ok }?.obj()?.optString("uuid").orEmpty()
            val values = mutableMapOf("page" to "1", "pageSize" to "50")
            if (id.isNotBlank()) values["integralId"] = id
            repository.call("integral_detail", values, isCurrent = isCurrent)
        }
        else -> return SocialResult(true, "", null)
    }
    if (!reply.ok) return SocialResult(false, reply.message.ifBlank { reply.code }, null)
    val list = socialRows(kind, reply.data)
    val nextCursor = if (kind == "posts") {
        list.lastOrNull()?.couiText("createDate", "publishDate", "showDate", fallback = "").orEmpty()
    } else ""
    val more = when (kind) {
        // 「我的文章」：游标还在且本页塞满，才敢继续翻
        "posts" -> nextCursor.isNotBlank() && list.size >= SOCIAL_PAGE_SIZE
        // 粉丝/关注：本页没塞满就是到底了（不能用空数组判，越界页也会回空）
        "fans", "follows" -> list.size >= SOCIAL_PAGE_SIZE
        else -> false
    }
    return SocialResult(true, "", SocialPage(list, more, nextCursor))
}

/** 把接口的 data 摊成行列表；点赞接口的 data 是两个固定键的对象，得先钻进 tzList。 */
private fun socialRows(kind: String, data: Any?): List<JSONObject> {
    if (kind == "likes") {
        (data as? JSONObject)?.optJSONObject("ps0004_02_002_VO")?.let { vo ->
            (vo.optJSONArray("tzList") ?: vo.optJSONArray("list"))?.let { return it.couiObjects() }
        }
    }
    return when (data) {
        is JSONArray -> data.couiObjects()
        is JSONObject -> (data.optJSONArray("list") ?: data.optJSONArray("rows")
            ?: data.optJSONArray("records") ?: data.optJSONArray("data")
            ?: data.optJSONArray("tzList"))?.couiObjects().orEmpty()
        else -> emptyList()
    }
}

/** 行唯一标识：帖子用 tuuid/uuid/postId，粉丝/关注用 fansId/followerId。 */
private fun socialId(row: JSONObject): String =
    row.couiText("tuuid", "uuid", "postId", "articleId", "fansId", "followerId", "id", fallback = "")
        .takeIf { it.isNotBlank() && it != "\u2014" }.orEmpty()

/**
 * 头像字段：实测 `avatar`（OSS 图）是主字段，但社区数据来源多，
 * 这里按「用户/资料类接口常见命名」依次兜底，只收 http(s)，避免把 javascript:/data: 塞给下载器。
 */
private fun socialAvatar(row: JSONObject): String {
    val keys = listOf("avatar", "headImg", "headImgUrl", "headUrl", "picUrl", "userImg", "userImgUrl", "portrait", "imgUrl")
    for (key in keys) {
        val value = row.opt(key)
        if (value == null || value == JSONObject.NULL) continue
        val text = value.toString().trim()
        if (text.startsWith("https://") || text.startsWith("http://")) return text
    }
    return ""
}

/** 本人头像：user_info 是档案主来源（见「我的」页），取不到就不画。 */
private fun myAvatar(state: CouiState): String {
    val info = state.obj("user_info")
    if (info.length() > 0) {
        val fromInfo = socialAvatar(info)
        if (fromInfo.isNotBlank()) return fromInfo
    }
    val profile = state.obj("account_uid_like").optJSONObject("ps0004_01_004_VO")
    return profile?.let { socialAvatar(it) }.orEmpty()
}

/** 本人昵称，与「我的」页同一套兜底：档案 -> 账号名 -> 用户 ID。 */
private fun myNick(state: CouiState): String {
    val info = state.obj("user_info")
    val fromInfo = info.couiText("nickName", "memoName", fallback = "")
    if (fromInfo.isNotBlank() && fromInfo != "\u2014") return fromInfo
    val account = state.account ?: return ""
    return account.name.ifBlank { account.userid }
}

/**
 * 帖子图片：列表给 `bpictures`、详情给 `pictureUrls`，两处都可能是
 * **一段 JSON 字符串**（也可能是 null / "[]" / 真数组），且条目里 `show:false` 是「发帖时标了不展示」。
 * 只收 http(s)。多图按原顺序返回；一张都没有时退回封面图（视频帖就是封面）。
 */
private fun socialPictures(row: JSONObject): List<String> {
    val raw = row.opt("pictureUrls") ?: row.opt("bpictures")
    val array: JSONArray? = when (raw) {
        is JSONArray -> raw
        is String -> {
            val text = raw.trim()
            if (text.isEmpty() || text == "null") null else runCatching { JSONArray(text) }.getOrNull()
        }
        else -> null
    }
    val out = ArrayList<String>()
    array?.couiObjects()?.forEach { picture ->
        val show = picture.opt("show")
        val hidden = show == false || (show is String && show.equals("false", ignoreCase = true)) ||
            (show is Number && show.toInt() == 0)
        if (hidden) return@forEach
        val url = picture.optString("url").trim()
        if (url.startsWith("https://") || url.startsWith("http://")) out.add(url)
    }
    if (out.isEmpty()) {
        val cover = row.optString("coverPictureUrl").trim()
        if (cover.startsWith("https://") || cover.startsWith("http://")) out.add(cover)
    }
    return out
}

/** 正文：去掉 `&&topic&&` 这类服务端内部标记（同原版 postText）。 */
private fun socialPostText(row: JSONObject): String =
    row.couiText("tcontent", "content", "postContent", fallback = "")
        .replace(Regex("&&[A-Za-z]+&&"), "").trim()

private fun socialPostTitle(row: JSONObject): String {
    val title = row.couiText("ttitle", "title", "postTitle", fallback = "").takeIf { it != "\u2014" }.orEmpty()
    if (title.isNotBlank()) return title
    val text = socialPostText(row)
    return if (text.length > 24) text.take(24) + "\u2026" else text
}

/** 关注关系标记：接口字段不确定，只认「有证据显示」的那几种。 */
private fun socialFlag(row: JSONObject, vararg keys: String): Boolean {
    for (key in keys) {
        when (val value = row.opt(key)) {
            is Boolean -> if (value) return true
            is Number -> if (value.toInt() == 1) return true
            is String -> if (value.equals("true", true) || value == "1") return true
        }
    }
    return false
}

/** 积分明细合计（只统计正分，与原版 `gained` 口径一致）。 */
private fun integralGained(rows: List<JSONObject>): Int =
    rows.sumOf { row -> row.optDouble("integralScore", 0.0).takeIf { it > 0 }?.toInt() ?: 0 }

/* ------------------------------- 各个分区 ------------------------------- */

/**
 * 加载中的骨架：和真实列表同样的卡片行（圆形头像位 + 两条文字条），整体高度用 [minHeight] 兜住。
 *
 * 为什么要有它：以前加载态只画一个 96dp 的转圈，面板弹出时只有标题那么高，数据回来才猛地抽高
 * （用户反馈「高度跳」）。骨架让「弹出瞬间」就接近最终高度，转圈缩到卡片下方一行小字。
 */
@Composable
private fun SocialSkeleton(minHeight: Dp) {
    val colors = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme
    val styles = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles
    Column(Modifier.fillMaxWidth().heightIn(min = minHeight).padding(bottom = 16.dp)) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            // 骨架行之间不画分隔线（有底色块就已经能看出是占位）
            CardListGroup(showDividers = false) {
                repeat(SOCIAL_SKELETON_ROWS) { index ->
                    item(key = "social_skeleton_$index") {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.size(44.dp).clip(CircleShape).background(colors.container8))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.fillMaxWidth(0.55f).height(14.dp)
                                    .clip(RoundedCornerShape(7.dp)).background(colors.container8))
                                Box(Modifier.fillMaxWidth(0.32f).height(10.dp)
                                    .clip(RoundedCornerShape(5.dp)).background(colors.container8))
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            CompProgressIndicator(
                type = CompProgressIndicatorType.Small,
                modifier = Modifier.size(20.dp),
            )
            Text(
                stringResource(R.string.cp_loading),
                Modifier.padding(start = 8.dp),
                style = styles.bodyXS,
                color = colors.labelTertiary,
            )
        }
    }
}

/** 签到：连签/本次得分 + 当月统计 + 五态月历 + 图例。 */
@Composable
private fun SigninSection(state: CouiState, minHeight: Dp = 0.dp) {
    val signin = state.obj("signin_info").optJSONObject("data")
        ?: state.obj("signin_info").takeIf { it.length() > 0 }
    val count = state.obj("signin_count").couiText("signCount", "count", fallback = "\u2014")
    val score = signin?.couiText("integral", fallback = "\u2014") ?: "\u2014"
    val stat = signinMonthStat(signin)
    val days = signinCalendarDays(signin)
    // 外边距交给每张卡片自己（统一 12dp）：这样 SigninCalendar 卡片与上面几张同宽、不会被缩窄。
    Column(Modifier.fillMaxWidth().heightIn(min = minHeight).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup {
                item { BasicComponent(title = stringResource(R.string.cp_signin_streak), summary = count + " " + stringResource(R.string.coui_unit_day)) }
                item { BasicComponent(title = stringResource(R.string.cp_signin_score), summary = score + " " + stringResource(R.string.cp_unit_point)) }
            }
        }
        // 当月统计：一眼看出这个月签到做到哪一步，不用逐格数颜色
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.cp_signin_month),
                    style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyS,
                    color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SigninStatCell(stringResource(R.string.cp_signin_signed_days), stat.signed,
                        stringResource(R.string.coui_unit_day), Modifier.weight(1f))
                    SigninStatCell(stringResource(R.string.cp_signin_gift_days), stat.gift,
                        stringResource(R.string.coui_unit_day), Modifier.weight(1f))
                    SigninStatCell(stringResource(R.string.cp_signin_month_points), stat.points,
                        stringResource(R.string.cp_unit_point), Modifier.weight(1f))
                }
                if (stat.supplement > 0 || stat.missed > 0) {
                    Text(stringResource(R.string.cp_signin_extra_days, stat.supplement, stat.missed),
                        style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyXS,
                        color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelTertiary)
                }
            }
        }
        if (days.isEmpty()) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Text(stringResource(R.string.cp_signin_empty),
                    Modifier.fillMaxWidth().padding(16.dp),
                    style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyM,
                    color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
            }
        } else {
            // SigninCalendar 卡片内已经带了同一句提示，这里不再重复画一遍。
            SigninCalendar(days = days)
        }
        // 图例：五个色块一一对应月历里出现的五种状态
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.cp_signin_legend),
                    style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyS,
                    color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LegendDot(3, stringResource(R.string.cp_legend_signed))
                    LegendDot(0, stringResource(R.string.cp_legend_gift))
                    LegendDot(4, stringResource(R.string.cp_legend_supplement))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LegendDot(2, stringResource(R.string.cp_legend_missed))
                    LegendDot(null, stringResource(R.string.cp_legend_unknown))
                }
            }
        }
    }
}

@Composable
private fun LegendDot(statue: Int?, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(signTone(statue)))
        Text("${signinStateMark(statue)} $label", style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyXS,
            color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun SigninStatCell(label: String, value: Int, unit: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("$value $unit", style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.headlineXS, maxLines = 1)
        Text(label, style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyXS,
            color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary, maxLines = 1)
    }
}

/** 本月签到统计（只看 nowSignDetailVos：before/after 是上月末与下月初的补格）。 */
private data class SigninStat(val signed: Int, val gift: Int, val supplement: Int, val missed: Int, val points: Int)

private fun signinMonthStat(root: JSONObject?): SigninStat {
    val array = root?.optJSONArray("nowSignDetailVos") ?: return SigninStat(0, 0, 0, 0, 0)
    var signed = 0
    var gift = 0
    var supplement = 0
    var missed = 0
    var points = 0
    array.couiObjects().forEach { row ->
        val statue = (row.opt("signStatue") as? Number)?.toInt()
        when (statue) {
            0, 1 -> { signed++; gift++ }
            2 -> missed++
            3, 6 -> signed++
            4 -> supplement++
        }
        val score = (row.opt("integralScore") as? Number)?.toInt() ?: 0
        if (score > 0) points += score
    }
    return SigninStat(signed, gift, supplement, missed, points)
}

/** 碳贡献：来自车况接口（vehicle_home.green），不打接口，卡片化展示。 */
@Composable
private fun GreenSection(state: CouiState, minHeight: Dp = 0.dp) {
    val green = homeText(state.obj("vehicle_home"), "greenContribution", "green")
    Column(Modifier.fillMaxWidth().heightIn(min = minHeight).padding(horizontal = 12.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(green, style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.displayS, maxLines = 1)
                    Text(stringResource(R.string.coui_unit_kg),
                        Modifier.padding(bottom = 6.dp),
                        style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyS,
                        color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
                }
                Text(stringResource(R.string.cp_green),
                    style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyS,
                    color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.cp_green_note),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyXS,
                color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelTertiary,
            )
        }
    }
}

/* --------------------------------- 行 --------------------------------- */

/**
 * 积分明细一行：左边头像 + 「名称 + 时间」，右边带正负号的分数。
 * 头像优先用行里自带的（部分版本回传 avatar），没有就用本人头像——「凡用户都显示头像」。
 */
@Composable
private fun IntegralRow(row: JSONObject, fallbackAvatar: String) {
    val score = row.optDouble("integralScore", Double.NaN).takeIf { !it.isNaN() }
    val colors = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme
    // 用户要求：积分明细是「我的账目流水」，同一账号的头像重复出现没有意义，不加头像。
    BasicComponent(
        title = row.couiText("name", fallback = stringResource(R.string.cp_no_data)),
        summary = row.couiText("myDateStr", "createDateStr", fallback = "").takeIf { it.isNotBlank() && it != "\u2014" },
        endActions = {
            if (score != null) Text(
                text = (if (score >= 0) "+" else "") + String.format(java.util.Locale.US, "%.0f", score),
                style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyM,
                color = colors.labelPrimary,
            )
        },
    )
}

/** 每个懒列表项独立组合，首尾使用同一组卡片的圆角和行内间距。 */
@Composable
private fun SocialFeedRow(index: Int, count: Int, content: @Composable () -> Unit) {
    val colors = CardDefaults.defaultColors()
    val top = if (index == 0) CardDefaults.CornerRadius else 0.dp
    val bottom = if (index == count - 1) CardDefaults.CornerRadius else 0.dp
    CompositionLocalProvider(
        LocalCardListPosition provides cardListPositionOf(index, count),
        LocalContentColor provides colors.contentColor,
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .semantics(mergeDescendants = false) { isTraversalGroup = true }
            .squircleSurface(
            color = colors.color,
            topStart = top,
            topEnd = top,
            bottomEnd = bottom,
            bottomStart = bottom,
            weight = COUIRoundCorner.Normal.Weight,
        )) { content() }
    }
}

/**
 * 粉丝 / 关注一行：圆形头像 + 昵称 + 次级信息 + 行尾标记。
 * 次级信息按「签名 > 备注 > 关注时间 > 等级」取第一个有效的，避免空行。
 */
@Composable
private fun PersonRow(row: JSONObject) {
    val nick = row.couiText("nickName", "memoName", "name", fallback = stringResource(R.string.cp_no_data))
    val memo = row.optString("memoName").trim()
    val signature = row.couiText("signature", "signContent", fallback = "").trim()
    val level = row.couiText("level", fallback = "").trim()
    val time = row.couiText("createDate", "followTime", "createTime", "gmtCreate", fallback = "").trim()
    val official = row.couiText("salesConsultantFlag", fallback = "") == "1"
    val mutual = socialFlag(row, "mutual", "bothFollow", "isMutualFollow")
    val followed = socialFlag(row, "isFollow", "followStatus", "followed")
    val secondary = when {
        signature.isNotBlank() && signature != "\u2014" -> signature
        memo.isNotBlank() && memo != nick -> stringResource(R.string.cp_person_memo, memo)
        time.isNotBlank() && time != "\u2014" -> stringResource(R.string.cp_follow_time, time)
        level.isNotBlank() && level != "\u2014" -> stringResource(R.string.cp_level_value, level)
        else -> null
    }
    BasicComponent(
        title = nick,
        summary = secondary,
        startAction = { SocialAvatar(socialAvatar(row), 44.dp) },
        endActions = {
            // 行尾只放一个最说明关系的标记，避免一行堆三个 chip
            if (mutual) TagView(text = stringResource(R.string.cp_mutual_follow), modifier = Modifier.padding(start = 8.dp))
            else if (followed) TagView(text = stringResource(R.string.cp_followed), modifier = Modifier.padding(start = 8.dp))
            else if (official) TagView(text = stringResource(R.string.cp_official), modifier = Modifier.padding(start = 8.dp))
        },
    )
}

/**
 * 我的文章 / 我的点赞一行：头像 + 标题/正文 + 图片缩略图 + （可删时）删除按钮。
 *
 * 用 [BasicComponent] 的 `content` 版本：startAction 放头像、endActions 放删除，
 * 正文与缩略图由 content 自定义，行内间距仍由 COUI 统一给，不自己画边框。
 */
@Composable
private fun PostRow(
    row: JSONObject,
    deletable: Boolean,
    deleting: Boolean,
    onDelete: () -> Unit,
    onPreview: (String) -> Unit,
) {
    val pictures = socialPictures(row)
    val text = socialPostText(row)
    val title = row.couiText("ttitle", "title", "postTitle", fallback = "").takeIf { it != "\u2014" }.orEmpty()
    val time = row.couiText("showDate", "publishDate", "createDate", "date", fallback = "").takeIf { it != "\u2014" }.orEmpty()
    val colors = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme
    val styles = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles
    BasicComponent(
        startAction = { SocialAvatar(socialAvatar(row), 40.dp) },
        endActions = {
            if (deletable) IconButton(onClick = onDelete, enabled = !deleting) {
                Icon(COUIIcons.Delete, stringResource(R.string.cp_post_delete),
                    Modifier.size(20.dp), tint = colors.labelSecondary)
            }
        },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (title.isNotBlank() && title != text) {
                    Text(title, style = styles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (text.isNotBlank()) {
                    Text(text, style = styles.bodyS, color = colors.labelSecondary,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (pictures.isNotEmpty()) {
                    // 缩略图 72dp 圆角方块横向排列；图太多时自己横向滚动，不撑破卡片
                    LazyRow(Modifier.fillMaxWidth().height(72.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(pictures, key = { index, url -> "image:$index:$url" }) { index, url ->
                            PostThumb(url, stringResource(R.string.cp_post_image_number, index + 1, pictures.size), onPreview)
                        }
                    }
                }
                if (time.isNotBlank()) {
                    Text(time, style = styles.bodyXS, color = colors.labelTertiary, maxLines = 1)
                }
            }
        },
    )
}

/** 帖子缩略图：正方形圆角，点开看大图；加载失败就留一个空色块，不画破图标。 */
@Composable
private fun PostThumb(url: String, description: String, onPreview: (String) -> Unit) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(12.dp)
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    LaunchedEffect(url) {
        if (bitmap != null) return@LaunchedEffect
        bitmap = HomeVehicleImageCache.load(context, url)
    }
    Box(Modifier.size(72.dp).clip(shape)
        .background(io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.container8)
        .semantics { contentDescription = description }
        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.cp_post_image_preview)) { onPreview(url) }, contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(bitmap = image.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp).clip(shape))
        } else {
            Icon(COUIIcons.Contacts, null, Modifier.size(20.dp),
                tint = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelTertiary)
        }
    }
}

/** 圆形头像：加载中/失败都回退 COUI 联系人图标（与「我的」页头像同一套缓存）。 */
@Composable
private fun SocialAvatar(url: String, size: Dp) {
    val context = LocalContext.current
    val shape = CircleShape
    var bitmap by remember(url) { mutableStateOf(if (url.isBlank()) null else HomeVehicleImageCache.peek(url)) }
    LaunchedEffect(url) {
        if (url.isBlank() || bitmap != null) return@LaunchedEffect
        bitmap = HomeVehicleImageCache.load(context, url)
    }
    Box(Modifier.size(size).clip(shape)
        .background(io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.container8),
        contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(bitmap = image.asImageBitmap(), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(shape))
        } else {
            Icon(COUIIcons.Contacts, null, Modifier.size(size / 2.4f),
                tint = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
        }
    }
}

/** 弹层顶部「本人」条：头像 + 昵称 + 签名（账号资料接口没回来时整块不画）。 */
@Composable
private fun SocialAccountCard(state: CouiState) {
    val info = state.obj("user_info")
    val nick = myNick(state)
    val avatar = myAvatar(state)
    if (nick.isBlank() && avatar.isBlank()) return
    val signature = info.couiText("signature", fallback = "").takeIf { it.isNotBlank() && it != "\u2014" }
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        CardListGroup {
            item {
                BasicComponent(
                    title = nick.ifBlank { stringResource(R.string.cp_profile) },
                    summary = signature,
                    startAction = { SocialAvatar(avatar, 44.dp) },
                )
            }
        }
    }
}

/** 大图预览内容：按宽度铺满、高度封顶，避免竖图把对话框撑出屏幕。 */
@Composable
private fun SocialPreviewImage(url: String) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    var failed by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        if (bitmap != null) return@LaunchedEffect
        if (url.isBlank()) { failed = true; return@LaunchedEffect }
        try {
            bitmap = HomeVehicleImageCache.load(context, url)
            failed = bitmap == null
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val image = bitmap
    if (image != null) {
        Image(bitmap = image.asImageBitmap(), contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)
                .clip(RoundedCornerShape(16.dp)))
    } else if (failed) {
        Text(
            text = stringResource(R.string.cui_polish_image_failed),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(vertical = 24.dp),
        )
    } else {
        CompProgressIndicator(
            type = CompProgressIndicatorType.Large,
            modifier = Modifier.padding(vertical = 24.dp).size(56.dp),
        )
    }
}

/** 弹层里的小字说明（加载更多失败、删除结果、「到底了」都用它，避免各处各写一套）。 */
@Composable
private fun HintText(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 10.dp),
        style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.bodyXS,
        color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelTertiary,
    )
}

/** 保持现有调用签名，避免父级的 socialKind = null 提前截断库的收起动画。 */
@Composable
private fun SocialBottomSheet(
    show: Boolean,
    kind: String,
    title: String,
    subtitle: String?,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    content: @Composable () -> Unit,
) {
    val lazyFeed = kind in setOf("integral", "posts", "likes", "fans", "follows")
    CouiBottomSheet(
        show = show,
        heightFraction = if (lazyFeed) 0.85f else null,
        scrollContent = !lazyFeed,
        title = title,
        subtitle = subtitle,
        onDismiss = onDismissRequest,
        onDismissFinished = onDismissFinished,
        content = content,
    )
}
