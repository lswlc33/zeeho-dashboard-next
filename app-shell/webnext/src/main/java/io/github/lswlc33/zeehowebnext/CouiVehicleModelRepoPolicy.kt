package io.github.lswlc33.zeehowebnext

/** 凭据只参与内存比较和缓存键摘要，不落盘；会话代次仅用于拒绝迟到回调。 */
internal data class CouiModelIdentity(
    val accountId: String,
    val accountUser: String,
    val accountToken: String,
    val ownerId: String,
    val ownerUser: String,
    val ownerToken: String,
    val vin: String,
    val selectedVin: String,
    val accountEpoch: Long,
    val vehicleEpoch: Long,
    val demo: Boolean,
) {
    fun cacheParts(): List<String> = listOf(
        accountId, accountUser, accountToken, ownerId, ownerUser, ownerToken, vin, selectedVin, demo.toString(),
    )
}

internal data class CouiModelSelectionScope(
    val identity: CouiModelIdentity,
    val channel3d: Boolean,
    val kind: String,
)

/** 页面拥有选择代次。来源、账号、属主、车辆、通道、已保存选择或离页都会退休旧请求。 */
internal class CouiVehicleModelSelectionPolicy(initial: CouiModelSelectionScope) {
    class Ticket internal constructor(val scope: CouiModelSelectionScope, val revision: Long)
    private var scope = initial
    private var revision = 0L
    private var active = true

    fun update(next: CouiModelSelectionScope) {
        if (scope != next) { scope = next; revision++ }
    }
    fun capture(): Ticket = Ticket(scope, revision)
    fun accepts(ticket: Ticket, live: CouiModelSelectionScope): Boolean =
        active && ticket.revision == revision && ticket.scope == scope && scope == live &&
            live.identity.vin.isNotBlank() && live.identity.vin == live.identity.selectedVin
    fun saved() { revision++ }
    fun retire() { active = false; revision++ }
}
