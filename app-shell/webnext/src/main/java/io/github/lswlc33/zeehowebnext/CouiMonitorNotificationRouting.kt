package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal class CouiMonitorNotificationRoute private constructor(
    val type: String, val scope: String, val item: String, private val proof: String,
) {
    data class Target(val account: CouiAccount, val vin: String)
    val liveCharge: Boolean get() = item == "charge_progress" || item == PendingEvents.START

    fun resolve(context: Context): Target? {
        val snapshot = CouiAccountRetention.monitorSnapshot(context) ?: return null
        val target = if (type == "message") {
            snapshot.accounts.firstOrNull { CouiAccountRetention.scopeKey(it.id, it.userid, "") == scope }
                ?.let { Target(it, "") }
        } else {
            snapshot.accounts.firstNotNullOfOrNull { account ->
                snapshot.proofs.firstOrNull { CouiAccountRetention.matches(it, account) }?.vins
                    ?.firstOrNull { CouiAccountRetention.scopeKey(account.id, account.userid, it) == scope }
                    ?.let { Target(account, it) }
            }
        } ?: return null
        return target.takeIf { isAllowed(context, it) }
    }

    fun isAllowed(context: Context, target: Target): Boolean {
        val (a, v) = target
        return Notify.monitorRouteValid(context, type, scope, item, a.token, proof) &&
            if (v.isEmpty()) CouiAccountRetention.accountAllowed(context, a.id, a.token, a.userid)
            else CouiAccountRetention.vehicleAllowed(context, a.id, a.token, a.userid, v) &&
                (!liveCharge || MonitorIdentity.vehicles(context).any {
                    it.vehicleKey == scope && MonitorIdentity.authorized(context, it, "notification_click")
                })
    }

    companion object {
        private val scopePattern = Regex("scope:[0-9a-f]{64}")
        private val digestPattern = Regex("[0-9a-f]{64}")
        private val vehicleKinds = PendingEvents.MONITOR_KINDS.toSet() + "charge_progress"

        fun take(intent: Intent?): CouiMonitorNotificationRoute? {
            if (intent?.action != Notify.MONITOR_OPEN) return null
            val uri = intent.data ?: return null
            if (uri.scheme != "coui-notification" || uri.query != null || uri.fragment != null) return null
            val type = uri.authority ?: return null
            val parts = uri.pathSegments
            if (parts.size != 3 || !scopePattern.matches(parts[0]) || !digestPattern.matches(parts[2])) return null
            val item = parts[1]
            if (type == "message" && digestPattern.matches(item) || type == "vehicle" && item in vehicleKinds)
                return CouiMonitorNotificationRoute(type, parts[0], item, parts[2])
            return null
        }
    }
}

@Composable
internal fun CouiMonitorNotificationPage(
    repository: CouiRepository, route: CouiMonitorNotificationRoute, onVehicleOpened: () -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val prefs = remember(context) { context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE) }
    val theme = rememberCouiThemeController(prefs.getString("theme_mode", "system").orEmpty(),
        prefs.getString("accent", DEFAULT_COUI_ACCENT).orEmpty(), prefs.getBoolean("monet_enabled", false))
    var target by remember(route) { mutableStateOf<CouiMonitorNotificationRoute.Target?>(null) }
    var readIdentity by remember(route) { mutableStateOf<List<Any>?>(null) }
    var row by remember(route) { mutableStateOf<JSONObject?>(null) }
    var finished by remember(route) { mutableStateOf(false) }
    BackHandler(onBack = onClose)
    LaunchedEffect(route, repository) {
        try {
            repository.initialize()
            val resolved = withContext(Dispatchers.IO) { route.resolve(context) } ?: return@LaunchedEffect
            if (!route.isAllowed(context, resolved) || repository.state.value.demo) return@LaunchedEffect
            val a = resolved.account
            if (repository.state.value.currentAccountId != a.id) repository.selectAccount(a.id)
            val now = repository.state.value
            if (now.currentAccountId != a.id || !route.isAllowed(context, resolved)) return@LaunchedEffect
            target = resolved
            if (route.type == "vehicle") {
                repository.selectVehicle(resolved.vin, a.id)
                val latest = repository.state.value
                if (route.isAllowed(context, resolved) && latest.currentAccountId == a.id &&
                    latest.vehicle?.ownerAccountId == a.id && latest.selectedVin == resolved.vin) onVehicleOpened()
                return@LaunchedEffect
            }
            val identity = now.messageInboxIdentity()
            readIdentity = identity
            fun current() = repository.state.value.messageInboxIdentity() == identity && route.isAllowed(context, resolved)
            row = withTimeoutOrNull(15_000) {
                val fingerprints = HashSet<String>()
                val pageSize = 20
                for (page in 1..30) {
                    if (!current()) break
                    val reply = repository.call("msg_list", mapOf("page" to "$page", "pageSize" to "$pageSize"), isCurrent = ::current)
                    val data = parseCouiMessagePage(reply, page, pageSize) ?: break
                    if (!current() || !fingerprints.add(data.fingerprint)) break
                    data.rows.firstOrNull { Notify.digest(it.vehicleMessageId()) == route.item }?.let { return@withTimeoutOrNull it }
                    if (data.terminal) break
                }
                null
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* No unrelated target or content is shown on failure. */ }
        finally { finished = true }
    }
    val detail = row?.takeIf {
        state.messageInboxIdentity() == readIdentity && target?.let { route.isAllowed(context, it) } == true
    }
    val title = detail?.couiText("title", "msgTitle", fallback = stringResource(R.string.home_msg_untitled))
        ?: stringResource(R.string.monitor_notify_open)
    COUITheme(controller = theme, textStyles = CouiFonts.textStyles()) {
        CouiPage(title = title, onBack = onClose, modifier = Modifier.fillMaxSize()) {
            item {
                val text = when {
                    detail != null -> detail.couiText("detail", "content", "msgContent", "body", fallback = "")
                    finished -> stringResource(R.string.monitor_notify_unavailable)
                    else -> stringResource(R.string.monitor_notify_loading)
                }
                Text(text, modifier = Modifier.padding(16.dp), color = COUITheme.colorScheme.labelSecondary,
                    style = COUITheme.textStyles.bodyM)
            }
        }
    }
}
