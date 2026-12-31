package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** Actual foreground repository/request; storage and network boundaries are synthetic. */
fun main(args: Array<String>) = runBlocking {
    val context=Context(File(args.single(), "sound-request-guard"))
    val account=CouiAccount("synthetic-sound-owner","synthetic-sound-token","synthetic-sound-uid")
    val vehicle=CouiVehicle("SYNTHETIC_SOUND_VIN","Synthetic sound vehicle",account.id)
    CouiAccountStorage(context).save(CouiAccountStorage.Snapshot(listOf(account),account.id,vehicle.vin,account.id,listOf(vehicle),
        proofs=listOf(CouiAccountRetention.verified(account,listOf(vehicle.vin)))))
    val allowed=AtomicBoolean(true)
    val calls=mutableListOf<CouiApi.Request>()
    val repo=CouiRepository(context,CouiTransport { request ->
        calls+=request
        check(request.isCurrent?.invoke()==true) { "101 must carry live approval into actual transport" }
        allowed.set(false)
        check(request.isCurrent?.invoke()==false) { "transport predicate must observe later invalidation" }
        CouiReply(ok=true,code="0",http=200,data=true)
    })
    fun field(name:String)=CouiRepository::class.java.getDeclaredField(name).apply { isAccessible=true }
    field("initialized").setBoolean(repo,true)
    @Suppress("UNCHECKED_CAST")
    val state=field("mutableState").get(repo) as MutableStateFlow<CouiState>
    state.value=CouiState(accounts=listOf(account),currentAccountId=account.id,vehicles=listOf(vehicle),selectedVin=vehicle.vin,selectedVehicleAccountId=account.id)
    val parameter=JSONObject().put("soundType",3).put("nr","11").toString()
    repo.saveSetting("101",parameter) { allowed.get() }
    check(calls.size==1)
    check(calls.single().body?.optString("commond")=="101")
    check(calls.single().token==account.token)
    check(calls.single().body?.optString("vcu")==vehicle.vin)
    repo.saveSetting("101",parameter) { false }
    check(calls.size==1) { "invalid approval blocks101 before dispatch" }
    for (bad in listOf("0","1", "{\"soundType\":0,\"nr\":\"9\"}",
        "{\"soundType\":1,\"nr\":\"0\"}", "{\"soundType\":1,\"nr\":9}")) {
        check(!repo.saveSetting("101",bad).ok) { "invalid101 JSON must be rejected" }
    }
    check(calls.size==1) { "invalid101 values never reach transport" }
    println("PASS actual Repository sound101 live guard, identity/body and invalid-input rejection (synthetic boundaries)")
}
