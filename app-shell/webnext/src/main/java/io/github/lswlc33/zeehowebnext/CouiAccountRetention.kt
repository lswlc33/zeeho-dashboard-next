package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Private, credential-free retention. No expiry job: explicit category clearing is the only eraser. */
internal object CouiAccountRetention {
    const val MIN_RETAIN_MS = 30L * 24 * 60 * 60 * 1000
    private const val DIR = "coui-account-retention-v1"
    private val snapshots = ConcurrentHashMap<String, CouiAccountStorage.Snapshot>()
    private val removing = ConcurrentHashMap.newKeySet<String>()
    private val recovering = ConcurrentHashMap.newKeySet<String>()
    fun beginRemoval(context: Context, id: String) { MonitorIdentity.barrier(context) { removing.add(cacheKey(context) + "|" + id); MonitorIdentity.removing(context, id) } }
    fun endRemoval(context: Context, id: String) { removing.remove(cacheKey(context) + "|" + id) }
    data class Proof(val id: String, val uidDigest: String, val credentialDigest: String, val vins: List<String>,
        val historyVins: List<String> = vins)
    data class Retired(val id: String, val uidDigest: String, val removedAt: Long, val protectUntil: Long,
        val archiveId: String, val vehicleKeys: List<String>)

    fun uidDigest(uid: String): String = digest("coui-retained-uid-v1\u0000" + uid)
    private fun credentialDigest(token: String) = digest("coui-active-proof-v1\u0000" + token)
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun root(context: Context) = File(context.filesDir, DIR)
    private fun cacheKey(context: Context) = context.filesDir.absolutePath
    fun publish(context: Context, snapshot: CouiAccountStorage.Snapshot) {
        val rejected = AndroidKmpNativeAuth.rejectedAccountIds(context, snapshot)
        MonitorIdentity.barrier(context) {
            AndroidKmpNativeAuth.publish(context, rejected)
            snapshots[cacheKey(context)] = snapshot
            MonitorIdentity.published(context, snapshot)
        }
    }
    fun monitorSnapshot(context: Context) = snapshot(context)
    fun invalidate(context: Context) { snapshots.remove(cacheKey(context)) }
    fun beginRecovery(context: Context) { MonitorIdentity.barrier(context) { recovering.add(cacheKey(context)); invalidate(context) } }
    fun completeRecovery(context: Context) {
        val key = cacheKey(context)
        if (!recovering.contains(key)) return
        CouiAccountStorage(context).load() // 验证并重新发布真正恢复的 canonical；失败则保持关闭。
        recovering.remove(key)
    }
    private fun snapshot(context: Context): CouiAccountStorage.Snapshot? {
        val key = cacheKey(context)
        if (recovering.contains(key)) return null
        val saved = snapshots[key] ?: runCatching { CouiAccountStorage(context).load() }.getOrNull()
        return saved.takeUnless { recovering.contains(key) }
    }
    fun verified(account: CouiAccount, vins: List<String>) = Proof(account.id, uidDigest(account.userid),
        credentialDigest(account.token), vins.distinct().sorted())
    /** Historical ownership is retention evidence only; current vins always come from the latest verified list. */
    fun mergeHistory(previous: CouiAccountStorage.Snapshot, proof: Proof): Proof {
        val historical = previous.proofs.filter { it.id == proof.id && it.uidDigest == proof.uidDigest }.flatMap { it.historyVins }
        return proof.copy(historyVins = (historical + proof.historyVins + proof.vins).distinct().sorted())
    }
    fun matches(proof: Proof, account: CouiAccount) = proof.id == account.id && proof.uidDigest == uidDigest(account.userid) &&
        proof.credentialDigest == credentialDigest(account.token)
    fun hasProof(context: Context, account: CouiAccount) = snapshot(context)?.proofs?.any { matches(it, account) } == true
    fun restoredId(snapshot: CouiAccountStorage.Snapshot, uid: String): String? = snapshot.retired
        .filter { it.uidDigest == uidDigest(uid) }.maxByOrNull { it.removedAt }?.id
    fun scopeKey(id: String, uid: String, vin: String): String = "scope:" + digest(JSONArray().put(id).put(uidDigest(uid)).put(vin).toString())

