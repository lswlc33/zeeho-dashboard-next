package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Process
import android.system.Os
import android.util.AtomicFile
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 凭据只存在私有暂存文件和内存，异常仅返回固定错误码，禁止打印源文档。 */
internal class CouiMigrationFailure(val reason: String) : IOException(reason)
internal data class CouiMigrationReport(val accounts: Int, val samples: Int, val charges: Int, val settings: Int)
internal class CouiMigrationPlan(
    val accounts: List<CouiAccount>, val active: String, val selectedVin: String,
    val accountRows: List<JSONObject>, val panel: JSONObject, val preferences: JSONObject,
    val source: File?, val accountOnly: Boolean,
) : Closeable {
    override fun close() { source?.deleteRecursively() }
}

/** 只读取用户点击后授权的旧包固定目录；不注册任何跨应用的数据出口。 */
internal object CouiMigrationStore {
    const val OLD_PACKAGE = "io.github.lswlc33.zeehowebnext"
    private const val MAX_TOTAL = 64 * 1024 * 1024
    private const val MAX_FILE = 8 * 1024 * 1024
    private const val TRANSACTION = "coui-migration-transaction-v1"
    private val processLock = Any()
    private val nativeSettings = setOf("background", "messages_on", "charging_on", "auto_on", "auto_time",
        "auto_content", "auto_delete", "auto_gap", "auto_sign", "auto_tasks", "seatHideModesVins")
    private val batteryPath = Regex("battery/hist-[0-9a-f]{16}\\.bin")
    private val chargePath = Regex("charge-history/(?:charge-[0-9a-f]{64}\\.json|floor\\.json)")

    fun installed(context: Context): Boolean = runCatching {
        context.packageManager.getApplicationInfo(OLD_PACKAGE, 0); true
    }.getOrDefault(false)

    fun rootPlan(context: Context): CouiMigrationPlan {
        if (!installed(context)) fail("OLD_MISSING")
        val stage = File(context.cacheDir, "coui-migration-" + UUID.randomUUID()).apply { check(mkdir()) }
        Os.chmod(stage.path, 0x1c0)
        try {
            // 与当前 Android 用户隔离，工作资料中的旧包不会被错误地读成主用户的数据。
            val root = "/data/user/" + Process.myUid() / 100000 + "/" + OLD_PACKAGE
            val paths = mutableListOf("files/panel_store.json", "shared_prefs/webnext_native.xml")
            for (dir in listOf("battery", "charge-history")) {
                val full = "$root/files/$dir"
                val listing = rootRead("if [ -d '$full' ] && [ ! -L '$full' ]; then find '$full' -maxdepth 1 -type f; fi", 32 * 1024)
                    .toString(StandardCharsets.UTF_8).lineSequence().filter { it.isNotBlank() }.toList()
                if (listing.size > 64) fail("SOURCE_LIMIT")
                for (path in listing) {
                    if (!path.startsWith("$root/files/")) fail("SOURCE_INVALID")
                    val relative = path.removePrefix("$root/files/")
                    if (batteryPath.matches(relative) || chargePath.matches(relative)) paths += "files/$relative"
                }
            }
            var total = 0
            val hashes = LinkedHashMap<String, String>()
            for (relative in paths.distinct()) {
                val full = "$root/$relative"
                val exists = rootRead("if [ -e '$full' ]; then printf yes; fi", 16).toString(StandardCharsets.UTF_8) == "yes"
                if (!exists) continue
                val bytes = readPrivate(full)
                total += bytes.size
                if (total > MAX_TOTAL) fail("SOURCE_LIMIT")
                val local = File(stage, relative.removePrefix("files/").removePrefix("shared_prefs/"))
                local.parentFile!!.mkdirs(); atomicWrite(local, bytes)
                hashes[full] = sha(bytes)
            }
            // 旧版继续写入时不猜测快照是否完整：全部源文件再次只读核对，变化就整批重试。
            for ((full, hash) in hashes) if (sha(readPrivate(full)) != hash) fail("SOURCE_CHANGED")
            return try { privatePlan(stage) }
            catch (expected: CouiMigrationFailure) { throw expected }
            catch (_: Exception) { fail("SOURCE_INVALID") }
        } catch (error: Exception) {
            stage.deleteRecursively()
            if (error is CouiMigrationFailure) throw error
            fail("ROOT_UNAVAILABLE")
        }
    }

