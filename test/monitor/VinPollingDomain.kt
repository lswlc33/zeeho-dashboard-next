package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.security.MessageDigest

/** Canonical storage boundary only; production MonitorIdentity elects and authorizes every ticket. */
internal data class CouiAccount(val id: String, val token: String, val userid: String)
internal data class Car(val ownerAccountId: String, val vin: String, val name: String, val shared: Boolean)
internal fun Car.isSharedVehicle() = shared
internal object AppState { var foreground = false }
internal object CouiAccountStorage {
    data class Snapshot(val activeId: String, val accounts: List<CouiAccount>,
        val proofs: List<CouiAccountRetention.Proof>, val vehicles: List<Car>?)
}
internal object CouiAccountRetention {
    data class Proof(val id: String, val credentialDigest: String, val vins: List<String>)
    var latest: CouiAccountStorage.Snapshot? = null
    fun monitorSnapshot(c: Context) = latest
    fun uidDigest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    fun scopeKey(id: String, uid: String, vin: String) = "scope:" + uidDigest(id + "|" + uidDigest(uid) + "|" + vin)
    fun verified(a: CouiAccount, vins: List<String>) = Proof(a.id, uidDigest(a.token + "|" + a.userid), vins)
    fun matches(p: Proof, a: CouiAccount) = p.id == a.id && p.credentialDigest == verified(a, emptyList()).credentialDigest
    fun accountAllowed(c: Context, id: String, token: String, uid: String) =
        latest?.accounts?.any { it.id == id && it.token == token && it.userid == uid } == true
    fun vehicleAllowed(c: Context, id: String, token: String, uid: String, vin: String) =
        accountAllowed(c, id, token, uid) && latest?.proofs?.any { proof ->
            proof.id == id && vin in proof.vins && latest!!.accounts.any { matches(proof, it) }
        } == true
}
