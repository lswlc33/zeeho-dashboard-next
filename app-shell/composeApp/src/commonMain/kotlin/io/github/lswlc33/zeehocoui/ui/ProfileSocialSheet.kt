package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.PROFILE_SOCIAL_PAGE_SIZE
import io.github.lswlc33.zeehocoui.data.profileSocialResponseKey
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.data.profileSignDays
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import io.github.lswlc33.zeehocoui.ui.androidRideDate
import io.github.lswlc33.zeehocoui.ui.androidRideMonthLength
import io.github.lswlc33.zeehocoui.ui.androidRideShiftDay
import io.github.lswlc33.zeehocoui.ui.androidRideToday
import io.github.lswlc33.zeehocoui.ui.androidRideWeekday
import io.github.lswlc33.zeehocoui.ui.CouiBottomSheet
import io.github.lswlc33.zeehocoui.ui.DashboardCardVisibility
import io.github.lswlc33.zeehocoui.ui.RollingMetric
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource

// Pure social projection. Keep requests, mutation and platform image loaders outside this file.
internal data class ProfileSigninDay(val day: String, val date: String, val status: Int?, val currentMonth: Boolean)
internal data class ProfileSigninMonth(
    val signed: Int, val gift: Int, val supplement: Int, val missed: Int, val points: Int,
)
internal enum class ProfileSocialFeedState { Unknown, Loading, AuthenticationRequired, Error, Empty, Content }

internal data class ProfileSocialSnapshot(
    val hasAccount: Boolean = false,
    val available: Boolean = false,
    val signCount: String = "—",
    val signScore: String = "—",
    val month: ProfileSigninMonth? = null,
    val days: List<ProfileSigninDay> = emptyList(),
    val green: String = "—",
    val rows: List<JsonObject> = emptyList(),
    val feedState: ProfileSocialFeedState = ProfileSocialFeedState.Unknown,
    val canLoadMore: Boolean = false,
    val nextPage: Int = 2,
    val nextCursor: String = "",
    val moreFailed: Boolean = false,
    val requestFailed: Boolean = false,
    val failedPage: Int? = null,
    val failedCursor: String = "",
)

internal data class ProfileSocialPageRequest(val page: Int, val cursor: String = "")

internal fun isProfileSocialKind(kind: String): Boolean =
    kind in setOf("signin", "green", "posts", "likes", "fans", "follows")

internal fun profileSocialRequestAllowed(focused: Boolean, sheetActive: Boolean, identityCurrent: Boolean): Boolean =
    focused && sheetActive && identityCurrent

internal fun profileSocialSheetMaxHeight(windowHeight: Dp): Dp = windowHeight * 0.75f

/** Only successful replies in the current repository snapshot may enter the presentation. */
internal fun profileSocialFromResponses(
    state: AppState,
    kind: String,
    loading: Boolean = false,
    requestFailed: Boolean = false,
    requestAuthRequired: Boolean = false,
    failedPage: Int? = null,
    failedCursor: String = "",
): ProfileSocialSnapshot {
    val account = state.account ?: return ProfileSocialSnapshot()
    fun source(id: String): JsonElement? {
        val reply = (state.responses["profile:$id"] ?: state.responses[id])?.takeIf { it.ok && !it.auth } ?: return null
        return profileSocialPayload(reply.data, account.userid)
    }
    return when (kind) {
        "signin" -> {
            val signin = source("signin_info") as? JsonObject
            val count = state.profileSignDays()
            ProfileSocialSnapshot(
                hasAccount = true,
                available = signin?.text("integral", fallback = "—") != "—" && signin != null &&
                    profileSigninMonth(signin) != null && count != "—",
                signCount = count,
                signScore = signin?.text("integral", fallback = "—") ?: "—",
                month = profileSigninMonth(signin),
                days = profileSigninDays(signin),
            )
        }
        "green" -> {
            val home = (source("vehicle_home") as? JsonObject)?.takeIf { value ->
                state.vehicle != null && listOf("vin", "vinNo").all { key ->
                    value.text(key).let { it.isBlank() || it == state.selectedVin }
                }
            }
            val green = home?.text("greenContribution", "green", fallback = "—") ?: "—"
            ProfileSocialSnapshot(hasAccount = true, available = green != "—", green = green)
        }
        else -> {
            val id = when (kind) {
                "posts" -> "mine_article"
                "likes" -> "mine_like"
                "fans" -> "mine_fans"
                "follows" -> "mine_follows"
                else -> return ProfileSocialSnapshot(hasAccount = true)
            }
            val initialReply = if (kind == "likes") source(id)?.let { AppReply(ok = true, data = it) }
                else state.responses[profileSocialResponseKey(state, kind, 1)]
            if (initialReply == null) return ProfileSocialSnapshot(
                hasAccount = true,
                feedState = when {
                    requestAuthRequired -> ProfileSocialFeedState.AuthenticationRequired
                    loading -> ProfileSocialFeedState.Loading
                    requestFailed -> ProfileSocialFeedState.Error
                    else -> ProfileSocialFeedState.Unknown
                },
                requestFailed = requestFailed,
                failedPage = failedPage,
                failedCursor = failedCursor,
            )
            if (requestAuthRequired || initialReply.auth) return ProfileSocialSnapshot(hasAccount = true, feedState = ProfileSocialFeedState.AuthenticationRequired)
            if (!initialReply.ok) return ProfileSocialSnapshot(hasAccount = true, feedState = ProfileSocialFeedState.Error)
            val data = profileSocialPayload(initialReply.data, account.userid)
                ?: return ProfileSocialSnapshot(hasAccount = true, feedState = ProfileSocialFeedState.Error)
            if (!profileSocialHasRows(kind, data)) return ProfileSocialSnapshot(hasAccount = true, feedState = ProfileSocialFeedState.Error)

            val rows = mutableListOf<JsonObject>()
            val seen = mutableSetOf<String>()
            fun append(items: List<JsonObject>) {
                items.forEach { row ->
                    val key = row.text("tuuid", "uuid", "postId", "articleId", "fansId", "followerId", "id")
                    if (key.isBlank() || key == "—" || seen.add(key)) rows += row
                }
            }
            var pageRows = profileSocialRows(kind, data)
            append(pageRows)
            var page = 1
            var cursor = profileSocialCursor(pageRows)
            var canLoadMore = profileSocialHasMore(kind, pageRows, cursor)
            var moreFailed = false
            while (canLoadMore && page < 10000) {
                val nextPage = page + 1
                val next = state.responses[profileSocialResponseKey(state, kind, nextPage)]
                if (next == null) {
                    moreFailed = failedPage == nextPage
                    break
                }
                if (next.auth || !next.ok) {
                    moreFailed = true
                    break
                }
                val nextData = profileSocialPayload(next.data, account.userid)
                if (nextData == null || !profileSocialHasRows(kind, nextData)) {
                    moreFailed = true
                    break
                }
                pageRows = profileSocialRows(kind, nextData)
                append(pageRows)
                page = nextPage
                cursor = profileSocialCursor(pageRows)
                canLoadMore = profileSocialHasMore(kind, pageRows, cursor)
                if (failedPage == page) {
                    moreFailed = true
                    break
                }
            }
            ProfileSocialSnapshot(
                hasAccount = true,
                available = true,
                rows = rows,
                feedState = if (rows.isEmpty()) ProfileSocialFeedState.Empty else ProfileSocialFeedState.Content,
                canLoadMore = canLoadMore,
                nextPage = failedPage?.takeIf { it > 1 } ?: page + 1,
                nextCursor = failedPage?.takeIf { it > 1 }?.let { failedCursor } ?: cursor,
                moreFailed = moreFailed || failedPage == page || failedPage == page + 1,
                requestFailed = failedPage == 1,
                failedPage = failedPage,
                failedCursor = failedCursor,
            )
        }
    }
}

