package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** One versioned snapshot carries account pool, memberships, privacy setting and partitioned samples.
 * The platform provides atomic durable replacement; repository publishes state only after write succeeds. */
public object AppSnapshotCodec {
    public const val MAX_BYTES: Int = 1_048_576
    public const val MAP_VISIBILITY_KEY: String = "zeeho.map-visibility.v1"
    internal const val MAX_HISTORY = 2400
    internal const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000

    public fun encode(state: AppState): String = encode(state, emptySet())

    internal fun encode(state: AppState, attempts: Set<String>): String {
        val root = buildJsonObject {
            put("v",1); put("active",state.currentAccountId)
            put("selectedVin",state.selectedVin); put("selectedVehicleAccountId",state.selectedVehicleAccountId)
            put(MAP_VISIBILITY_KEY,state.mapVisible)
            put("accounts",JsonArray(state.accounts.map { a -> buildJsonObject {
                put("id",a.id); put("token",a.token); put("userid",a.userid)
                put("name",a.name); put("confirmedName",a.confirmedName)
            } }))
            put("vehicleMemberships",JsonArray(state.vehicles.map { v -> buildJsonObject {
                put("ownerAccountId",v.ownerAccountId)
                put("retained",v.retained); put("stale",v.stale)
                put("vehicle",JsonObject(v.raw + mapOf("vinNo" to JsonPrimitive(v.vin),"vehicleName" to JsonPrimitive(v.name))))
            } }))
            put("history",JsonArray(state.history.map { h -> buildJsonObject {
                put("accountId",h.accountId); put("ownerAccountId",h.ownerAccountId); put("vin",h.vin); put("t",h.timeMs)
                put("v",h.voltage?.let(::JsonPrimitive) ?: JsonNull)
                put("c",h.temperatureC?.let(::JsonPrimitive) ?: JsonNull)
                put("soc",h.soc?.let(::JsonPrimitive) ?: JsonNull)
            } }))
            if (attempts.isNotEmpty()) put(AppFeatureUploadJournal.KEY, AppFeatureUploadJournal.encode(attempts))
        }.toString()
        decode(root)
        return root
    }

    public fun decode(text: String): AppState = decodeRoot(parseRoot(text))

    internal fun parseRoot(text: String): JsonObject =
        StrictJson.parse(text, MAX_BYTES) as? JsonObject ?: fail("SNAPSHOT_FIELDS")

    /** Only for callers holding a tree parsed with the snapshot byte and nesting limits. */
    internal fun decodeRoot(root: JsonObject): AppState {
        if ((root["v"] as? JsonPrimitive)?.intOrNull != 1 || (root["v"] as? JsonPrimitive)?.isString != false) fail("SNAPSHOT_VERSION")
        val rows = root["accounts"] as? JsonArray ?: fail("SNAPSHOT_FIELDS")
        if (rows.size > AppAccountCodec.MAX_ACCOUNTS) fail("ACCOUNT_LIMIT")
        val ids=mutableSetOf<String>(); val tokens=mutableSetOf<String>(); val uids=mutableSetOf<String>()
        val accounts = rows.map { element ->
            val row = element as? JsonObject ?: fail("SNAPSHOT_FIELDS")
            val a = AppAccount(row.string("id"),row.string("token"),row.string("userid"),row.optionalString("name"),row.optionalString("confirmedName"))
            if (!Regex("[A-Za-z0-9_-]{1,80}").matches(a.id) || !ids.add(a.id)) fail("ACCOUNT_ID")
            if (!AppCredentials.validToken(a.token) || !tokens.add(a.token)) fail("ACCOUNT_TOKEN")
            if (!AppCredentials.validUid(a.userid) || !uids.add(a.userid)) fail("ACCOUNT_USERID")
            if (listOf(a.name,a.confirmedName).any { it.length > 80 || it.any { c -> c.code < 32 || c.code == 127 } }) fail("ACCOUNT_NAME")
            a
        }
        val active=root.string("active")
        if (if (accounts.isEmpty()) active.isNotEmpty() else active !in ids) fail("ACCOUNT_ACTIVE")
        val members = root.optionalArray("vehicleMemberships")
        if (members.size > 400) fail("VEHICLE_LIMIT")
        val membershipIds=mutableSetOf<Pair<String,String>>()
        val vehicles=members.map { element ->
            val row=element as? JsonObject ?: fail("SNAPSHOT_FIELDS")
            val owner=row.string("ownerAccountId")
            val raw=row["vehicle"] as? JsonObject ?: fail("SNAPSHOT_FIELDS")
            val vin=raw.string("vinNo")
            if (owner !in ids || !validVin(vin) || !membershipIds.add(owner to vin)) fail("ACCOUNT_VEHICLE")
            val retained=row.optionalBoolean("retained")
            val stale=row.optionalBoolean("stale")
            AppVehicle(vin,raw.optionalString("vehicleName"),owner,raw,retained,stale)
        }
        val vin=root.optionalString("selectedVin"); val owner=root.optionalString("selectedVehicleAccountId")
        if ((vin.isEmpty() != owner.isEmpty()) || (vin.isNotEmpty() && (owner to vin) !in membershipIds)) fail("ACCOUNT_SELECTION")
        val visible=root[MAP_VISIBILITY_KEY]?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.booleanOrNull ?: fail("MAP_VISIBILITY") } ?: false
        val historyRows=root.optionalArray("history")
        if (historyRows.size > MAX_HISTORY) fail("HISTORY_LIMIT")
        val observed = HashSet<HistoryKey>(historyRows.size)
        val history=historyRows.map { element ->
            val row=element as? JsonObject ?: fail("SNAPSHOT_FIELDS")
            val h=AppHistorySample(row.string("accountId"),row.string("ownerAccountId"),row.string("vin"),
                (row["t"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: fail("HISTORY_TIME"),
                row.optionalNumber("v"),row.optionalNumber("c"),row.optionalNumber("soc"))
            if (h.accountId !in ids || h.ownerAccountId !in ids || !validVin(h.vin) || h.timeMs <= 0 ||
                (h.voltage==null && h.temperatureC==null && h.soc==null)) fail("HISTORY_FIELDS")
            if (!observed.add(HistoryKey(h.accountId, h.ownerAccountId, h.vin, h.timeMs))) fail("HISTORY_DUPLICATE")
            h
        }
        return AppState(accounts=accounts,currentAccountId=active,vehicles=vehicles,selectedVin=vin,
            selectedVehicleAccountId=owner,mapVisible=visible,history=history,accountsLoaded=true)
    }

    private data class HistoryKey(val account: String, val owner: String, val vin: String, val time: Long)

    private fun JsonObject.optionalString(key: String): String = if (key in this) string(key) else ""
    private fun JsonObject.optionalArray(key: String): JsonArray = if (key in this) this[key] as? JsonArray ?: fail("SNAPSHOT_FIELDS") else JsonArray(emptyList())
    private fun JsonObject.optionalBoolean(key: String): Boolean = if (key in this) (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: fail("SNAPSHOT_FIELDS") else false
    private fun JsonObject.optionalNumber(key: String): Double? = this[key]?.takeUnless { it is JsonNull }?.let {
        val p=it as? JsonPrimitive ?: fail("HISTORY_FIELDS")
        if (p.isString) fail("HISTORY_FIELDS")
        p.doubleOrNull?.takeIf(Double::isFinite) ?: fail("HISTORY_FIELDS")
    }
    private val vinPattern = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
    internal fun validVin(vin: String): Boolean = vinPattern.matches(vin)
}
