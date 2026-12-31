package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.system.Os
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

/** Private-file account persistence with bounded strict decoding and AtomicFile rollback. */
internal class CouiAccountStorage(context: Context) {
    private val app = context.applicationContext
    private val file = File(app.filesDir, "coui_accounts_v1.json")
    private val lock = locks.computeIfAbsent(file.absolutePath) { Any() }
    private val atomic = AtomicFile(file)

    data class Snapshot(val accounts: List<CouiAccount>, val activeId: String, val selectedVin: String,
        val selectedVehicleAccountId: String = "", val vehicles: List<CouiVehicle>? = null,
        val retired: List<CouiAccountRetention.Retired> = emptyList(),
        val proofs: List<CouiAccountRetention.Proof> = emptyList()) {
        fun hasSameContentAs(other: Snapshot): Boolean {
            // JSONObject 按引用比较；迁移读回须比较实际持久化的 JSON 内容。
            fun content(rows: List<CouiVehicle>?) = rows?.map { vehicle ->
                vehicle.ownerAccountId to AccountBackupCodec.parseStrict(JSONObject(vehicle.raw.toString())
                    .put("vinNo", vehicle.vin).put("vehicleName", vehicle.name).toString(), MAX_BYTES)
            }
            return copy(vehicles = null) == other.copy(vehicles = null) && content(vehicles) == content(other.vehicles)
        }
    }

