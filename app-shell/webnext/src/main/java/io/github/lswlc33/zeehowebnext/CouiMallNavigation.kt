package io.github.lswlc33.zeehowebnext

/** Mall-only back stack. Returning from an address picker preserves the existing checkout draft. */
internal data class CouiMallNavigation(val entries: List<CouiMallDestination> = listOf(CouiMallDestination(CouiMallScreen.Browse))) {
    init { require(entries.isNotEmpty() && entries.first().screen == CouiMallScreen.Browse) }
    val current: CouiMallDestination get() = entries.last()
    fun push(screen: CouiMallScreen, productId: String = ""): CouiMallNavigation {
        // Both detail screens address a row by its service id, so neither may be opened without one.
        require(screen !in setOf(CouiMallScreen.Detail, CouiMallScreen.OrderDetail) || productId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val next = CouiMallDestination(screen, productId)
        return if (next == current) this else copy(entries = entries + next)
    }
    fun back(): CouiMallNavigation? = if (entries.size > 1) copy(entries = entries.dropLast(1)) else null
}
