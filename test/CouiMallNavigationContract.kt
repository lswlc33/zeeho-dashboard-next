package io.github.lswlc33.zeehowebnext

/** Synthetic destinations only; no repository, account, vehicle or network is available. */
fun main() {
    var checks = 0
    fun expect(value: Boolean, message: String) { check(value) { message }; checks++ }
    val home = CouiMallNavigation()
    expect(home.current.screen == CouiMallScreen.Browse, "mall opens on browse")
    expect(home.back() == null, "system back leaves root mall")
    val detail = home.push(CouiMallScreen.Detail, "synthetic-product")
    expect(detail.current.productId == "synthetic-product", "product identity travels with detail route")
    expect(detail.back() == home, "detail returns to original browse")
    expect(home.entries.size == 1, "navigation snapshots remain immutable")
    expect(detail.push(CouiMallScreen.Detail, "synthetic-product") == detail, "duplicate detail is not stacked")
    expect(runCatching { home.push(CouiMallScreen.Detail) }.isFailure, "detail rejects missing product identity")
    expect(runCatching { home.push(CouiMallScreen.Detail, "invalid/id") }.isFailure, "detail rejects path injection")
    val cart = detail.push(CouiMallScreen.Cart)
    expect(cart.push(CouiMallScreen.Cart) == cart, "repeated cart toolbar action is idempotent")
    val checkout = cart.push(CouiMallScreen.Checkout)
    val picker = checkout.push(CouiMallScreen.Addresses)
    expect(picker.back() == checkout, "address picker returns to the same checkout snapshot")
    expect(picker.back()?.current?.screen == CouiMallScreen.Checkout, "address return does not reinitialize checkout route")
    expect(checkout.back() == cart, "checkout back returns to selected cart")
    val order = checkout.push(CouiMallScreen.Order)
    expect(order.current.screen == CouiMallScreen.Order, "created order has a distinct destination")
    expect(order.back() == checkout, "order back retains checkout context")
    val ledger = home.push(CouiMallScreen.Ledger)
    expect(ledger.current.screen == CouiMallScreen.Ledger, "ledger toolbar destination")
    expect(ledger.back() == home, "ledger returns to browse")
    val addresses = home.push(CouiMallScreen.Addresses)
    expect(addresses.back() == home, "standalone addresses return to browse")
    expect(runCatching { CouiMallNavigation(emptyList()) }.isFailure, "stack cannot be empty")
    expect(runCatching { CouiMallNavigation(listOf(CouiMallDestination(CouiMallScreen.Cart))) }.isFailure, "root is always browse")
    println("Mall navigation: $checks offline checks passed")
}