private fun profileSocialPayload(data: JsonElement?, expectedUid: String): JsonElement? {
    if (expectedUid.isBlank()) return null
    var current = data?.takeUnless { it is JsonNull } ?: return null
    val owners = mutableListOf<JsonObject>()
    var depth = 0
    while (depth++ < 4) {
        val layer = current as? JsonObject ?: break
        owners += layer
        val nested = layer["data"]?.takeUnless { it is JsonNull } ?: break
        if (nested !is JsonObject && nested !is JsonArray) break
        current = nested
    }
    val identityMismatch = owners.any { layer ->
        listOf("uid", "userId", "userid").any { key ->
            layer[key]?.takeUnless { it is JsonNull }?.let { value ->
                (value as? JsonPrimitive)?.content != expectedUid
            } == true
        }
    }
    return current.takeUnless { identityMismatch }
}

private fun profileSocialHasRows(kind: String, data: JsonElement): Boolean {
    if (data is JsonArray) return true
    val root = data as? JsonObject ?: return false
    if (kind == "likes") {
        val vo = root["ps0004_02_002_VO"] as? JsonObject
        if (vo?.get("tzList") is JsonArray || vo?.get("list") is JsonArray) return true
    }
    return listOf("list", "rows", "records", "data", "tzList").any { root[it] is JsonArray }
}

private fun profileSocialCursor(rows: List<JsonObject>): String =
    rows.lastOrNull()?.text("createDate", "publishDate", "showDate")?.takeUnless { it == "—" }.orEmpty()

private fun profileSocialHasMore(kind: String, rows: List<JsonObject>, cursor: String): Boolean = when (kind) {
    "posts" -> rows.size >= PROFILE_SOCIAL_PAGE_SIZE && cursor.isNotBlank()
    "fans", "follows" -> rows.size >= PROFILE_SOCIAL_PAGE_SIZE
    else -> false
}

internal fun profileSocialRows(kind: String, data: JsonElement?): List<JsonObject> {
    val root = data as? JsonObject
    if (kind == "likes") {
        val vo = root?.get("ps0004_02_002_VO") as? JsonObject
        val rows = (vo?.get("tzList") as? JsonArray) ?: (vo?.get("list") as? JsonArray)
        if (rows != null) return rows.mapNotNull { it as? JsonObject }
    }
    val rows = data as? JsonArray ?: listOf("list", "rows", "records", "data", "tzList")
        .firstNotNullOfOrNull { root?.get(it) as? JsonArray }
    return rows.orEmpty().mapNotNull { it as? JsonObject }
}

private fun JsonElement?.profileSocialInt(): Int? = (this as? JsonPrimitive)
    ?.takeUnless { it.isString || it is JsonNull }?.doubleOrNull?.takeIf(Double::isFinite)?.toInt()

internal fun profileSigninDays(root: JsonObject?): List<ProfileSigninDay> =
    listOf("beforeSignDetailVos", "nowSignDetailVos", "afterSignDetailVos").flatMap { key ->
        (root?.get(key) as? JsonArray).orEmpty().mapNotNull { item ->
            val row = item as? JsonObject ?: return@mapNotNull null
            val date = androidRideDate(row.text("createDate")) ?: return@mapNotNull null
            ProfileSigninDay(date.takeLast(2), date, row["signStatue"].profileSocialInt(), key == "nowSignDetailVos")
        }
    }

internal enum class SigninState {
    Signed, Gift, Supplement, Missed, Unknown, Future, Outside;

