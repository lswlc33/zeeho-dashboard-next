package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.math.BigDecimal

/** One account/vehicle epoch and one page lifetime; late replies cannot populate another identity. */
internal class CouiMallSession(private val repository: CouiRepository, val identity: CouiMallIdentity,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val journal: CouiMallWriteJournal = CouiMallWriteJournal.shared) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var open = true
    var busy by mutableStateOf(false); private set
    var failure by mutableStateOf(""); private set
    var categories by mutableStateOf<List<CouiMallCategory>?>(null); private set
    var category by mutableStateOf(""); private set
    var products by mutableStateOf<List<CouiMallProduct>?>(null); private set
    var productTotal by mutableStateOf<Int?>(null); private set
    var productPage by mutableStateOf(0); private set
    var detail by mutableStateOf<CouiMallDetail?>(null); private set
    var cart by mutableStateOf<List<CouiMallCartLine>?>(null); private set
    var cartQuote by mutableStateOf<List<CouiMallCartLine>?>(null); private set
    var cartCount by mutableStateOf<Int?>(null); private set
    var addresses by mutableStateOf<List<CouiMallAddress>?>(null); private set
    var selectedAddress by mutableStateOf<CouiMallAddress?>(null); private set
    var totalPoints by mutableStateOf<BigDecimal?>(null); private set
    var ledger by mutableStateOf<List<JSONObject>?>(null); private set
    var ledgerPage by mutableStateOf(0); private set
    var ledgerMore by mutableStateOf(true); private set
    var orderLines by mutableStateOf<List<CouiMallOrderLine>>(emptyList()); private set
    var quote by mutableStateOf<CouiMallQuote?>(null); private set
    var requestedIntegral by mutableStateOf(BigDecimal.ZERO); private set
    var orderId by mutableStateOf(""); private set
    var orderUncertain by mutableStateOf(journal.pending(identity.accountId, "order") != null); private set
    var writeUncertain by mutableStateOf(listOf("cart", "address").any { journal.pending(identity.accountId, it) != null }); private set
    private var revision = 0L
    private var quoteAt = 0L

    private fun syncJournal() {
        orderUncertain = journal.pending(identity.accountId, "order") != null
        writeUncertain = listOf("cart", "address").any { journal.pending(identity.accountId, it) != null }
    }
    private fun requireWritable() {
        syncJournal()
        if (orderUncertain) throw CouiMallFailure("ORDER_UNKNOWN")
        if (writeUncertain) throw CouiMallFailure("WRITE_UNKNOWN")
    }
    private fun fingerprint(value: String) = CouiMallWriteJournal.digest(value)
    private fun cartFingerprint(rows: List<CouiMallCartLine>) = fingerprint(rows.map {
        listOf(it.product.id, it.skuId, it.quantity.toString()).joinToString("|")
    }.sorted().joinToString("\n"))
    private fun addressFingerprint(address: CouiMallAddress) = fingerprint(listOf(address.name.trim(), address.phone.trim(),
        address.province.trim(), address.city.trim(), address.region.trim(), address.detail.trim(), address.default.toString()).joinToString("\n"))
    private suspend fun mutate(slot: String, expected: String, id: String, values: Map<String, String> = emptyMap(),
        body: JSONObject? = null, accepted: (Any?) -> Boolean = { it == true }): CouiReply {
        requireWritable()
        if (!active()) throw CancellationException()
        if (!journal.begin(identity.accountId, slot, expected)) throw CouiMallFailure("WRITE_UNKNOWN")
        syncJournal()
        val reply = repository.call(id, values, body, isCurrent = ::active)
        if (!active()) throw CancellationException()
        if (!reply.ok || reply.auth) {
            // Only a definite server rejection releases the reservation. Transport/5xx/malformed replies may have committed.
            if ((reply.code == "10000" && reply.data == false) ||
                (reply.http in 200..499 && reply.code.isNotBlank() && reply.code != "10000" && reply.code != "STALE"))
                journal.clear(identity.accountId, slot)
            syncJournal()
            throw CouiMallFailure(if (reply.auth) "AUTH" else if (slot == "order") "ORDER_UNKNOWN" else "WRITE_UNKNOWN")
        }
        if (!accepted(reply.data)) throw CouiMallFailure(if (slot == "order") "ORDER_UNKNOWN" else "WRITE_UNKNOWN")
        journal.clear(identity.accountId, slot)
        syncJournal()
        return reply
    }
    /** A readback can resolve only the exact desired state, never infer that a missing write was rolled back. */
    fun reconcileWrites() = run {
        readCart(); readAddresses(); syncJournal()
        if (writeUncertain) throw CouiMallFailure("WRITE_UNKNOWN")
        if (orderUncertain) throw CouiMallFailure("ORDER_UNKNOWN")
    }

    fun active(): Boolean = open && CouiMallIdentity.from(repository.state.value) == identity
    fun close() { open = false; scope.cancel() }
    private suspend fun request(id: String, values: Map<String, String> = emptyMap(), body: JSONObject? = null): CouiReply {
        if (!active()) throw CancellationException()
        val reply = repository.call(id, values, body, isCurrent = ::active)
        if (!active()) throw CancellationException()
        if (!reply.ok || reply.auth) throw CouiMallFailure(when {
            reply.auth -> "AUTH"
            reply.code == "STALE" -> "STALE"
            else -> "REQUEST"
        })
        return reply
    }
    private fun run(block: suspend () -> Unit) {
        if (busy || !active()) return
        busy = true; failure = ""
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (active()) failure = (error as? CouiMallFailure)?.reason ?: "MALFORMED" }
            finally { if (active()) busy = false }
        }
    }
    private suspend fun totals() {
        val total = request("integral_total").obj()
        totalPoints = CouiMallContract.number(total, "availableIntegralTotal") ?: CouiMallContract.number(total, "integralTotal")
        cartCount = request("mall_cart_count").data?.toString()?.toBigDecimalOrNull()?.let { runCatching { it.intValueExact() }.getOrNull() }?.takeIf { it >= 0 }
    }
    fun browse() = run {
        categories = null; products = null
        val next = CouiMallContract.categories(request("mall_categories").data)
        categories = next
        category = category.takeIf { id -> next.any { it.id == id } } ?: next.firstOrNull()?.id.orEmpty()
        if (category.isNotEmpty()) loadProducts(category, false) else { products = emptyList(); productTotal = 0; productPage = 1 }
        totals()
    }
    private suspend fun loadProducts(id: String, more: Boolean) {
        val page = if (more) productPage + 1 else 1
        val next = CouiMallContract.products(request("mall_products", mapOf("productCategoryId" to id, "page" to page.toString())).data)
        products = (if (more) products.orEmpty() + next.products else next.products).distinctBy { it.id }
        productTotal = next.total; productPage = page; category = id
    }
    fun category(id: String) = run { products = null; loadProducts(id, false) }
    fun moreProducts() = run { if (category.isNotEmpty() && products.orEmpty().size < (productTotal ?: 0)) loadProducts(category, true) }
    private suspend fun readDetail(id: String): CouiMallDetail {
        val detail = request("mall_detail", mapOf("productId" to id)).data
        val check = request("mall_skus", mapOf("productId" to id)).data
        return CouiMallContract.detail(id, detail, check)
    }
    fun detail(id: String) = run { detail = null; detail = readDetail(id) }
    private suspend fun readCart() {
        cart = null; cartQuote = null; invalidateQuote()
        val next = CouiMallContract.cart(request("mall_cart").data)
        require(next.map { it.id }.distinct().size == next.size)
        cart = next
        if (journal.pending(identity.accountId, "cart") == "cart:" + cartFingerprint(next)) journal.clear(identity.accountId, "cart")
        syncJournal()
        cartCount = request("mall_cart_count").data?.toString()?.toIntOrNull()
    }
    fun cart() = run { readCart() }
    fun addToCart(line: CouiMallOrderLine) = run {
        requireWritable()
        val body = CouiMallContract.addCart(line)
        val fresh = readDetail(line.productId)
        val sku = fresh.skus.singleOrNull { it.id == line.skuId } ?: throw CouiMallFailure("STOCK")
        if (fresh.saleFlag != "1" || fresh.maximum(sku)?.let { line.quantity <= it } != true) throw CouiMallFailure("STOCK")
        val before = CouiMallContract.cart(request("mall_cart").data)
        // Existing-line add semantics are not captured; an ambiguous add to it must stay reserved.
        val existing = before.any { it.product.id == line.productId && it.skuId == line.skuId }
        val expected = if (existing) "add:" + fingerprint(body.toString()) else "cart:" + cartFingerprint(before +
            CouiMallCartLine("pending", fresh.product, line.skuId, sku.description, line.quantity, sku.stock, fresh.limitType, fresh.limit, fresh.remaining))
        mutate("cart", expected, "mall_cart_add", body = body) { data ->
            data is Number && data.toString().toBigDecimalOrNull()?.let { it.signum() >= 0 && runCatching { it.intValueExact() }.isSuccess } == true
        }
        readCart()
    }
    fun cartQuantity(row: CouiMallCartLine, value: Int) = run {
        requireWritable()
        val before = CouiMallContract.cart(request("mall_cart").data)
        val current = before.singleOrNull { it.id == row.id && it.skuId == row.skuId && it.product.id == row.product.id }
            ?: throw CouiMallFailure("STALE")
        val body = CouiMallContract.quantity(current, value)
        if (current.quantity != value) mutate("cart", "cart:" + cartFingerprint(before.map { if (it.id == current.id) it.copy(quantity = value) else it }),
            "mall_cart_quantity", body = body)
        readCart()
    }
    /** Cart rows are re-specified in a bottom sheet, so the SKU list of one product is read on demand. */
    var cartEdit by mutableStateOf<CouiMallDetail?>(null); private set
    fun editCartLine(row: CouiMallCartLine) = run { cartEdit = null; cartEdit = readDetail(row.product.id) }
    /** Quantity and SKU move together: the captured cart write carries uuid + skuId + quantity. */
    fun cartLine(row: CouiMallCartLine, skuId: String, value: Int) = run {
        requireWritable()
        val before = CouiMallContract.cart(request("mall_cart").data)
        val current = before.singleOrNull { it.id == row.id && it.skuId == row.skuId && it.product.id == row.product.id }
            ?: throw CouiMallFailure("STALE")
        val fresh = readDetail(current.product.id)
        val sku = fresh.skus.singleOrNull { it.id == skuId } ?: throw CouiMallFailure("STOCK")
        if (fresh.saleFlag != "1" || fresh.maximum(sku)?.let { value <= it } != true) throw CouiMallFailure("STOCK")
        val body = CouiMallContract.quantity(current, skuId, value)
        if (current.skuId != skuId || current.quantity != value) mutate("cart",
            "cart:" + cartFingerprint(before.map { if (it.id == current.id) it.copy(skuId = skuId, quantity = value) else it }),
            "mall_cart_quantity", body = body)
        readCart()
    }
    fun removeCart(rows: List<CouiMallCartLine>) = run {
        requireWritable()
        val before = CouiMallContract.cart(request("mall_cart").data)
        require(rows.isNotEmpty() && rows.map { it.id }.distinct().size == rows.size)
        val selected = rows.map { row -> before.singleOrNull { it.id == row.id && it.product.id == row.product.id && it.skuId == row.skuId }
            ?: throw CouiMallFailure("STALE") }
        val expected = before.filterNot { current -> selected.any { it.id == current.id } }
        mutate("cart", "cart:" + cartFingerprint(expected), "mall_cart_remove", body = CouiMallContract.removeCart(selected))
        readCart()
    }
    fun calculateCart(rows: List<CouiMallCartLine>) = run {
        cartQuote = null
        val data = request("mall_cart_discount", body = CouiMallContract.cartDiscount(rows)).obj()
        cartQuote = CouiMallContract.cartQuote(data, rows)
    }
    private suspend fun readAddresses() {
        addresses = null
        val next = CouiMallContract.addresses(request("mall_addresses").data)
        require(next.map { it.id }.distinct().size == next.size)
        addresses = next
        val pending = journal.pending(identity.accountId, "address")
        val resolved = when {
            pending?.startsWith("save:") == true -> next.count { addressFingerprint(it) == pending.removePrefix("save:") } == 1
            pending?.startsWith("default:") == true -> next.count { it.default && fingerprint(it.id) == pending.removePrefix("default:") } == 1
            pending?.startsWith("delete:") == true -> next.none { fingerprint(it.id) == pending.removePrefix("delete:") }
            else -> false
        }
        if (resolved) journal.clear(identity.accountId, "address")
        syncJournal()
        val selected = next.firstOrNull { it.id == selectedAddress?.id } ?: next.firstOrNull { it.default } ?: next.firstOrNull()
        if (selected != selectedAddress) invalidateQuote()
        selectedAddress = selected
    }
    fun addresses() = run { readAddresses() }
    fun selectAddress(address: CouiMallAddress) { if (!busy && addresses.orEmpty().contains(address)) { selectedAddress = address; invalidateQuote() } }
    fun saveAddress(address: CouiMallAddress) = run {
        requireWritable()
        val body = CouiMallContract.addressBody(address)
        readAddresses()
        if (address.id.isNotBlank() && addresses.orEmpty().none { it.id == address.id }) throw CouiMallFailure("STALE")
        if (addresses.orEmpty().none { addressFingerprint(it) == addressFingerprint(address) && (address.id.isBlank() || it.id == address.id) })
            mutate("address", "save:" + addressFingerprint(address), "mall_address_save", body = body)
        readAddresses()
    }
    fun defaultAddress(address: CouiMallAddress) = run {
        requireWritable()
        val body = CouiMallContract.defaultAddress(address)
        readAddresses()
        val current = addresses.orEmpty().singleOrNull { it.id == address.id } ?: throw CouiMallFailure("STALE")
        if (!current.default) mutate("address", "default:" + fingerprint(address.id), "mall_address_default", body = body)
        readAddresses()
    }
    fun deleteAddress(address: CouiMallAddress) = run {
        requireWritable()
        require(address.id.isNotBlank())
        readAddresses()
        if (addresses.orEmpty().any { it.id == address.id })
            mutate("address", "delete:" + fingerprint(address.id), "mall_address_delete", mapOf("uuid" to address.id))
        readAddresses()
    }
    fun checkout(lines: List<CouiMallOrderLine>) = run {
        requireWritable()
        require(lines.isNotEmpty() && lines.all { it.quantity > 0 } && lines.map { it.productId to it.skuId }.distinct().size == lines.size)
        orderLines = lines.toList(); requestedIntegral = BigDecimal.ZERO; orderId = ""
        invalidateQuote(); readAddresses(); totals()
    }
    private fun invalidateQuote() { revision += 1; quote = null; quoteAt = 0L }
    fun integral(value: BigDecimal) { if (!busy && value.signum() >= 0) { requestedIntegral = value; invalidateQuote() } }
    fun calculateOrder() = run {
        requireWritable()
        quote = null
        if (orderId.isNotBlank()) throw CouiMallFailure("QUOTE")
        if (orderLines.isEmpty() || selectedAddress?.valid() != true) throw CouiMallFailure("ADDRESS")
        // Re-read availability; exact prices and the final amount always come from the calculation endpoint.
        orderLines.forEach { line ->
            val fresh = readDetail(line.productId)
            val sku = fresh.skus.singleOrNull { it.id == line.skuId } ?: throw CouiMallFailure("STOCK")
            if (fresh.saleFlag != "1" || fresh.maximum(sku)?.let { line.quantity <= it } != true) throw CouiMallFailure("STOCK")
        }
        val result = CouiMallContract.quote(request("mall_order_discount", body = CouiMallContract.orderDiscount(orderLines, requestedIntegral)).data, orderLines)
        quote = result; quoteAt = System.nanoTime()
    }
    /** Called only by the order confirmation dialog. An unknown result disables duplicate submission. */
    fun createOrder() = run {
        requireWritable()
        if (orderId.isNotBlank()) throw CouiMallFailure("QUOTE")
        val captured = quote ?: throw CouiMallFailure("QUOTE")
        val address = selectedAddress ?: throw CouiMallFailure("ADDRESS")
        if (quoteAt == 0L || System.nanoTime() - quoteAt > 120_000_000_000L) throw CouiMallFailure("QUOTE")
        val body = CouiMallContract.createOrder(orderLines, address, captured)
        val capturedRevision = revision
        val freshAddresses = CouiMallContract.addresses(request("mall_addresses").data)
        if (freshAddresses.singleOrNull { it.id == address.id } != address) { invalidateQuote(); throw CouiMallFailure("ADDRESS") }
        val check = request("mall_order_check", body = CouiMallContract.orderCheck(orderLines, captured.integral))
        if (check.data != true || capturedRevision != revision || !active()) throw CouiMallFailure("QUOTE")
        val result = mutate("order", fingerprint(body.toString()), "mall_order_create", body = body) { data ->
            runCatching { CouiMallContract.createdOrder(data) }.isSuccess
        }
        orderId = CouiMallContract.createdOrder(result.data)
        quote = null; quoteAt = 0L
    }
    fun ledger(more: Boolean = false) = run {
        if (!more) { ledger = null; ledgerPage = 0; ledgerMore = true }
        val total = request("integral_total").obj()
        totalPoints = CouiMallContract.number(total, "availableIntegralTotal") ?: CouiMallContract.number(total, "integralTotal")
        val id = CouiMallContract.id(total, "uuid")
        val nextPage = ledgerPage + 1
        val reply = request("integral_detail", mapOf("integralId" to id, "page" to nextPage.toString()))
        val rows = when (val data = reply.data) {
            is org.json.JSONArray -> CouiMallContract.objects(data)
            is JSONObject -> CouiMallContract.objects(data.opt("list"))
            else -> throw CouiMallFailure("MALFORMED")
        }
        if (rows.any { CouiMallContract.text(it, "name").isBlank() || CouiMallContract.text(it, "integralScore").toBigDecimalOrNull() == null })
            throw CouiMallFailure("MALFORMED")
        ledger = rows
        ledgerPage = 1; ledgerMore = false
    }
    // Order browsing is read-only: no journal entry, no write uncertainty, and a stale tab simply reloads.
    var orderList by mutableStateOf<List<CouiMallOrder>?>(null); private set
    var orderFilter by mutableStateOf(0); private set
    var orderPage by mutableStateOf(0); private set
    var orderMore by mutableStateOf(false); private set
    var orderDetail by mutableStateOf<CouiMallOrderDetail?>(null); private set
    fun orders(status: Int = 0, more: Boolean = false) = run {
        require(status in 0..5)
        if (!more || status != orderFilter) { orderList = null; orderPage = 0; orderMore = false }
        orderFilter = status
        val nextPage = orderPage + 1
        val reply = request("mall_orders", mapOf("page" to nextPage.toString(), "status" to status.toString()))
        val rows = CouiMallContract.orders(reply.data)
        // The capture never returns more than one page worth; a shorter page ends the list.
        require(rows.size <= 10)
        val known = if (more) orderList.orEmpty() else emptyList()
        orderList = (known + rows.filterNot { row -> known.any { it.id == row.id } }).distinctBy { it.id }
        orderPage = nextPage
        orderMore = rows.size >= 10
    }
    fun order(id: String) = run {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        orderDetail = null
        orderDetail = CouiMallContract.orderDetail(id, request("mall_order_detail", mapOf("orderId" to id)).data)
    }
}
