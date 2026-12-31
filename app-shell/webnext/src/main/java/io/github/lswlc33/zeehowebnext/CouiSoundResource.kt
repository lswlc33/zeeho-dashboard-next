package io.github.lswlc33.zeehowebnext

/** Built-in resources share id=0 but belong to the action that returned them. */
internal data class CouiSoundResource(
    val id: String,
    val name: String,
    val url: String,
    val audioNo: Int,
    val defaultSlot: Int? = null,
) {
    fun appliesTo(slot: Int): Boolean = slot in 1..4 && (id != "0" || defaultSlot == slot)

    companion object {
        fun select(rows: List<CouiSoundResource>, id: String?, slot: Int): CouiSoundResource? =
            rows.singleOrNull { it.id == id && it.appliesTo(slot) }
    }
}
