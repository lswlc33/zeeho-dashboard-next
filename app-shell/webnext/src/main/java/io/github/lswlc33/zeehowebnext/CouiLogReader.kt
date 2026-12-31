package io.github.lswlc33.zeehowebnext

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.util.function.Consumer

internal data class CouiJournalRow(
    val id: String,
    val accountId: String,
    val account: String,
    val title: String,
    val at: Long,
    val kind: String,
    val level: String,
    val category: String,
    val json: JSONObject,
)
internal data class CouiJournalPage(val rows: List<CouiJournalRow>, val next: String, val generation: Long, val scanned: Int = rows.size)
internal data class CouiStorageSize(val id: String, val title: Int, val bytes: Long?, val files: Long?)
internal data class CouiAutoAccount(
    val id: String,
    val label: String,
    val available: Boolean,
    val participating: Boolean,
    val sign: Boolean,
    val tasks: Boolean,
    val content: String,
    val deleteAfterPost: Boolean,
    val gapMs: String,
    val entry: AccountPool.Entry?,
)
internal data class CouiAutoSnapshot(
    val session: NativeStore.Session,
    val enabled: Boolean,
    val time: String,
    val randomEnabled: Boolean,
    val randomRangeMinutes: Int,
    val accounts: List<CouiAutoAccount>,
    val lastAt: Long,
    val lastResult: String,
)

/** 只经原生 journal 查询，不打开私有日志文件；展示前再遮蔽 token 和已知凭据原值。 */
internal object CouiLogReader {
    suspend fun read(context: Context, after: String, secrets: List<String>, limit: Int = 120): CouiJournalPage = withContext(Dispatchers.IO) {
        require(limit in 1..CouiLogSearch.PAGE_SIZE)
        currentCoroutineContext().ensureActive()
        val root = try { JSONObject(AppLog.readJson(context, after, limit)) }
        catch (failure: IOException) {
            if (failure.message == "cursor_expired") throw CouiLogSearch.Invalidated()
            throw failure
        }
        currentCoroutineContext().ensureActive()
        if (root.optBoolean("resetRequired")) throw CouiLogSearch.Invalidated()
        val rows = root.optJSONArray("entries") ?: throw IOException("journal_shape")
        val result = ArrayList<CouiJournalRow>(rows.length())
        val mask = SecretMask(context, secrets)
        for (index in 0 until rows.length()) {
            currentCoroutineContext().ensureActive()
            val input = rows.optJSONObject(index) ?: continue
            val clean = scrub(input, mask) as? JSONObject ?: continue
            result += CouiJournalRow(clean.optString("id"), clean.optString("accountId"), clean.optString("account"),
                clean.optString("title"), clean.optLong("at"), clean.optString("kind"), clean.optString("level"),
                clean.optString("category"), clean)
        }
        CouiJournalPage(result, root.optString("nextAfter"), root.optLong("generation", -1), rows.length())
    }

    suspend fun search(
        context: Context,
        query: String,
        secrets: List<String>,
        current: () -> Boolean,
        publish: suspend (CouiLogSearch.Progress<CouiJournalRow>) -> Unit,
    ) = withContext(Dispatchers.Default) {
        val parsed = CouiLogQuery.parse(query)
        CouiLogSearch.scan(query,
            read = { after, limit ->
                val page = read(context, after, secrets, limit)
                CouiLogSearch.Page(page.rows, page.next, page.generation, page.scanned)
            },
            id = CouiJournalRow::id, text = { searchText(it.json) },
            current = current,
            publish = { progress -> withContext(Dispatchers.Main.immediate) { if (current()) publish(progress) } },
            accept = { _, row -> CouiLogQuery.matches(parsed, row, searchText(row.json)) },
        )
    }

    // 仅搜索时展开已脱敏的 JSON，不让普通翻页或匹配结果持有全文副本。
    private fun searchText(clean: JSONObject) = buildString {
        append(clean.toString())
        fun appendValues(value: Any?) {
            when (value) {
                is JSONObject -> value.keys().forEach { appendValues(value.opt(it)) }
                is JSONArray -> for (i in 0 until value.length()) appendValues(value.opt(i))
                is String -> { append('\n'); append(value) }
            }
        }
        appendValues(clean)
    }

    fun safeText(context: Context, text: String, secrets: List<String>): String {
        return AppLog.sanitize(SecretMask(context, secrets).applyTo(text))
    }

    // exportText 已逐条规范化和脱敏，整份文件只需额外遮盖本机账号凭据，不能再套单条上限。
    fun exportText(context: Context, secrets: List<String>): String =
        SecretMask(context, secrets).applyTo(AppLog.exportText(context))

