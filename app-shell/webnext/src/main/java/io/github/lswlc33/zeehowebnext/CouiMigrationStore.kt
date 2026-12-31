package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.system.Os
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** 凭据只存在私有暂存文件和内存，异常仅返回固定错误码，禁止打印源文档。 */
internal class CouiMigrationFailure(val reason: String) : IOException(reason)
internal data class CouiMigrationReport(val accounts: Int, val samples: Int, val charges: Int, val settings: Int,
    val rides: Int = 0, val images: Int = 0, val retained: Int = 0, val inductive: Int = 0,
    val materials: Int = 0, val retainedUploads: Int = 0, val retainedStyles: Int = 0)
internal data class CouiMigrationPreview(val samples: Int = 0, val charges: Int = 0, val rides: Int = 0,
    val images: Int = 0, val settings: Int = 0, val retained: Int = 0, val inductive: Int = 0, val rebind: Int = 0,
    val materials: Int = 0, val retainedUploads: Int = 0, val retainedStyles: Int = 0)
internal class CouiMigrationPlan(
    val accounts: List<CouiAccount>, val active: String, val selectedVin: String,
    val accountRows: List<JSONObject>, val panel: JSONObject, val preferences: JSONObject,
    val source: File?, val accountOnly: Boolean,
    val preview: CouiMigrationPreview = CouiMigrationPreview(), val bundleId: String = "",
    val preferenceSets: JSONObject = JSONObject(),
    val vehicleMaterials: CouiFullMigration.VehicleMaterials = CouiFullMigration.VehicleMaterials(),
) : Closeable {
    override fun close() { source?.deleteRecursively() }
}

/** Only a user-selected local document enters this transaction; no cross-sandbox or root access. */
internal object CouiMigrationStore {
    private const val MAX_FILE = 8 * 1024 * 1024
    private const val TRANSACTION = "coui-migration-transaction-v1"
    private val processLock = Any()
    // Source automation definitions remain retained; an already-enabled target scheduler must not execute imported tasks.
    private val nativeSettings = setOf("messages_on", "charging_on", "seatHideModesVins")
    private val batteryPath = Regex("battery/hist-[0-9a-f]{16}\\.bin")
    private val chargePath = Regex("charge-history/(?:charge-[0-9a-f]{64}\\.json|floor\\.json)")

    fun backupPlan(context: Context, uri: Uri): CouiMigrationPlan {
        return context.contentResolver.openInputStream(uri)?.buffered()?.use { input ->
            input.mark(4); val first = input.read(); val second = input.read(); input.reset()
            if (first == 0x50 && second == 0x4b) CouiFullMigration.plan(context, input) else backupPlan(input)
        } ?: fail("BACKUP_INVALID")
    }

    internal fun backupPlan(input: java.io.InputStream): CouiMigrationPlan {
        val bytes = readBounded(input, CouiAccountStorage.MAX_BACKUP_BYTES)
        val rows = try { AccountBackupCodec.decode(utf8(bytes)) } catch (_: Exception) { fail("BACKUP_INVALID") }
        val accounts = rows.map { CouiAccount("a_" + UUID.randomUUID().toString().replace("-", ""), it.token, it.userid, "") }
        validateAccounts(accounts)
        return CouiMigrationPlan(accounts, accounts.first().id, "", emptyList(), JSONObject(), JSONObject(), null, true)
    }