    val signed get() = this == Signed || this == Gift
}

private fun signinState(status: Int?) = when (status) {
    3, 6 -> SigninState.Signed
    0, 1 -> SigninState.Gift
    4 -> SigninState.Supplement
    2 -> SigninState.Missed
    else -> SigninState.Unknown
}

internal data class SigninCell(val date: String, val state: SigninState, val joinsStart: Boolean, val joinsEnd: Boolean)

internal fun signinWeeks(days: List<ProfileSigninDay>, today: String): List<List<SigninCell>> {
    val byDate = days.filter { it.currentMonth }.associateBy { it.date }
    val month = byDate.keys.firstOrNull()?.take(7) ?: return emptyList()
    val first = "$month-01"
    val offset = (androidRideWeekday(first) + 6) % 7
    val length = androidRideMonthLength(month.take(4).toInt(), month.takeLast(2).toInt())
    return List((offset + length + 6) / 7) { week ->
        val dates = List(7) { androidRideShiftDay(first, week * 7 + it - offset) }
        val states = dates.map { date ->
            when {
                !date.startsWith(month) -> SigninState.Outside
                date > today -> SigninState.Future
                else -> signinState(byDate[date]?.status)
            }
        }
        dates.mapIndexed { i, date ->
            val signed = states[i].signed
            SigninCell(date, states[i], signed && states.getOrNull(i - 1)?.signed == true,
                signed && states.getOrNull(i + 1)?.signed == true)
        }
    }
}

/** A missing month is unknown; an explicitly returned empty month is zero records. */
internal fun profileSigninMonth(root: JsonObject?): ProfileSigninMonth? {
    val rows = root?.get("nowSignDetailVos") as? JsonArray ?: return null
    var signed = 0
    var gift = 0
    var supplement = 0
    var missed = 0
    var points = 0
    rows.mapNotNull { it as? JsonObject }.forEach { row ->
        val state = signinState(row["signStatue"].profileSocialInt())
        if (state.signed) signed++
        if (state == SigninState.Gift) gift++
        if (state == SigninState.Missed) missed++
        if (state == SigninState.Supplement) supplement++
        row["integralScore"].profileSocialInt()?.takeIf { it > 0 }?.let { points += it }
    }
    return ProfileSigninMonth(signed, gift, supplement, missed, points)
}

internal fun profileSocialFlag(row: JsonObject, vararg keys: String): Boolean = keys.any { key ->
    val value = row[key] as? JsonPrimitive
    value?.content?.let { it.equals("true", ignoreCase = true) || it == "1" } == true
}

internal fun profileSocialPostText(row: JsonObject): String =
    row.text("tcontent", "content", "postContent").replace(Regex("&&[A-Za-z]+&&"), "").trim()

