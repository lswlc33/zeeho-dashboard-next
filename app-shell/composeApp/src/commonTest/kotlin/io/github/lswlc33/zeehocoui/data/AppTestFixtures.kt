package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** ALL values in this package are synthetic; no personal credentials, accounts or VINs. */
internal const val SYNTHETIC_TOKEN_A = "SYNTHETIC_ONLY_TOKEN_ALPHA"
internal const val SYNTHETIC_TOKEN_B = "SYNTHETIC_ONLY_TOKEN_BRAVO"
internal const val SYNTHETIC_UID_A = "synthetic-user-alpha"
internal const val SYNTHETIC_UID_B = "synthetic-user-bravo"
internal const val SYNTHETIC_VEHICLE = "SYNTHETIC_VEHICLE_ALPHA"
internal val syntheticA = AppAccount("synthetic_a",SYNTHETIC_TOKEN_A,SYNTHETIC_UID_A)
internal val syntheticB = AppAccount("synthetic_b",SYNTHETIC_TOKEN_B,SYNTHETIC_UID_B)

internal class SyntheticPlatform : AppPlatform {
    var now = 1_800_000_000_000L
    var ids = 0
    val digests = mutableListOf<Pair<String,String>>()
    var unlockFailure: String? = null
    var beforeUnlock: (() -> Unit)? = null
    override fun nowMillis(): Long = now
    override fun randomId(): String = "synthetic0000000000000000"+(++ids).toString().padStart(8,'0')
    // Deliberately deterministic digest double; platform production digest has separate tests.
    override fun digest(algorithm: String, bytes: ByteArray): ByteArray {
        digests += algorithm to bytes.decodeToString()
        if (algorithm=="SHA-256") {
            // Synthetic deterministic 32-byte hash, not a protocol or cryptographic implementation.
            val result=ByteArray(32)
            bytes.forEachIndexed { index, byte -> result[index%32]=(result[index%32].toInt()*31+byte.toInt()).toByte() }
            return result
        }
        return if (algorithm=="SHA-1") byteArrayOf(0x01,0x23,0x45,0x67) else byteArrayOf(0x7f,0x00,0x42)
    }
    override fun encryptUnlockSecret(vin: String, lockFlag: Int): String {
        beforeUnlock?.invoke()
        unlockFailure?.let { throw AppFailure(it) }
        return "synthetic-secret-$lockFlag-$vin"
    }
}
internal class SyntheticStore(var value: String? = null) : SecureAppStore {
    var reads = 0
    var writes = 0
    var failRead = false
    var failWrite = false
    var beforeWrite: (suspend () -> Unit)? = null
    override suspend fun read(): String? { reads++; if (failRead) error("synthetic storage failure"); return value }
    override suspend fun write(value: String) {
        beforeWrite?.invoke()
        if (failWrite) error("synthetic storage failure")
        this.value=value; writes++
    }
}
internal class SyntheticTransport(private val platform: SyntheticPlatform) : AppTransport {
    val requests = mutableListOf<AppRequest>()
    var handler: (suspend (AppRequest) -> AppReply)? = null
    override suspend fun execute(request: AppRequest): AppReply {
        requests += request
        return handler?.invoke(request) ?: reply(request)
    }
    fun reply(request: AppRequest): AppReply {
        val data: JsonElement = when (request.endpointId) {
            "signin_count" -> buildJsonObject { put("count", 7) }
            "vehicle_list" -> buildJsonArray { add(buildJsonObject { put("vinNo",SYNTHETIC_VEHICLE);put("vehicleName","Synthetic vehicle") }) }
            "account_uid_like", "account_uid_favorite", "account_uid_activity" -> buildJsonObject {
                put("ps0004_01_004_VO",buildJsonObject { put("id",if (request.token==SYNTHETIC_TOKEN_A) SYNTHETIC_UID_A else SYNTHETIC_UID_B) })
            }
            "battery_info" -> buildJsonObject { put("batteryInfoList",buildJsonArray { add(buildJsonObject {
                put("voltage",73.25); put("soc",62); put("batteryTemp",26)
            }) }) }
            "vehicle_home" -> buildJsonObject { put("totalMileage",125.5) }
            "mine_fans", "mine_follows", "mine_article", "mine_article_more" -> buildJsonObject {
                put("uid", if (request.token == SYNTHETIC_TOKEN_A) SYNTHETIC_UID_A else SYNTHETIC_UID_B)
                put("list", buildJsonArray { add(buildJsonObject { put("id", request.endpointId + "-synthetic") }) })
            }
            else -> buildJsonObject { put("synthetic",true) }
        }
        return AppReply(true,"10000",data=data,http=200,requestAt=platform.now,receivedAt=platform.now)
    }
}
internal fun syntheticState(twoAccounts: Boolean = true): AppState {
    val accounts=if (twoAccounts) listOf(syntheticA,syntheticB) else listOf(syntheticA)
    return AppState(accounts=accounts,currentAccountId=syntheticA.id,
        vehicles=accounts.map { AppVehicle(SYNTHETIC_VEHICLE,"Synthetic vehicle",it.id) },
        selectedVin=SYNTHETIC_VEHICLE,selectedVehicleAccountId=syntheticA.id,accountsLoaded=true)
}
internal fun syntheticBackup(vararg accounts: AppAccount): String = AppAccountCodec.encode(accounts.toList())