    internal fun privatePlan(stage: File, providedPrefs: JSONObject = JSONObject()): CouiMigrationPlan {
        val panelFile = File(stage, "panel_store.json")
        val panel = if (panelFile.exists()) strictObject(panelFile, MAX_FILE) else JSONObject()
        for (key in panel.keys()) {
            if (key.length !in 1..256 || panel.opt(key) !is String || panel.getString(key).toByteArray().size > 2 * 1024 * 1024)
                fail("SOURCE_INVALID")
        }
        val prefs = providedPrefs
        val pool = panel.optString(AccountPool.KEY).takeIf { it.isNotBlank() }?.let { strictObject(it, 2 * 1024 * 1024) }
        val accountRows = ArrayList<JSONObject>()
        val accounts = ArrayList<CouiAccount>()
        val rows = pool?.optJSONArray("accounts") ?: JSONArray()
        if (rows.length() > CouiAccountStorage.MAX_ACCOUNTS) fail("ACCOUNT_LIMIT")
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: fail("SOURCE_INVALID")
            val token = CouiCredentials.cleanToken(row.optString("token"))
            val uid = CouiCredentials.normalizeUid(row.opt("uid")) ?: fail("SOURCE_INVALID")
            val id = row.optString("id")
            accounts += CouiAccount(id, token, uid, row.optString("label").take(80))
            accountRows += row
        }
        if (accounts.isEmpty() && pool == null && panel.optString("zeeho.session.cleared.v1") != "1") {
            val session = panel.optString("zeeho.session.v1").takeIf { it.isNotBlank() }?.let { strictObject(it, 1024 * 1024) }
            val legacy = AccountBackupCodec.legacySession(session?.toString(), prefs.optString("token"), prefs.optString("uid"))
            if (legacy != null) accounts += CouiAccount("single", legacy.token, legacy.userid, "")
        }
        if (accounts.isNotEmpty()) validateAccounts(accounts)
        val active = pool?.optString("active").orEmpty().ifBlank { accounts.firstOrNull()?.id.orEmpty() }
        if (active.isNotEmpty() && accounts.none { it.id == active }) fail("SOURCE_INVALID")
        val selected = if (pool?.optString("mode") == "aggregate") pool.optString("aggregateVin") else
            accountRows.firstOrNull { it.optString("id") == active }?.optString("vin").orEmpty().ifBlank {
                panel.optString("zeeho.session.v1").takeIf { it.isNotBlank() }?.let { strictObject(it, 1024 * 1024).optString("vin") }.orEmpty()
                    .ifBlank { prefs.optString("vin") }
            }
        if (selected.length > 128 || selected.any { it.code < 32 }) fail("SOURCE_INVALID")
        return CouiMigrationPlan(accounts, active, selected, accountRows, panel, prefs, stage, false)
    }

    private fun validateAccounts(accounts: List<CouiAccount>) {
        if (accounts.isEmpty() || accounts.size > CouiAccountStorage.MAX_ACCOUNTS) fail("ACCOUNT_LIMIT")
        val ids = HashSet<String>(); val uids = HashSet<String>(); val tokens = HashSet<String>()
        accounts.forEach {
            if (!it.id.matches(Regex("[A-Za-z0-9_-]{1,80}")) || !ids.add(it.id)
                || !CouiCredentials.validToken(it.token) || !tokens.add(it.token)
                || it.userid.length !in 1..128 || it.userid.any { c -> c.code < 32 || c.code == 127 }
                || !uids.add(it.userid)) fail("SOURCE_INVALID")
        }
    }

    /** Repository 已持账号写锁；两类历史锁覆盖准备、备份、提交和回滚，不覆盖网络请求。 */
    fun apply(context: Context, plan: CouiMigrationPlan,
        after: CouiAccountStorage.Snapshot, idMap: Map<String, String>, storage: CouiAccountStorage): CouiMigrationReport = synchronized(processLock) {
        BatteryHistory.migrationLocked {
            ChargeLog.migrationLocked { RideStore.migrationLocked {
                recoverLocked(context)
                val transaction = File(context.noBackupFilesDir, TRANSACTION)
                check(transaction.mkdir()); Os.chmod(transaction.path, 0x1c0)
                try {
                    val puts = JSONObject()
                    for (key in plan.panel.keys()) {
                        if (!panelSetting(key)) continue
                        val mapped = mapKey(key, idMap)
                        if (PanelStore.get(context, mapped) == null)
                            puts.put(mapped, mapPanelValue(key, plan.panel.getString(key), plan.accounts, idMap))
                    }
                    val currentPool = runCatching { JSONObject(PanelStore.get(context, AccountPool.KEY).orEmpty()) }.getOrElse { JSONObject() }
                    val existingRows = currentPool.optJSONArray("accounts") ?: JSONArray()
                    val mergedRows = JSONArray()
                    for (account in after.accounts) {
                        var row: JSONObject? = null
                        for (i in 0 until existingRows.length()) if (existingRows.getJSONObject(i).optString("id") == account.id) row = existingRows.getJSONObject(i)
                        if (row == null) row = plan.accountRows.firstOrNull { idMap[it.optString("id")] == account.id }
                        val result = row?.let { JSONObject(it.toString()) } ?: JSONObject()
                        mergedRows.put(result.put("id", account.id).put("token", account.token).put("uid", account.userid).put("label", account.name))
                    }
                    val pool = JSONObject(currentPool.toString()).put("v", 1).put("accounts", mergedRows).put("active", after.activeId)
                    if (!pool.has("mode")) pool.put("mode", runCatching { JSONObject(plan.panel.optString(AccountPool.KEY)).optString("mode", "separate") }.getOrDefault("separate"))
                    if (plan.bundleId.isNotEmpty()) {
                        pool.put("aggregateVin", after.selectedVin)
                        for (i in 0 until mergedRows.length()) {
                            val row = mergedRows.getJSONObject(i); val vehicles = JSONArray()
                            after.vehicles.orEmpty().filter { it.ownerAccountId == row.optString("id") }.forEach { vehicle ->
                                vehicles.put(JSONObject(vehicle.raw.toString()).put("vin", vehicle.vin).put("name", vehicle.name))
                            }
                            row.put("vehicles", vehicles)
                            if (row.optString("id") == after.activeId) row.put("vin", after.selectedVin)
                        }
                    }
                    puts.put(AccountPool.KEY, pool.toString())
                    val prefChanges = preferencesFor(context, plan, pool)
                    val writes = LinkedHashMap<String, File>()
                    var samples = 0; var charges = 0
                    val source = plan.source
                    if (source != null) {
                        // 先解析全局清除墓碑，即使源目录没有账本也不能放过损坏 floor。
                        val sourceFloor = ChargeLog.migrationFloor(File(source, "charge-history"))
                        for (incoming in File(source, "battery").listFiles().orEmpty().sortedBy { it.name }) {
                            val relative = "battery/" + incoming.name
                            if (!batteryPath.matches(relative)) fail("SOURCE_INVALID")
                            val prepared = File(transaction, "prepared-" + writes.size)
                            samples += BatteryHistory.prepareMigration(incoming, target(context, relative), prepared)
                            writes[relative] = prepared
                        }
                        for (incoming in File(source, "charge-history").listFiles().orEmpty().sortedBy { it.name }) {
                            if (incoming.name == "floor.json") continue // 上面已完整校验，水位传入每一条账本。
                            // 旧格式每个采样点至少占六个节点；文件仍限 2 MiB，账号备份不放宽。
                            val ledgerLimit = 2 * 1024 * 1024
                            val text = utf8(incoming.inputStream().use { readBounded(it, ledgerLimit) })
                            val ledger = try {
                                AccountBackupCodec.parseStrict(text, ledgerLimit, 400_000)
                                JSONObject(text)
                            } catch (_: Exception) { fail("SOURCE_INVALID") }
                            val oldOwner = ledger.optString("ownerId")
                            val owner = plan.accounts.firstOrNull { it.id == oldOwner } ?: fail("SOURCE_INVALID")
                            if (ledger.optString("ownerUid") != owner.userid || ledger.optString("vin").length !in 1..128) fail("SOURCE_INVALID")
                            val newOwner = idMap[owner.id] ?: fail("SOURCE_INVALID")
                            val relative = "charge-history/" + ChargeLog.migrationName(newOwner, owner.userid, ledger.getString("vin"))
                            val prepared = File(transaction, "prepared-" + writes.size)
                            charges += ChargeLog.prepareMigration(incoming, target(context, relative), prepared, newOwner, owner.userid, sourceFloor)
                            writes[relative] = prepared
                        }
                    }
                    val extra = CouiFullMigration.prepareExtras(context, plan, after, idMap, writes, transaction)
                    // 先完整准备所有文件并校验，再写恢复日志；日志落盘之前不改任何现有数据。
                    val journal = JSONObject().put("version", 1).put("files", JSONArray()).put("panel", JSONObject()).put("prefs", JSONObject())
                    writes["coui_accounts_v1.json"] = File(transaction, "accounts-persisted-by-storage")
                    val files = journal.getJSONArray("files")
                    for ((relative, _) in writes) {
                        val current = target(context, relative)
                        val backup = File(transaction, "before-" + files.length())
                        if (current.exists()) atomicCopy(backup, current)
                        files.put(JSONObject().put("path", relative).put("present", current.exists()).put("backup", backup.name))
                    }
                    for (key in puts.keys()) journal.getJSONObject("panel").put(key, PanelStore.get(context, key) ?: JSONObject.NULL)
                    for ((name, changes) in prefChanges) {
                        val old = JSONObject(); val current = context.getSharedPreferences(name, 0)
                        for (key in changes.keys()) old.put(key, encodePreference(current.all[key]))
                        journal.getJSONObject("prefs").put(name, old)
                    }
                    atomicWrite(File(transaction, "journal.json"), journal.toString().toByteArray(StandardCharsets.UTF_8))
                    try {
                        for ((relative, prepared) in writes) if (relative != "coui_accounts_v1.json") atomicCopy(target(context, relative), prepared)
                        if (!PanelStore.commit(context, JSONObject().put("puts", puts).put("removes", JSONArray()).toString())) fail("WRITE_FAILED")
                        for ((name, changes) in prefChanges) applyPreferences(context.getSharedPreferences(name, 0), changes)
                        storage.save(after)
                        if (!storage.load().hasSameContentAs(after)) fail("WRITE_FAILED")
                        atomicWrite(File(transaction, "committed"), byteArrayOf(1))
                    } catch (failure: Exception) {
                        try {
                            CouiAccountRetention.beginRecovery(context)
                            restore(context, transaction, journal)
                            finishTransaction(transaction)
                            CouiAccountRetention.completeRecovery(context)
                        }
                        catch (_: Exception) { fail("RECOVERY_REQUIRED") }
                        throw failure
                    }
                    finishTransaction(transaction)
                    CouiMigrationReport(plan.accounts.size, samples, charges, puts.length() - 1 + prefChanges.values.sumOf { it.length() },
                        extra.rides, extra.images, extra.retained, extra.inductive, extra.materials, extra.retainedUploads, extra.retainedStyles)
                } catch (failure: Exception) {
                    if (!File(transaction, "journal.json").exists()) transaction.deleteRecursively()
                    throw failure
                }
            } }
        }
    }

    fun recover(context: Context) = synchronized(processLock) {
        BatteryHistory.migrationLocked { ChargeLog.migrationLocked { RideStore.migrationLocked { recoverLocked(context) } } }
    }
    private fun recoverLocked(context: Context) {
        val transaction = File(context.noBackupFilesDir, TRANSACTION)
        if (!transaction.exists()) {
            try { CouiAccountRetention.completeRecovery(context) }
            catch (_: Exception) { fail("RECOVERY_REQUIRED") }
            return
        }
        CouiAccountRetention.beginRecovery(context)
        if (Files.isSymbolicLink(transaction.toPath())) fail("RECOVERY_REQUIRED")
        try {
            if (!File(transaction, "committed").exists() && File(transaction, "journal.json").exists())
                restore(context, transaction, strictObject(File(transaction, "journal.json"), 4 * 1024 * 1024))
            finishTransaction(transaction)
            CouiAccountRetention.completeRecovery(context)
        } catch (_: Exception) { fail("RECOVERY_REQUIRED") }
    }
    private fun finishTransaction(transaction: File) {
        // 恢复入口必须先撤销：即使清理备份时中断，也不能重放已结束的事务。
        Files.deleteIfExists(File(transaction, "journal.json").toPath())
        transaction.deleteRecursively()
    }
    private fun restore(context: Context, transaction: File, journal: JSONObject) {
        if (journal.optInt("version") != 1) fail("RECOVERY_REQUIRED")
        val files = journal.getJSONArray("files")
        for (i in 0 until files.length()) {
            val item = files.getJSONObject(i); val destination = target(context, item.getString("path"))
            if (item.getString("backup") != "before-$i") fail("RECOVERY_REQUIRED")
            if (item.getBoolean("present")) atomicCopy(destination, File(transaction, "before-$i"))
            else Files.deleteIfExists(destination.toPath())
            if (item.getString("path") == "coui_accounts_v1.json") {
                Files.deleteIfExists(File(destination.path + ".bak").toPath()); Files.deleteIfExists(File(destination.path + ".new").toPath())
            }
        }
        val puts = JSONObject(); val removes = JSONArray(); val panel = journal.getJSONObject("panel")
        for (key in panel.keys()) if (panel.isNull(key)) removes.put(key) else puts.put(key, panel.getString(key))
        if (!PanelStore.commit(context, JSONObject().put("puts", puts).put("removes", removes).toString())) fail("RECOVERY_REQUIRED")
        val prefs = journal.getJSONObject("prefs")
        for (name in prefs.keys()) {
            if (name !in setOf("webnext_native", "coui_ui", "market_routes", "zeeho_cast", "zeeho_cast_learned", "coui_vehicle_style")) fail("RECOVERY_REQUIRED")
            applyPreferences(context.getSharedPreferences(name, 0), prefs.getJSONObject(name))
        }
    }
    private fun preferencesFor(context: Context, plan: CouiMigrationPlan, pool: JSONObject): Map<String, JSONObject> {
        if (plan.accountOnly) return emptyMap()
        val native = JSONObject(); val existing = context.getSharedPreferences("webnext_native", 0)
        for (key in plan.preferences.keys()) {
            if ((key in nativeSettings || key.matches(Regex("notify_[A-Za-z_]+"))) && !existing.contains(key))
                native.put(key, encodePreference(plan.preferences.opt(key)))
        }
        val ui = JSONObject(); val uiCurrent = context.getSharedPreferences("coui_ui", 0)
        if (!uiCurrent.contains("acc_mode")) ui.put("acc_mode", encodePreference(pool.optString("mode", "separate")))
        // 原版 Android savePrefs 主要写 WebView localStorage["zeeho.dash"]；这里只迁移存在的
        // 原生镜像。last_dark 仅为解析后的系统栏状态，不能拿它冒充用户选择的主题模式。
        val dash = plan.panel.optString("zeeho.dash").takeIf { it.isNotBlank() }?.let { strictObject(it, 2 * 1024 * 1024) }
        dash?.optString("theme")?.takeIf { dash.optInt("themeV") >= 2 && it in setOf("system", "light", "dark") }?.let {
            if (!uiCurrent.contains("theme_mode")) ui.put("theme_mode", encodePreference(it))
        }
        dash?.optString("accent")?.takeIf { it in setOf("blue", "green", "purple", "orange", "red", "pink") }?.let {
            if (!uiCurrent.contains("accent")) ui.put("accent", encodePreference(it))
        }
        // 原版地图源保存在 PanelStore，COUI 的地图真正消费 coui_ui/map_provider。
        plan.panel.optString("zeeho.map-provider.v1").takeIf { it == "amap" || it == "tianditu" }?.let {
            if (!uiCurrent.contains("map_provider")) ui.put("map_provider", encodePreference(it))
        }
        val result = linkedMapOf("webnext_native" to native, "coui_ui" to ui)
        CouiFullMigration.preferenceChanges(context, plan, native).forEach { (name, values) -> result[name] = values }
        return result
    }
    private fun panelSetting(key: String): Boolean = key.startsWith("zeeho.") &&
        !Regex("(?i)^zeeho\\.(token|accounts|session|demo|capture|store\\.removed|homecache|profile|dash|build|carKey)(?:[.@:]|$)").containsMatchIn(key) &&
        !key.contains("credential", true)
    /** 隐藏场次镜像同时绑定账号命名空间与车主 ID，只改外部键会让隐藏标记失效。 */
    private fun mapPanelValue(key: String, raw: String, accounts: List<CouiAccount>, ids: Map<String, String>): String {
        if (key != "zeeho.chg.v1" && !key.startsWith("zeeho.chg.v1@")) return raw
        val mirror = strictObject(raw, 2 * 1024 * 1024)
        for (vin in mirror.keys()) {
            val ledger = mirror.optJSONObject(vin) ?: fail("SOURCE_INVALID")
            for ((idField, uidField) in listOf("nativeOwnerId" to "nativeOwnerUid", "ownerId" to "ownerUid")) {
                if (!ledger.has(idField)) continue
                val ownerId = ledger.optString(idField)
                val mappedId = ids[ownerId] ?: continue
                val owner = accounts.firstOrNull { it.id == ownerId } ?: fail("SOURCE_INVALID")
                if (ledger.optString(uidField) != owner.userid) fail("ACCOUNT_CONFLICT")
                ledger.put(idField, mappedId)
            }
        }
        return mirror.toString()
    }

    private fun mapKey(key: String, ids: Map<String, String>): String {
        // 只按原始键映射一次；新 ID 恰好也是另一条旧 ID 时不能发生二次串号。
        for ((old, new) in ids) if (old != new) for (separator in listOf("@", "::", ":")) {
            if (key.endsWith(separator + old)) return key.removeSuffix(old) + new
        }
        return key
    }
    private fun encodePreference(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Boolean -> JSONObject().put("type", "boolean").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Long -> JSONObject().put("type", "long").put("value", value)
        is Float -> JSONObject().put("type", "float").put("value", value.toDouble())
        is String -> JSONObject().put("type", "string").put("value", value)
        is Set<*> -> JSONObject().put("type", "set").put("value", JSONArray(value.toList()))
        else -> fail("SOURCE_INVALID")
    }
    private fun applyPreferences(prefs: SharedPreferences, values: JSONObject) {
        val editor = prefs.edit()
        for (key in values.keys()) {
            if (values.isNull(key)) { editor.remove(key); continue }
            val item = values.getJSONObject(key)
            when (item.getString("type")) {
                "boolean" -> editor.putBoolean(key, item.getBoolean("value"))
                "int" -> editor.putInt(key, item.getInt("value"))
                "long" -> editor.putLong(key, item.getLong("value"))
                "float" -> editor.putFloat(key, item.getDouble("value").toFloat())
                "string" -> editor.putString(key, item.getString("value"))
                "set" -> editor.putStringSet(key, item.getJSONArray("value").let { rows -> (0 until rows.length()).map { rows.getString(it) }.toSet() })
                else -> fail("SOURCE_INVALID")
            }
        }
        if (!editor.commit()) fail("WRITE_FAILED")
    }
    private fun target(context: Context, relative: String): File {
        if (relative != "coui_accounts_v1.json" && !batteryPath.matches(relative) && !chargePath.matches(relative) && !CouiFullMigration.destination(relative)) fail("SOURCE_INVALID")
        val privateVault = relative.startsWith("private-vault/")
        val root = (if (privateVault) context.noBackupFilesDir else context.filesDir).canonicalFile
        val destination = File(root, if (privateVault) relative.removePrefix("private-vault/") else relative)
        if (Files.isSymbolicLink(destination.toPath()) || Files.isSymbolicLink(destination.parentFile!!.toPath())
            || !destination.canonicalPath.startsWith(root.path + File.separator)) fail("SOURCE_INVALID")
        var ancestor = destination.parentFile
        while (ancestor != null && ancestor != root) {
            if (Files.isSymbolicLink(ancestor.toPath())) fail("SOURCE_INVALID")
            ancestor = ancestor.parentFile
        }
        return destination
    }
    private fun readFile(file: File): ByteArray {
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile) fail("SOURCE_INVALID")
        return file.inputStream().use { readBounded(it, MAX_FILE) }
    }
    private fun readBounded(input: java.io.InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream(); val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer); if (n < 0) break
            if (out.size() + n > limit) fail("SOURCE_LIMIT")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
    private fun atomicCopy(file: File, source: File) {
        if (Files.isSymbolicLink(source.toPath()) || !source.isFile || source.length() > 64L * 1024 * 1024) fail("SOURCE_LIMIT")
        file.parentFile!!.mkdirs()
        if (Files.isSymbolicLink(file.toPath()) || Files.isSymbolicLink(file.parentFile!!.toPath())) fail("SOURCE_INVALID")
        val expected = FullMigrationArchive.sha(source)
        val atomic = AtomicFile(file); var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            source.inputStream().use { input ->
                val buffer = ByteArray(8192); var size = 0L
                while (true) { val n = input.read(buffer); if (n < 0) break; size += n; if (size > 64L * 1024 * 1024) fail("SOURCE_LIMIT"); stream!!.write(buffer, 0, n) }
            }
            stream!!.flush(); stream!!.fd.sync(); atomic.finishWrite(stream); stream = null
            Os.chmod(file.path, 0x180)
            if (!file.isFile || FullMigrationArchive.sha(file) != expected) fail("WRITE_FAILED")
        } catch (failure: Exception) { if (stream != null) atomic.failWrite(stream); throw failure }
    }
    private fun atomicWrite(file: File, bytes: ByteArray) {
        file.parentFile!!.mkdirs()
        if (Files.isSymbolicLink(file.toPath()) || Files.isSymbolicLink(file.parentFile!!.toPath())) fail("SOURCE_INVALID")
        val atomic = AtomicFile(file); var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite(); stream.write(bytes); stream.flush(); stream.fd.sync(); atomic.finishWrite(stream); stream = null
            Os.chmod(file.path, 0x180)
            if (!file.isFile || !MessageDigest.isEqual(readFile(file), bytes)) fail("WRITE_FAILED")
        } catch (failure: Exception) { if (stream != null) atomic.failWrite(stream); throw failure }
    }
    private fun strictObject(file: File, limit: Int): JSONObject = strictObject(utf8(file.inputStream().use { readBounded(it, limit) }), limit)
    private fun strictObject(text: String, limit: Int): JSONObject {
        try { AccountBackupCodec.parseStrict(text, limit); return JSONObject(text) }
        catch (_: Exception) { fail("SOURCE_INVALID") }
    }
    private fun utf8(bytes: ByteArray): String = try { StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        catch (_: Exception) { fail("SOURCE_INVALID") }
    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun fail(reason: String): Nothing = throw CouiMigrationFailure(reason)
}