    /** NativeStore also consults this after a durable removal, before any stale projection can be used. */
    @JvmStatic fun accountAllowed(context: Context, id: String, token: String, uid: String): Boolean {
        if (removing.contains(cacheKey(context) + "|" + id)) return false
        val saved = snapshot(context) ?: return false // unknown canonical authority cannot authorize a request
        return AndroidKmpNativeAuth.allowed(context, id) && saved.accounts.any { it.id == id && it.token == token && it.userid == uid }
    }
    @JvmStatic fun vehicleAllowed(context: Context, id: String, token: String, uid: String, vin: String): Boolean {
        val saved = snapshot(context) ?: return false
        if (removing.contains(cacheKey(context) + "|" + id)) return false
        if (!AndroidKmpNativeAuth.allowed(context, id)) return false
        val account = saved.accounts.firstOrNull { it.id == id && it.token == token && it.userid == uid } ?: return false
        return saved.proofs.any { matches(it, account) && vin in it.vins }
    }
    @JvmStatic fun vehicleKey(context: Context, vin: String): String? {
        val session = NativeStore.vehicleSession(context, vin) ?: return null
        val saved = snapshot(context) ?: return null
        val account = saved.accounts.firstOrNull { it.id == session.vehicleAccountId && it.token == session.vehicleToken &&
            it.userid == session.vehicleUid } ?: return null
        if (removing.contains(cacheKey(context) + "|" + account.id)) return null
        val proof = saved.proofs.firstOrNull { matches(it, account) && vin in it.vins } ?: return null
        return scopeKey(proof.id, account.userid, vin)
    }
    @JvmStatic fun vehicleKey(context: Context, ownerId: String, token: String, uid: String, vin: String): String? =
        if (vehicleAllowed(context, ownerId, token, uid, vin)) scopeKey(ownerId, uid, vin) else null