    private class SecretMask(context: Context, secrets: List<String>) {
        val hidden: String = context.getString(R.string.cu_token_hidden)
        private val ordered = secrets.filter { it.length >= 8 }.distinct().sortedByDescending { it.length }
        fun applyTo(text: String): String {
            var clean = text
            for (secret in ordered) clean = clean.replace(secret, hidden)
            return clean
        }
    }

    private fun scrub(value: Any?, mask: SecretMask, depth: Int = 0): Any? {
        if (depth > 24) return mask.hidden
        return when (value) {
            is JSONObject -> JSONObject().also { output ->
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    output.put(key, if (key.contains("token", true) || key.equals("Authorization", true))
                        mask.hidden else scrub(value.opt(key), mask, depth + 1))
                }
            }
            is JSONArray -> JSONArray().also { output -> for (i in 0 until value.length()) output.put(scrub(value.opt(i), mask, depth + 1)) }
            is String -> AppLog.sanitizeJournalField(mask.applyTo(value))
            else -> value ?: JSONObject.NULL
        }
    }

    /** Formats already-scrubbed journal data without exposing authority, query or fragment. */
    fun requestSummary(row: CouiJournalRow): String? {
        val method = row.json.optString("method").trim().uppercase()
        val url = row.json.optString("url").trim()
        if (method.isEmpty() || url.isEmpty()) return null
        val pathUrl = url.substringBefore("#").substringBefore("?")
        val path = runCatching { URI(pathUrl).rawPath.orEmpty().ifEmpty { "/" } }.getOrNull() ?: return null
        return method + " " + path
    }

    fun displayJson(row: CouiJournalRow, pretty: Boolean): String {
        if (!pretty) return row.json.toString()
        val copy = JSONObject(row.json.toString())
        for (field in listOf("reqBody", "respBody", "detail")) {
            val raw = copy.opt(field) as? String ?: continue
            val text = raw.trim()
            if (text.length > 200_000) continue
            try {
                if (text.startsWith("{")) copy.put(field, JSONObject(text))
                else if (text.startsWith("[")) copy.put(field, JSONArray(text))
            } catch (_: Exception) { /* 非 JSON 正文原样保留。 */ }
        }
        return copy.toString(2)
    }
}

/** 固定类别只测量；历史删除只调对应业务类的公开到包内方法。 */
internal object CouiUtilityStorage {
    suspend fun measure(context: Context): List<CouiStorageSize> = withContext(Dispatchers.IO) {
        fun category(id: String, title: Int, collect: (Consumer<File>) -> Unit): CouiStorageSize {
            val roots = linkedSetOf<File>()
            return try {
                collect(Consumer { roots += it })
                val total = longArrayOf(0, 0)
                for (root in roots) LocalStorageJobs.measure(root, total, 0)
                CouiStorageSize(id, title, total[0], total[1])
            } catch (_: Exception) { CouiStorageSize(id, title, null, null) }
        }
        listOf(
            category("temporary", R.string.cu_temporary) { visitor -> temporaryChildren(context).forEach(visitor::accept) },
            category("webcache", R.string.cu_webcache) { it.accept(File(context.filesDir, "webcache")) },
            category("battery", R.string.cu_battery_history) { BatteryHistory.visitStored(context, it) },
            category("archives", R.string.cu_battery_archives) { BatteryHistory.visitArchives(context, it) },
            category("charge", R.string.cu_charge_history) { ChargeLog.visitHistoryStored(context, it) },
            category("estimate", R.string.cu_charge_estimate) { ChargeLog.visitStored(context, it) },
            category("logs", R.string.cu_log_storage) { AppLog.visitStored(context, it) },
            category("protected", R.string.cu_protected) {
                it.accept(File(context.filesDir.parentFile, "shared_prefs")); it.accept(context.noBackupFilesDir)
            },
        )
    }
    private fun temporaryChildren(context: Context): List<File> = listOfNotNull(context.cacheDir, context.externalCacheDir)
        .distinctBy { it.absolutePath }.flatMap { root ->
            if (Files.isSymbolicLink(root.toPath())) throw IOException("unsafe_path")
            if (!root.exists()) emptyList() else root.listFiles()?.filter { it.name != "update" } ?: throw IOException("unreadable_directory")
        }
    suspend fun clear(context: Context, action: String, session: NativeStore.Session) = withContext(Dispatchers.IO) {
        require(NativeStore.sameAccount(context, session))
        when (action) {
            "temporary" -> temporaryChildren(context).forEach { LocalStorageJobs.deleteTree(it, 0) }
            "battery" -> BatteryHistory.clearStored(context)
            "charge" -> {
                require(NativeStore.sameVehicle(context, session))
                StatusFeed.awaitPageSync()
                val reply = JSONObject(ChargeLog.clearHistory(context, session))
                check(reply.optBoolean("ok"))
            }
            "estimate" -> ChargeLog.clearStored(context)
            "logs" -> AppLog.clear(context)
            else -> throw IllegalArgumentException("unknown_category")
        }
    }
}