/** The list uses bpictures; article detail uses pictureUrls. Both may be JSON strings or arrays. */
internal fun profileSocialPictures(row: JsonObject): List<String> {
    fun array(value: JsonElement?): JsonArray? {
        if (value == null || value is JsonNull) return null
        return value as? JsonArray ?: (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { encoded ->
            encoded.trim().takeIf { it.isNotEmpty() && !it.equals("null", true) }
                ?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() }
        }
    }
    fun visibleImages(raw: JsonElement?): List<String> = array(raw).orEmpty().mapNotNull { item ->
        val picture = item as? JsonObject
        val type = (picture?.get("type") as? JsonPrimitive)?.content?.trim()?.lowercase().orEmpty()
        if (type in setOf("video", "movie")) return@mapNotNull null
        val show = picture?.get("show") as? JsonPrimitive
        val hidden = show?.content?.equals("false", ignoreCase = true) == true || show?.content == "0" ||
            show?.takeUnless { it.isString }?.doubleOrNull?.toInt() == 0
        val url = if (picture == null) (item as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            else picture.text("url", "imageUrl", "picUrl", "src")
        url.trim().takeIf { !hidden && profileSocialAvatarUrlAllowed(it) }
    }
    val pictures = visibleImages(row["pictureUrls"]).ifEmpty { visibleImages(row["bpictures"]) }
    return pictures.ifEmpty {
        listOfNotNull(row.text("coverPictureUrl").trim().takeIf(::profileSocialAvatarUrlAllowed))
    }
}

/** Merge a current-owner detail object over its list projection; unknown wrappers stay unknown. */
internal fun profileSocialPostDetail(row: JsonObject, detail: JsonElement?, expectedUid: String): JsonObject {
    val payload = profileSocialPayload(detail, expectedUid) as? JsonObject ?: return row
    val article = listOf("article", "articleInfo", "post", "detail", "commonArticle")
        .firstNotNullOfOrNull { payload[it] as? JsonObject } ?: payload
    val articleOwner = listOf("uid", "userId", "userid").firstNotNullOfOrNull { key ->
        (article[key] as? JsonPrimitive)?.content
    }
    if (articleOwner != null && articleOwner != expectedUid) return row
    return JsonObject(row + article)
}

/** Same profile image fields as the read-only native social sheet; downloads stay in the Android host. */
internal fun profileSocialAvatar(row: JsonObject): String {
    val keys = listOf("avatar", "headImg", "headImgUrl", "headUrl", "picUrl", "userImg", "userImgUrl", "portrait", "imgUrl")
    for (key in keys) {
        val value = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: continue
        if (profileSocialAvatarUrlAllowed(value)) return value
    }
    return ""
}

/** Structural allow-list; Android revalidates DNS/IP, scheme, port, user-info and fragment at the asset boundary. */
internal fun profileSocialAvatarUrlAllowed(raw: String): Boolean {
    if (raw.length !in 1..16_384 || raw.any { it.code !in 33..126 } ||
        !raw.startsWith("https://", ignoreCase = true) || '#' in raw) return false
    val authority = raw.substring(8).substringBefore('/').substringBefore('?')
    if (authority.isBlank() || '@' in authority || '%' in authority || authority.startsWith('[')) return false
    val colon = authority.lastIndexOf(':')
    val host = if (colon >= 0) {
        if (authority.substring(colon + 1) != "443") return false
        authority.substring(0, colon)
    } else authority
    val normalizedHost = host.lowercase()
    if (normalizedHost.length > 253 || normalizedHost.endsWith('.') || normalizedHost == "localhost" ||
        normalizedHost.endsWith(".localhost") || normalizedHost.endsWith(".local") ||
        normalizedHost.all { it.isDigit() || it == '.' }) return false
    val labels = normalizedHost.split('.')
    return labels.size >= 2 && labels.all { label ->
        label.length in 1..63 && label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
            label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
    }
}

internal data class ProfileSocialAvatarPolicy(val shouldDisplay: Boolean, val shouldRequest: Boolean)

internal fun profileSocialAvatarPolicy(active: Boolean, focused: Boolean, identityCurrent: Boolean, url: String): ProfileSocialAvatarPolicy {
    val display = active && identityCurrent && profileSocialAvatarUrlAllowed(url)
    return ProfileSocialAvatarPolicy(shouldDisplay = display, shouldRequest = display && focused)
}

// Shared UI: Android CouiSocialSheet card/section order, dimensions and row presentation.
/** Embed in the profile page's overlays slot. Dismiss removes it only after the sheet exit. */
@Composable
public fun SharedProfileSocialSheet(
    state: AppState,
    kind: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissStarted: (() -> Unit)? = null,
    loading: Boolean = false,
    loadingPage: Int? = null,
    requestFailed: Boolean = false,
    failedPage: Int? = null,
    failedCursor: String = "",
    requestAuthRequired: Boolean = false,
    onRetry: (() -> Unit)? = null,
    onLoadMore: ((Int, String) -> Unit)? = null,
) {
    val identity = listOf(state.currentAccountId, state.selectedVin, state.selectedVehicleAccountId,
        state.accountEpoch, state.vehicleEpoch, kind)
    key(identity) {
        var shown by remember { mutableStateOf(true) }
        val snapshot = remember(state, kind, loading, requestFailed, requestAuthRequired, failedPage, failedCursor) {
            profileSocialFromResponses(state, kind, loading, requestFailed, requestAuthRequired, failedPage, failedCursor)
        }
        val feed = kind in setOf("posts", "likes", "fans", "follows")
        val title = when (kind) {
            "signin" -> Res.string.profile_social_signin
            "green" -> Res.string.profile_social_green
            "posts" -> Res.string.profile_social_posts
            "likes" -> Res.string.profile_social_likes
            "fans" -> Res.string.profile_social_fans
            else -> Res.string.profile_social_follows
        }
        val subtitle = when {
            !snapshot.hasAccount -> stringResource(Res.string.profile_social_no_account)
            feed -> stringResource(when (snapshot.feedState) {
                ProfileSocialFeedState.Loading -> Res.string.profile_social_loading
                ProfileSocialFeedState.AuthenticationRequired -> Res.string.profile_social_auth_required
                ProfileSocialFeedState.Error -> Res.string.profile_social_error
                ProfileSocialFeedState.Unknown -> Res.string.profile_social_missing
                ProfileSocialFeedState.Empty -> Res.string.profile_social_no_data
                ProfileSocialFeedState.Content -> Res.string.profile_social_row_count
            }, snapshot.rows.size)
            kind == "signin" && requestAuthRequired -> stringResource(Res.string.profile_social_auth_required)
            kind == "signin" && loading && snapshot.month == null && snapshot.signScore == "—" ->
                stringResource(Res.string.profile_social_loading)
            kind == "signin" && requestFailed -> stringResource(Res.string.profile_social_error)
            !snapshot.available -> stringResource(Res.string.profile_social_missing)
            kind == "signin" -> null
            else -> stringResource(Res.string.profile_social_readonly)
        }
        val windowHeightPx = LocalWindowInfo.current.containerSize.height
        val sheetModifier = modifier.then(
            if (windowHeightPx > 0) Modifier.heightIn(max = with(LocalDensity.current) {
                profileSocialSheetMaxHeight(windowHeightPx.toDp())
            }) else Modifier,
        )
        CouiBottomSheet(
            show = shown,
            onDismiss = { shown = false; onDismissStarted?.invoke() },
            modifier = sheetModifier,
            title = stringResource(title),
            subtitle = subtitle,
            onDismissFinished = onDismiss,
        ) {
            when {
                !snapshot.hasAccount -> Text(stringResource(Res.string.profile_social_no_account),
                    Modifier.fillMaxWidth().padding(20.dp), style = COUITheme.textStyles.bodyM)
                kind == "signin" -> ProfileSigninSection(
                    snapshot, loading, requestFailed, requestAuthRequired, onRetry, androidRideToday(state),
                )
                kind == "green" -> ProfileGreenSection(snapshot)
                else -> ProfileSocialFeed(state, kind, snapshot, loading, loadingPage, onRetry, onLoadMore, shown)
            }
        }
    }
}

@Composable
private fun ProfileSigninSection(
    snapshot: ProfileSocialSnapshot,
    loading: Boolean,
    requestFailed: Boolean,
    requestAuthRequired: Boolean,
    onRetry: (() -> Unit)?,
    today: String,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            requestAuthRequired -> ProfileSocialHint(stringResource(Res.string.profile_social_auth_required))
            requestFailed -> {
                ProfileSocialHint(stringResource(Res.string.profile_social_error))
                if (onRetry != null) BasicComponent(title = stringResource(Res.string.profile_social_retry), onClick = onRetry)
            }
            loading && snapshot.month == null && snapshot.signScore == "—" -> {
                Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
                ProfileSocialHint(stringResource(Res.string.profile_social_loading))
            }
            !snapshot.available && snapshot.month == null && snapshot.signScore == "—" -> {
                ProfileSocialHint(stringResource(Res.string.profile_social_missing))
                if (onRetry != null) BasicComponent(title = stringResource(Res.string.profile_social_retry), onClick = onRetry)
            }
        }
        val colors = COUITheme.colorScheme
        val month = snapshot.month
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val unit = stringResource(Res.string.profile_social_unit_day)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ProfileSigninStat(stringResource(Res.string.profile_social_signin_streak), snapshot.signCount,
                        unit, Modifier.weight(1f), colors.labelTheme)
                    Spacer(Modifier.width(1.dp).height(26.dp).background(colors.divider))
                    ProfileSigninStat(stringResource(Res.string.profile_social_signin_signed_days),
                        month?.signed?.toString() ?: "—", unit, Modifier.weight(1f), colors.labelPrimary)
                    Spacer(Modifier.width(1.dp).height(26.dp).background(colors.divider))
                    ProfileSigninStat(stringResource(Res.string.profile_social_signin_gift_days),
                        month?.gift?.toString() ?: "—", unit, Modifier.weight(1f), colors.labelPrimary)
                }
                HorizontalDivider()
                val point = stringResource(Res.string.profile_social_unit_point)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Text(stringResource(Res.string.profile_social_signin_score) + "  ${snapshot.signScore} $point",
                        style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
                    Text(stringResource(Res.string.profile_social_signin_month_points) + "  ${month?.points ?: "—"} $point",
                        style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
                }
            }
        }
        val weeks = remember(snapshot.days, today) { signinWeeks(snapshot.days, today) }
        if (weeks.isNotEmpty()) ProfileSigninCalendar(weeks, today)
        if (weeks.isEmpty() && month != null) ProfileSocialHint(stringResource(Res.string.profile_social_signin_empty))
        Text(stringResource(Res.string.profile_social_signin_hint), Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ProfileSigninStat(label: String, value: String, unit: String, modifier: Modifier, color: Color) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RollingMetric("$value $unit", style = COUITheme.textStyles.headlineXS, color = color, overflow = TextOverflow.Clip)
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun signinLabel(state: SigninState): String = stringResource(when (state) {
    SigninState.Signed -> Res.string.profile_social_legend_signed
    SigninState.Gift -> Res.string.profile_social_legend_gift
    SigninState.Supplement -> Res.string.profile_social_legend_supplement
    SigninState.Missed -> Res.string.profile_social_legend_missed
    SigninState.Unknown -> Res.string.profile_social_legend_unknown
    SigninState.Future -> Res.string.profile_social_signin_future
    SigninState.Outside -> Res.string.profile_social_signin_outside
})

@Composable
private fun ProfileSigninCalendar(weeks: List<List<SigninCell>>, today: String) {
    val colors = COUITheme.colorScheme
    val month = weeks.first().last().date.take(7)
    val todayLabel = stringResource(Res.string.profile_social_signin_today, today.takeLast(2).toInt())
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.profile_social_signin_header, month.take(4), month.takeLast(2)),
                    Modifier.weight(1f), style = COUITheme.textStyles.headlineXS)
                if (today.startsWith(month)) {
                    Spacer(Modifier.size(10.dp).border(1.5.dp, colors.labelTheme, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(todayLabel, style = COUITheme.textStyles.bodyS, color = colors.labelTheme)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                stringResource(Res.string.profile_social_signin_weekdays).split(" ").forEach { weekday ->
                    Text(weekday, Modifier.weight(1f), style = COUITheme.textStyles.bodyXS,
                        textAlign = TextAlign.Center, color = colors.labelSecondary)
                }
            }
            weeks.forEach { week ->
                Row(Modifier.fillMaxWidth()) {
                    week.forEach { cell ->
                        ProfileSigninCell(cell, todayLabel.takeIf { today == cell.date && cell.state != SigninState.Outside },
                            Modifier.weight(1f))
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(SigninState.Signed, SigninState.Gift, SigninState.Supplement, SigninState.Missed,
                    SigninState.Unknown).forEach { state ->
                    Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        SigninMark(state)
                        Text(signinLabel(state), style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileSigninCell(cell: SigninCell, today: String?, modifier: Modifier) {
    val colors = COUITheme.colorScheme
    val state = cell.state
    val description = listOfNotNull(cell.date, today, signinLabel(state)).joinToString(", ")
    Box(modifier.height(44.dp).clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            // Use the measured cell center, including fractional pixels on uneven seven-column rows.
            val radius = minOf(18.dp.toPx(), size.minDimension / 2)
            val rtl = layoutDirection == LayoutDirection.Rtl
            val left = if (rtl) cell.joinsEnd else cell.joinsStart
            val right = if (rtl) cell.joinsStart else cell.joinsEnd
            val band = colors.containerThemeHalftone
            if (state == SigninState.Signed) {
                val start = if (left) -radius else center.x - radius
                val end = if (right) size.width + radius else center.x + radius
                clipRect {
                    drawRoundRect(band, Offset(start, center.y - radius), Size(end - start, 2 * radius),
                        CornerRadius(radius))
                }
            }
            if (state == SigninState.Gift) {
                // The gift itself forms the end cap. Never paint a second arc behind its outer edge.
                if (left || right) {
                    val start = if (left) 0f else center.x
                    val end = if (right) size.width else center.x
                    drawRect(band, Offset(start, center.y - radius), Size(end - start, 2 * radius))
                }
                drawCircle(colors.containerYellow, radius, center)
            }
            if (state == SigninState.Supplement) drawCircle(colors.containerViolet, radius, center)
            if (today != null) {
                val stroke = 1.5.dp.toPx()
                val outer = minOf(radius + 3.dp.toPx(), size.minDimension / 2)
                drawCircle(colors.labelTheme, outer - stroke / 2, center, style = Stroke(stroke))
            }
        }
        val foreground = when (state) {
            SigninState.Signed -> colors.labelPrimary
            SigninState.Gift -> if (colors.isDark) colors.yellow else colors.orangeVariant
            SigninState.Supplement -> if (colors.isDark) colors.violet else colors.violetVariant
            SigninState.Outside -> colors.labelTertiary
            else -> colors.labelSecondary
        }
        Column(Modifier.size(36.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text(cell.date.takeLast(2).toInt().toString(), style = COUITheme.textStyles.bodyM,
                color = foreground, maxLines = 1)
            if (state != SigninState.Signed) SigninMark(state, 10.dp)
        }
    }
}

@Composable
private fun SigninMark(state: SigninState, iconSize: Dp = 12.dp) {
    val colors = COUITheme.colorScheme
    when (state) {
        SigninState.Signed -> Spacer(Modifier.size(14.dp, 7.dp).background(colors.labelTheme, CircleShape))
        SigninState.Gift -> Canvas(Modifier.size(iconSize)) {
            val u = size.minDimension / 12f
            val ink = if (colors.isDark) colors.yellow else colors.orangeVariant
            drawCircle(ink, 1.6f * u, Offset(4.4f * u, 2.6f * u), style = Stroke(u))
            drawCircle(ink, 1.6f * u, Offset(7.6f * u, 2.6f * u), style = Stroke(u))
            drawRect(ink, Offset(0f, 4 * u), Size(12 * u, 2 * u))
            drawRect(ink, Offset(u, 7 * u), Size(4.4f * u, 5 * u))
            drawRect(ink, Offset(6.6f * u, 7 * u), Size(4.4f * u, 5 * u))
        }
        SigninState.Supplement, SigninState.Missed -> Canvas(Modifier.size(iconSize)) {
            val plus = state == SigninState.Supplement
            val ink = if (plus) colors.violet else colors.labelSecondary
            val r = size.width * 0.4f
            drawLine(ink, center - Offset(r, 0f), center + Offset(r, 0f), 1.5.dp.toPx())
            if (plus) drawLine(ink, center - Offset(0f, r), center + Offset(0f, r), 1.5.dp.toPx())
        }
        SigninState.Unknown -> Text("?", style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
        SigninState.Future, SigninState.Outside -> Unit
    }
}

@Composable
private fun ProfileGreenSection(snapshot: ProfileSocialSnapshot) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RollingMetric(snapshot.green, style = COUITheme.textStyles.displayS, color = LocalContentColor.current,
                        overflow = TextOverflow.Clip)
                    Text(stringResource(Res.string.profile_social_unit_kg), Modifier.padding(bottom = 6.dp),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
                Text(stringResource(Res.string.profile_social_green), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Text(stringResource(Res.string.profile_social_green_note),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
        }
        if (!snapshot.available) ProfileSocialHint(stringResource(Res.string.profile_social_missing))
    }
}

@Composable
private fun ProfileSocialFeed(
    state: AppState,
    kind: String,
    snapshot: ProfileSocialSnapshot,
    loading: Boolean,
    loadingPage: Int?,
    onRetry: (() -> Unit)?,
    onLoadMore: ((Int, String) -> Unit)?,
    active: Boolean,
) {
    val rows = snapshot.rows
    val loadingFirst = loading && loadingPage == 1 && rows.isNotEmpty()
    val loadingMore = loading && loadingPage != null && loadingPage > 1 && rows.isNotEmpty()
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        when (snapshot.feedState) {
            ProfileSocialFeedState.Unknown -> {
                ProfileSocialHint(stringResource(Res.string.profile_social_missing))
                if (onRetry != null) BasicComponent(title = stringResource(Res.string.profile_social_retry), onClick = onRetry)
            }
            ProfileSocialFeedState.Loading -> {
                Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
                ProfileSocialHint(stringResource(Res.string.profile_social_loading))
            }
            ProfileSocialFeedState.AuthenticationRequired ->
                ProfileSocialHint(stringResource(Res.string.profile_social_auth_required))
            ProfileSocialFeedState.Error -> {
                ProfileSocialHint(stringResource(Res.string.profile_social_error))
                if (onRetry != null) BasicComponent(title = stringResource(Res.string.profile_social_retry), onClick = onRetry)
            }
            ProfileSocialFeedState.Empty -> {
                ProfileSocialHint(stringResource(Res.string.profile_social_no_data))
                if (onRetry != null) BasicComponent(title = stringResource(Res.string.profile_social_retry), onClick = onRetry)
            }
            ProfileSocialFeedState.Content -> {
                if (loadingFirst) ProfileSocialLoading(stringResource(Res.string.profile_social_loading))
                if (snapshot.requestFailed) {
                    ProfileSocialHint(stringResource(Res.string.feedback_profile_social_request_failed))
                    if (onRetry != null) BasicComponent(title = stringResource(Res.string.profile_social_retry), onClick = onRetry)
                }
                if (kind == "likes") ProfileSocialAccountCard(state, active)
                rows.forEachIndexed { index, row ->
                    ProfileSocialFeedRow(index, rows.size) {
                        if (kind == "posts" || kind == "likes") ProfileSocialPostRow(row, kind == "posts", state, active)
                        else ProfileSocialPersonRow(row, state, active)
                    }
                }
                when {
                    loadingMore -> ProfileSocialLoading(stringResource(Res.string.profile_social_loading_more))
                    snapshot.moreFailed -> {
                        ProfileSocialHint(stringResource(Res.string.profile_social_more_error))
                        if (onLoadMore != null) BasicComponent(
                            title = stringResource(Res.string.profile_social_retry),
                            onClick = { onLoadMore(snapshot.nextPage, snapshot.nextCursor) },
                        )
                    }
                    snapshot.canLoadMore && onLoadMore != null -> BasicComponent(
                        title = stringResource(Res.string.feedback_profile_load_more),
                        onClick = { onLoadMore(snapshot.nextPage, snapshot.nextCursor) },
                    )
                }
                ProfileSocialHint(stringResource(if (kind == "posts" || kind == "likes")
                    Res.string.profile_social_posts_unavailable else Res.string.profile_social_readonly))
            }
        }
    }
}

@Composable
private fun ProfileSocialLoading(label: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp))
        ProfileSocialHint(label)
    }
}

@Composable
private fun ProfileSocialFeedRow(index: Int, count: Int, content: @Composable () -> Unit) {
    val colors = CardDefaults.defaultColors()
    val top = if (index == 0) CardDefaults.CornerRadius else 0.dp
    val bottom = if (index == count - 1) CardDefaults.CornerRadius else 0.dp
    CompositionLocalProvider(LocalCardListPosition provides cardListPositionOf(index, count),
        LocalContentColor provides colors.contentColor) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .semantics(mergeDescendants = false) { isTraversalGroup = true }
            .squircleSurface(color = colors.color, topStart = top, topEnd = top, bottomEnd = bottom,
                bottomStart = bottom, weight = COUIRoundCorner.Normal.Weight)) { content() }
    }
}

@Composable
private fun ProfileSocialPersonRow(row: JsonObject, state: AppState, active: Boolean) {
    val nick = row.text("nickName", "memoName", "name", fallback = stringResource(Res.string.profile_social_no_data))
    val memo = row.text("memoName").trim()
    val signature = row.text("signature", "signContent").trim()
    val level = row.text("level").trim()
    val time = row.text("createDate", "followTime", "createTime", "gmtCreate").trim()
    val summary = when {
        signature.isNotBlank() && signature != "—" -> signature
        memo.isNotBlank() && memo != nick -> stringResource(Res.string.profile_social_person_memo, memo)
        time.isNotBlank() && time != "—" -> stringResource(Res.string.profile_social_follow_time, time)
        level.isNotBlank() && level != "—" -> stringResource(Res.string.profile_social_level_value, level)
        else -> null
    }
    BasicComponent(title = nick, summary = summary, startAction = { ProfileSocialAvatar(state, profileSocialAvatar(row), 44.dp, active) }, endActions = {
        val label = when {
            profileSocialFlag(row, "mutual", "bothFollow", "isMutualFollow") -> Res.string.profile_social_mutual_follow
            profileSocialFlag(row, "isFollow", "followStatus", "followed") -> Res.string.profile_social_followed
            row.text("salesConsultantFlag") == "1" -> Res.string.profile_social_official
            else -> null
        }
        if (label != null) TagView(text = stringResource(label), modifier = Modifier.padding(start = 8.dp))
    })
}

@Composable
private fun ProfileSocialPostRow(row: JsonObject, deletable: Boolean, state: AppState, active: Boolean) {
    val pictures = profileSocialPictures(row)
    val text = profileSocialPostText(row)
    val title = row.text("ttitle", "title", "postTitle").takeUnless { it == "—" }.orEmpty()
    val time = row.text("showDate", "publishDate", "createDate", "date").takeUnless { it == "—" }.orEmpty()
    val postId = row.text("tuuid", "uuid", "postId", "articleId", "id").takeUnless { it == "—" }.orEmpty()
    val identity = state.profileIdentity()
    val port = LocalProfileHostPort.current
    val repository = port.repository
    var detailsShown by remember(identity, postId) { mutableStateOf(false) }
    var detail by remember(identity, postId) { mutableStateOf<JsonObject?>(null) }
    var loadingDetail by remember(identity, postId) { mutableStateOf(false) }
    var detailFailed by remember(identity, postId) { mutableStateOf(false) }

    LaunchedEffect(detailsShown, identity, postId, repository) {
        if (!detailsShown || postId.isBlank() || repository == null || state.account == null || !active) return@LaunchedEffect
        loadingDetail = true
        detailFailed = false
        try {
            val reply = repository.callFeature(identity, "post_detail", mapOf("postId" to postId))
            if (detailsShown && repository.featureIdentityCurrent(identity)) {
                if (reply.ok && !reply.auth) {
                    detail = profileSocialPostDetail(row, reply.data, state.account?.userid.orEmpty())
                } else detailFailed = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (detailsShown && repository.featureIdentityCurrent(identity)) detailFailed = true
        } finally {
            if (repository.featureIdentityCurrent(identity)) loadingDetail = false
        }
    }

    BasicComponent(onClick = { detailsShown = true }, content = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileSocialAvatar(state, profileSocialAvatar(row), 40.dp, active, Modifier.align(Alignment.Top))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (title.isNotBlank() && title != text) Text(title, style = COUITheme.textStyles.bodyM,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (text.isNotBlank()) Text(text, style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (pictures.isNotEmpty()) {
                    // A lone picture gets a wide tile; grids stay square so the row never shows a framed blank.
                    val single = pictures.size == 1
                    LazyRow(Modifier.fillMaxWidth().height(if (single) 150.dp else 72.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(pictures, key = { index, url -> "image:" + index + ":" + url }) { index, url ->
                            val description = stringResource(Res.string.profile_social_image_unavailable, index + 1, pictures.size)
                            Box(Modifier.then(if (single) Modifier.fillMaxWidth(0.72f) else Modifier.size(72.dp))
                                .clip(RoundedCornerShape(12.dp)).semantics { contentDescription = description }) {
                                ProfileSocialImage(state, url, active, Modifier.fillMaxSize(), ContentScale.Crop)
                            }
                        }
                    }
                }
                if (time.isNotBlank()) Text(time, style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary, maxLines = 1)
            }
            if (deletable) IconButton(onClick = {}, enabled = false, modifier = Modifier.align(Alignment.Top)) {
                Icon(COUIIcons.Delete, stringResource(Res.string.profile_social_delete_unavailable), Modifier.size(20.dp),
                    tint = COUITheme.colorScheme.labelSecondary)
            }
        }
    })

    val visibleDetail = detail ?: row
    val detailTitle = visibleDetail.text("ttitle", "title", "postTitle").takeUnless { it == "—" }.orEmpty()
    val detailText = profileSocialPostText(visibleDetail)
    val detailPictures = profileSocialPictures(visibleDetail)
    CouiBottomSheet(
        show = detailsShown,
        onDismiss = { detailsShown = false },
        title = detailTitle.ifBlank { stringResource(Res.string.profile_social_posts) },
        subtitle = when {
            loadingDetail -> stringResource(Res.string.profile_social_loading)
            detailFailed -> stringResource(Res.string.profile_social_error)
            else -> visibleDetail.text("showDate", "publishDate", "createDate", "date").takeUnless { it == "—" }.orEmpty()
        },
        heightFraction = 0.75f,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (detailText.isNotBlank()) Text(detailText, style = COUITheme.textStyles.bodyM)
            if (detailPictures.isEmpty()) {
                Text(
                    stringResource(if (detailFailed) Res.string.profile_social_error else Res.string.profile_social_no_data),
                    style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary,
                )
            }
            detailPictures.forEachIndexed { index, url ->
                val description = stringResource(Res.string.profile_social_image_unavailable, index + 1, detailPictures.size)
                // The picture keeps its own ratio at full width instead of a fixed-height frame with grey bars.
                ProfileSocialImage(state, url, active && detailsShown, Modifier.fillMaxWidth().semantics { contentDescription = description },
                    ContentScale.Crop, fitWidth = true)
            }
        }
    }
}

@Composable
private fun ProfileSocialImage(
    state: AppState,
    url: String,
    active: Boolean,
    modifier: Modifier,
    contentScale: ContentScale,
    fitWidth: Boolean = false,
) {
    val repository = LocalProfileHostPort.current.repository
    val identity = state.profileIdentity()
    val identityCurrent = rememberUpdatedState(repository?.featureIdentityCurrent(identity) == true)
    val displayActive = rememberUpdatedState(active && identityCurrent.value && profileSocialAvatarUrlAllowed(url))
    val bitmap = profileRemoteImage(identity, url, displayActive.value, displayActive.value, 8 * 1024 * 1024)
    val visible = bitmap.takeIf { displayActive.value }
    // Before the decode finishes a 16:9 placeholder reserves the same slot, so the sheet does not jump.
    val ratio = visible?.let { it.width.toFloat() / it.height } ?: (16f / 9f)
    Box(modifier.then(if (fitWidth) Modifier.aspectRatio(ratio) else Modifier)
        .clip(RoundedCornerShape(if (fitWidth) 16.dp else 12.dp)).background(COUITheme.colorScheme.container8),
        contentAlignment = Alignment.Center) {
        if (visible != null) DashboardCardVisibility(visible = true, modifier = Modifier.fillMaxSize(), animateInitial = true) { active ->
            if (active) Image(visible, null, Modifier.fillMaxSize(), contentScale = contentScale)
        }
        else Icon(COUIIcons.Contacts, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelTertiary)
    }
}

@Composable
private fun ProfileSocialAvatar(state: AppState, url: String, size: Dp, active: Boolean, modifier: Modifier = Modifier) {
    val repository = LocalProfileHostPort.current.repository
    val identity = state.profileIdentity()
    val focused = LocalWindowInfo.current.isWindowFocused
    val identityCurrent = rememberUpdatedState(repository?.featureIdentityCurrent(identity) == true)
    val policy = profileSocialAvatarPolicy(active && state.account != null, focused, identityCurrent.value, url)
    val visible = profileRemoteImage(identity, url, policy.shouldDisplay, policy.shouldRequest, 4 * 1024 * 1024)
    val description = if (visible == null) stringResource(Res.string.profile_social_avatar_unavailable) else null
    Box(modifier.size(size).clip(CircleShape).background(COUITheme.colorScheme.container8)
        .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center) {
        if (visible != null) DashboardCardVisibility(visible = true, modifier = Modifier.fillMaxSize(), animateInitial = true) { active ->
            if (active) Image(visible, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        else Icon(COUIIcons.Contacts, null, Modifier.size(size / 2.4f), tint = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun ProfileSocialAccountCard(state: AppState, active: Boolean) {
    val user = profileModelFromResponses(state, "").user ?: return
    if (user.nickname.isBlank() && user.avatarUrl.isBlank()) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        CardListGroup {
            item { BasicComponent(title = user.nickname.ifBlank { stringResource(Res.string.profile_social_profile) },
                summary = user.signature.takeIf { it.isNotBlank() && it != "—" },
                startAction = { ProfileSocialAvatar(state, user.avatarUrl, 44.dp, active) }) }
        }
    }
}

@Composable
private fun ProfileSocialHint(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
}
