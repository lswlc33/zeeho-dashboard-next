package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.UUID

/** Validates every incoming category before the existing durable transaction starts. */
internal object CouiFullMigration {
    private const val MAX = FullMigrationArchive.MAX_FILE
    private fun fail(): Nothing = throw CouiMigrationFailure("SOURCE_INVALID")
    fun plan(context: Context, input: InputStream): CouiMigrationPlan {
        val stage = File(context.cacheDir, "coui-migration-" + UUID.randomUUID())
        if (!stage.mkdir()) throw CouiMigrationFailure("WRITE_FAILED")
        android.system.Os.chmod(stage.path, 0x1c0)
        try {
            val bundle = try { FullMigrationArchive.decodeFiles(input, stage) } catch (failure: Exception) {
                throw CouiMigrationFailure(if (failure.message == "MIGRATION_ARCHIVE_LIMIT") "SOURCE_LIMIT" else "SOURCE_INVALID")
            }
            val sets = FullMigrationArchive.`object`(bundle.entries.getValue("preferences.json").readBytes(), MAX)
            validatePreferenceSets(sets)
            val native = JSONObject()
            sets.optJSONObject("webnext_native")?.let { rows -> for (key in rows.keys()) { val value = decodePreference(rows.getJSONObject(key)); native.put(key, if (value is Set<*>) JSONArray(value.toList()) else value) } }
            File(stage, "panel_store.json").writeBytes(bundle.entries.getValue("panel.json").readBytes())
            val base = CouiMigrationStore.privatePlan(stage, native)
            val scopes = scopes(stage, base.accounts)
            val materials = validateWeb(stage, bundle.entries, base.accounts)
            var samples = 0; var charges = 0; var rides = 0; var images = 0; var retained = 0
            val empty = File(stage, "absent-current")
            val prepared = File(stage, "preflight-prepared")
            val floor = ChargeLog.migrationFloor(File(stage, "charge-history"))
            for ((path, source) in bundle.entries) when (FullMigrationArchive.category(path)) {
                "battery" -> { samples += BatteryHistory.prepareMigration(File(stage, path), empty, prepared); prepared.delete() }
                "charge" -> if (path != "charge-history/floor.json") {
                    if (path == "charge_log.json") FullMigrationArchive.`object`(source.readBytes(), MAX)
                    else {
                        val ledger = FullMigrationArchive.`object`(source.readBytes(), 2 * 1024 * 1024)
                        val owner = base.accounts.firstOrNull { it.id == ledger.optString("ownerId") && it.userid == ledger.optString("ownerUid") } ?: fail()
                        if (path != "charge-history/" + ChargeLog.migrationName(owner.id, owner.userid, ledger.getString("vin"))) fail()
                        charges += ChargeLog.prepareMigration(File(stage, path), empty, prepared, owner.id, owner.userid, floor); prepared.delete()
                    }
                }
                "rides" -> if (path.startsWith("rides-v1/")) {
                    if (scopes.none { it.getString("hash") == path.split('/')[1] }) fail()
                    validateRide(source, path.substringAfterLast('/').removeSuffix(".jsonl")); rides++
                }
                "widgets" -> { if (scopes.none { "widget_car_custom_" + it.getString("widgetHash") + ".png" == path }) fail(); validatePng(source.readBytes()); images++ }
                "diagnostics" -> retained++
            }
            val vaults = FullMigrationArchive.array(bundle.entries.getValue("inductive.json").readBytes())
            val seen = HashSet<String>()
            for (i in 0 until vaults.length()) {
                val row = vaults.getJSONObject(i)
                val owner = base.accounts.firstOrNull { it.id == row.optString("ownerId") && it.userid == row.optString("ownerUid") } ?: fail()
                val vin = row.getString("vin")
                if (!seen.add(owner.id + ":" + vin)) fail()
                InductiveVehicle.restore(row, vin, owner.id, owner.userid)
            }
            val digest = bundle.entries.entries.joinToString("\n") { it.key + ":" + FullMigrationArchive.sha(it.value) }
            val id = FullMigrationArchive.sha(digest.toByteArray(StandardCharsets.UTF_8))
            return CouiMigrationPlan(base.accounts, base.active, base.selectedVin, base.accountRows, base.panel, native, stage, false,
                CouiMigrationPreview(samples, charges, rides, images, base.panel.length() + preferenceCount(sets), retained + materials, vaults.length(), bundle.manifest.getInt("rebindRequired")), id, sets)
        } catch (failure: Exception) { stage.deleteRecursively(); throw failure }
    }
    private fun validateWeb(stage: File, entries: Map<String, File>, accounts: List<CouiAccount>): Int {
        val web = FullMigrationArchive.`object`(File(stage, "web-data.json").readBytes(), MAX)
        FullMigrationArchive.requireKeys(web, "version", "localStorage", "databases")
        if (web.getInt("version") != 1) fail()
        val local = web.getJSONObject("localStorage")
        for (key in local.keys()) {
            if (key !in setOf("zeeho.dash", "zeeho_ck_mode", "zeeho.inductive-mini-position") &&
                !key.matches(Regex("zeeho[.]wallmarket[.]upload:.{1,128}"))) fail()
            val value = local.opt(key) as? String ?: fail()
            if (value.toByteArray().size > 2 * 1024 * 1024) fail()
            if (key == "zeeho.dash") FullMigrationArchive.`object`(value.toByteArray(StandardCharsets.UTF_8), 2 * 1024 * 1024)
            // Per-account upload choices stay inert with their original UID; never attach to the current account.
        }
        val databases = web.getJSONObject("databases")
        FullMigrationArchive.requireKeys(databases, "zeeho-vehicle-style", "zeeho-wallmarket-uploads")
        val used = HashSet<String>()
        fun inspect(value: Any?, depth: Int) {
            if (depth > 32) fail()
            when (value) {
                is JSONObject -> if (value.has("migrationBlob")) {
                    FullMigrationArchive.requireKeys(value, "migrationBlob", "parts", "size", "mime", "name", "lastModified")
                    if (value.getInt("migrationBlob") != 1 || value.getLong("size") !in 0..64L * 1024 * 1024 ||
                        value.getString("mime").length > 256 || value.getString("name").length > 512 || value.getLong("lastModified") < 0) fail()
                    val parts = value.getJSONArray("parts"); var size = 0L
                    for (i in 0 until parts.length()) {
                        val path = parts.getString(i)
                        if (!path.matches(Regex("web-assets/blob-[0-9]{6}-part-[0-9]{6}[.]bin")) || !used.add(path)) fail()
                        val file = entries[path] ?: fail(); if (file.length() > 256 * 1024) fail(); size += file.length()
                    }
                    if (size != value.getLong("size")) fail()
                } else for (key in value.keys()) inspect(value.opt(key), depth + 1)
                is JSONArray -> for (i in 0 until value.length()) inspect(value.opt(i), depth + 1)
                is String, is Number, is Boolean, null -> Unit
                else -> if (value !== JSONObject.NULL) fail()
            }
        }
        var records = 0
        for (name in databases.keys()) {
            val rows = databases.getJSONArray(name); if (rows.length() > 512) fail()
            val ids = HashSet<String>()
            for (i in 0 until rows.length()) { val row = rows.getJSONObject(i); if (!ids.add(row.getString("id"))) fail(); inspect(row, 0) }
            records += rows.length()
        }
        if (entries.keys.filter { it.startsWith("web-assets/") }.toSet() != used) fail()
        return records
    }
    private fun preferenceCount(sets: JSONObject): Int = sets.keys().asSequence().sumOf { sets.getJSONObject(it).length() }
    private fun validatePreferenceSets(sets: JSONObject) {
        for (name in sets.keys()) {
            if (!FullMigrationArchive.preferenceName(name)) fail()
            val rows = sets.getJSONObject(name)
            for (key in rows.keys()) {
                if (key.length !in 1..256 || key.any { it.code < 32 }) fail()
                decodePreference(rows.getJSONObject(key))
            }
        }
    }
    private fun decodePreference(row: JSONObject): Any {
        FullMigrationArchive.requireKeys(row, "type", "value")
        val value = row.opt("value")
        return when (row.getString("type")) {
            "string" -> (value as? String)?.takeIf { it.toByteArray().size <= 2 * 1024 * 1024 } ?: fail()
            "boolean" -> value as? Boolean ?: fail()
            "int" -> (value as? Number)?.toLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE && value.toDouble() == it.toDouble() }?.toInt() ?: fail()
            "long" -> (value as? Number)?.toLong()?.takeIf { value.toDouble() == it.toDouble() } ?: fail()
            "float" -> (value as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: fail()
            "set" -> { val rows = value as? JSONArray ?: fail(); val values = (0 until rows.length()).map { rows.opt(it) as? String ?: fail() }; if (values.size != values.toSet().size) fail(); values.toSet() }
            else -> fail()
        }
    }
    private fun scopes(stage: File, accounts: List<CouiAccount>): List<JSONObject> {
        val rows = FullMigrationArchive.array(File(stage, "ride-scopes.json").readBytes())
        val seen = HashSet<String>()
        return (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            FullMigrationArchive.requireKeys(row, "accountId", "uid", "ownerId", "ownerUid", "vin", "hash", "widgetHash")
            if (accounts.none { it.id == row.getString("accountId") && it.userid == row.getString("uid") } ||
                accounts.none { it.id == row.getString("ownerId") && it.userid == row.getString("ownerUid") }) fail()
            val vin = row.getString("vin"); if (!vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) fail()
            val hash = FullMigrationArchive.scopeHash(row.getString("accountId"), row.getString("uid"), row.getString("ownerId"), row.getString("ownerUid"), vin)
            val widget = FullMigrationArchive.sha(JSONArray().put(row.getString("ownerId")).put(row.getString("ownerUid")).put(vin).toString().toByteArray(StandardCharsets.UTF_8))
            if (hash != row.getString("hash") || widget != row.getString("widgetHash") || !seen.add(hash)) fail()
            row
        }
    }
    private fun validatePng(bytes: ByteArray) {
        if (bytes.size < 45 || !bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) fail()
        var at = 8; var image = false; var end = false
        while (at < bytes.size) {
            if (at + 12 > bytes.size) fail()
            val size = java.nio.ByteBuffer.wrap(bytes, at, 4).int
            if (size < 0 || at.toLong() + size + 12 > bytes.size) fail()
            val type = String(bytes, at + 4, 4, StandardCharsets.US_ASCII)
            val crc = java.util.zip.CRC32().apply { update(bytes, at + 4, size + 4) }.value
            if (crc != (java.nio.ByteBuffer.wrap(bytes, at + 8 + size, 4).int.toLong() and 0xffffffffL)) fail()
            if (at == 8) {
                if (type != "IHDR" || size != 13) fail()
                val dimensions = java.nio.ByteBuffer.wrap(bytes, at + 8, 8)
                if (dimensions.int !in 1..4096 || dimensions.int !in 1..4096) fail()
            } else if (type == "IHDR") fail()
            if (type == "IDAT") image = true
            if (type == "IEND") { if (size != 0 || at + 12 != bytes.size) fail(); end = true }
            at += size + 12
        }
        if (!image || !end) fail()
    }
    private fun validateRide(file: File, id: String) {
        var index = 0
        file.inputStream().buffered().use { input ->
            val bytes = java.io.ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) { if (bytes.size() != 0 || index == 0) fail(); break }
                if (next != 10) { if (bytes.size() >= 4096) fail(); bytes.write(next); continue }
                if (++index > 1_000_010) fail()
                val row = FullMigrationArchive.`object`(bytes.toByteArray(), 4096); bytes.reset()
                if (index == 1) { if (row.optString("type") != "header" || row.optInt("version") != 1 || row.optString("recordingId") != id) fail() }
                else if (row.optString("type") !in setOf("sample", "gap", "end")) fail()
            }
        }
    }
    fun destination(path: String): Boolean = path.matches(Regex("(?:rides-v1/[0-9a-f]{64}/[0-9a-f-]{36}[.]jsonl|widget_car_custom_[0-9a-f]{64}[.]png|charge_log[.]json|private-vault/(?:retained-[0-9a-f]{64}-)?inductive-[0-9a-f]{64}[.]vault|migration-retained/[0-9a-f]{64}/(?:panel[.]json|preferences[.]json|ride-scopes[.]json|web-data[.]json|charge_log[.]json|web-assets/blob-[0-9]{6}-part-[0-9]{6}[.]bin|(?:app-log|notify|diagnostics|bt-debug|inductive-key|inductive-diagnostics)/(?:[A-Za-z0-9_.-]+/)?[A-Za-z0-9_.-]+|capture-diag[.]log))"))

    /** Existing values win; the complete non-executable source state remains in a private retained archive. */
    fun prepareExtras(context: Context, plan: CouiMigrationPlan, after: CouiAccountStorage.Snapshot, ids: Map<String, String>,
        writes: LinkedHashMap<String, File>, transaction: File): CouiMigrationPreview {
        val stage = plan.source ?: return CouiMigrationPreview()
        if (plan.bundleId.isEmpty()) return CouiMigrationPreview()
        val scopes = scopes(stage, plan.accounts)
        fun target(path: String): File = if (path.startsWith("private-vault/")) File(context.noBackupFilesDir, path.removePrefix("private-vault/")) else File(context.filesDir, path)
        fun preserve(path: String, source: File) {
            if (!destination(path)) fail()
            val current = target(path)
            if (current.exists()) {
                if (Files.isSymbolicLink(current.toPath()) || !current.isFile) fail()
                if (current.length() != source.length() || FullMigrationArchive.sha(current) != FullMigrationArchive.sha(source)) throw CouiMigrationFailure("ACCOUNT_CONFLICT")
                return
            }
            writes[path] = source
        }
        var rides = 0; var images = 0; var retained = 0; var inductive = 0
        for (file in stage.walkTopDown().filter { it.isFile }.toList()) {
            val path = file.relativeTo(stage).invariantSeparatorsPath
            when {
                path.startsWith("rides-v1/") -> {
                    val row = scopes.firstOrNull { it.getString("hash") == path.split('/')[1] } ?: fail()
                    val hash = FullMigrationArchive.scopeHash(ids.getValue(row.getString("accountId")), row.getString("uid"), ids.getValue(row.getString("ownerId")), row.getString("ownerUid"), row.getString("vin"))
                    preserve("rides-v1/$hash/" + file.name, file); rides++
                }
                path.startsWith("widget_car_custom_") -> {
                    val row = scopes.firstOrNull { "widget_car_custom_" + it.getString("widgetHash") + ".png" == path } ?: fail()
                    val hash = FullMigrationArchive.sha(JSONArray().put(ids.getValue(row.getString("ownerId"))).put(row.getString("ownerUid")).put(row.getString("vin")).toString().toByteArray(StandardCharsets.UTF_8))
                    preserve("widget_car_custom_$hash.png", file); images++
                }
                path == "charge_log.json" -> {
                    preserve("migration-retained/" + plan.bundleId + "/" + path, file); retained++
                    if (!target(path).exists()) preserve(path, file)
                }
                path in setOf("panel.json", "preferences.json", "ride-scopes.json", "web-data.json") || path.startsWith("web-assets/") || runCatching { FullMigrationArchive.category(path) == "diagnostics" }.getOrDefault(false) -> {
                    preserve("migration-retained/" + plan.bundleId + "/" + path, file); retained++
                }
            }
        }
        val vaultFile = File(stage, "inductive.json")
        if (vaultFile.exists()) {
            val rows = FullMigrationArchive.array(vaultFile.readBytes())
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i); val ownerId = ids[row.getString("ownerId")] ?: fail()
                val owner = after.accounts.firstOrNull { it.id == ownerId && it.userid == row.getString("ownerUid") } ?: fail()
                val session = NativeStore.Session(owner.id, owner.token, owner.userid, row.getString("vin"), "", owner.id, owner.token, owner.userid, 1, 1)
                val output = File(transaction, "prepared-vault-$i")
                val name = InductiveVault.prepareMigration(context, session, row, output)
                val path = "private-vault/$name"
                if (!target(path).exists()) preserve(path, output)
                else {
                    val retainedPath = "private-vault/retained-" + plan.bundleId + "-" + name
                    if (!target(retainedPath).exists()) preserve(retainedPath, output)
                    retained++
                }
                inductive++
            }
        }
        return CouiMigrationPreview(rides = rides, images = images, retained = retained, inductive = inductive)
    }
    fun preferenceChanges(context: Context, plan: CouiMigrationPlan, native: JSONObject): Map<String, JSONObject> {
        if (plan.bundleId.isEmpty()) return emptyMap()
        val result = linkedMapOf("webnext_native" to native)
        for (name in listOf("market_routes", "zeeho_cast", "zeeho_cast_learned")) {
            val rows = plan.preferenceSets.optJSONObject(name) ?: continue
            val current = context.getSharedPreferences(name, 0); val values = JSONObject()
            for (key in rows.keys()) if (!current.contains(key)) values.put(key, rows.getJSONObject(key))
            result[name] = values
        }
        val source = plan.preferenceSets.optJSONObject("webnext_native") ?: return result
        val current = context.getSharedPreferences("webnext_native", 0)
        val safe = Regex("widget_(?:dark|show_name|show_time|time_mode|tap)|seatHideModesVins|notify_[A-Za-z_]+")
        for (key in source.keys()) if (safe.matches(key) && !current.contains(key)) native.put(key, source.getJSONObject(key))
        return result
    }
}