    fun backupPlan(context: Context, uri: Uri): CouiMigrationPlan {
        return context.contentResolver.openInputStream(uri)?.use(::backupPlan) ?: fail("BACKUP_INVALID")
    }

    internal fun backupPlan(input: java.io.InputStream): CouiMigrationPlan {
        val bytes = readBounded(input, CouiAccountStorage.MAX_BACKUP_BYTES)
        val rows = try { AccountBackupCodec.decode(utf8(bytes)) } catch (_: Exception) { fail("BACKUP_INVALID") }
        val accounts = rows.map { CouiAccount("a_" + UUID.randomUUID().toString().replace("-", ""), it.token, it.userid, "") }
        validateAccounts(accounts)
        return CouiMigrationPlan(accounts, accounts.first().id, "", emptyList(), JSONObject(), JSONObject(), null, true)
    }

    private fun privatePlan(stage: File): CouiMigrationPlan {
        val panelFile = File(stage, "panel_store.json")
        val panel = if (panelFile.exists()) strictObject(panelFile, MAX_FILE) else JSONObject()
        for (key in panel.keys()) {
            if (key.length !in 1..256 || panel.opt(key) !is String || panel.getString(key).toByteArray().size > 2 * 1024 * 1024)
                fail("SOURCE_INVALID")
        }
        val prefs = File(stage, "webnext_native.xml").takeIf { it.exists() }?.let(::readPreferences) ?: JSONObject()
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
        if (accounts.isEmpty()) {
            val session = panel.optString("zeeho.session.v1").takeIf { it.isNotBlank() }?.let { strictObject(it, 1024 * 1024) }
            val token = session?.optString("token").orEmpty().ifBlank { prefs.optString("token") }
            val uid = (session?.opt("profileUid") ?: session?.opt("uid") ?: prefs.opt("uid"))
                .let(CouiCredentials::normalizeUid) ?: fail("SOURCE_EMPTY")
            accounts += CouiAccount("single", CouiCredentials.cleanToken(token), uid, "")
        }
        validateAccounts(accounts)
        val active = pool?.optString("active").orEmpty().ifBlank { accounts.first().id }
        if (accounts.none { it.id == active }) fail("SOURCE_INVALID")
        val selected = if (pool?.optString("mode") == "aggregate") pool.optString("aggregateVin") else
            accountRows.firstOrNull { it.optString("id") == active }?.optString("vin").orEmpty()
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
            ChargeLog.migrationLocked {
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
                    // 先完整准备所有文件并校验，再写恢复日志；日志落盘之前不改任何现有数据。
                    val journal = JSONObject().put("version", 1).put("files", JSONArray()).put("panel", JSONObject()).put("prefs", JSONObject())
                    writes["coui_accounts_v1.json"] = File(transaction, "accounts-persisted-by-storage")
                    val files = journal.getJSONArray("files")
                    for ((relative, _) in writes) {
                        val current = target(context, relative)
                        val backup = File(transaction, "before-" + files.length())
                        if (current.exists()) atomicWrite(backup, readFile(current))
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
                        for ((relative, prepared) in writes) if (relative != "coui_accounts_v1.json") atomicWrite(target(context, relative), readFile(prepared))
                        if (!PanelStore.commit(context, JSONObject().put("puts", puts).put("removes", JSONArray()).toString())) fail("WRITE_FAILED")
                        for ((name, changes) in prefChanges) applyPreferences(context.getSharedPreferences(name, 0), changes)
                        storage.save(after)
                        if (storage.load() != after) fail("WRITE_FAILED")
                        atomicWrite(File(transaction, "committed"), byteArrayOf(1))
                    } catch (failure: Exception) {
                        try { restore(context, transaction, journal); finishTransaction(transaction) }
                        catch (_: Exception) { fail("RECOVERY_REQUIRED") }
                        throw failure
                    }
                    finishTransaction(transaction)
                    CouiMigrationReport(plan.accounts.size, samples, charges, puts.length() - 1 + prefChanges.values.sumOf { it.length() })
                } catch (failure: Exception) {
                    if (!File(transaction, "journal.json").exists()) transaction.deleteRecursively()
                    throw failure
                }
            }
        }
    }

    fun recover(context: Context) = synchronized(processLock) {
        BatteryHistory.migrationLocked { ChargeLog.migrationLocked { recoverLocked(context) } }
    }
    private fun recoverLocked(context: Context) {
        val transaction = File(context.noBackupFilesDir, TRANSACTION)
        if (!transaction.exists()) return
        if (Files.isSymbolicLink(transaction.toPath())) fail("RECOVERY_REQUIRED")
        if (File(transaction, "committed").exists() || !File(transaction, "journal.json").exists()) {
            finishTransaction(transaction); return
        }
        try { restore(context, transaction, strictObject(File(transaction, "journal.json"), 4 * 1024 * 1024)) }
        catch (_: Exception) { fail("RECOVERY_REQUIRED") }
        finishTransaction(transaction)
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
            if (item.getBoolean("present")) atomicWrite(destination, readFile(File(transaction, "before-$i")))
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
            if (name !in setOf("webnext_native", "coui_ui")) fail("RECOVERY_REQUIRED")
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
        return mapOf("webnext_native" to native, "coui_ui" to ui)
    }
    private fun panelSetting(key: String): Boolean = key.startsWith("zeeho.") &&
        !Regex("(?i)^zeeho\\.(token|accounts|session|capture|store\\.removed|homecache|profile|dash|build|carKey)(?:[.@:]|$)").containsMatchIn(key) &&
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
                else -> fail("SOURCE_INVALID")
            }
        }
        if (!editor.commit()) fail("WRITE_FAILED")
    }
    private fun readPreferences(file: File): JSONObject {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(utf8(readFile(file)).reader())
        val result = JSONObject()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.DOCDECL || event == XmlPullParser.ENTITY_REF) fail("SOURCE_INVALID")
            if (event == XmlPullParser.START_TAG && parser.depth == 2) {
                val name = parser.getAttributeValue(null, "name") ?: fail("SOURCE_INVALID")
                val value = parser.getAttributeValue(null, "value")
                val decoded: Any = when (parser.name) {
                    "string" -> parser.nextText()
                    "boolean" -> when (value) { "true" -> true; "false" -> false; else -> fail("SOURCE_INVALID") }
                    "int" -> value?.toIntOrNull() ?: fail("SOURCE_INVALID")
                    "long" -> value?.toLongOrNull() ?: fail("SOURCE_INVALID")
                    "float" -> value?.toFloatOrNull()?.takeIf { it.isFinite() } ?: fail("SOURCE_INVALID")
                    "set" -> { while (parser.next() != XmlPullParser.END_TAG || parser.depth != 2) { if (parser.eventType == XmlPullParser.END_DOCUMENT) fail("SOURCE_INVALID") }; "" }
                    else -> fail("SOURCE_INVALID")
                }
                if (result.has(name)) fail("SOURCE_INVALID")
                result.put(name, decoded)
            }
            event = parser.next()
        }
        return result
    }
    private fun readPrivate(full: String): ByteArray = rootRead(
        "[ -f '$full' ] && [ ! -L '$full' ] && [ \"\$(realpath '$full')\" = '$full' ] && cat '$full'", MAX_FILE)
    private fun rootRead(command: String, limit: Int): ByteArray {
        val process = try { ProcessBuilder("su", "-c", command).start() } catch (_: Exception) { fail("ROOT_UNAVAILABLE") }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val result = executor.submit<ByteArray> { process.inputStream.use { readBounded(it, limit) } }
            val errors = executor.submit { process.errorStream.use { input -> val buffer = ByteArray(1024); while (input.read(buffer) >= 0) Unit } }
            if (!process.waitFor(30, TimeUnit.SECONDS)) fail("ROOT_UNAVAILABLE")
            if (process.exitValue() != 0) fail("ROOT_UNAVAILABLE")
            errors.get(5, TimeUnit.SECONDS)
            return result.get(5, TimeUnit.SECONDS)
        } catch (_: Exception) { fail("ROOT_UNAVAILABLE") }
        finally { process.destroyForcibly(); executor.shutdownNow() }
    }
    private fun target(context: Context, relative: String): File {
        if (relative != "coui_accounts_v1.json" && !batteryPath.matches(relative) && !chargePath.matches(relative)) fail("SOURCE_INVALID")
        val root = context.filesDir.canonicalFile
        val destination = File(root, relative)
        if (Files.isSymbolicLink(destination.toPath()) || Files.isSymbolicLink(destination.parentFile!!.toPath())
            || !destination.canonicalPath.startsWith(root.path + File.separator)) fail("SOURCE_INVALID")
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
