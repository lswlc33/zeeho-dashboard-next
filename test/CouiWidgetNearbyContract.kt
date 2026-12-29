package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.ComposeProbe
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

private var checks = 0
private fun verify(ok:Boolean, reason:String) {checks++;check(ok){reason}}
private fun fixture() = CouiState(
    accounts=listOf(CouiAccount("viewer","viewer-token","viewer-uid"),CouiAccount("owner","owner-token","owner-uid")),
    currentAccountId="viewer",selectedVin="VIN-A",vehicles=listOf(CouiVehicle("VIN-A","fixture","owner")),
    responses=mapOf("vehicle_home" to CouiReply(ok=true,data=JSONObject().put("pic","https://fixture.invalid/A.png")
        .put("bluetoothAddress","AA:BB:CC:DD:EE:FF"))),accountEpoch=7,vehicleEpoch=8,
)
private fun changedAccount(state:CouiState, id:String, change:(CouiAccount)->CouiAccount)=
    state.copy(accounts=state.accounts.map{if(it.id==id)change(it) else it})
private fun released(guard:CouiWidgetProjectionGuard):Boolean = guard.javaClass.getDeclaredField("identityCurrent").let {
    it.isAccessible=true;it.get(guard)==null
}

fun main() = runBlocking {
    val app = Context()
    val activity = Context(app)
    var current = fixture()
    val original = current
    val native = NativeStore.active
    verify(couiWidgetIdentityMatches(original,native),"完整身份匹配")
    for ((label,stale) in listOf(
        "viewer token" to changedAccount(original,"viewer"){it.copy(token="old")},
        "viewer UID" to changedAccount(original,"viewer"){it.copy(userid="old")},
        "owner token" to changedAccount(original,"owner"){it.copy(token="old")},
        "owner UID" to changedAccount(original,"owner"){it.copy(userid="old")},
        "owner ID" to original.copy(vehicles=listOf(CouiVehicle("VIN-A","fixture","viewer"))),
        "VIN" to original.copy(selectedVin="VIN-B"),"demo" to original.copy(demo=true),
    )) {
        val before=WidgetCar.writes
        syncCouiWidgetCar(activity,stale){current}
        verify(WidgetCar.writes==before,"入口拒绝旧身份 $label")
    }
    syncCouiWidgetCar(activity,original){current}
    verify(WidgetCar.writes==1 && WidgetCar.data.isNotEmpty(),"生产函数写入有界图片")
    verify(WidgetCar.context===app && WidgetProviders.context===app,"写入与重绘只收到appContext")
    val firstGuard=WidgetCar.retainedGuard as CouiWidgetProjectionGuard
    verify(!firstGuard.getAsBoolean() && released(firstGuard),"完成后释放provider并关闭guard")
    val heldContext=firstGuard.javaClass.getDeclaredField("app").let{it.isAccessible=true;it.get(firstGuard)}
    verify(heldContext===app && heldContext!==activity,"静态任务guard无Activity引用")

    // 用户要求「无论如何都要有图片显示」：取不到新图时保留上一张，不写空 dataUrl（07e8634 起）。
    val beforeImageFailures=WidgetCar.writes
    HomeVehicleImageCache.fail=true
    syncCouiWidgetCar(activity,original){current}
    verify(WidgetCar.writes==beforeImageFailures && WidgetCar.data.isNotEmpty(),"加载返回null保留旧投影")
    HomeVehicleImageCache.fail=false
    HomeVehicleImageCache.error=IllegalArgumentException("bad image")
    syncCouiWidgetCar(activity,original){current}
    verify(WidgetCar.writes==beforeImageFailures && WidgetCar.data.isNotEmpty(),"解码异常保留旧投影")
    HomeVehicleImageCache.error=null
    Bitmap.failCompress=true
    syncCouiWidgetCar(activity,original){current}
    verify(WidgetCar.writes==beforeImageFailures && WidgetCar.data.isNotEmpty(),"编码失败保留旧投影")
    Bitmap.failCompress=false

    HomeVehicleImageCache.error=CancellationException("cancelled image load")
    val beforeCancel=WidgetCar.writes
    var cancelled=false
    try {syncCouiWidgetCar(activity,original){current}}catch(_:CancellationException){cancelled=true}
    verify(cancelled && WidgetCar.writes==beforeCancel,"加载取消上抛且不清除任何图")
    HomeVehicleImageCache.error=null

    val changes=listOf<(CouiState)->CouiState>(
        {it.copy(accountEpoch=it.accountEpoch+1)}, {it.copy(vehicleEpoch=it.vehicleEpoch+1)},
        {changedAccount(it,"viewer"){a->a.copy(token="changed")}},
        {changedAccount(it,"owner"){a->a.copy(token="changed")}},
        {it.copy(selectedVin="VIN-B")}, {it.copy(demo=true)},
    )
    for ((index,change) in changes.withIndex()) {
        current=original
        val before=WidgetCar.writes
        HomeVehicleImageCache.beforeLoad={current=change(original)}
        syncCouiWidgetCar(activity,original){current}
        verify(WidgetCar.writes==before,"加载期间repository变化拒绝写入 $index")
    }
    current=original
    HomeVehicleImageCache.beforeLoad=null
    CouiVehicleStyle.beforeResolve={CouiVehicleStyle.choice=CouiVehicleStyle.Choice("B")}
    val beforeChoice=WidgetCar.writes
    syncCouiWidgetCar(activity,original){current}
    verify(WidgetCar.writes==beforeChoice,"加载期间选择变化拒绝写入和清图")
    CouiVehicleStyle.beforeResolve=null
    CouiVehicleStyle.choice=CouiVehicleStyle.Choice()

    // 直接执行生产guard，覆盖原生身份与仓库两层变化。
    val guard=CouiWidgetProjectionGuard(activity,native,CouiVehicleStyle.choice,null,null) {
        current.vehicleEpoch == original.vehicleEpoch
    }
    verify(guard.getAsBoolean(),"实时guard有效")
    NativeStore.active=native.copy(vehicleToken="replacement")
    verify(!guard.getAsBoolean(),"原生凭据变化失效")
    NativeStore.active=native
    current=original.copy(vehicleEpoch=9)
    verify(!guard.getAsBoolean(),"repository代次变化失效")
    current=original
    guard.close()
    verify(!guard.getAsBoolean() && released(guard),"显式关闭释放provider")

    WidgetCar.pending=true
    val previous=WidgetCar.retainedGuard
    val pending=async {syncCouiWidgetCar(activity,original){current}}
    withTimeout(5_000){while(WidgetCar.retainedGuard===previous)yield()}
    val pendingGuard=WidgetCar.retainedGuard as CouiWidgetProjectionGuard
    pending.cancelAndJoin()
    verify(!pendingGuard.getAsBoolean() && released(pendingGuard),"排队期间取消也释放provider")
    WidgetCar.pending=false

    // 完整编译并调用生产Nearby函数；假Compose只记录effect键，不替写成功序号算法。
    LocalContext.current=activity
    val repository=CouiRepository(original)
    fun compose():CouiNearbyState {ComposeProbe.begin();return rememberCouiNearbyVehicle(original,repository,true)}
    compose()
    NearbyVehicle.latest!!.emit(-61)
    val first=compose()
    val firstKeys=ComposeProbe.launches.last()
    verify(first.rssi == -61 && firstKeys.first()==1L,"第一次成功更新生产effect序号")
    first.requestScan()
    compose()
    NearbyVehicle.latest!!.emit(-61)
    val second=compose()
    val secondKeys=ComposeProbe.launches.last()
    verify(second.rssi == -61 && secondKeys.first()==2L && secondKeys!=firstKeys,"相同RSSI重扫仍重启有效期")
    // 生产Nearby完整身份闸门：相同VIN的旧凭据不能触发扫描，迟到结果也不能回填。
    fun freshCompose(captured:CouiState, latest:CouiState=captured):CouiNearbyState {
        ComposeProbe.remembered.clear()
        ComposeProbe.begin()
        repository.state.value=latest
        return rememberCouiNearbyVehicle(captured,repository,true)
    }
    for ((label,stale) in listOf(
        "viewer token" to changedAccount(original,"viewer"){it.copy(token="old")},
        "viewer UID" to changedAccount(original,"viewer"){it.copy(userid="old")},
        "owner token" to changedAccount(original,"owner"){it.copy(token="old")},
        "owner UID" to changedAccount(original,"owner"){it.copy(userid="old")},
        "owner ID" to original.copy(vehicles=listOf(CouiVehicle("VIN-A","fixture","viewer"))),
    )) {
        val before=NearbyVehicle.beginCount
        freshCompose(stale)
        verify(NearbyVehicle.beginCount==before,"Nearby旧state同VIN禁止开扫 $label")
        freshCompose(original,stale)
        verify(NearbyVehicle.beginCount==before,"Nearby仓库凭据变化禁止开扫 $label")
    }
    for (latest in listOf(original.copy(accountEpoch=99),original.copy(vehicleEpoch=99))) {
        val before=NearbyVehicle.beginCount
        freshCompose(original,latest)
        verify(NearbyVehicle.beginCount==before,"Nearby仓库代次变化禁止开扫")
    }
    freshCompose(original)
    val scan=NearbyVehicle.latest!!
    verify(scan.callback!=null,"Nearby完整身份允许开扫")
    repository.state.value=changedAccount(original,"owner"){it.copy(userid="changed")}
    verify(scan.currentGuard?.invoke()==false,"Nearby结果前属主UID变化即失效")
    scan.emit(-35)
    ComposeProbe.begin()
    val dropped=rememberCouiNearbyVehicle(original,repository,true)
    verify(dropped.rssi==null,"Nearby丢弃迟到RSSI")
    freshCompose(original)
    val nativeScan=NearbyVehicle.latest!!
    NativeStore.active=native.copy(token="new-token")
    verify(nativeScan.currentGuard?.invoke()==false,"Nearby原生凭据变化立即失效")
    NativeStore.active=native
    println("PASS: $checks production projection/guard/BLE assertions; actual Kotlin functions compiled and executed")
}
