package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

private var count = 0
private fun scenario(name: String, operation: () -> Unit) {
    operation(); count++; println("PASS " + name)
}
private fun account(id: String, uid: String, token: String = "synthetic-token-" + uid) = CouiAccount(id, token, uid, "Fixture")
private fun snapshot(vararg accounts: CouiAccount) = CouiAccountStorage.Snapshot(accounts.toList(), accounts.firstOrNull()?.id.orEmpty(), "VIN_FIXTURE")
private fun expectFailure(reason: String? = null, operation: () -> Unit) {
    val error = runCatching(operation).exceptionOrNull() ?: error("Expected failure")
    if (reason != null) check((error as? CouiMigrationFailure)?.reason == reason) { "Unexpected safe error category" }
}
private fun ledger(owner: String, uid: String, vin: String = "VIN_FIXTURE") = JSONObject()
    .put("version", 3).put("ownerId", owner).put("ownerUid", uid).put("vin", vin)
    .put("revision", 2).put("clearAt", 0).put("at", 900).put("state", -1)
    .put("current", JSONObject.NULL).put("segments", JSONArray()).put("legacy", JSONArray())
private fun segment(id: String, from: Long, to: Long) = JSONObject().put("id", id).put("from", from).put("to", to)
private fun point(t: Long) = JSONObject().put("t", t).put("soc", 50).put("v", 70).put("a", 2).put("w", 140)
private fun fixtureFile(root: File, owner: String, uid: String, doc: JSONObject): File {
    root.mkdirs()
    return File(root, ChargeLog.migrationName(owner, uid, doc.getString("vin"))).apply { writeText(doc.toString()) }
}
private fun files(root: File): Map<String, List<Byte>> = if (!root.exists()) emptyMap() else root.walkTopDown()
    .filter { it.isFile }.associate { it.relativeTo(root).path to it.readBytes().toList() }
private fun plan(source: File?, rows: List<CouiAccount>, panel: JSONObject = JSONObject()) = CouiMigrationPlan(
    rows, rows.first().id, "VIN_FIXTURE", emptyList(), panel, JSONObject(), source, source == null)


private fun fullArchive(root: File, owner: CouiAccount, extra: Map<String, ByteArray> = emptyMap(), prefs: JSONObject = JSONObject(),
    web: JSONObject = JSONObject().put("version",1).put("localStorage",JSONObject()).put("databases",JSONObject().put("zeeho-vehicle-style",JSONArray()).put("zeeho-wallmarket-uploads",JSONArray())), scopes: JSONArray = JSONArray(), panelValues: JSONObject = JSONObject()): File {
    val directory = File(root,"input-" + java.util.UUID.randomUUID()).apply { mkdirs() }
    val row = JSONObject().put("id", owner.id).put("uid", owner.userid).put("token", owner.token).put("label", "Synthetic fixture").put("vin", "VIN_FIXTURE")
    val panel = JSONObject().put(AccountPool.KEY, JSONObject().put("v",1).put("active",owner.id).put("mode","separate").put("accounts",JSONArray().put(row)).toString())
        .put("zeeho.synthetic.preference", "source")
    for (key in panelValues.keys()) panel.put(key, panelValues.getString(key))
    val values = linkedMapOf("panel.json" to panel.toString().toByteArray(), "preferences.json" to prefs.toString().toByteArray(),
        "inductive.json" to "[]".toByteArray(), "ride-scopes.json" to scopes.toString().toByteArray(), "web-data.json" to web.toString().toByteArray())
    values.putAll(extra)
    val sources = java.util.LinkedHashMap<String,File>()
    for ((path,bytes) in values) sources[path] = File(directory,path).apply { parentFile.mkdirs();writeBytes(bytes) }
    return File(root,"archive-" + java.util.UUID.randomUUID() + ".zip").also { FullMigrationArchive.encodeFiles(sources,it,1) }
}
private fun syntheticPng(red: Int = 0): ByteArray {
    val out=java.io.ByteArrayOutputStream();out.write(byteArrayOf(-119,80,78,71,13,10,26,10))
    fun chunk(name:String,data:ByteArray){val type=name.toByteArray();val crc=java.util.zip.CRC32().apply{update(type);update(data)}
        java.io.DataOutputStream(out).apply{writeInt(data.size);write(type);write(data);writeInt(crc.value.toInt())}}
    chunk("IHDR",java.nio.ByteBuffer.allocate(13).putInt(1).putInt(1).put(8).put(6).put(0).put(0).put(0).array())
    val pixels=java.io.ByteArrayOutputStream();java.util.zip.DeflaterOutputStream(pixels).use{it.write(byteArrayOf(0,red.toByte(),0,0,-1))}
    chunk("IDAT",pixels.toByteArray());chunk("IEND",byteArrayOf());return out.toByteArray()
}
private fun typed(type: String, value: Any) = JSONObject().put("type",type).put("value",value)
private fun corruptCentral(bytes: ByteArray, operation: (ByteArray,Int) -> Unit): ByteArray {
    val copy=bytes.copyOf()
    for(i in 0..copy.size-46) if(copy[i]==0x50.toByte() && copy[i+1]==0x4b.toByte() && copy[i+2]==1.toByte() && copy[i+3]==2.toByte()) { operation(copy,i);return copy }
    error("missing central fixture")
}

