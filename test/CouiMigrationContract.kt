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
    println("Migration contracts passed: " + count)
}
