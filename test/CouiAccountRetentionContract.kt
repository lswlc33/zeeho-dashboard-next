package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

// All identities, tokens and vehicles below are synthetic; Transport never opens a socket.
private val first = CouiAccount("retained_fixture_id", "fixture_token_before", "fixture_uid_a")
private const val replacement = "fixture_token_after"
private const val outsider = "fixture_token_other"
private fun requireSafe(value: Boolean, label: String) { check(value) { label } }
@Suppress("UNCHECKED_CAST")
private fun flow(repo: CouiRepository) = CouiRepository::class.java.getDeclaredField("mutableState")
    .apply { isAccessible = true }.get(repo) as MutableStateFlow<CouiState>
private class Offline : CouiTransport {
    var uid = first.userid
    var listed = true
    var vin = "VIN_RETENTION_SYNTHETIC"
    override suspend fun execute(request: CouiApi.Request): CouiReply = when(request.endpoint.id) {
        "account_uid_like", "account_uid_favorite", "account_uid_activity" -> CouiReply(ok=true,
            data=JSONObject().put("ps0004_01_004_VO",JSONObject().put("id",uid)))
        "user_info" -> CouiReply(ok=true,data=JSONObject().put("data",JSONObject().put("userInfo",
            JSONObject().put("userId",uid).put("nickName","Synthetic"))))
        "vehicle_list" -> CouiReply(ok=true,data=JSONArray().also {
            if(listed) it.put(JSONObject().put("vinNo",vin).put("vehicleName","Synthetic"))
        })
        else -> CouiReply(ok=true,data=JSONObject())
    }
}
private class Fixture(root: File, label: String) {
    val context=Context(File(root,label)); val storage=CouiAccountStorage(context); val api=Offline()
    val repo=CouiRepository(context,api)
    init {
        storage.save(CouiAccountStorage.Snapshot(listOf(first),first.id,"",vehicles=emptyList()))
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible=true }.setBoolean(repo,true)
        flow(repo).value=CouiState(accounts=listOf(first),currentAccountId=first.id)
    }
    fun raw()=File(context.filesDir,"coui_accounts_v1.json").readText()
}
fun main(args:Array<String>)=runBlocking {
    val root=File(args.single()).apply { mkdirs() }; var cases=0
    suspend fun scenario(label:String, block:suspend ()->Unit) { withTimeout(10_000) { block() };cases++;println("PASS "+label) }
    scenario("removal revokes credentials and persists only a credential-free retired record") {
        val f=Fixture(root,"revoke");f.repo.removeAccount(first.id)
        requireSafe(f.repo.state.value.accounts.isEmpty(),"removed account remains active")
        requireSafe(f.storage.load().accounts.isEmpty(),"removed account remains on disk")
        val raw=f.raw();val doc=JSONObject(raw);val retired=doc.getJSONArray("retired")
        requireSafe(retired.length()==1,"retired identity missing")
        requireSafe(!raw.contains(first.token)&&!raw.contains(first.userid),"retired metadata leaks credentials or raw UID")
        val row=retired.getJSONObject(0)
        requireSafe(row.getLong("protectUntil")-row.getLong("removedAt")>=30L*24*60*60*1000,"retention starts before removal")
        requireSafe(NativeStore.session(f.context).optString("token").isEmpty(),"native credential remains")
        requireSafe(!PanelStore.get(f.context,AccountPool.KEY).orEmpty().contains(first.token),"pool credential remains")
        val restarted=CouiRepository(f.context,f.api);restarted.initialize()
        requireSafe(restarted.state.value.accounts.isEmpty(),"retired archive auto logs in")
    }
    scenario("verified same UID with a new token reuses the original local identity") {
        val f=Fixture(root,"same");f.repo.removeAccount(first.id);f.repo.addToken(replacement)
        requireSafe(f.repo.state.value.accounts.single().id==first.id,"verified re-add changes local identity")
        requireSafe(f.repo.state.value.accounts.single().token==replacement,"replacement token not saved")
        requireSafe(!f.raw().contains(first.token),"old token resurrected")
    }
    scenario("different verified UID sharing a VIN never receives a retired local identity") {
        val f=Fixture(root,"other");f.repo.removeAccount(first.id);f.api.uid="fixture_uid_b";f.repo.addToken(outsider)
        requireSafe(f.repo.state.value.accounts.single().id!=first.id,"different UID reused retired ID")
        requireSafe(JSONObject(f.raw()).getJSONArray("retired").length()==1,"different UID consumed retired metadata")
    }
    scenario("forged backup UID cannot restore a retired identity") {
        val f=Fixture(root,"forged");f.repo.removeAccount(first.id);f.api.uid="fixture_uid_b"
        val backup=JSONArray().put(JSONObject().put("token",outsider).put("userid",first.userid)).toString()
        requireSafe(runCatching { f.repo.importAccounts(backup) }.isFailure,"forged UID backup accepted")
        requireSafe(f.storage.load().accounts.isEmpty(),"failed backup persisted active identity")
        requireSafe(JSONObject(f.raw()).getJSONArray("retired").length()==1,"failed backup consumed retention")
    }
    scenario("local migration cannot claim a retired UID or reserved stable ID") {
        val f=Fixture(root,"migration");f.repo.removeAccount(first.id)
        val before=f.storage.load()
        requireSafe(runCatching { CouiAccountStorage.mergeMigration(before,listOf(first),first.id,"") }.isFailure,
            "unverified migration unlocked retired identity")
        val spoof=first.copy(userid="fixture_uid_b")
        requireSafe(runCatching { CouiAccountStorage.mergeMigration(before,listOf(spoof),spoof.id,"") }.isFailure,
            "unverified migration claimed retired local ID")
    }
    scenario("frozen owned bytes survive source eviction while legacy VIN-only data stays sealed") {
        val f=Fixture(root,"archives");f.repo.addToken(first.token)
        val vin="VIN_RETENTION_SYNTHETIC";val key=CouiAccountRetention.vehicleKey(f.context,vin)!!
        fun sha(v:String)=java.security.MessageDigest.getInstance("SHA-256").digest(v.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
        val owned=File(f.context.filesDir,"battery/hist-"+sha(key).take(16)+".bin").apply { parentFile.mkdirs();writeText("SYNTHETIC_OWNED_BATTERY") }
        val legacy=File(f.context.filesDir,"battery/hist-"+sha(vin).take(16)+".bin").apply { writeText("SYNTHETIC_AMBIGUOUS_LEGACY") }
        val charge=File(f.context.filesDir,"charge-history/charge-"+sha(JSONArray().put(first.id).put(first.userid).put(vin).toString())+".json")
        charge.parentFile.mkdirs();charge.writeText(JSONObject().put("ownerId",first.id).put("ownerUid",first.userid).put("vin",vin).put("at",System.currentTimeMillis()-40L*86400000).toString())
        PanelStore.put(f.context,AccountPool.KEY,JSONObject().put("v",1).put("accounts",JSONArray().put(JSONObject().put("id",first.id).put("noSign",true).put("addedAt",1234))).toString())
        f.repo.removeAccount(first.id)
        requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").isEmpty(),"signed-out archive is readable")
        owned.delete();charge.delete();legacy.delete()
        f.repo.addToken(replacement)
        requireSafe(CouiAccountRetention.vehicleKey(f.context,vin)==key,"verified owner scope changed")
        val files=CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory")
        requireSafe(files.size==1 && files.single().readText()=="SYNTHETIC_OWNED_BATTERY","eviction removed owned frozen bytes or exposed legacy")
        requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"chargeHistory").size==1,"charge frozen copy missing")
        val retained=f.storage.load().retired.single();requireSafe(retained.protectUntil>=retained.removedAt+CouiAccountRetention.MIN_RETAIN_MS,"removedAt boundary violated")
        requireSafe(CouiAccountRetention.accountPreferences(f.context,first.id).optBoolean("noSign"),"task opt-out was lost")
        requireSafe(!File(f.context.filesDir,"coui-account-retention-v1/"+retained.archiveId+"/account-preferences.json").readText().contains(first.token),"preferences archive contains credentials")
        f.repo.removeAccount(first.id);f.api.uid="fixture_uid_b";f.repo.addToken(outsider)
        requireSafe(CouiAccountRetention.vehicleKey(f.context,vin)!=key,"different UID shares owned scope")
        requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").isEmpty(),"different UID read old owner's frozen bytes")
    }
    scenario("same UID without current server vehicle association cannot unseal VIN data") {
        val f=Fixture(root,"no-vehicle");f.repo.addToken(first.token)
        val vin="VIN_RETENTION_SYNTHETIC";val key=CouiAccountRetention.vehicleKey(f.context,vin)!!
        f.repo.removeAccount(first.id);f.api.listed=false;f.repo.addToken(replacement)
        requireSafe(f.repo.state.value.accounts.single().id==first.id,"same UID identity not restored")
        requireSafe(CouiAccountRetention.vehicleKey(f.context,vin)==null,"missing server association unsealed VIN")
        requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").isEmpty(),"unassociated account read archive")
    }
    scenario("archive preparation failure leaves account and canonical credentials intact") {
        val f=Fixture(root,"archive-fails");File(f.context.filesDir,"coui-account-retention-v1").writeText("SYNTHETIC_BLOCKER")
        requireSafe(runCatching { f.repo.removeAccount(first.id) }.isFailure,"archive failure reported deletion success")
        requireSafe(f.storage.load().accounts.single().token==first.token,"archive failure removed credentials")
        requireSafe(f.repo.state.value.accounts.single().id==first.id,"archive failure removed UI account")
    }
    scenario("unavailable local settings cannot silently discard retained user preferences") {
        val f=Fixture(root,"preferences-unavailable");PanelStore.setAvailable(f.context,false)
        requireSafe(runCatching { f.repo.removeAccount(first.id) }.isFailure,"unavailable source reported success")
        PanelStore.setAvailable(f.context,true);requireSafe(f.storage.load().accounts.single().id==first.id,"unavailable source removed account")
    }
    scenario("explicit category clear removes frozen bytes and survives restart without resurrection") {
        val f=Fixture(root,"clear");f.repo.addToken(first.token)
        val vin="VIN_RETENTION_SYNTHETIC";val key=CouiAccountRetention.vehicleKey(f.context,vin)!!
        val sha=java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
        File(f.context.filesDir,"battery/hist-"+sha.take(16)+".bin").apply { parentFile.mkdirs();writeText("SYNTHETIC_CLEAR_ME") }
        f.repo.removeAccount(first.id);f.repo.addToken(replacement)
        val archived=CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").single();requireSafe(archived.isFile,"archive missing before clear")
        CouiAccountRetention.clearCategory(f.context,"batteryHistory")
        requireSafe(!archived.exists(),"clear leaves retained byte file")
        f.storage.load();requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").isEmpty(),"clear resurrects on reload")
    }
    scenario("retention metadata rejects a boundary shorter than removal plus thirty days") {
        val row=CouiAccountRetention.Retired("synthetic",CouiAccountRetention.uidDigest("synthetic-uid"),1000,1001,"a".repeat(32),emptyList())
        requireSafe(runCatching { CouiAccountRetention.decodeRetired(CouiAccountRetention.retiredJson(row)) }.isFailure,"short retention accepted")
    }
    scenario("actual charge decoder preserves all thirteen live scopes and frozen older records") {
        RetentionChargeProbe.verify(File(root,"charge-policy"))
    }
    scenario("silent AtomicFile finish failure cannot acknowledge canonical account removal") {
        val f=Fixture(root,"commit-failure");android.util.AtomicFile.failFinishName="coui_accounts_v1.json"
        requireSafe(runCatching { f.repo.removeAccount(first.id) }.isFailure,"silent finish failure reported success")
        requireSafe(f.storage.load().accounts.single().token==first.token,"failed commit removed prior credential")
        requireSafe(f.repo.state.value.accounts.single().id==first.id,"failed commit removed UI account")
    }
    scenario("crash after canonical removal cannot authorize a stale native credential") {
        val f=Fixture(root,"crash-gap");f.repo.addToken(first.token)
        val saved=f.storage.load();val retired=CouiAccountRetention.freeze(f.context,first,listOf("VIN_RETENTION_SYNTHETIC"))
        f.storage.save(CouiAccountStorage.Snapshot(emptyList(),"","",vehicles=emptyList(),retired=listOf(retired)))
        requireSafe(!CouiAccountRetention.accountAllowed(f.context,first.id,first.token,first.userid),"stale native credential remains authorized")
        val restarted=CouiRepository(f.context,f.api);restarted.initialize()
        requireSafe(restarted.state.value.accounts.isEmpty(),"crash gap auto logs in retired identity")
    }
    scenario("previously verified unbound VIN is frozen without retaining current read authorization") {
        val f=Fixture(root,"historical-vin");f.repo.addToken(first.token)
        val oldVin="VIN_RETENTION_SYNTHETIC";val key=CouiAccountRetention.vehicleKey(f.context,oldVin)!!
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
        val source=File(f.context.filesDir,"battery/hist-"+hash.take(16)+".bin").apply { parentFile.mkdirs();writeText("SYNTHETIC_HISTORICAL_VIN") }
        f.api.vin="VIN_RETENTION_SYNTHETIC_NEW";f.repo.addToken(first.token)
        val proof=CouiAccountRetention.proofJson(f.storage.load().proofs.single())
        requireSafe(proof.getJSONArray("vins").toString()==JSONArray().put(f.api.vin).toString(),"old VIN remains currently authorized")
        requireSafe(CouiAccountRetention.vehicleKey(f.context,oldVin)==null,"historical VIN index grants current access")
        requireSafe(proof.optJSONArray("historyVins")?.toString()?.contains(oldVin)==true,"successful refresh discarded historical verified VIN")
        f.storage.load();f.repo.removeAccount(first.id);source.delete()
        f.api.vin=oldVin;f.repo.addToken(replacement)
        requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").single().readText()=="SYNTHETIC_HISTORICAL_VIN", "unbound historical VIN was not frozen before live-file eviction")
    }
    scenario("historical proof index is backward compatible and never merges another principal") {
        val old=CouiAccountRetention.verified(first,listOf("VIN_OLD_SYNTHETIC"))
        val legacy=CouiAccountRetention.proofJson(old).apply { remove("historyVins") }
        requireSafe(CouiAccountRetention.decodeProof(legacy).historyVins==old.vins,"legacy proof decode lost known VIN")
        val previous=CouiAccountStorage.Snapshot(listOf(first),first.id,"",proofs=listOf(old))
        val next=CouiAccountRetention.verified(first.copy(token=replacement),listOf("VIN_CURRENT_SYNTHETIC"))
        val merged=CouiAccountRetention.mergeHistory(previous,next)
        requireSafe(merged.vins==next.vins && merged.historyVins.toSet()==(old.vins+next.vins).toSet(),"token rotation discarded history or widened current VINs")
        requireSafe(CouiAccountRetention.decodeProof(CouiAccountRetention.proofJson(merged))==merged,"new proof serialization dropped historical index")
        val otherId=CouiAccountRetention.verified(first.copy(id="another_synthetic_id"),next.vins)
        val otherUid=CouiAccountRetention.verified(first.copy(userid="another_synthetic_uid"),next.vins)
        requireSafe(CouiAccountRetention.mergeHistory(previous,otherId).historyVins==next.vins,"historical evidence crossed local IDs")
        requireSafe(CouiAccountRetention.mergeHistory(previous,otherUid).historyVins==next.vins,"historical evidence crossed UIDs")
        val invalid=CouiAccountRetention.proofJson(merged).put("historyVins",JSONArray())
        requireSafe(runCatching { CouiAccountRetention.decodeProof(invalid) }.isFailure,"history index omits current verified VINs")
    }
    scenario("removal pause blocks account tasks and vehicle admission then failure cleanup restores both") {
        val f=Fixture(root,"admission-pause");f.repo.addToken(first.token);val vin=f.api.vin
        requireSafe(CouiAccountRetention.accountAllowed(f.context,first.id,first.token,first.userid),"active account not authorized")
        requireSafe(CouiAccountRetention.vehicleAllowed(f.context,first.id,first.token,first.userid,vin),"current verified VIN not authorized")
        CouiAccountRetention.beginRemoval(f.context,first.id)
        try {
            requireSafe(!CouiAccountRetention.accountAllowed(f.context,first.id,first.token,first.userid),"account task admitted while removing")
            requireSafe(!CouiAccountRetention.vehicleAllowed(f.context,first.id,first.token,first.userid,vin),"vehicle work admitted while removing")
        } finally { CouiAccountRetention.endRemoval(f.context,first.id) }
        requireSafe(CouiAccountRetention.accountAllowed(f.context,first.id,first.token,first.userid),"failed removal never reopened account admission")
        requireSafe(CouiAccountRetention.vehicleAllowed(f.context,first.id,first.token,first.userid,vin),"failed removal never reopened vehicle admission")
    }
    scenario("missing own manifest is damaged while another principal's bad archive stays isolated") {
        val f=Fixture(root,"archive-damage");f.repo.addToken(first.token);val vin=f.api.vin
        val key=CouiAccountRetention.vehicleKey(f.context,vin)!!;val current=f.storage.load()
        val retired=CouiAccountRetention.freeze(f.context,first,listOf(vin))
        val foreign=retired.copy(id="synthetic_foreign_id",uidDigest=CouiAccountRetention.uidDigest("synthetic_foreign_uid"),archiveId="d".repeat(32))
        f.storage.save(current.copy(retired=listOf(retired,foreign)))
        requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").isEmpty(),"foreign damaged archive affected current principal")
        val manifest=File(f.context.filesDir,"coui-account-retention-v1/"+retired.archiveId+"/manifest.json")
        requireSafe(manifest.delete(),"synthetic manifest was not removed")
        val failure=runCatching { CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory") }.exceptionOrNull()
        requireSafe(failure?.message=="RETENTION_ARCHIVE_DAMAGED","missing relevant manifest became empty successful history")
        CouiAccountRetention.clearCategory(f.context,"batteryHistory")
        requireSafe(CouiAccountRetention.frozenFiles(f.context,key,"batteryHistory").isEmpty(),"explicit clear did not suppress damaged archive")
    }
    scenario("restored aggregate viewer recovers owner telemetry only with both current principals verified") {
        val context=Context(File(root,"viewer-telemetry"));val storage=CouiAccountStorage(context)
        val owner=CouiAccount("synthetic_owner_id","synthetic_owner_token","synthetic_owner_uid")
        val viewer=first.copy(token=replacement);val vin="VIN_SYNTHETIC_AGGREGATE"
        val key=JSONArray().put(first.id).put(owner.id).put(vin).toString()
        val initial=CouiAccountStorage.Snapshot(listOf(first,owner),first.id,vin,owner.id,
            proofs=listOf(CouiAccountRetention.verified(first,emptyList()),CouiAccountRetention.verified(owner,listOf(vin))))
        storage.save(initial)
        val telemetry=JSONObject().put(key,JSONArray().put(JSONObject().put("t",1234).put("v",72).put("c",25)))
        PanelStore.put(context,"zeeho.coui.battery.telemetry.v1",telemetry.toString())
        val retired=CouiAccountRetention.freeze(context,first,emptyList())
        storage.save(initial.copy(accounts=listOf(owner),activeId=owner.id,proofs=listOf(initial.proofs[1]),retired=listOf(retired)))
        val restored=initial.copy(accounts=listOf(viewer,owner),retired=listOf(retired),proofs=listOf(CouiAccountRetention.verified(viewer,emptyList()),initial.proofs[1]))
        storage.save(restored)
        fun project(active:CouiAccount) { NativeStore.updateSessionV2(context,JSONObject().put("accountId",active.id).put("token",active.token).put("uid",active.userid)
            .put("vin",vin).put("vehicleAccountId",owner.id).put("vehicleToken",owner.token).put("vehicleUid",owner.userid)
            .put("vehicles",JSONArray().put(JSONObject().put("vin",vin).put("accountId",owner.id).put("token",owner.token).put("uid",owner.userid)))) }
        project(viewer)
        requireSafe(CouiAccountRetention.frozenTelemetry(context,key).length()==1,"restored viewer could not read its aggregate telemetry")
        project(owner);requireSafe(CouiAccountRetention.frozenTelemetry(context,key).length()==0,"different current viewer read aggregate telemetry")
        project(viewer)
        storage.save(restored.copy(proofs=listOf(restored.proofs[0],CouiAccountRetention.verified(owner,emptyList()))))
        requireSafe(CouiAccountRetention.frozenTelemetry(context,key).length()==0,"historical owner proof bypassed current VIN association")
        storage.save(restored)
        CouiAccountRetention.publish(context,restored.copy(retired=listOf(retired.copy(uidDigest=CouiAccountRetention.uidDigest("synthetic_other_uid")))))
        requireSafe(CouiAccountRetention.frozenTelemetry(context,key).length()==0,"retired principal UID mismatch exposed telemetry")
        storage.load()
        val file=File(context.filesDir,"coui-account-retention-v1/"+retired.archiveId+"/telemetry.json")
        requireSafe(file.delete(),"synthetic telemetry was not removed")
        val failure=runCatching { CouiAccountRetention.frozenTelemetry(context,key) }.exceptionOrNull()
        requireSafe(failure?.message=="RETENTION_ARCHIVE_DAMAGED","missing telemetry archive became successful empty history")
        CouiAccountRetention.clearCategory(context,"batteryHistory")
        requireSafe(CouiAccountRetention.frozenTelemetry(context,key).length()==0,"cleared telemetry archive resurrected")
    }
    println("Account retention repository contract: "+cases+" synthetic offline scenarios passed")
}