fun main(args: Array<String>) {
    val root = File(args.single()).apply { mkdirs() }
    scenario("account file missing or mistyped accounts is rejected without rewriting") {
        val context = Context(File(root, "invalid-accounts")); val storage = CouiAccountStorage(context)
        val file = File(context.filesDir, "coui_accounts_v1.json")
        for (raw in listOf("{\"v\":1,\"active\":\"\"}", "{\"v\":1,\"accounts\":{},\"active\":\"\"}")) {
            file.writeText(raw)
            expectFailure { storage.load() }
            check(file.readText() == raw)
        }
    }
    scenario("invalid account UID cannot enter durable storage or account backup") {
        val context = Context(File(root, "invalid-uid")); val storage = CouiAccountStorage(context)
        val local = account("local", "uid-A"); storage.save(snapshot(local))
        val file = File(context.filesDir, "coui_accounts_v1.json")
        val original = file.readText()
        for (uid in listOf("u".repeat(129), "uid\nA", "uid" + 127.toChar())) {
            expectFailure { storage.save(snapshot(local.copy(userid = uid))) }
            expectFailure { CouiAccountStorage.encodeBackup(listOf(local.copy(userid = uid))) }
            check(file.readText() == original)
            val raw = JSONObject(original).also { it.getJSONArray("accounts").getJSONObject(0).put("userid", uid) }.toString()
            file.writeText(raw); expectFailure { storage.load() }; check(file.readText() == raw)
            file.writeText(original)
        }
        val raw = JSONObject(original).also { it.getJSONArray("accounts").getJSONObject(0).put("userid", JSONObject()) }.toString()
        file.writeText(raw); expectFailure { storage.load() }; check(file.readText() == raw)
    }
    scenario("valid account backup round trips through production credential validation") {
        val local = account("valid", "uid-A")
        check(CouiAccountStorage.decodeBackup(CouiAccountStorage.encodeBackup(listOf(local))) == listOf(local.token to local.userid))
    }
    scenario("official export and legacy single-account file use the same bounded import path") {
        val a = account("A", "uid-A"); val b = account("B", "uid-B")
        val export = AccountBackupCodec.encode(listOf(b, a).map { AccountBackupCodec.Entry(it.token, it.userid) })
        CouiMigrationStore.backupPlan(export.byteInputStream()).use { p ->
            check(p.accountOnly && p.source == null && p.active == p.accounts.first().id)
            check(p.accounts.map { it.userid } == listOf(b.userid, a.userid))
        }
        val single = JSONObject().put("token", a.token).put("userId", a.userid).toString()
        CouiMigrationStore.backupPlan(single.byteInputStream()).use { check(it.accounts.single().userid == a.userid) }
        expectFailure("BACKUP_INVALID") { CouiMigrationStore.backupPlan("[{\"token\":0}]".byteInputStream()) }
        expectFailure("SOURCE_LIMIT") { CouiMigrationStore.backupPlan(ByteArray(CouiAccountStorage.MAX_BACKUP_BYTES + 1).inputStream()) }
    }
    scenario("duplicate UID keeps new-app credentials and maps old ID") {
        val local = account("new-id", "uid-A", "synthetic-current")
        val old = account("old-id", "uid-A", "synthetic-previous")
        val merged = CouiAccountStorage.mergeMigration(snapshot(local), listOf(old), old.id, "VIN_OLD")
        check(merged.snapshot.accounts == listOf(local))
        check(merged.ids == mapOf("old-id" to "new-id"))
        check(merged.snapshot.activeId == "new-id" && merged.snapshot.selectedVin == "VIN_OLD")
    }
    scenario("colliding local ID is remapped and active follows the mapping") {
        val local = account("collision", "uid-A"); val old = account("collision", "uid-B")
        val merged = CouiAccountStorage.mergeMigration(snapshot(local), listOf(old), old.id, "")
        val target = merged.ids.getValue(old.id)
        check(target != old.id && target.startsWith("a_"))
        check(merged.snapshot.accounts.single { it.id == target }.userid == old.userid)
        check(merged.snapshot.activeId == target)
    }
    scenario("repeating migration is idempotent by UID") {
        val local = account("same-id", "uid-A"); val old = account("old-id", "uid-B")
        val first = CouiAccountStorage.mergeMigration(snapshot(local), listOf(old), old.id, "VIN_OLD")
        val second = CouiAccountStorage.mergeMigration(first.snapshot, listOf(old), old.id, "VIN_OLD")
        check(first == second)
    }
    scenario("cross-user token ownership conflict leaves account snapshot unchanged") {
        val context = Context(File(root, "conflict")); val storage = CouiAccountStorage(context)
        val local = account("local", "uid-A", "synthetic-shared"); storage.save(snapshot(local))
        val before = files(context.filesDir)
        expectFailure("ACCOUNT_CONFLICT") {
            CouiAccountStorage.mergeMigration(storage.load(), listOf(account("old", "uid-B", "synthetic-shared")), "old", "")
        }
        check(files(context.filesDir) == before)
    }
    scenario("account limit rejects whole merge") {
        val full = (1..20).map { account("a-" + it, "uid-" + it) }
        expectFailure("ACCOUNT_LIMIT") {
            CouiAccountStorage.mergeMigration(CouiAccountStorage.Snapshot(full, full[0].id, ""), listOf(account("extra", "uid-21")), "extra", "")
        }
    }
    scenario("source and destination floors prune segments, points and stale current") {
        val src = File(root, "floor-source"); val dest = File(root, "floor-dest").apply { mkdirs() }
        val incoming = ledger("old", "uid-A").put("segments", JSONArray().put(segment("deleted", 100, 200)).put(segment("cross", 400, 900)))
            .put("legacy", JSONArray().put(JSONObject().put("id", "legacy").put("at", 800)
                .put("pts", JSONArray().put(point(400)).put(point(800)))))
        val source = fixtureFile(src, "old", "uid-A", incoming)
        File(src, "floor.json").writeText("{\"version\":3,\"at\":500,\"clearAll\":700,\"revision\":50}")
        val local = ledger("new", "uid-A").put("current", JSONObject().put("id", "stale").put("from", 300).put("at", 600)).put("state", 1)
        val current = fixtureFile(dest, "new", "uid-A", local)
        File(dest, "floor.json").writeText("{\"version\":3,\"at\":600,\"revision\":90}")
        val out = File(root, "floor-out.json")
        ChargeLog.prepareMigration(source, current, out, "new", "uid-A", ChargeLog.migrationFloor(src))
        val result = JSONObject(out.readText())
        check(result.getLong("clearAt") == 700L && result.getLong("revision") == 701L)
        check(result.getJSONArray("segments").length() == 1)
        check(result.getJSONArray("segments").getJSONObject(0).getLong("from") == 701L)
        check(result.getJSONArray("legacy").getJSONObject(0).getJSONArray("pts").length() == 1)
        check(result.isNull("current") && result.getInt("state") == -1)
        check(JSONObject(source.readText()).getJSONArray("segments").length() == 2)
    }
    scenario("migration with same-VIN membership cache verifies JSON content and retains rollback") {
        val context = Context(File(root, "membership-cache")); val storage = CouiAccountStorage(context)
        val local = account("local", "uid-A"); val shared = account("shared", "uid-B")
        val owned = CouiVehicle("VIN_FIXTURE", "Synthetic owner", local.id,
            JSONObject().put("sharedFlag", 0).put("details", JSONObject().put("synthetic", true)))
        val member = owned.copy(ownerAccountId = shared.id, raw = JSONObject().put("sharedFlag", 1))
        storage.save(CouiAccountStorage.Snapshot(listOf(local, shared), local.id, owned.vin, shared.id, listOf(owned, member)))
        val before = storage.load()
        val old = account("old", "uid-C")
        val merged = CouiAccountStorage.mergeMigration(before, listOf(old), old.id, "")
        val migration = plan(null, listOf(old))
        val bytes = files(context.filesDir)
        PanelStore.failNext = true
        expectFailure("WRITE_FAILED") { CouiMigrationStore.apply(context, migration, merged.snapshot, merged.ids, storage) }
        check(files(context.filesDir) == bytes && storage.load().hasSameContentAs(before))
        repeat(2) {
            CouiMigrationStore.apply(context, migration, merged.snapshot, merged.ids, storage)
            val loaded = storage.load()
            check(loaded.hasSameContentAs(merged.snapshot) && loaded.vehicles?.size == 2)
            check(loaded.selectedVehicleAccountId == shared.id)
            check(loaded.vehicles!!.map { row -> row.ownerAccountId } == listOf(local.id, shared.id))
        }
        val changed = merged.snapshot.copy(vehicles = listOf(owned.copy(raw = JSONObject().put("sharedFlag", 1)), member))
        check(!storage.load().hasSameContentAs(changed))
        check(!storage.load().hasSameContentAs(merged.snapshot.copy(selectedVehicleAccountId = local.id)))
    }
    scenario("bounded old charging ledger with 18000 samples survives migration") {
        val context = Context(File(root, "dense-ledger")); val storage = CouiAccountStorage(context)
        val source = File(root, "dense-ledger-source"); val old = account("old", "uid-A")
        val sessions = JSONArray(); val start = System.currentTimeMillis() - 20000L
        repeat(30) { n ->
            val points = JSONArray(); repeat(600) { p -> points.put(point(start + n * 600 + p)) }
            sessions.put(JSONObject().put("id", "fixture-$n").put("at", start + n * 600 + 599).put("pts", points))
        }
        val input = fixtureFile(File(source, "charge-history"), old.id, old.userid, ledger(old.id, old.userid).put("legacy", sessions))
        check(input.length() < 2 * 1024 * 1024)
        val merge = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        CouiMigrationStore.apply(context, plan(source, listOf(old)), merge.snapshot, merge.ids, storage)
        val saved = JSONObject(File(context.filesDir, "charge-history/" + input.name).readText()).getJSONArray("legacy")
        check(saved.length() == 30 && (0 until saved.length()).all { saved.getJSONObject(it).getJSONArray("pts").length() == 600 })
    }
    scenario("floor is validated even without charging ledgers") {
        val context = Context(File(root, "invalid-floor")); val storage = CouiAccountStorage(context)
        val local = account("local", "uid-A"); storage.save(snapshot(local))
        val source = File(root, "invalid-floor-source").apply { mkdirs() }
        File(source, "charge-history").mkdirs()
        File(source, "charge-history/floor.json").writeText("{\"version\":3,\"at\":0,\"clearAll\":-1}")
        val old = account("old", "uid-B"); val merged = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        val before = files(context.filesDir); val commits = PanelStore.commits; val prefs = context.preferenceCommits()
        expectFailure { CouiMigrationStore.apply(context, plan(source, listOf(old)), merged.snapshot, merged.ids, storage) }
        check(files(context.filesDir) == before && PanelStore.commits == commits && context.preferenceCommits() == prefs)
    }
    scenario("late invalid ledger causes no writes to destination, prefs or accounts") {
        val context = Context(File(root, "prevalidation")); val storage = CouiAccountStorage(context)
        val local = account("local", "uid-A"); storage.save(snapshot(local))
        val source = File(root, "prevalidation-source").apply { mkdirs() }
        val old = account("old", "uid-B")
        fixtureFile(File(source, "charge-history"), old.id, old.userid,
            ledger(old.id, old.userid).put("segments", JSONArray().put(segment("good", 700, 900))))
        File(source, "charge-history/charge-" + "f".repeat(64) + ".json").writeText("{\"version\":3}")
        val merged = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        val before = files(context.filesDir); val commits = PanelStore.commits; val prefs = context.preferenceCommits()
        expectFailure { CouiMigrationStore.apply(context, plan(source, listOf(old)), merged.snapshot, merged.ids, storage) }
        check(files(context.filesDir) == before && PanelStore.commits == commits && context.preferenceCommits() == prefs)
        check(!File(context.noBackupFilesDir, "coui-migration-transaction-v1").exists())
    }
    scenario("preference mapping follows real keys and keeps privacy booleans") {
        val context = Context(File(root, "settings")); val storage = CouiAccountStorage(context)
        val old = account("old", "uid-A"); val merged = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        val source = File(root, "settings-source").apply { mkdirs() }
        val panel = JSONObject().put("zeeho.map-provider.v1", "tianditu")
            .put("zeeho.map-visibility.v1", "{\"home\":false,\"ride\":true}")
            .put("zeeho.dash", "{\"themeV\":2,\"theme\":\"dark\",\"accent\":\"purple\"}")
        CouiMigrationStore.apply(context, plan(source, listOf(old), panel), merged.snapshot, merged.ids, storage)
        val ui = context.getSharedPreferences("coui_ui", 0)
        check(ui.getString("map_provider", "") == "tianditu")
        check(ui.getString("theme_mode", "") == "dark" && ui.getString("accent", "") == "purple")
        check(JSONObject(PanelStore.get(context, "zeeho.map-visibility.v1")).opt("home") == false)
        check(storage.load() == merged.snapshot)
    }
    scenario("hidden charging mirror remaps namespace and both owner IDs") {
        val context = Context(File(root, "hidden-mirror")); val storage = CouiAccountStorage(context)
        val current = account("new-id", "uid-A", "synthetic-current")
        val old = account("old-id", "uid-A", "synthetic-previous")
        storage.save(snapshot(current))
        val merged = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        val hiddenSession = JSONObject().put("id", "hidden-fixture").put("hidden", true)
        val mirror = JSONObject().put("VIN_FIXTURE", JSONObject()
            .put("nativeOwnerId", old.id).put("nativeOwnerUid", old.userid)
            .put("ownerId", old.id).put("ownerUid", old.userid)
            .put("sessions", JSONArray().put(hiddenSession)))
        val original = mirror.toString()
        val panel = JSONObject().put("zeeho.chg.v1@old-id", original)
        val source = File(root, "hidden-mirror-source").apply { mkdirs() }
        CouiMigrationStore.apply(context, plan(source, listOf(old), panel), merged.snapshot, merged.ids, storage)
        val stored = JSONObject(PanelStore.get(context, "zeeho.chg.v1@new-id")).getJSONObject("VIN_FIXTURE")
        check(stored.getString("nativeOwnerId") == current.id && stored.getString("ownerId") == current.id)
        check(stored.getString("nativeOwnerUid") == current.userid && stored.getString("ownerUid") == current.userid)
        check(stored.getJSONArray("sessions").getJSONObject(0).getBoolean("hidden"))
        check(PanelStore.get(context, "zeeho.chg.v1@old-id") == null)
        check(panel.getString("zeeho.chg.v1@old-id") == original)
    }
    scenario("hidden mirror owner UID conflict rejects before destination writes") {
        val context = Context(File(root, "hidden-conflict")); val storage = CouiAccountStorage(context)
        val current = account("new-id", "uid-A"); val old = account("old-id", "uid-A")
        storage.save(snapshot(current))
        val merged = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        val panel = JSONObject().put("zeeho.chg.v1@old-id", JSONObject().put("VIN_FIXTURE", JSONObject()
            .put("nativeOwnerId", old.id).put("nativeOwnerUid", "wrong-owner")
            .put("sessions", JSONArray())).toString())
        val source = File(root, "hidden-conflict-source").apply { mkdirs() }
        val before = files(context.filesDir); val commits = PanelStore.commits; val prefs = context.preferenceCommits()
        expectFailure("ACCOUNT_CONFLICT") {
            CouiMigrationStore.apply(context, plan(source, listOf(old), panel), merged.snapshot, merged.ids, storage)
        }
        check(files(context.filesDir) == before && PanelStore.commits == commits && context.preferenceCommits() == prefs)
    }
    scenario("missing native theme mirror does not infer mode from rendered last_dark") {
        val context = Context(File(root, "missing-theme")); val storage = CouiAccountStorage(context)
        val old = account("old", "uid-A"); val merged = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        val source = File(root, "missing-theme-source").apply { mkdirs() }
        val migration = plan(source, listOf(old)).let { CouiMigrationPlan(it.accounts, it.active, it.selectedVin, it.accountRows, it.panel,
            JSONObject().put("last_dark", true), source, false) }
        CouiMigrationStore.apply(context, migration, merged.snapshot, merged.ids, storage)
        check(!context.getSharedPreferences("coui_ui", 0).contains("theme_mode"))
    }
    for (rollbackFails in listOf(false, true)) scenario(if (rollbackFails)
        "post-save rollback failure closes authority until same-process recovery" else
        "post-save marker failure restores disk cache proofs archives and clear tombstones") {
        val context = Context(File(root, "post-save-" + rollbackFails)); val storage = CouiAccountStorage(context)
        val local = account("local", "uid-A"); val incoming = account("incoming", "uid-B")
        val vin = "VIN_FIXTURE"; val key = CouiAccountRetention.scopeKey(local.id, local.userid, vin)
        val session = NativeStore.Session("", "", "", "", "", "", "", "", 0, 0)
        session.accountId = local.id; session.token = local.token; session.uid = local.userid
        session.vehicleAccountId = local.id; session.vehicleToken = local.token; session.vehicleUid = local.userid
        NativeStore.setVehicleSession(context, session)
        val proof = CouiAccountRetention.verified(local, listOf(vin)).copy(historyVins = listOf(vin, "VIN_PREVIOUS"))
        storage.save(snapshot(local).copy(proofs = listOf(proof)))
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }.take(16)
        File(context.filesDir, "battery/hist-" + hash + ".bin").apply { parentFile.mkdirs(); writeText("synthetic-frozen-payload") }
        fixtureFile(File(context.filesDir, "charge-history"), local.id, local.userid, ledger(local.id, local.userid))
        val retired = CouiAccountRetention.freeze(context, local, listOf(vin))
        storage.save(storage.load().copy(retired = listOf(retired)))
        CouiAccountRetention.clearScope(context, key, "chargeHistory")
        val before = storage.load(); val bytesBefore = files(context.filesDir)
        check(CouiAccountRetention.frozenFiles(context, key, "batteryHistory").single().readText() == "synthetic-frozen-payload")
        val archive = fullArchive(root, incoming)
        CouiFullMigration.plan(context, archive.inputStream()).use { p ->
            val merged = CouiFullMigration.mergeSelection(p, CouiAccountStorage.mergeMigration(before, p.accounts, p.active, p.selectedVin))
            var sawSavedAuthority = false; var sawRecoveryClosed = false
            android.util.AtomicFile.failedStarts = 0
            android.util.AtomicFile.failStartName = "committed"
            android.util.AtomicFile.failStartAfterName = if (rollbackFails) "coui_accounts_v1.json" else ""
            android.util.AtomicFile.failureObserver = Runnable {
                if (android.util.AtomicFile.failedStarts == 1) sawSavedAuthority = CouiAccountRetention.accountAllowed(context, incoming.id, incoming.token, incoming.userid)
                if (android.util.AtomicFile.failedStarts == 2) sawRecoveryClosed = !CouiAccountRetention.accountAllowed(context, incoming.id, incoming.token, incoming.userid) &&
                    !CouiAccountRetention.vehicleAllowed(context, local.id, local.token, local.userid, vin)
            }
            try {
                expectFailure(if (rollbackFails) "RECOVERY_REQUIRED" else null) { CouiMigrationStore.apply(context, p, merged.snapshot, merged.ids, storage) }
            } finally {
                android.util.AtomicFile.failStartName = ""; android.util.AtomicFile.failStartAfterName = ""; android.util.AtomicFile.failureObserver = null
            }
            check(sawSavedAuthority) { "Fault did not occur after durable storage save and cache publication" }
            if (rollbackFails) {
                check(sawRecoveryClosed) { "Partially restored authority remained readable" }
                check(storage.load().accounts.any { it.id == incoming.id }) { "Rollback file fault missed its intended window" }
                check(!CouiAccountRetention.accountAllowed(context, incoming.id, incoming.token, incoming.userid))
                check(!CouiAccountRetention.vehicleAllowed(context, local.id, local.token, local.userid, vin))
                CouiMigrationStore.recover(context)
            }
            check(!CouiAccountRetention.accountAllowed(context, incoming.id, incoming.token, incoming.userid)) { "Rolled-back imported credentials survived in helper cache" }
            check(CouiAccountRetention.accountAllowed(context, local.id, local.token, local.userid))
            check(CouiAccountRetention.vehicleAllowed(context, local.id, local.token, local.userid, vin))
            check(!CouiAccountRetention.vehicleAllowed(context, local.id, local.token, local.userid, "VIN_PREVIOUS"))
            check(storage.load().hasSameContentAs(before) && files(context.filesDir) == bytesBefore)
            check(CouiAccountRetention.frozenFiles(context, key, "batteryHistory").single().readText() == "synthetic-frozen-payload")
            check(CouiAccountRetention.frozenFiles(context, key, "chargeHistory").isEmpty())
            CouiMigrationStore.apply(context, p, merged.snapshot, merged.ids, storage)
            check(storage.load().retired == before.retired && storage.load().proofs == before.proofs)
            check(CouiAccountRetention.frozenFiles(context, key, "chargeHistory").isEmpty())
            check(!CouiAccountRetention.vehicleAllowed(context, incoming.id, incoming.token, incoming.userid, vin))
        }
    }
    scenario("commit fault restores original account file, settings and history") {
        val context = Context(File(root, "rollback")); val storage = CouiAccountStorage(context)
        val local = account("local", "uid-A"); storage.save(snapshot(local))
        val source = File(root, "rollback-source").apply { mkdirs() }
        val old = account("old", "uid-B")
        fixtureFile(File(source, "charge-history"), old.id, old.userid,
            ledger(old.id, old.userid).put("segments", JSONArray().put(segment("good", 700, 900))))
        val merged = CouiAccountStorage.mergeMigration(storage.load(), listOf(old), old.id, "")
        val before = files(context.filesDir)
        PanelStore.failNext = true
        expectFailure { CouiMigrationStore.apply(context, plan(source, listOf(old)), merged.snapshot, merged.ids, storage) }
        check(files(context.filesDir) == before)
        check(storage.load() == snapshot(local))
        val newer = snapshot(local.copy(name = "After rollback")); storage.save(newer)
        CouiMigrationStore.recover(context)
        check(storage.load() == newer) { "A finished rollback replayed over a later local edit" }
    }
    scenario("full ZIP preflights without writes and roundtrips rides images typed preferences and retained materials") {
        val context=Context(File(root,"full-roundtrip"));val storage=CouiAccountStorage(context)
        val local=account("local","uid-A");storage.save(snapshot(local))
        context.getSharedPreferences("zeeho_cast",0).edit().putString("last_profile","local-value").commit()
        val old=account("old","uid-A");val vin="VIN_FIXTURE"
        val hash=FullMigrationArchive.scopeHash(old.id,old.userid,old.id,old.userid,vin)
        val widget=FullMigrationArchive.sha(JSONArray().put(old.id).put(old.userid).put(vin).toString().toByteArray())
        val scope=JSONObject().put("accountId",old.id).put("uid",old.userid).put("ownerId",old.id).put("ownerUid",old.userid).put("vin",vin).put("hash",hash).put("widgetHash",widget)
        val id="00000000-0000-4000-8000-000000000001"
        val ride=(JSONObject().put("type","header").put("version",1).put("recordingId",id).put("startedAt",1).toString()+"\n").toByteArray()
        val png=syntheticPng()
        val prefs=JSONObject().put("zeeho_cast",JSONObject().put("last_profile",typed("string","source-value")).put("fixture_set",typed("set",JSONArray().put("a").put("b"))))
            .put("webnext_native",JSONObject().put("background",typed("boolean",true)).put("auto_on",typed("boolean",true)).put("widget_dark",typed("boolean",true)))
            .put("root_supervisor",JSONObject().put("enabled",typed("boolean",true)))
            .put("WebViewChromiumPrefs",JSONObject().put("platform_fixture",typed("boolean",true)))
        val archive=fullArchive(root,old,mapOf("rides-v1/$hash/$id.jsonl" to ride,"widget_car_custom_$widget.png" to png,"app-log/journal.json" to "[]".toByteArray()),prefs,scopes=JSONArray().put(scope))
        val before=files(context.filesDir);val commits=PanelStore.commits;val prefCommits=context.preferenceCommits()
        CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            check(p.preview.rides==1 && p.preview.images==1)
            check(files(context.filesDir)==before && PanelStore.commits==commits && context.preferenceCommits()==prefCommits)
            val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
            CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
            val mapped=FullMigrationArchive.scopeHash(local.id,local.userid,local.id,local.userid,vin)
            check(File(context.filesDir,"rides-v1/$mapped/$id.jsonl").readBytes().contentEquals(ride))
            check(context.getSharedPreferences("zeeho_cast",0).getString("last_profile","")=="local-value")
            check(context.getSharedPreferences("zeeho_cast",0).all["fixture_set"]==setOf("a","b"))
            check(!context.getSharedPreferences("webnext_native",0).contains("background") && !context.getSharedPreferences("webnext_native",0).contains("auto_on"))
            check(!context.getSharedPreferences("root_supervisor",0).contains("enabled"))
            check(!context.getSharedPreferences("WebViewChromiumPrefs",0).contains("platform_fixture"))
            check(File(context.filesDir,"migration-retained/"+p.bundleId+"/web-data.json").isFile)
        }
    }
    scenario("repeat import preserves regenerated widget projection and retains source image") {
        val context=Context(File(root,"widget-projection-repeat"));val storage=CouiAccountStorage(context)
        val old=account("old","uid-A");val vin="VIN_FIXTURE"
        val hash=FullMigrationArchive.scopeHash(old.id,old.userid,old.id,old.userid,vin)
        val widget=FullMigrationArchive.sha(JSONArray().put(old.id).put(old.userid).put(vin).toString().toByteArray())
        val path="widget_car_custom_$widget.png";val original=syntheticPng();val projected=syntheticPng(127)
        val scope=JSONObject().put("accountId",old.id).put("uid",old.userid).put("ownerId",old.id).put("ownerUid",old.userid).put("vin",vin).put("hash",hash).put("widgetHash",widget)
        val archive=fullArchive(root,old,mapOf(path to original),scopes=JSONArray().put(scope))
        var bundle=""
        fun applyArchive() { CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            bundle=p.bundleId;val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
            CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
        } }
        applyArchive()
        val active=File(context.filesDir,path);check(active.readBytes().contentEquals(original))
        // Home/widget synchronization normally replaces this derived image after import.
        active.writeBytes(projected)
        repeat(2) { applyArchive();check(active.readBytes().contentEquals(projected)) }
        val retained=File(context.filesDir,"migration-retained/$bundle/$path")
        check(retained.readBytes().contentEquals(original))
        check(context.filesDir.walkTopDown().count { it.isFile && it.name==path }==2)
        retained.writeBytes(projected)
        val before=files(context.filesDir);val commits=PanelStore.commits;val prefs=context.preferenceCommits()
        expectFailure("ACCOUNT_CONFLICT") { applyArchive() }
        check(files(context.filesDir)==before && PanelStore.commits==commits && context.preferenceCommits()==prefs)
        check(!File(context.noBackupFilesDir,"coui-migration-transaction-v1").exists())
    }
    scenario("repeat import accepts only appended ride recovery and retains original bytes") {
        val context=Context(File(root,"ride-recovery-repeat"));val storage=CouiAccountStorage(context)
        val old=account("old","uid-A");val vin="VIN_FIXTURE"
        val hash=FullMigrationArchive.scopeHash(old.id,old.userid,old.id,old.userid,vin)
        val widget=FullMigrationArchive.sha(JSONArray().put(old.id).put(old.userid).put(vin).toString().toByteArray())
        val scope=JSONObject().put("accountId",old.id).put("uid",old.userid).put("ownerId",old.id).put("ownerUid",old.userid).put("vin",vin).put("hash",hash).put("widgetHash",widget)
        val id="00000000-0000-4000-8000-000000000002";val path="rides-v1/$hash/$id.jsonl"
        val original=(JSONObject().put("type","header").put("version",1).put("recordingId",id).put("startedAt",1).toString()+"\n").toByteArray()
        val marker=JSONObject().put("type","end").put("recordingId",id).put("state","interrupted").put("reason","unfinished_record")
            .put("endedAt",2).put("recordedSamples",0).put("elapsedMs",0).put("countIsPartial",false)
        val recovered=original+("\n"+marker+"\n").toByteArray()
        val archive=fullArchive(root,old,mapOf(path to original),scopes=JSONArray().put(scope));var bundle=""
        fun applyArchive() { CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            bundle=p.bundleId;val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
            CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
        } }
        applyArchive();val active=File(context.filesDir,path);active.writeBytes(recovered)
        repeat(2) { applyArchive();check(active.readBytes().contentEquals(recovered)) }
        check(File(context.filesDir,"migration-retained/$bundle/$path").readBytes().contentEquals(original))
        for (invalid in listOf(recovered.toString(Charsets.UTF_8).replace("startedAt\":1","startedAt\":2").toByteArray(),
            original+("\n"+JSONObject(marker.toString()).put("reason","user_edit")+"\n").toByteArray(),
            original+("\n"+JSONObject(marker.toString()).put("endedAt",2.5)+"\n").toByteArray(),
            original+("\n"+JSONObject(marker.toString()).put("recordedSamples",0.5)+"\n").toByteArray(),
            original+("\n"+JSONObject(marker.toString()).put("elapsedMs",0.5)+"\n").toByteArray(),
            recovered+"{}\n".toByteArray())) {
            active.writeBytes(invalid);val before=files(context.filesDir);val commits=PanelStore.commits;val prefs=context.preferenceCommits()
            expectFailure("ACCOUNT_CONFLICT") { applyArchive() }
            check(files(context.filesDir)==before && PanelStore.commits==commits && context.preferenceCommits()==prefs)
            check(!File(context.noBackupFilesDir,"coui-migration-transaction-v1").exists())
        }
    }
    scenario("full ZIP rollback restores additional files and typed preferences") {
        val context=Context(File(root,"full-rollback"));val storage=CouiAccountStorage(context)
        val local=account("local","uid-A");storage.save(snapshot(local))
        val old=account("old","uid-B");val archive=fullArchive(root,old,mapOf("app-log/journal.json" to "[]".toByteArray()),
            JSONObject().put("zeeho_cast",JSONObject().put("fixture",typed("long",9007199254740991L))))
        val before=files(context.filesDir)
        CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
            PanelStore.failNext=true
            expectFailure { CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage) }
            check(files(context.filesDir)==before && storage.load()==snapshot(local))
            check(!context.getSharedPreferences("zeeho_cast",0).contains("fixture"))
        }
        CouiMigrationStore.recover(context);check(files(context.filesDir)==before)
    }
    scenario("ZIP rejects central symlinks, duplicate aliases, paths, forged package and unknown categories") {
        val context=Context(File(root,"malicious-archive"));val old=account("old","uid-A");val good=fullArchive(root,old).readBytes()
        val before=files(context.filesDir)
        val symlink=corruptCentral(good){bytes,at->bytes[at+40]=0;bytes[at+41]=0xa0.toByte()}
        expectFailure { CouiFullMigration.plan(context,symlink.inputStream()) }
        val mismatch=corruptCentral(good){bytes,at->bytes[at+46]='X'.code.toByte()}
        expectFailure { CouiFullMigration.plan(context,mismatch.inputStream()) }
        for(name in listOf("../outside","/outside","battery/../outside","unknown.json"))expectFailure { FullMigrationArchive.category(name) }
        val stage=File(root,"forged-package").apply{mkdirs()}
        val bundle=FullMigrationArchive.decodeFiles(good.inputStream(),stage)
        val invalid=java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(invalid).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.json"));zip.write(bundle.manifest.put("sourcePackage","synthetic.invalid").toString().toByteArray());zip.closeEntry()
            for((path,file)in bundle.entries){zip.putNextEntry(java.util.zip.ZipEntry(path));zip.write(file.readBytes());zip.closeEntry()}
        }
        expectFailure { CouiFullMigration.plan(context,invalid.toByteArray().inputStream()) }
        check(files(context.filesDir)==before)
    }
    scenario("20 and 60 MiB user materials remain chunked and survive import without resuming uploads") {
        for(mebibytes in listOf(20,60)){
            val context=Context(File(root,"large-$mebibytes"));val storage=CouiAccountStorage(context);val old=account("old","uid-A")
            val chunks=linkedMapOf<String,ByteArray>();val parts=JSONArray();val random=java.util.Random(42)
            for(i in 1..mebibytes*4){val path="web-assets/blob-000001-part-"+i.toString().padStart(6,'0')+".bin";parts.put(path);chunks[path]=ByteArray(256*1024).also{random.nextBytes(it)}}
            val blob=JSONObject().put("migrationBlob",1).put("parts",parts).put("size",mebibytes*1024*1024).put("mime","model/gltf-binary").put("name","synthetic.glb").put("lastModified",0)
            val web=JSONObject().put("version",1).put("localStorage",JSONObject().put("zeeho.dash","{\"theme\":\"dark\",\"themeV\":2}"))
                .put("databases",JSONObject().put("zeeho-vehicle-style",JSONArray().put(JSONObject().put("id","current").put("baseBlob",blob))).put("zeeho-wallmarket-uploads",JSONArray()))
            val archive=fullArchive(root,old,chunks,web=web)
            CouiFullMigration.plan(context,archive.inputStream()).use { p ->
                val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
                CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
                val retained=File(context.filesDir,"migration-retained/"+p.bundleId+"/web-assets")
                check(retained.listFiles()!!.sumOf{it.length()}==mebibytes*1024L*1024)
                check(retained.listFiles()!!.all{it.length()<=256*1024})
            }
        }
    }
    scenario("late preference failure rolls back already-written data and all typed preference values") {
        val context=Context(File(root,"late-pref-failure"));val storage=CouiAccountStorage(context)
        val local=account("local","uid-A");storage.save(snapshot(local));val before=files(context.filesDir)
        context.getSharedPreferences("zeeho_cast",0).edit().putStringSet("old_set",setOf("kept")).putLong("old_long",1234L).commit()
        val incoming=JSONObject().put("zeeho_cast",JSONObject().put("new_set",typed("set",JSONArray().put("fixture"))).put("new_long",typed("long",42)))
            .put("webnext_native",JSONObject().put("widget_dark",typed("boolean",true)))
        val archive=fullArchive(root,account("old","uid-B"),mapOf("app-log/journal.json" to "[]".toByteArray()),incoming)
        CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
            context.failPreferenceCommit("zeeho_cast")
            expectFailure { CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage) }
            check(files(context.filesDir)==before && storage.load()==snapshot(local))
            val restored=context.getSharedPreferences("zeeho_cast",0).all
            check(restored["old_set"]==setOf("kept") && restored["old_long"]==1234L && !restored.containsKey("new_set") && !restored.containsKey("new_long"))
            check(!context.getSharedPreferences("webnext_native",0).contains("widget_dark"))
        }
    }
    scenario("startup recovery restores interrupted additional files private vault and typed prefs then cannot replay") {
        val context=Context(File(root,"interrupt-recovery"));val storage=CouiAccountStorage(context);val local=account("local","uid-A");storage.save(snapshot(local))
        val accountFile=File(context.filesDir,"coui_accounts_v1.json");val before=accountFile.readBytes()
        val transaction=File(context.noBackupFilesDir,"coui-migration-transaction-v1").apply{mkdirs()}
        File(transaction,"before-0").writeBytes(before)
        val retained="migration-retained/"+"a".repeat(64)+"/web-assets/blob-000001-part-000001.bin"
        File(context.filesDir,retained).apply{parentFile.mkdirs();writeBytes(byteArrayOf(1,2,3))}
        val vault="inductive-"+"b".repeat(64)+".vault";File(context.noBackupFilesDir,vault).writeBytes(byteArrayOf(4,5,6))
        accountFile.writeText("partially-overwritten")
        context.getSharedPreferences("zeeho_cast",0).edit().putString("fixture","after").commit()
        val journal=JSONObject().put("version",1).put("files",JSONArray()
            .put(JSONObject().put("path","coui_accounts_v1.json").put("present",true).put("backup","before-0"))
            .put(JSONObject().put("path",retained).put("present",false).put("backup","before-1"))
            .put(JSONObject().put("path","private-vault/"+vault).put("present",false).put("backup","before-2")))
            .put("panel",JSONObject()).put("prefs",JSONObject().put("zeeho_cast",JSONObject().put("fixture",typed("string","before"))))
        File(transaction,"journal.json").writeText(journal.toString())
        CouiMigrationStore.recover(context)
        check(accountFile.readBytes().contentEquals(before) && !File(context.filesDir,retained).exists() && !File(context.noBackupFilesDir,vault).exists())
        check(context.getSharedPreferences("zeeho_cast",0).getString("fixture","")=="before")
        val later=snapshot(local.copy(name="later"));storage.save(later);CouiMigrationStore.recover(context);check(storage.load()==later)
    }
    scenario("source legacy charge and resealed key survive existing target collisions and repeated imports") {
        val context=Context(File(root,"retained-collisions"));val storage=CouiAccountStorage(context);val local=account("local","uid-A");val old=account("old","uid-A");storage.save(snapshot(local))
        val legacy=File(context.filesDir,"charge_log.json").apply{writeText("{\"local\":true}")}
        val vault=File(context.noBackupFilesDir,"inductive-"+"b".repeat(64)+".vault").apply{writeText("local-key")}
        val keys=JSONArray().put(JSONObject().put("ownerId",old.id).put("ownerUid",old.userid).put("vin","VIN_FIXTURE"))
        val archive=fullArchive(root,old,mapOf("charge_log.json" to "{\"source\":true}".toByteArray(),"inductive.json" to keys.toString().toByteArray()))
        repeat(2){CouiFullMigration.plan(context,archive.inputStream()).use{p->val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin);CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
            check(legacy.readText()=="{\"local\":true}" && vault.readText()=="local-key")
            check(File(context.filesDir,"migration-retained/"+p.bundleId+"/charge_log.json").readText()=="{\"source\":true}")
            check(File(context.noBackupFilesDir,"retained-"+p.bundleId+"-"+vault.name).readText()=="synthetic-resealed-vault")
        }}
    }
    scenario("single 12 MiB diagnostic entity streams through commit rollback and repeated import") {
        val context=Context(File(root,"large-native"));val storage=CouiAccountStorage(context);val old=account("old","uid-A")
        val bytes=ByteArray(12*1024*1024).also{java.util.Random(71).nextBytes(it)}
        val archive=fullArchive(root,old,mapOf("capture-diag.log" to bytes))
        CouiFullMigration.plan(context,archive.inputStream()).use{p->val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
            PanelStore.failNext=true;expectFailure{CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)}
            check(!File(context.filesDir,"migration-retained/"+p.bundleId+"/capture-diag.log").exists())
            repeat(2){CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)}
            val retained=File(context.filesDir,"migration-retained/"+p.bundleId+"/capture-diag.log")
            check(retained.length()==bytes.size.toLong() && FullMigrationArchive.sha(retained)==FullMigrationArchive.sha(bytes))
        }
    }
    scenario("startup removes only captured abandoned UUID stages and preserves newly created work and recovery journal") {
        val context=Context(File(root,"staging-cleanup"));val stale=File(context.cacheDir,"coui-migration-00000000-0000-4000-8000-000000000001").apply{mkdirs();File(this,"credential").writeText("synthetic")}
        val export=File(context.cacheDir,"full-export-web-00000000-0000-4000-8000-000000000002").apply{mkdirs();File(this,"blob").writeBytes(byteArrayOf(1))}
        val captures=FullMigrationArchive.staleStages(context.cacheDir)
        val active=File(context.cacheDir,"coui-migration-00000000-0000-4000-8000-000000000003").apply{mkdirs()}
        val journal=File(context.noBackupFilesDir,"coui-migration-transaction-v1").apply{mkdirs()}
        check(FullMigrationArchive.clearStages(captures) && !stale.exists() && !export.exists() && active.exists() && journal.exists())
        check(FullMigrationArchive.clearStages(captures))
    }
    scenario("source automation definitions remain inert even when target automation is already enabled") {
        val context=Context(File(root,"inert-automation"));val storage=CouiAccountStorage(context);val old=account("old","uid-A")
        context.getSharedPreferences("webnext_native",0).edit().putBoolean("auto_on",true).commit()
        val source=JSONObject().put("webnext_native",JSONObject().put("auto_tasks",typed("string","synthetic-source-task")).put("auto_time",typed("string","12:34")))
        val archive=fullArchive(root,old,prefs=source)
        CouiFullMigration.plan(context,archive.inputStream()).use{p->val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin);CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
            val prefs=context.getSharedPreferences("webnext_native",0);check(prefs.all["auto_on"]==true && !prefs.contains("auto_tasks") && !prefs.contains("auto_time"))
            check(File(context.filesDir,"migration-retained/"+p.bundleId+"/preferences.json").readText().contains("synthetic-source-task"))
        }
    }
    scenario("unowned picture follows exact baseId but stays sealed across rollback and repeated import") {
        val context=Context(File(root,"native-picture"));val storage=CouiAccountStorage(context);val old=account("old","uid-B")
        val local=account("local","uid-A");val key=CouiAccountRetention.scopeKey(local.id,local.userid,"VIN_FIXTURE")
        storage.save(snapshot(local).copy(proofs=listOf(CouiAccountRetention.verified(local,listOf("VIN_FIXTURE")))))
        val styles=context.getSharedPreferences("coui_vehicle_style",0)
        styles.edit().putString(key,"synthetic-existing-scoped-choice").commit()
        val scoped=File(context.filesDir,"vehicle-art/pic-"+key.removePrefix("scope:")+".bin").apply{parentFile.mkdirs();writeText("synthetic-existing-scoped-image")}
        val png=syntheticPng();val part="web-assets/blob-000001-part-000001.bin"
        val blob=JSONObject().put("migrationBlob",1).put("name","").put("lastModified",0).put("size",png.size).put("mime","image/png").put("parts",JSONArray().put(part))
        val rows=JSONArray().put(JSONObject().put("id","current").put("baseId","other-source").put("channel","pic").put("baseBlob",JSONObject(blob.toString()).put("parts",JSONArray().put("web-assets/blob-000002-part-000001.bin"))))
            .put(JSONObject().put("id","selected-source").put("channel","pic").put("blob",blob))
        val web=JSONObject().put("version",1).put("localStorage",JSONObject()).put("databases",JSONObject().put("zeeho-vehicle-style",rows)
            .put("zeeho-wallmarket-uploads",JSONArray().put(JSONObject().put("id","pending-fixture").put("state","pending"))))
        val choices=JSONObject().put("VIN_FIXTURE",JSONObject().put("channel","pic").put("kind","custom").put("customId","selected-source").put("customName","Fixture picture"))
            .put("VIN_MISSING",JSONObject().put("channel","pic").put("kind","custom").put("customId","missing-source"))
        val archive=fullArchive(root,old,mapOf(part to png,"web-assets/blob-000002-part-000001.bin" to png),web=web,panelValues=JSONObject().put("zeeho.vehicle.style.v1",JSONObject().put("vins",choices).toString()))
        CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            check(p.preview.materials==0 && p.preview.retainedUploads==1 && p.preview.retainedStyles==2)
            check(p.vehicleMaterials.files.getValue("VIN_FIXTURE").getValue("vehicle-art/pic-VIN_FIXTURE.bin").readBytes().contentEquals(png))
            val merged=CouiFullMigration.mergeSelection(p,CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin))
            context.failPreferenceCommit("coui_ui")
            expectFailure { CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage) }
            check(!File(context.filesDir,"vehicle-art/pic-VIN_FIXTURE.bin").exists() && !styles.contains("VIN_FIXTURE"))
            val report=CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
            check(report.materials==0 && report.retainedStyles==2 && report.retainedUploads==1)
            check(!File(context.filesDir,"vehicle-art/pic-VIN_FIXTURE.bin").exists())
            check(styles.all==mapOf(key to "synthetic-existing-scoped-choice") && scoped.readText()=="synthetic-existing-scoped-image")
            check(File(context.filesDir,"migration-retained/"+p.bundleId+"/"+part).readBytes().contentEquals(png))
            check(!CouiAccountRetention.vehicleAllowed(context,old.id,old.token,old.userid,"VIN_FIXTURE"))
            val before=files(context.filesDir);val privateBefore=files(context.noBackupFilesDir)
            CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
            check(before==files(context.filesDir) && privateBefore==files(context.noBackupFilesDir))
        }
    }
    scenario("unowned GLB validates baked colors and keeps original bytes sealed without native activation") {
        val context=Context(File(root,"native-glb"));val storage=CouiAccountStorage(context);val old=account("old","uid-A")
        val nodes=JSONArray().put(JSONObject().put("name","ZEEHO").put("children",JSONArray().put(1).put(2).put(3)))
            .put(JSONObject().put("mesh",0)).put(JSONObject().put("mesh",1)).put(JSONObject().put("mesh",2)).put(JSONObject().put("name","C-Plug"))
        val materials=JSONArray();val meshes=JSONArray()
        for((i,name) in listOf("A-Paint","A-Metal-H-Black","A-ABS").withIndex()) {
            materials.put(JSONObject().put("name",name).put("pbrMetallicRoughness",JSONObject().put("baseColorFactor",JSONArray().put(.2).put(.2).put(.2).put(.5))))
            meshes.put(JSONObject().put("primitives",JSONArray().put(JSONObject().put("material",i))))
        }
        val json=JSONObject().put("asset",JSONObject().put("version","2.0")).put("scene",0)
            .put("scenes",JSONArray().put(JSONObject().put("nodes",JSONArray().put(0).put(4)))).put("nodes",nodes).put("meshes",meshes).put("materials",materials)
        val encoded=json.toString().toByteArray();val padded=(encoded.size+3) and -4
        val buffer=java.nio.ByteBuffer.allocate(32+padded).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0x46546c67).putInt(2).putInt(buffer.capacity()).putInt(padded).putInt(0x4e4f534a).put(encoded)
        while(buffer.position()<20+padded)buffer.put(32.toByte())
        buffer.putInt(4).putInt(0x004e4942).put(byteArrayOf(1,2,3,4));val glb=buffer.array()
        val part="web-assets/blob-000001-part-000001.bin";val blob=JSONObject().put("migrationBlob",1).put("name","").put("lastModified",0).put("size",glb.size).put("mime","model/gltf-binary").put("parts",JSONArray().put(part))
        val rows=JSONArray().put(JSONObject().put("id","current").put("baseId","selected-model").put("channel","pic3d").put("baseBlob",blob))
        val web=JSONObject().put("version",1).put("localStorage",JSONObject()).put("databases",JSONObject().put("zeeho-vehicle-style",rows).put("zeeho-wallmarket-uploads",JSONArray()))
        val choice=JSONObject().put("channel","pic3d").put("kind","custom").put("customId","selected-model").put("colors",JSONObject().put("paint","#ff0000"))
        val archive=fullArchive(root,old,mapOf(part to glb),web=web,panelValues=JSONObject().put("zeeho.vehicle.style.v1",JSONObject().put("vins",JSONObject().put("VIN_FIXTURE",choice)).toString()))
        CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            check(p.preview.materials==0 && p.preview.retainedStyles==1)
            val merged=CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin)
            val report=CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
            check(report.materials==0 && report.retainedStyles==1)
            check(!File(context.filesDir,"vehicle-art/3d-VIN_FIXTURE.bin").exists() && !context.getSharedPreferences("coui_vehicle_style",0).contains("VIN_FIXTURE"))
            check(File(context.filesDir,"migration-retained/"+p.bundleId+"/"+part).readBytes().contentEquals(glb))
            val result=p.vehicleMaterials.files.getValue("VIN_FIXTURE").getValue("vehicle-art/3d-VIN_FIXTURE.bin").readBytes();val b=java.nio.ByteBuffer.wrap(result).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val length=b.getInt(12);val model=JSONObject(String(result,20,length));val rgba=model.getJSONArray("materials").getJSONObject(0).getJSONObject("pbrMetallicRoughness").getJSONArray("baseColorFactor")
            check((rgba.opt(0) as Number).toDouble()==1.0 && (rgba.opt(1) as Number).toDouble()==0.0 && (rgba.opt(3) as Number).toDouble()==.5)
            check(model.getJSONArray("scenes").getJSONObject(0).getJSONArray("nodes").length()==1)
            check(result.copyOfRange(result.size-4,result.size).contentEquals(byteArrayOf(1,2,3,4)))
        }
    }
    scenario("aggregate import maps VIN membership and owner without borrowing active credentials") {
        val context=Context(File(root,"aggregate-memberships"));val storage=CouiAccountStorage(context);val old=account("old","uid-A")
        val rows=JSONArray().put(JSONObject().put("id","old").put("uid","uid-A").put("token",old.token).put("vehicles",JSONArray().put(JSONObject().put("vin","VIN_FIXTURE").put("name","Shared").put("shared",true))))
            .put(JSONObject().put("id","owner").put("uid","uid-B").put("token","synthetic-owner-token").put("vehicles",JSONArray().put(JSONObject().put("vin","VIN_FIXTURE").put("name","Owner").put("shared",false))))
        val pool=JSONObject().put("v",1).put("active","old").put("mode","aggregate").put("aggregateVin","VIN_FIXTURE").put("accounts",rows)
        val archive=fullArchive(root,old,panelValues=JSONObject().put(AccountPool.KEY,pool.toString()))
        CouiFullMigration.plan(context,archive.inputStream()).use { p ->
            val merged=CouiFullMigration.mergeSelection(p,CouiAccountStorage.mergeMigration(storage.load(),p.accounts,p.active,p.selectedVin))
            check(merged.snapshot.vehicles?.size==2 && merged.snapshot.activeId==merged.ids["old"] && merged.snapshot.selectedVehicleAccountId==merged.ids["owner"])
            CouiMigrationStore.apply(context,p,merged.snapshot,merged.ids,storage)
            val saved=storage.load();check(saved.vehicles?.size==2 && saved.selectedVehicleAccountId==merged.ids["owner"])
        }
    }
    scenario("legacy session fallback never pairs a web token with an unrelated native UID") {
        check(AccountBackupCodec.legacySession(null,"synthetic-native","uid-A").userid=="uid-A")
        check(AccountBackupCodec.legacySession("{\"token\":\"synthetic-web\",\"profileUid\":\"uid-B\"}","synthetic-native","uid-A").userid=="uid-B")
        check(AccountBackupCodec.legacySession("{\"token\":\"synthetic-native\"}","synthetic-native","uid-A").userid=="uid-A")
        expectFailure { AccountBackupCodec.legacySession("{\"token\":\"synthetic-web\"}","synthetic-native","uid-A") }
        expectFailure { AccountBackupCodec.legacySession("{\"token\":\"synthetic-native\",\"uid\":\"uid-B\"}","synthetic-native","uid-A") }
    }
    println("Migration contracts passed: " + count)
}
