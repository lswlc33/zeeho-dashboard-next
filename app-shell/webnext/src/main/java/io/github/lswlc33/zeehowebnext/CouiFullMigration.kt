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
            validateWeb(stage, bundle.entries, base.accounts)
            val materialState = vehicleMaterials(stage, base.panel)
            val currentStyles = context.getSharedPreferences("coui_vehicle_style", 0)
            val restoredMaterials = materialState.files.keys.count { !currentStyles.contains(it) }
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
                CouiMigrationPreview(samples, charges, rides, images, base.panel.length() + preferenceCount(sets),
                    bundle.entries.keys.count { it in setOf("panel.json", "preferences.json", "ride-scopes.json", "web-data.json", "charge_log.json") || it.startsWith("web-assets/") || FullMigrationArchive.category(it) == "diagnostics" },
                    vaults.length(), bundle.manifest.getInt("rebindRequired"), restoredMaterials, materialState.retainedUploads,
                    materialState.retainedStyles + materialState.files.keys.count { currentStyles.contains(it) }), id, sets, materialState)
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
    private fun recoveredRide(current: File, source: File): Boolean = runCatching {
        val extra = current.length() - source.length()
        if (extra !in 3L..4098L || source.useLines { rows -> rows.any { JSONObject(it).optString("type") == "end" } }) return@runCatching false
        val tail = current.inputStream().buffered().use { destination ->
            source.inputStream().buffered().use { input ->
                val expected = ByteArray(8192); val actual = ByteArray(8192)
                while (true) {
                    val count = input.read(expected)
                    if (count < 0) break
                    var offset = 0
                    while (offset < count) {
                        val read = destination.read(actual, offset, count - offset)
                        if (read < 0) return@runCatching false
                        offset += read
                    }
                    for (index in 0 until count) if (expected[index] != actual[index]) return@runCatching false
                }
            }
            destination.readBytes()
        }
        if (tail.size.toLong() != extra || tail.first() != 10.toByte() || tail.last() != 10.toByte()) return@runCatching false
        val marker = FullMigrationArchive.`object`(tail.copyOfRange(1, tail.size - 1), 4096)
        fun integral(name: String, minimum: Long, maximum: Long): Boolean =
            (marker.opt(name) as? Number)?.toString()?.toLongOrNull()?.let { it in minimum..maximum } == true
        marker.keys().asSequence().toSet() == setOf("type", "recordingId", "state", "reason", "endedAt", "recordedSamples", "elapsedMs", "countIsPartial") &&
            marker.optString("type") == "end" && marker.optString("recordingId") == source.name.removeSuffix(".jsonl") &&
            marker.optString("state") == "interrupted" && marker.optString("reason") == "unfinished_record" &&
            integral("endedAt", 1L, Long.MAX_VALUE) && integral("recordedSamples", 0L, 100_000L) &&
            integral("elapsedMs", 0L, Long.MAX_VALUE) && marker.opt("countIsPartial") is Boolean
    }.getOrDefault(false)

    fun destination(path: String): Boolean = path.matches(Regex("(?:vehicle-art/(?:3d-|pic-)[A-Za-z0-9][A-Za-z0-9_-]{0,63}[.]bin(?:[.]name)?|rides-v1/[0-9a-f]{64}/[0-9a-f-]{36}[.]jsonl|widget_car_custom_[0-9a-f]{64}[.]png|charge_log[.]json|private-vault/(?:retained-[0-9a-f]{64}-)?inductive-[0-9a-f]{64}[.]vault|migration-retained/[0-9a-f]{64}/(?:panel[.]json|preferences[.]json|ride-scopes[.]json|web-data[.]json|charge_log[.]json|web-assets/blob-[0-9]{6}-part-[0-9]{6}[.]bin|(?:app-log|notify|diagnostics|bt-debug|inductive-key|inductive-diagnostics)/(?:[A-Za-z0-9_.-]+/)?[A-Za-z0-9_.-]+|capture-diag[.]log|widget_car_custom_[0-9a-f]{64}[.]png|rides-v1/[0-9a-f]{64}/[0-9a-f-]{36}[.]jsonl))"))

    /** Existing values win; the complete non-executable source state remains in a private retained archive. */
    fun prepareExtras(context: Context, plan: CouiMigrationPlan, after: CouiAccountStorage.Snapshot, ids: Map<String, String>,
        writes: LinkedHashMap<String, File>, transaction: File): CouiMigrationPreview {
        val stage = plan.source ?: return CouiMigrationPreview()
        if (plan.bundleId.isEmpty()) return CouiMigrationPreview()
        val scopes = scopes(stage, plan.accounts)
        fun target(path: String): File = if (path.startsWith("private-vault/")) File(context.noBackupFilesDir, path.removePrefix("private-vault/")) else File(context.filesDir, path)
        fun preserve(path: String, source: File, keepExisting: Boolean = false) {
            if (!destination(path)) fail()
            val current = target(path)
            if (current.exists()) {
                if (Files.isSymbolicLink(current.toPath()) || !current.isFile) fail()
                if (!keepExisting && (current.length() != source.length() || FullMigrationArchive.sha(current) != FullMigrationArchive.sha(source)) &&
                    !(path.startsWith("rides-v1/") && recoveredRide(current, source))) throw CouiMigrationFailure("ACCOUNT_CONFLICT")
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
                    // 原生列表只会给未结束记录追加恢复标记；原记录留档，其他字节冲突仍拒绝。
                    preserve("migration-retained/" + plan.bundleId + "/" + path, file); retained++
                    preserve("rides-v1/$hash/" + file.name, file); rides++
                }
                path.startsWith("widget_car_custom_") -> {
                    val row = scopes.firstOrNull { "widget_car_custom_" + it.getString("widgetHash") + ".png" == path } ?: fail()
                    val hash = FullMigrationArchive.sha(JSONArray().put(ids.getValue(row.getString("ownerId"))).put(row.getString("ownerUid")).put(row.getString("vin")).toString().toByteArray(StandardCharsets.UTF_8))
                    // 首页会按当前车图重新生成小组件投影；目标现值优先，源图单独留档供核对。
                    preserve("migration-retained/" + plan.bundleId + "/" + path, file); retained++
                    preserve("widget_car_custom_$hash.png", file, keepExisting = true); images++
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
                if (!target(path).exists()) preserve(path, output) else retained++
                // 首次就留目的端密钥加密的同一份信封，重复导入不能再生成第二份随机密文副本。
                val retainedPath = "private-vault/retained-" + plan.bundleId + "-" + name
                if (!target(retainedPath).exists()) preserve(retainedPath, output)
                inductive++
            }
        }
        val styles = context.getSharedPreferences("coui_vehicle_style", 0)
        var materials = 0; var retainedStyles = plan.vehicleMaterials.retainedStyles
        for ((vin, values) in plan.vehicleMaterials.files) {
            if (styles.contains(vin)) { retainedStyles++; continue }
            for ((path, file) in values) preserve(path, file)
            materials++
        }
        return CouiMigrationPreview(rides = rides, images = images, retained = retained, inductive = inductive, materials = materials,
            retainedUploads = plan.vehicleMaterials.retainedUploads, retainedStyles = retainedStyles)
    }
    fun preferenceChanges(context: Context, plan: CouiMigrationPlan, native: JSONObject): Map<String, JSONObject> {
        if (plan.bundleId.isEmpty()) return emptyMap()
        val result = linkedMapOf("webnext_native" to native)
        val styles = context.getSharedPreferences("coui_vehicle_style", 0); val values = JSONObject()
        for (vin in plan.vehicleMaterials.choices.keys()) if (!styles.contains(vin)) values.put(vin, JSONObject().put("type", "string").put("value", plan.vehicleMaterials.choices.getString(vin)))
        result["coui_vehicle_style"] = values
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

    data class VehicleMaterials(val choices: JSONObject = JSONObject(), val files: Map<String, Map<String, File>> = emptyMap(),
        val retainedStyles: Int = 0, val retainedUploads: Int = 0)

    /** 只接到已知 VIN/baseId 的母本；旧上传任务仍完整留档，不执行任何远端动作。 */
    private fun vehicleMaterials(stage: File, panel: JSONObject): VehicleMaterials {
        val web = FullMigrationArchive.`object`(File(stage, "web-data.json").readBytes(), MAX)
        val databases = web.getJSONObject("databases")
        val rows = databases.getJSONArray("zeeho-vehicle-style")
        val selection = panel.optString("zeeho.vehicle.style.v1").takeIf { it.isNotBlank() }
            ?.let { FullMigrationArchive.`object`(it.toByteArray(StandardCharsets.UTF_8), 2 * 1024 * 1024) }?.optJSONObject("vins") ?: JSONObject()
        val choices = JSONObject(); val files = linkedMapOf<String, Map<String, File>>(); var retained = 0
        val directory = File(stage, "prepared-vehicle-art").apply { mkdirs() }
        for (vin in selection.keys().asSequence().toList().sorted()) {
            if (!vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}"))) fail()
            val style = selection.optJSONObject(vin) ?: fail()
            val channel = if (style.optString("channel") == "pic3d") "pic3d" else "pic"
            val kind = style.optString("kind")
            if (kind !in setOf("default", "preset", "custom")) fail()
            if (kind == "default") {
                choices.put(vin, JSONObject().put("channel", channel).put("kind", "default").toString()); continue
            }
            val baseId = if (kind == "custom") style.optString("customId") else channel + (if (channel == "pic3d") ":v2:" else ":") + style.optString("presetId")
            if (baseId.isBlank() || baseId.length > 512) fail()
            var record: JSONObject? = null
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (row.optString("id") == "current" && row.optString("baseId") == baseId && row.optJSONObject("baseBlob") != null) record = row
            }
            if (record == null) for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (row.optString("id") == baseId && row.optJSONObject("blob") != null) record = row
            }
            val found = record
            if (found == null) { retained++; continue }
            if (found.has("channel") && found.optString("channel") != channel) fail()
            val blob = found.optJSONObject("baseBlob") ?: found.optJSONObject("blob") ?: fail()
            val limit = if (channel == "pic3d") 60L * 1024 * 1024 else 8L * 1024 * 1024
            if (blob.getLong("size") !in 1..limit) fail()
            val stem = (if (channel == "pic3d") "3d-" else "pic-") + vin + ".bin"
            val file = File(directory, stem)
            file.outputStream().use { output ->
                val parts = blob.getJSONArray("parts")
                for (i in 0 until parts.length()) File(stage, parts.getString(i)).inputStream().use { it.copyTo(output) }
            }
            if (file.length() != blob.getLong("size")) fail()
            if (channel == "pic3d") prepareVehicleGlb(file, style.optJSONObject("colors") ?: JSONObject())
            else validateVehicleImage(file)
            val name = style.optString("customName").ifBlank { found.optString("name") }.ifBlank { style.optString("presetId") }.ifBlank { "Migrated vehicle" }.take(120)
            val nameFile = File(directory, stem + ".name").apply { writeText(name, StandardCharsets.UTF_8) }
            choices.put(vin, JSONObject().put("channel", channel).put("kind", "custom").put("customName", name).toString())
            files[vin] = linkedMapOf("vehicle-art/$stem" to file, "vehicle-art/$stem.name" to nameFile)
        }
        return VehicleMaterials(choices, files, retained, databases.getJSONArray("zeeho-wallmarket-uploads").length())
    }

    private fun validateVehicleImage(file: File) {
        val bytes = file.readBytes()
        if (bytes.size >= 8 && bytes[0] == (-119).toByte() && bytes[1] == 80.toByte()) { validatePng(bytes); return }
        if (bytes.size >= 4 && bytes[0] == (-1).toByte() && bytes[1] == (-40).toByte() && bytes[2] == (-1).toByte() &&
            bytes[bytes.size - 2] == (-1).toByte() && bytes.last() == (-39).toByte()) return
        if (bytes.size >= 12 && String(bytes, 0, 4, StandardCharsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, StandardCharsets.US_ASCII) == "WEBP" &&
            java.nio.ByteBuffer.wrap(bytes, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() + 8 == bytes.size.toLong()) return
        fail()
    }

    /** 与旧版 derive 一样从母本制备；颜色写进 GLB，原生消费者无需依赖退役的 Web 存储。BIN 逐字保留。 */
    private fun prepareVehicleGlb(file: File, colors: JSONObject) {
        val bytes = file.readBytes(); val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 20 || bytes.size % 4 != 0 || buffer.int != 0x46546c67 || buffer.int != 2 || buffer.int != bytes.size) fail()
        val jsonLength = buffer.int
        if (jsonLength !in 1..4 * 1024 * 1024 || jsonLength % 4 != 0 || jsonLength.toLong() + 20 > bytes.size || buffer.int != 0x4e4f534a) fail()
        val json = FullMigrationArchive.`object`(bytes.copyOfRange(20, 20 + jsonLength), 4 * 1024 * 1024)
        if (json.optJSONObject("asset")?.optString("version") != "2.0") fail()
        val binOffset = 20 + jsonLength
        if (binOffset < bytes.size) {
            if (binOffset + 8 > bytes.size || buffer.getInt(binOffset) < 0 || buffer.getInt(binOffset) % 4 != 0 ||
                buffer.getInt(binOffset).toLong() + binOffset + 8 != bytes.size.toLong() || buffer.getInt(binOffset + 4) != 0x004e4942) fail()
        }
        fun embedded(value: Any?, depth: Int) {
            if (depth > 64) fail()
            if (value is JSONObject) for (key in value.keys()) {
                val child = value.opt(key)
                if (key == "uri" && (child !is String || !child.matches(Regex("data:[A-Za-z0-9.+/-]+(?:;[A-Za-z0-9=.+-]+)*;base64,[A-Za-z0-9+/]*={0,2}")))) fail()
                embedded(child, depth + 1)
            } else if (value is JSONArray) for (i in 0 until value.length()) embedded(value.opt(i), depth + 1)
        }
        embedded(json, 0)
        val nodes = json.optJSONArray("nodes") ?: JSONArray(); val meshes = json.optJSONArray("meshes") ?: JSONArray()
        val materials = json.optJSONArray("materials") ?: JSONArray(); val scenes = json.optJSONArray("scenes") ?: JSONArray()
        fun descendants(roots: JSONArray): Set<Int> {
            val seen = linkedSetOf<Int>(); val todo = java.util.ArrayDeque<Int>()
            for (i in 0 until roots.length()) todo.add((roots.opt(i) as? Number)?.toInt() ?: -1)
            while (!todo.isEmpty()) {
                val index = todo.removeLast(); val node = nodes.optJSONObject(index) ?: continue
                if (!seen.add(index)) continue
                val children = node.optJSONArray("children") ?: continue
                for (i in 0 until children.length()) todo.add((children.opt(i) as? Number)?.toInt() ?: -1)
            }
            return seen
        }
        fun used(indices: Set<Int>): Set<Int> {
            val result = linkedSetOf<Int>()
            for (index in indices) {
                val primitives = meshes.optJSONObject(nodes.getJSONObject(index).optInt("mesh", -1))?.optJSONArray("primitives") ?: continue
                for (i in 0 until primitives.length()) primitives.optJSONObject(i)?.optInt("material", -1)?.takeIf { it >= 0 }?.let { result.add(it) }
            }
            return result
        }
        val roots = scenes.optJSONObject(json.optInt("scene", 0))?.optJSONArray("nodes") ?: JSONArray()
        val body = descendants(roots).any { index ->
            val node = nodes.getJSONObject(index); val children = node.optJSONArray("children") ?: JSONArray()
            val members = descendants(children); val names = used(members).map { materials.optJSONObject(it)?.optString("name").orEmpty() }
            node.optString("name").matches(Regex("ZEEHO(?:[_. -].*)?", RegexOption.IGNORE_CASE)) && children.length() >= 2 && members.size >= 3 &&
                listOf("A-Paint", "A-Metal", "A-ABS").all { prefix -> names.any { it.startsWith(prefix) } }
        }
        if (!body) return
        val drop = setOf("C-Plug", "C-Plug2", "C-LightPoint"); var changed = false
        for (i in 0 until scenes.length()) {
            val scene = scenes.getJSONObject(i); val old = scene.optJSONArray("nodes") ?: continue; val next = JSONArray()
            for (j in 0 until old.length()) if (nodes.optJSONObject((old.opt(j) as? Number)?.toInt() ?: -1)?.optString("name") !in drop) next.put(old.opt(j))
            if (next.length() != old.length()) { scene.put("nodes", next); changed = true }
        }
        val visible = scenes.optJSONObject(json.optInt("scene", 0))?.optJSONArray("nodes") ?: JSONArray()
        for (index in used(descendants(visible))) {
            val material = materials.optJSONObject(index) ?: continue; val name = material.optString("name")
            if (name.startsWith("S-") || name == "T-Hole") continue
            val legacy = when {
                name == "A-Paint" || name.startsWith("A-Paint-") -> "paint"
                name == "A-ABS" || name.startsWith("A-ABS-") -> "plastic"
                name == "A-Metal-H-Black" -> "metal"
                name == "A-Metal-L-Silver" || name == "A-Metal-H-Silver" -> "silver"
                name == "A-MH" || name.startsWith("A-MH-") -> "trim"
                name == "T-Wheel" -> "wheel"
                name == "T-BrakeFlange" -> "brake"
                else -> ""
            }
            val color = colors.optString("mat:$name").ifBlank { colors.optString(legacy) }
            if (!color.matches(Regex("#[0-9a-fA-F]{6}"))) continue
            val pbr = material.optJSONObject("pbrMetallicRoughness") ?: JSONObject().also { material.put("pbrMetallicRoughness", it) }
            val factor = JSONArray()
            for (at in listOf(1, 3, 5)) { val value = color.substring(at, at + 2).toInt(16) / 255.0; factor.put(if (value <= .04045) value / 12.92 else Math.pow((value + .055) / 1.055, 2.4)) }
            factor.put((pbr.optJSONArray("baseColorFactor")?.opt(3) as? Number)?.toDouble() ?: 1.0); pbr.put("baseColorFactor", factor); changed = true
        }
        if (!changed) return
        val encoded = json.toString().toByteArray(StandardCharsets.UTF_8); val padded = (encoded.size + 3) and -4
        val output = java.nio.ByteBuffer.allocate(20 + padded + bytes.size - binOffset).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        output.putInt(0x46546c67).putInt(2).putInt(output.capacity()).putInt(padded).putInt(0x4e4f534a).put(encoded)
        while (output.position() < 20 + padded) output.put(32.toByte())
        output.put(bytes, binOffset, bytes.size - binOffset)
        if (output.capacity() > 60 * 1024 * 1024) fail()
        file.writeBytes(output.array())
    }

    /** 恢复每个账号的同 VIN 关联；聚合选择沿用旧版“非共享优先、池顺序其次”的属主规则。 */
    fun mergeSelection(plan: CouiMigrationPlan, merged: CouiAccountStorage.MigrationMerge): CouiAccountStorage.MigrationMerge {
        if (plan.bundleId.isEmpty()) return merged
        val imported = ArrayList<CouiVehicle>()
        for (row in plan.accountRows) {
            val owner = merged.ids[row.getString("id")] ?: fail(); val vehicles = row.optJSONArray("vehicles") ?: JSONArray()
            if (vehicles.length() > 200) fail()
            for (i in 0 until vehicles.length()) {
                val vehicle = vehicles.optJSONObject(i) ?: fail(); val vin = vehicle.optString("vin").ifBlank { vehicle.optString("vinNo") }
                if (!vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) fail()
                val name = vehicle.optString("name").ifBlank { vehicle.optString("vehicleName") }.take(120)
                val raw = JSONObject(vehicle.toString()).put("vinNo", vin).put("vehicleName", name).put("sharedFlag", if (vehicle.optBoolean("shared")) 1 else vehicle.optInt("sharedFlag"))
                imported += CouiVehicle(vin, name, owner, raw)
            }
        }
        val before = merged.snapshot
        val memberships = (before.vehicles.orEmpty() + imported).distinctBy { it.ownerAccountId to it.vin }
        val pool = plan.panel.optString(AccountPool.KEY).takeIf { it.isNotBlank() }?.let { JSONObject(it) }
        val candidates = imported.filter { it.vin == before.selectedVin }
        val selectedOwner = if (pool?.optString("mode") == "aggregate") candidates.minByOrNull { it.raw.optInt("sharedFlag") }?.ownerAccountId.orEmpty()
            else candidates.firstOrNull { it.ownerAccountId == before.activeId }?.ownerAccountId.orEmpty()
        return merged.copy(snapshot = before.copy(selectedVehicleAccountId = selectedOwner, vehicles = memberships))
    }
}
