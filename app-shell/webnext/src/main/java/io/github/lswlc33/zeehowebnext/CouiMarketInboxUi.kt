package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal val LocalCouiMarketInbox = staticCompositionLocalOf<CouiMarketInbox?> { null }

/** 只在车机壁纸页持有；离页或转后台时取消，账号身份与车辆属主独立。 */
@Composable
internal fun rememberCouiMarketInbox(repository: CouiRepository, requestScope: CouiFeatureRequestScope): CouiMarketInbox {
    val context = LocalContext.current.applicationContext
    val state by repository.state.collectAsState()
    val preferences = remember(context) { context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE) }
    val sourceRevision = remember(preferences) { AtomicLong(0L) }
    var configChange by remember(preferences) { mutableIntStateOf(0) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "zeeho.wallmarket.url" || key == null) {
                // 即使 A → B → A，也使旧地址请求失效；不只比较最后的 URL 字符串。
                sourceRevision.incrementAndGet()
                configChange++
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val base = remember(configChange, requestScope) { runCatching { couiMarketInboxBase(context) }.getOrNull() }
    val account = state.account
    val identity = listOf(base, configChange, account?.id, account?.userid, account?.token, state.accountEpoch, state.demo)
    val parentScope = rememberCoroutineScope()
    val inbox = remember(repository, identity, requestScope) {
        val capturedEpoch = state.accountEpoch
        val capturedRevision = sourceRevision.get()
        val job = SupervisorJob(parentScope.coroutineContext[Job])
        val scope = CoroutineScope(parentScope.coroutineContext + job)
        val available = !state.demo && account != null && account.token.isNotBlank()
        val current: () -> Boolean = {
            val now = repository.state.value
            val selected = now.account
            job.isActive && requestScope.isActive && !now.demo && available && selected != null &&
                selected.id == account?.id && selected.userid == account?.userid && selected.token == account?.token &&
                now.accountEpoch == capturedEpoch && sourceRevision.get() == capturedRevision &&
                runCatching { couiMarketInboxBase(context) }.getOrNull() == base
        }
        CouiMarketInbox(
            available = available,
            transport = if (available && base != null) couiMarketInboxTransport(context, base, account!!.token, current, requestScope) else null,
            scope = scope,
            isCurrent = current,
            initialError = if (available && base == null) CouiMarketInboxError.CONFIG else null,
        )
    }
    DisposableEffect(inbox) { onDispose { inbox.dispose() } }
    LaunchedEffect(inbox, requestScope) { if (requestScope.isActive) inbox.refresh() }
    return inbox
}

/** 壁纸功能页内部的回复列表，不参与全局消息与角标。 */
@Composable
internal fun CouiWallpaperRepliesSection() {
    val inbox = LocalCouiMarketInbox.current ?: return
    if (!inbox.available) return
    val scope = rememberCoroutineScope()
    Text(stringResource(R.string.mk_replies), style = COUITheme.textStyles.bodyM,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 6.dp))
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            if (inbox.error != null) {
                item(key = "market-inbox-error") {
                    BasicComponent(
                        title = stringResource(when (inbox.error) {
                            CouiMarketInboxError.CONFIG -> R.string.market_inbox_config_error
                            CouiMarketInboxError.WRITE -> R.string.market_inbox_write_error
                            CouiMarketInboxError.PARTIAL -> R.string.market_inbox_partial
                            else -> R.string.market_inbox_load_error
                        }),
                        summary = stringResource(R.string.mk_refresh),
                        onClick = { inbox.refresh() },
                    )
                }
            }
            if (inbox.loading || inbox.markingRead || !inbox.loaded && inbox.error == null) {
                item(key = "market-inbox-loading") {
                    BasicComponent(title = stringResource(if (inbox.markingRead)
                        R.string.market_inbox_marking else R.string.market_inbox_loading))
                }
            } else if (inbox.loaded && inbox.replies.isEmpty()) {
                item(key = "market-inbox-empty") { BasicComponent(title = stringResource(R.string.mk_replies_empty)) }
            }
            inbox.replies.forEach { reply ->
                item(key = "market-reply-" + reply.id) {
                    BasicComponent(
                        title = reply.author.ifBlank { stringResource(R.string.mk_anonymous) },
                        summary = reply.content,
                        startBadge = !reply.read,
                        onClick = {
                            if (!reply.read && !inbox.markingRead) scope.launch { inbox.markRead(reply) }
                        },
                    )
                }
            }
            if (inbox.loaded && inbox.unreadCount > inbox.replies.count { !it.read }) {
                item(key = "market-inbox-older") {
                    BasicComponent(title = stringResource(R.string.market_inbox_older))
                }
            }
        }
    }
}