internal object CouiUtilityAutomation {
    suspend fun read(context: Context, state: CouiState): CouiAutoSnapshot = withContext(Dispatchers.IO) {
        require(!state.demo)
        synchronized(NativeStore.LOCK) {
            val session = NativeStore.snapshot(context)
            require(session.accountId == state.currentAccountId && session.token == state.account?.token)
            val rows = state.accounts.map { account ->
                val entry = AccountPool.find(context, account.id)
                val valid = entry != null && entry.token == account.token && entry.uid == account.userid
                val settings = NativeStore.autoTaskSettings(context, account.id)
                CouiAutoAccount(account.id, CouiLogReader.safeText(context, account.name.ifBlank { account.userid }, state.accounts.map { it.token }),
                    valid, valid && entry!!.participating, settings.sign, settings.tasks, settings.content,
                    settings.delete, settings.gap.toString(), if (valid) entry else null)
            }
            CouiAutoSnapshot(session, NativeStore.autoEnabled(context), NativeStore.autoTime(context),
                NativeStore.autoRandomEnabled(context), NativeStore.autoRandomRangeMinutes(context), rows,
                NativeStore.autoLastAt(context), CouiLogReader.safeText(context, NativeStore.autoLastResult(context), state.accounts.map { it.token }))
        }
    }

    suspend fun save(context: Context, baseline: CouiAutoSnapshot, draft: CouiAutoSnapshot, isCurrent: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        synchronized(NativeStore.LOCK) {
            if (!isCurrent() || !NativeStore.sameAccount(context, baseline.session)) return@synchronized false
            val current = NativeStore.snapshot(context)
            if (current.epoch != baseline.session.epoch || current.vehicleEpoch != baseline.session.vehicleEpoch) return@synchronized false
            if (!matchesSchedule(context, baseline)) return@synchronized false
            require(NativeStore.validTime(draft.time))
            for (before in baseline.accounts) {
                val target = before.entry ?: continue
                val now = AccountPool.find(context, before.id)
                if (!target.sameCredential(now) || now?.participating != before.participating) return@synchronized false
                val actual = NativeStore.autoTaskSettings(context, before.id)
                if (actual.sign != before.sign || actual.tasks != before.tasks || actual.content != before.content ||
                    actual.delete != before.deleteAfterPost || actual.gap.toString() != before.gapMs) return@synchronized false
            }
            for (account in draft.accounts.filter { it.available }) {
                val gap = account.gapMs.toIntOrNull()
                require(gap != null && gap in 0..60000 && account.content.length <= 2000)
                val target = baseline.accounts.first { it.id == account.id }.entry ?: return@synchronized false
                check(NativeStore.patchAutoScope(context, baseline.session, target,
                    JSONObject().put("accountId", account.id).put("sign", account.sign).put("tasks", account.tasks)))
                check(NativeStore.patchAutoTaskParams(context, baseline.session, target,
                    JSONObject().put("accountId", account.id).put("postContent", account.content)
                        .put("deleteAfterPost", account.deleteAfterPost).put("gapMs", gap)))
            }
            if (!isCurrent() || !NativeStore.sameAccount(context, baseline.session)) return@synchronized false
            NativeStore.setAuto(context, draft.enabled, draft.time, draft.randomEnabled, draft.randomRangeMinutes,
                NativeStore.autoContent(context), NativeStore.autoDelete(context), NativeStore.autoGap(context), NativeStore.autoLastResult(context))
            // 不使用 ensure/schedule：这两条会补跑今天。这里只安排下一常规时刻。
            val scheduleChanged = baseline.time != draft.time || baseline.randomEnabled != draft.randomEnabled ||
                (draft.randomEnabled && baseline.randomRangeMinutes != draft.randomRangeMinutes)
            if (draft.enabled && (!baseline.enabled || scheduleChanged)) AutoTaskScheduler.scheduleTomorrow(context)
            if (!draft.enabled && baseline.enabled) AutoTaskScheduler.cancel(context)
            if (!matchesSchedule(context, draft)) return@synchronized false
            draft.accounts.filter { it.available }.all { account ->
                val actual = NativeStore.autoTaskSettings(context, account.id)
                actual.sign == account.sign && actual.tasks == account.tasks && actual.content == NativeStore.normalizeAutoContent(account.content) &&
                    actual.delete == account.deleteAfterPost && actual.gap.toString() == account.gapMs.toInt().toString()
            }
        }
    }

    private fun matchesSchedule(context: Context, config: CouiAutoSnapshot): Boolean =
        NativeStore.autoEnabled(context) == config.enabled && NativeStore.autoTime(context) == config.time &&
            NativeStore.autoRandomEnabled(context) == config.randomEnabled &&
            NativeStore.autoRandomRangeMinutes(context) == config.randomRangeMinutes
}