    @JvmStatic fun recentKey(context: Context, vin: String): String = vehicleKey(context, vin).orEmpty()
    fun proofJson(proof: Proof) = JSONObject().put("id",proof.id).put("uidDigest",proof.uidDigest)
        .put("credentialDigest",proof.credentialDigest).put("vins",JSONArray(proof.vins)).put("historyVins",JSONArray(proof.historyVins))
    fun retiredJson(row: Retired) = JSONObject().put("id",row.id).put("uidDigest",row.uidDigest).put("removedAt",row.removedAt)
        .put("protectUntil",row.protectUntil).put("archiveId",row.archiveId).put("vehicleKeys",JSONArray(row.vehicleKeys))
    private fun strings(row: JSONObject, key: String): List<String> {
        val values=row.getJSONArray(key);require(values.length()<=1000) { "RETENTION_FIELDS" }
        return (0 until values.length()).map { values.getString(it) }.also { require(it.distinct().size==it.size) { "RETENTION_FIELDS" } }
    }
    fun decodeProof(row: JSONObject): Proof {
        require(row.length()==if(row.has("historyVins")) 5 else 4) { "RETENTION_FIELDS" }
        val vins = strings(row,"vins")
        return Proof(row.getString("id"),row.getString("uidDigest"),row.getString("credentialDigest"),vins,
            if(row.has("historyVins")) strings(row,"historyVins") else vins).also {
            require(it.id.matches(Regex("[A-Za-z0-9_-]{1,80}")) && it.uidDigest.matches(Regex("[0-9a-f]{64}")) &&
                it.credentialDigest.matches(Regex("[0-9a-f]{64}")) && it.historyVins.containsAll(it.vins) &&
                it.historyVins.all { vin -> vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) }) { "RETENTION_PROOF" }
        }
    }
    fun decodeRetired(row: JSONObject): Retired {
        require(row.length()==6) { "RETENTION_FIELDS" }
        return Retired(row.getString("id"),row.getString("uidDigest"),row.getLong("removedAt"),row.getLong("protectUntil"),
            row.getString("archiveId"),strings(row,"vehicleKeys")).also {
            require(it.id.matches(Regex("[A-Za-z0-9_-]{1,80}")) && it.uidDigest.matches(Regex("[0-9a-f]{64}")) &&
                it.archiveId.matches(Regex("[0-9a-f]{32}")) && it.removedAt>0 && it.removedAt<=Long.MAX_VALUE-MIN_RETAIN_MS &&
                it.protectUntil>=it.removedAt+MIN_RETAIN_MS && it.vehicleKeys.all { key -> key.matches(Regex("scope:[0-9a-f]{64}")) }) { "RETENTION_RECORD" }
        }
    }

    /** Caller drains history writers before entering their migration locks. Copies never mutate the originals. */
    fun freeze(context: Context, account: CouiAccount, vins: List<String>, now: Long = System.currentTimeMillis()): Retired {
        require(now>0 && now<=Long.MAX_VALUE-MIN_RETAIN_MS) { "RETENTION_CLOCK" }
        val saved=snapshot(context) ?: error("RETENTION_AUTHORITY")
        val ownedVins=(vins + saved.proofs.filter { matches(it,account) }.flatMap { it.historyVins }).distinct()
        val keys=ownedVins.map { scopeKey(account.id,account.userid,it) }
        val archiveId=UUID.randomUUID().toString().replace("-","")
        val folder=File(root(context),archiveId);check(folder.mkdirs()) { "RETENTION_ARCHIVE" }
        val files=JSONArray();var index=0
        fun copy(source: File, category: String, key: String) {
            if(!source.exists()) return
            check(source.isFile && !Files.isSymbolicLink(source.toPath())) { "RETENTION_SOURCE" }
            val target=File(folder,"part-"+(index++)+".bin")
            source.inputStream().use { input -> FileOutputStream(target).use { out -> input.copyTo(out);out.flush();out.fd.sync() } }
            check(source.length()==target.length() && fileDigest(source)==fileDigest(target)) { "RETENTION_ARCHIVE" }
            files.put(JSONObject().put("file",target.name).put("category",category).put("key",key).put("sha256",fileDigest(target)))
        }
        try {
            for((i,vin) in ownedVins.withIndex()) {
                val key=keys[i]
                copy(File(context.filesDir,"battery/hist-"+digest(key).take(16)+".bin"),"batteryHistory",key)
                // Legacy VIN-only bytes have no principal evidence. Preserve but never unseal them.
                copy(File(context.filesDir,"battery/hist-"+digest(vin).take(16)+".bin"),"batteryHistory","")
            }
            File(context.filesDir,"charge-history").listFiles()?.filter { it.name.matches(Regex("charge-[0-9a-f]{64}\\.json")) }?.forEach { source ->
                val ledger=JSONObject(source.readText())
                if(ledger.optString("ownerId")==account.id && ledger.optString("ownerUid")==account.userid) {
                    val vin=ledger.getString("vin");copy(source,"chargeHistory",scopeKey(account.id,account.userid,vin))
                }
            }
            val poolState=PanelStore.readState(context,AccountPool.KEY);check(poolState.available) { "RETENTION_SOURCE_UNAVAILABLE" }
            val pool=poolState.value?.let { raw -> JSONObject(raw).also { check(it.optDouble("v")==1.0 && it.optJSONArray("accounts")!=null) { "RETENTION_SOURCE_UNAVAILABLE" } }.getJSONArray("accounts") } ?: JSONArray()
            val preferences=JSONObject()
            for(i in 0 until pool.length()) { val row=pool.getJSONObject(i)
                if(row.optString("id")==account.id) {
                    if(row.opt("noSign") is Boolean) preferences.put("noSign",row.opt("noSign"))
                    if(row.opt("addedAt") is Number) preferences.put("addedAt",row.opt("addedAt"))
                }
            }
            atomic(File(folder,"account-preferences.json"),preferences.toString())
            val telemetryState=PanelStore.readState(context,"zeeho.coui.battery.telemetry.v1");check(telemetryState.available) { "RETENTION_SOURCE_UNAVAILABLE" }
            val telemetry=JSONObject(telemetryState.value ?: "{}")
            val rows=JSONObject();val iterator=telemetry.keys()
            while(iterator.hasNext()) { val key=iterator.next();val scope=runCatching { JSONArray(key) }.getOrNull()
                if(key in keys || scope?.opt(0)==account.id || scope?.opt(1)==account.id) rows.put(key,telemetry.opt(key)) }
            atomic(File(folder,"telemetry.json"),rows.toString())
            atomic(File(folder,"manifest.json"),JSONObject().put("version",1).put("files",files).toString())
            return Retired(account.id,uidDigest(account.userid),now,now+MIN_RETAIN_MS,archiveId,keys)
        } catch(failure: Exception) { folder.deleteRecursively();throw IllegalStateException("RETENTION_ARCHIVE_FAILED",failure) }
    }
    private fun fileDigest(file: File): String {
        val hash=MessageDigest.getInstance("SHA-256");file.inputStream().use { input -> val buffer=ByteArray(65536)
            while(true) { val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n) } }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun atomic(file: File, value: String) {
        check(file.parentFile?.isDirectory==true || file.parentFile?.mkdirs()==true) { "RETENTION_DIRECTORY" }
        val temporary=File(file.parentFile,file.name+".new-"+UUID.randomUUID())
        try {
            FileOutputStream(temporary).use { out -> out.write(value.toByteArray(StandardCharsets.UTF_8));out.flush();out.fd.sync() }
            Files.move(temporary.toPath(),file.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { if(temporary.exists())temporary.delete() }
    }
    private fun cleared(context: Context, archiveId: String, category: String) = File(root(context),"cleared/"+archiveId+"-"+category).exists()
    @JvmStatic fun frozenFiles(context: Context, key: String, category: String): Array<File> {
        val saved=snapshot(context) ?: return emptyArray();val out=ArrayList<File>()
        val authorized=saved.accounts.firstOrNull { account -> saved.proofs.any { proof -> matches(proof,account) &&
            proof.vins.any { vin -> scopeKey(account.id,account.userid,vin)==key && vehicleKey(context,vin)==key } } } ?: return emptyArray()
        for(row in saved.retired) {
            if(row.id!=authorized.id || row.uidDigest!=uidDigest(authorized.userid))continue
            if(cleared(context,row.archiveId,category) || cleared(context,row.archiveId,category+"-"+digest(key)))continue
            val folder=File(root(context),row.archiveId);val manifest=File(folder,"manifest.json")
            check(manifest.isFile && !Files.isSymbolicLink(manifest.toPath())) { "RETENTION_ARCHIVE_DAMAGED" }
            val files=JSONObject(manifest.readText()).getJSONArray("files")
            for(i in 0 until files.length()) { val entry=files.getJSONObject(i)
                if(entry.getString("category")!=category || entry.getString("key")!=key || key.isEmpty())continue
                val name=entry.getString("file");check(name.matches(Regex("part-[0-9]+\\.bin"))) { "RETENTION_MANIFEST" }
                val file=File(folder,name);check(file.isFile && !Files.isSymbolicLink(file.toPath()) && fileDigest(file)==entry.getString("sha256")) { "RETENTION_ARCHIVE_DAMAGED" }
                out+=file
            }
        }
        return out.toTypedArray()
    }
    fun frozenTelemetry(context: Context, key: String): JSONArray {
        val result=JSONArray();val saved=snapshot(context) ?: return result
        val scope=runCatching { JSONArray(key) }.getOrNull() ?: return result
        if(scope.length()!=3)return result
        val viewer=scope.getString(0);val owner=scope.getString(1);val vin=scope.getString(2)
        val session=NativeStore.vehicleSession(context,vin) ?: return result
        if(session.accountId!=viewer || session.vehicleAccountId!=owner ||
            !accountAllowed(context,viewer,session.token,session.uid) ||
            !vehicleAllowed(context,owner,session.vehicleToken,session.vehicleUid,vin))return result
        for(row in saved.retired) {
            if(row.id!=viewer && row.id!=owner)continue
            val principal=saved.accounts.firstOrNull { it.id==row.id && uidDigest(it.userid)==row.uidDigest } ?: continue
            if(!hasProof(context,principal) || cleared(context,row.archiveId,"batteryHistory") ||
                cleared(context,row.archiveId,"batteryHistory-"+digest(scopeKey(owner,session.vehicleUid,vin))))continue
            val folder=File(root(context),row.archiveId);val manifest=File(folder,"manifest.json")
            val file=File(folder,"telemetry.json")
            check(manifest.isFile && !Files.isSymbolicLink(manifest.toPath()) &&
                file.isFile && !Files.isSymbolicLink(file.toPath())) { "RETENTION_ARCHIVE_DAMAGED" }
            val archived=JSONObject(file.readText())
            val points=archived.optJSONArray(key) ?: archived.optJSONArray(scopeKey(owner,session.vehicleUid,vin)) ?: continue
            for(i in 0 until points.length())result.put(points.opt(i))
        }
        return result
    }
    fun accountPreferences(context: Context, id: String): JSONObject {
        val saved=snapshot(context) ?: return JSONObject()
        val account=saved.accounts.firstOrNull { it.id==id } ?: return JSONObject()
        if(!hasProof(context,account))return JSONObject()
        val row=saved.retired.filter { it.id==id && it.uidDigest==uidDigest(account.userid) }.maxByOrNull { it.removedAt } ?: return JSONObject()
        val file=File(root(context),row.archiveId+"/account-preferences.json")
        val raw=if(file.isFile) JSONObject(file.readText()) else JSONObject();val out=JSONObject()
        if(raw.opt("noSign") is Boolean)out.put("noSign",raw.opt("noSign"))
        if(raw.opt("addedAt") is Number && raw.optLong("addedAt")>=0)out.put("addedAt",raw.optLong("addedAt"))
        return out
    }
    private fun erase(context: Context, archiveId: String, category: String, key: String? = null) {
        val folder=File(root(context),archiveId);val manifest=File(folder,"manifest.json")
        if(!manifest.isFile)return
        val files=JSONObject(manifest.readText()).getJSONArray("files")
        for(i in 0 until files.length()) { val entry=files.getJSONObject(i)
            if(entry.getString("category")!=category || key!=null && entry.getString("key")!=key)continue
            val name=entry.getString("file");check(name.matches(Regex("part-[0-9]+\\.bin"))) { "RETENTION_MANIFEST" }
            val target=File(folder,name);check(!target.exists() || target.delete()) { "RETENTION_CLEAR_FAILED" }
        }
        if(category=="batteryHistory") {
            val telemetry=File(folder,"telemetry.json")
            if(key==null) check(!telemetry.exists() || telemetry.delete()) { "RETENTION_CLEAR_FAILED" }
            else if(telemetry.isFile) {
                val rows=JSONObject(telemetry.readText());val remove=mutableListOf<String>()
                val accounts=snapshot(context)?.accounts.orEmpty()
                rows.keys().forEach { candidate ->
                    val scope=runCatching { JSONArray(candidate) }.getOrNull()
                    val owner=if(scope?.length()==3) accounts.firstOrNull { it.id==scope.opt(1)?.toString() } else null
                    if(candidate==key || owner!=null && scopeKey(owner.id,owner.userid,scope!!.opt(2)?.toString().orEmpty())==key)remove+=candidate
                }
                remove.forEach { rows.remove(it) };atomic(telemetry,rows.toString())
            }
        }
    }
    @JvmStatic fun clearScope(context: Context, key: String, category: String) {
        require(category in setOf("batteryHistory","chargeHistory","chargeEstimate"))
        val saved=snapshot(context) ?: error("RETENTION_AUTHORITY")
        for(row in saved.retired) {
            atomic(File(root(context),"cleared/"+row.archiveId+"-"+category+"-"+digest(key)),"cleared")
            erase(context,row.archiveId,category,key)
        }
    }
    /** Tombstones precede erasure. A crash or a failed erase can never make an archive visible again. */
    @JvmStatic fun clearCategory(context: Context, category: String) {
        require(category in setOf("batteryHistory","chargeHistory","chargeEstimate")) { "RETENTION_CATEGORY" }
        val saved=snapshot(context) ?: error("RETENTION_AUTHORITY")
        for(row in saved.retired) {
            atomic(File(root(context),"cleared/"+row.archiveId+"-"+category),"cleared")
            erase(context,row.archiveId,category)
        }
    }
}