    fun load(): Snapshot = synchronized(lock) {
        if (!file.exists() && !File(file.path + ".bak").exists()) return@synchronized Snapshot(emptyList(), "", "").also { CouiAccountRetention.publish(app, it) }
        val bytes = atomic.openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(output.size() + n <= MAX_BYTES) { "ACCOUNT_STORAGE_SIZE" }
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        }
        val raw = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        AccountBackupCodec.parseStrict(raw, MAX_BYTES)
        val root = JSONObject(raw)
        require(root.optInt("v", -1) == 1) { "ACCOUNT_STORAGE_VERSION" }
        val rows = root.optJSONArray("accounts") ?: throw IllegalArgumentException("ACCOUNT_FIELDS")
        require(rows.length() <= MAX_ACCOUNTS) { "ACCOUNT_COUNT" }
        val accounts = ArrayList<CouiAccount>(rows.length())
        val ids = HashSet<String>()
        val tokens = HashSet<String>()
        val uids = HashSet<String>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val id = row.getString("id")
            val token = CouiCredentials.cleanToken(row.getString("token"))
            val uid = CouiCredentials.normalizeUid(row.opt("userid")) ?: throw IllegalArgumentException("ACCOUNT_USERID")
            require(id.matches(Regex("[A-Za-z0-9_-]{1,80}")) && ids.add(id)) { "ACCOUNT_ID" }
            require(CouiCredentials.validToken(token) && tokens.add(token)) { "ACCOUNT_TOKEN" }
            require(uid.isNotBlank() && uids.add(uid)) { "ACCOUNT_USERID" }
            val name = row.optString("name", "").take(80)
            accounts += CouiAccount(id, token, uid, name, row.optString("confirmedName", "").take(80))
        }
        val active = root.optString("active", "")
        require(if (accounts.isEmpty()) active.isEmpty() else ids.contains(active)) { "ACCOUNT_ACTIVE" }
        val selectedOwner = root.optString("selectedVehicleAccountId", "")
        require(selectedOwner.isEmpty() || ids.contains(selectedOwner)) { "ACCOUNT_VEHICLE_OWNER" }
        // 旧存储没有关联缓存时仍走原生恢复；新缓存保留每个账号的同 VIN 关联，包括空列表。
        val memberships = if (root.has("vehicleMemberships")) root.getJSONArray("vehicleMemberships") else null
        val vehicles = memberships?.let { array ->
            (0 until array.length()).map { index ->
                val row = array.getJSONObject(index)
                val ownerId = row.getString("ownerAccountId")
                val rawVehicle = row.getJSONObject("vehicle")
                val vin = rawVehicle.getString("vinNo")
                require(ownerId in ids && vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) { "ACCOUNT_VEHICLE" }
                CouiVehicle(vin, rawVehicle.optString("vehicleName", "未命名车辆"), ownerId, rawVehicle)
            }
        }?.distinctBy { it.ownerAccountId to it.vin }
        val retiredRows = root.optJSONArray("retired") ?: JSONArray()
        val proofRows = root.optJSONArray("proofs") ?: JSONArray()
        require(!root.has("retired") || root.opt("retired") is JSONArray) { "RETENTION_FIELDS" }
        require(!root.has("proofs") || root.opt("proofs") is JSONArray) { "RETENTION_FIELDS" }
        val retired = (0 until retiredRows.length()).map { CouiAccountRetention.decodeRetired(retiredRows.getJSONObject(it)) }
        val proofs = (0 until proofRows.length()).map { CouiAccountRetention.decodeProof(proofRows.getJSONObject(it)) }
        require(proofs.map { it.id }.distinct().size == proofs.size && proofs.all { proof -> accounts.any { CouiAccountRetention.matches(proof, it) } }) { "RETENTION_PROOF" }
        require(retired.map { it.archiveId }.distinct().size == retired.size && retired.all { row -> accounts.none { it.id == row.id && CouiAccountRetention.uidDigest(it.userid) != row.uidDigest } }) { "RETENTION_RECORD" }
        Snapshot(accounts, active, root.optString("selectedVin", ""), selectedOwner, vehicles, retired, proofs)
            .also { CouiAccountRetention.publish(app, it) }
    }

    fun save(snapshot: Snapshot) = synchronized(lock) {
        require(snapshot.accounts.size <= MAX_ACCOUNTS) { "ACCOUNT_COUNT" }
        val ids = HashSet<String>()
        val tokens = HashSet<String>()
        val uids = HashSet<String>()
        val rows = JSONArray()
        snapshot.accounts.forEach { account ->
            require(account.id.matches(Regex("[A-Za-z0-9_-]{1,80}")) && ids.add(account.id)) { "ACCOUNT_ID" }
            require(CouiCredentials.validToken(account.token) && tokens.add(account.token)) { "ACCOUNT_TOKEN" }
            require(CouiCredentials.normalizeUid(account.userid) == account.userid && uids.add(account.userid)) { "ACCOUNT_USERID" }
            rows.put(JSONObject().put("id", account.id).put("token", account.token)
                .put("userid", account.userid).put("name", account.name.take(80))
                .put("confirmedName", account.confirmedName.take(80)))
        }
        require(if (snapshot.accounts.isEmpty()) snapshot.activeId.isEmpty() else ids.contains(snapshot.activeId)) { "ACCOUNT_ACTIVE" }
        require(snapshot.selectedVin.length <= 128) { "ACCOUNT_VIN" }
        require(snapshot.selectedVehicleAccountId.isEmpty() || ids.contains(snapshot.selectedVehicleAccountId)) { "ACCOUNT_VEHICLE_OWNER" }
        val document = JSONObject().put("v", 1).put("active", snapshot.activeId)
            .put("selectedVin", snapshot.selectedVin).put("selectedVehicleAccountId", snapshot.selectedVehicleAccountId).put("accounts", rows)
        snapshot.vehicles?.let { vehicles ->
            val memberships = JSONArray()
            vehicles.distinctBy { it.ownerAccountId to it.vin }.forEach { vehicle ->
                require(vehicle.ownerAccountId in ids && vehicle.vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) { "ACCOUNT_VEHICLE" }
                memberships.put(JSONObject().put("ownerAccountId", vehicle.ownerAccountId).put("vehicle",
                    JSONObject(vehicle.raw.toString()).put("vinNo", vehicle.vin).put("vehicleName", vehicle.name)))
            }
            document.put("vehicleMemberships", memberships)
        }
        require(snapshot.retired.map { it.archiveId }.distinct().size == snapshot.retired.size) { "RETENTION_RECORD" }
        require(snapshot.retired.all { row -> CouiAccountRetention.decodeRetired(CouiAccountRetention.retiredJson(row)) == row && snapshot.accounts.none { it.id == row.id && CouiAccountRetention.uidDigest(it.userid) != row.uidDigest } }) { "RETENTION_RECORD" }
        require(snapshot.proofs.map { it.id }.distinct().size == snapshot.proofs.size && snapshot.proofs.all { proof -> CouiAccountRetention.decodeProof(CouiAccountRetention.proofJson(proof)) == proof && snapshot.accounts.any { CouiAccountRetention.matches(proof, it) } }) { "RETENTION_PROOF" }
        document.put("retired", JSONArray(snapshot.retired.map(CouiAccountRetention::retiredJson)))
            .put("proofs", JSONArray(snapshot.proofs.map(CouiAccountRetention::proofJson)))
        val data = document.toString().toByteArray(StandardCharsets.UTF_8)
        require(data.size <= MAX_BYTES) { "ACCOUNT_STORAGE_SIZE" }
        // Reconcile/history refreshes often project the same native account snapshot. Its exact
        // published bytes already passed validation, so avoid another fsync + readback.
        if (file.exists() && file.length() == data.size.toLong()) {
            val current = runCatching { atomic.openRead().use { it.readBytes() } }.getOrNull()
            if (current != null && current.contentEquals(data)) {
                CouiAccountRetention.publish(app, snapshot)
                runCatching { Os.chmod(file.absolutePath, 0x180) }
                return@synchronized
            }
        }
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(data)
            stream.flush()
            stream.fd.sync()
            atomic.finishWrite(stream)
            stream = null
            check(file.length() == data.size.toLong() && atomic.openRead().use { it.readBytes() }.contentEquals(data)) { "ACCOUNT_STORAGE_COMMIT" }
            CouiAccountRetention.publish(app, snapshot)
            runCatching { Os.chmod(file.absolutePath, 0x180) } // 0600: app-private token storage
        } catch (failure: Exception) {
            if (stream != null) atomic.failWrite(stream)
            runCatching { load() }.onFailure { CouiAccountRetention.invalidate(app) }
            throw failure
        }
    }

    fun createAccount(token: String, uid: String, name: String): CouiAccount = CouiAccount(
        id = "a_" + UUID.randomUUID().toString().replace("-", ""),
        token = token,
        userid = uid,
        name = name.trim().take(80),
    )

    data class MigrationMerge(val snapshot: Snapshot, val ids: Map<String, String>)

    companion object {
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        /** 只计算合并结果。重复 UID 保留新版凭据，token 跨 UID 冲突整批拒绝。 */
        fun mergeMigration(current: Snapshot, incoming: List<CouiAccount>, active: String, vin: String): MigrationMerge {
            val accounts = current.accounts.toMutableList()
            val ids = LinkedHashMap<String, String>()
            for (item in incoming) {
                // Local claims cannot unlock a retained principal or its reserved namespace.
                if (current.retired.any { it.id == item.id || it.uidDigest == CouiAccountRetention.uidDigest(item.userid) })
                    throw CouiMigrationFailure("RETAINED_ACCOUNT_REQUIRES_VERIFICATION")
                if (accounts.any { it.token == item.token && it.userid != item.userid })
                    throw CouiMigrationFailure("ACCOUNT_CONFLICT")
                val existing = accounts.firstOrNull { it.userid == item.userid }
                val merged = existing ?: item.copy(id = item.id.takeIf { id -> accounts.none { it.id == id } }
                    ?: ("a_" + UUID.randomUUID().toString().replace("-", "")))
                if (existing == null) accounts += merged
                ids[item.id] = merged.id
            }
            if (accounts.size > MAX_ACCOUNTS) throw CouiMigrationFailure("ACCOUNT_LIMIT")
            val target = if (incoming.isEmpty() && active.isEmpty()) current.activeId else ids[active]
                ?: throw CouiMigrationFailure("SOURCE_INVALID")
            return MigrationMerge(Snapshot(accounts, target, vin.ifBlank { current.selectedVin },
                if (vin.isBlank()) current.selectedVehicleAccountId else "", current.vehicles, current.retired,
                current.proofs.filter { proof -> accounts.any { CouiAccountRetention.matches(proof, it) } }), ids)
        }

        const val MAX_ACCOUNTS = 20
        const val MAX_BYTES = 1024 * 1024
        const val MAX_TOKEN_LENGTH = 8192
        const val MAX_USERID_LENGTH = 128
        const val MAX_BACKUP_BYTES = 1024 * 1024

        /** Exact compatibility format: [{"token":"…","userid":"…"}], no extra fields. */
        fun decodeBackup(text: String): List<Pair<String, String>> {
            require(text.toByteArray(StandardCharsets.UTF_8).size <= MAX_BACKUP_BYTES) { "BACKUP_SIZE" }
            val strict = AccountBackupCodec.parseStrict(text, MAX_BACKUP_BYTES)
            require(strict is List<*>) { "BACKUP_FIELDS" }
            val rows = JSONArray(text)
            require(rows.length() in 1..MAX_ACCOUNTS) { "BACKUP_COUNT" }
            val out = ArrayList<Pair<String, String>>(rows.length())
            val owners = HashMap<String, String>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                require(row.length() == 2 && row.opt("token") is String && row.opt("userid") is String) { "BACKUP_FIELDS" }
                val token = CouiCredentials.cleanToken(row.getString("token"))
                val uid = row.getString("userid")
                require(CouiCredentials.validToken(token) && token.length <= MAX_TOKEN_LENGTH) { "BACKUP_TOKEN" }
                require(uid.isNotBlank() && uid.length <= MAX_USERID_LENGTH && uid.none { it.code < 32 || it.code == 127 }) { "BACKUP_USERID" }
                val previousOwner = owners.putIfAbsent(token, uid)
                require(previousOwner == null || previousOwner == uid) { "BACKUP_TOKEN_OWNER_CONFLICT" }
                if (out.none { it.first == token && it.second == uid }) out += token to uid
            }
            return out
        }

        fun encodeBackup(accounts: List<CouiAccount>): String {
            require(accounts.isNotEmpty() && accounts.size <= MAX_ACCOUNTS) { "BACKUP_COUNT" }
            val rows = JSONArray()
            accounts.forEach { account ->
                require(CouiCredentials.validToken(account.token)) { "BACKUP_TOKEN" }
                require(CouiCredentials.normalizeUid(account.userid) == account.userid) { "BACKUP_USERID" }
                rows.put(JSONObject().put("token", account.token).put("userid", account.userid))
            }
            return rows.toString().also { require(it.toByteArray(StandardCharsets.UTF_8).size <= MAX_BACKUP_BYTES) { "BACKUP_SIZE" } }
        }
    }
}
