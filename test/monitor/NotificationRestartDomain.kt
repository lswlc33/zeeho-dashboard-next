package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.security.MessageDigest

// Canonical account publication is synthetic; MonitorIdentity and PendingEvents are real.
internal data class CouiAccount(val id: String, val token: String, val userid: String)
internal object CouiAccountStorage {
    data class Snapshot(val activeId: String, val accounts: List<CouiAccount>,
                        val proofs: List<CouiAccountRetention.Proof>, val vehicles: List<Car>?)
}
internal data class Car(val ownerAccountId: String, val vin: String, val name: String, val shared: Boolean = false)
internal fun Car.isSharedVehicle() = shared
internal object CouiAccountRetention {
    data class Proof(val id: String, val credentialDigest: String, val vins: List<String>)
    var latest: CouiAccountStorage.Snapshot? = null
    val removing = hashSetOf<String>()
    fun monitorSnapshot(c: Context) = latest
    fun uidDigest(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    fun scopeKey(id: String, uid: String, vin: String) = "scope:" + uidDigest(id + "|" + uidDigest(uid) + "|" + vin)
    fun verified(a: CouiAccount, vins: List<String>) = Proof(a.id, uidDigest(a.token + "|" + a.userid), vins)
    fun matches(p: Proof, a: CouiAccount) = p.id == a.id && p.credentialDigest == verified(a, emptyList()).credentialDigest
    fun accountAllowed(c: Context, id: String, token: String, uid: String) = id !in removing &&
        latest?.accounts?.any { it.id == id && it.token == token && it.userid == uid } == true
    fun vehicleAllowed(c: Context, id: String, token: String, uid: String, vin: String) =
        accountAllowed(c, id, token, uid) && latest?.proofs?.any { p ->
            p.id == id && vin in p.vins && latest!!.accounts.any { matches(p, it) }
        } == true
}
