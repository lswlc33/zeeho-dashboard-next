package io.github.lswlc33.zeehocoui.data

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.platform.MallHostPort
import io.github.lswlc33.zeehocoui.platform.MallRegion
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal enum class MallReviewKind { AddCart, EditCart, RemoveCart, SaveAddress, DefaultAddress, DeleteAddress, CreateOrder }
internal class MallReview(
    val kind: MallReviewKind, val summary: String, val ticket: AppFeatureWriteTicket, val slot: String, val expected: String,
    val accepted: (JsonElement?) -> Boolean, val beforeSend: suspend () -> Unit, val after: suspend (JsonElement?) -> Unit,
)

/** One page lifetime, captured account and vehicle epochs, and explicit one-use mutation reviews. */
@Stable
internal class MallSession(val repository: AppRepository, val host: MallHostPort, private val scope: CoroutineScope) {
    val identity = repository.captureFeatureIdentity()
    private var open = true
    private var operation: Job? = null
    private var reviewGeneration = 0L
    private var operationReviewGeneration = 0L
    private val images = mutableSetOf<String>()
    // Lazy list items are disposed when they leave the viewport. Keep successful bitmaps
    // with the identity-scoped session so returning to a row renders the existing image
    // immediately instead of flashing an empty placeholder while the host is queried again.
    private val imageCache = mutableStateMapOf<String, androidx.compose.ui.graphics.ImageBitmap>()
    private val imageCacheOrder = mutableListOf<String>()
    private val imageMutex = Mutex()
    private val imageLoads = mutableMapOf<String, Deferred<androidx.compose.ui.graphics.ImageBitmap?>>()
    private val maxImageCacheEntries = 64
    var busy by mutableStateOf(false); private set
    var failure by mutableStateOf(""); private set
    var journalReady by mutableStateOf(false); private set
    var writeUncertain by mutableStateOf(false); private set
    var orderUncertain by mutableStateOf(false); private set
    var review by mutableStateOf<MallReview?>(null); private set
    var regions by mutableStateOf<List<MallRegion>>(emptyList()); private set
    var categories by mutableStateOf<List<MallCategory>?>(null); private set
    var category by mutableStateOf(""); private set
    var products by mutableStateOf<List<MallProduct>?>(null); private set
    var productsCategory by mutableStateOf<String?>(null); private set
    var productTotal by mutableStateOf(0); private set
    private var productPage = 0
    var detail by mutableStateOf<MallDetail?>(null); private set
    var cart by mutableStateOf<List<MallCartLine>?>(null); private set
    var cartQuote by mutableStateOf<List<MallCartLine>?>(null); private set
    var cartCount by mutableStateOf<Int?>(null); private set
    var cartEdit by mutableStateOf<MallDetail?>(null); private set
    var addresses by mutableStateOf<List<MallAddress>?>(null); private set
    var selectedAddress by mutableStateOf<MallAddress?>(null); private set
    var totalPoints by mutableStateOf<String?>(null); private set
    var ledger by mutableStateOf<List<MallLedgerRow>?>(null); private set
    var orderLines by mutableStateOf<List<MallOrderLine>>(emptyList()); private set
    var requestedIntegral by mutableStateOf("0"); private set
    var quote by mutableStateOf<MallQuote?>(null); private set
    private var quoteAt: TimeMark? = null
    private var revision = 0L
    var orderId by mutableStateOf(""); private set
    var orderList by mutableStateOf<List<MallOrder>?>(null); private set
    var orderListFilter by mutableStateOf<Int?>(null); private set
    var orderFilter by mutableStateOf(0); private set
    private var orderPage = 0
    var orderMore by mutableStateOf(false); private set
    var orderDetail by mutableStateOf<MallOrderDetail?>(null); private set
    val writable get() = host.durableWrites && journalReady && current() && !busy && !writeUncertain && !orderUncertain

    fun current(): Boolean = open && repository.featureIdentityCurrent(identity)
    private fun guard() { if (!current()) throw CancellationException("mall_identity_changed") }
    fun close() {
        open = false
        dismissReview()
        operation?.cancel()
        imageLoads.values.forEach { it.cancel() }
        imageLoads.clear()
        imageCache.clear()
        imageCacheOrder.clear()
        images.clear()
    }
    fun dismissReview() { reviewGeneration++; review?.let { repository.cancelFeatureWrite(it.ticket.id) }; review = null }
    private fun launch(block: suspend () -> Unit) {
        if (busy || !current()) return
        busy = true; failure = ""
        operationReviewGeneration = reviewGeneration
        operation = scope.launch {
            try { guard(); syncJournal(); block(); guard() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (current()) failure = (error as? MallFailure)?.reason ?: (error as? AppFailure)?.code ?: "MALFORMED" }
            finally { busy = false }
        }
    }
    private suspend fun read(id: String, params: Map<String, String> = emptyMap(), body: JsonObject? = null): AppReply {
        guard(); val reply = repository.callFeature(identity, id, params, body); guard()
        if (!reply.ok || reply.auth) throw MallFailure(if (reply.auth) "AUTH" else "REQUEST")
        return reply
    }
    private suspend fun syncJournal() {
        if (!host.durableWrites) { journalReady = false; return }
        val order = host.pending(identity.accountId, "order")
        val cart = host.pending(identity.accountId, "cart")
        val address = host.pending(identity.accountId, "address")
        guard(); orderUncertain = order != null; writeUncertain = cart != null || address != null; journalReady = true
    }
    private suspend fun requireWritable() {
        syncJournal()
        if (!host.durableWrites || !journalReady) throw MallFailure("HOST")
        if (orderUncertain) throw MallFailure("ORDER_UNKNOWN")
        if (writeUncertain) throw MallFailure("WRITE_UNKNOWN")
        guard()
    }
    private fun fingerprint(value: String) = repository.featureSha256(value.encodeToByteArray())
    private fun cartFingerprint(rows: List<MallCartLine>) = fingerprint(rows.map {
        listOf(it.product.id, it.skuId, it.quantity.toString()).joinToString("|")
    }.sorted().joinToString("\n"))
    private fun addressFingerprint(row: MallAddress) = fingerprint(listOf(row.name.trim(), row.phone.trim(), row.province.trim(),
        row.city.trim(), row.region.trim(), row.detail.trim(), row.default.toString()).joinToString("\n"))
    private suspend fun clear(slot: String) {
        if (!host.clear(identity.accountId, slot)) throw MallFailure(if (slot == "order") "ORDER_UNKNOWN" else "WRITE_UNKNOWN")
        syncJournal()
    }
    private fun authorize(product: MallProduct) { if (product.image.isNotBlank()) images += product.image }
    private fun authorize(detail: MallDetail) { authorize(detail.product); images += detail.images; detail.skus.forEach { if (it.image.isNotBlank()) images += it.image } }

    /** Snapshot read used by composables so a lazy item can render a cached bitmap immediately. */
    fun cachedImage(url: String): androidx.compose.ui.graphics.ImageBitmap? = imageCache[url]

    private suspend fun loadImage(url: String): androidx.compose.ui.graphics.ImageBitmap? {
        val bitmap = try {
            host.image(url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        guard()
        if (bitmap != null) imageMutex.withLock {
            imageCache.remove(url)
            imageCache[url] = bitmap
            imageCacheOrder.remove(url)
            imageCacheOrder += url
            while (imageCacheOrder.size > maxImageCacheEntries) {
                imageCacheOrder.removeFirstOrNull()?.let(imageCache::remove)
            }
        }
        return bitmap
    }

    suspend fun image(url: String): androidx.compose.ui.graphics.ImageBitmap? {
        guard()
        if (url !in images) return null
        val cached = imageMutex.withLock {
            imageCache[url]?.also {
                imageCacheOrder.remove(url)
                imageCacheOrder += url
            }
        }
        if (cached != null) return cached
        val load = imageMutex.withLock {
            imageLoads[url] ?: run {
                lateinit var created: Deferred<androidx.compose.ui.graphics.ImageBitmap?>
                created = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        loadImage(url)
                    } finally {
                        imageMutex.withLock { if (imageLoads[url] === created) imageLoads.remove(url) }
                    }
                }
                imageLoads[url] = created
                created
            }
        }
        load.start()
        return load.await().also { guard() }
    }
    private suspend fun totals() {
        val total = MallContract.obj(read("integral_total").data)
        totalPoints = MallContract.amount(total, "availableIntegralTotal") ?: MallContract.amount(total, "integralTotal")
        cartCount = (read("mall_cart_count").data as? JsonPrimitive)?.content?.let { MallContract.decimal(it)?.toIntOrNull() }?.takeIf { it >= 0 }
    }
    fun browse() = launch {
        if (regions.isEmpty()) { val table = host.regions(); guard(); regions = table }
        val next = MallContract.categories(read("mall_categories").data)
        categories = next
        category = category.takeIf { value -> next.any { it.id == value } } ?: next.firstOrNull()?.id.orEmpty()
        if (category.isNotBlank()) loadProducts(category, false) else { products = emptyList(); productsCategory = category; productTotal = 0; productPage = 1 }
        totals()
    }
    private suspend fun loadProducts(id: String, more: Boolean) {
        val page = if (more) productPage + 1 else 1
        val next = MallContract.products(read("mall_products", mapOf("productCategoryId" to id, "page" to page.toString())).data)
        products = (if (more) products.orEmpty() + next.products else next.products).distinctBy { it.id }
        next.products.forEach(::authorize); productsCategory = id; category = id; productTotal = next.total; productPage = page
    }
    fun category(id: String) = launch { require(categories.orEmpty().any { it.id == id }); category = id; loadProducts(id, false) }
    fun moreProducts() = launch { if (category.isNotBlank() && products.orEmpty().size < productTotal) loadProducts(category, true) }
    private suspend fun readDetail(id: String): MallDetail = MallContract.detail(id, read("mall_detail", mapOf("productId" to id)).data,
        read("mall_skus", mapOf("productId" to id)).data).also(::authorize)
    fun detail(id: String) = launch { detail = readDetail(id) }
    private suspend fun validateLine(line: MallOrderLine): MallDetail {
        val fresh = readDetail(line.productId)
        val sku = fresh.skus.singleOrNull { it.id == line.skuId } ?: throw MallFailure("STOCK")
        if (fresh.saleFlag != "1" || line.quantity < 1 || fresh.maximum(sku)?.let { line.quantity <= it } != true) throw MallFailure("STOCK")
        return fresh
    }
    private fun invalidateQuote() { revision++; quote = null; quoteAt = null }
    private suspend fun readCart() {
        cartQuote = null; invalidateQuote()
        val next = MallContract.cart(read("mall_cart").data); cart = next; next.forEach { authorize(it.product) }
        if (host.durableWrites && host.pending(identity.accountId, "cart") == "cart:" + cartFingerprint(next)) clear("cart")
        syncJournal()
        cartCount = (read("mall_cart_count").data as? JsonPrimitive)?.content?.let { MallContract.decimal(it)?.toIntOrNull() }
    }
    fun cart() = launch { readCart() }
    fun editCart(row: MallCartLine) = launch { cartEdit = null; cartEdit = readDetail(row.product.id) }
    private suspend fun freshCart(expected: List<MallCartLine>) {
        val next = MallContract.cart(read("mall_cart").data)
        if (cartFingerprint(next) != cartFingerprint(expected)) throw MallFailure("STALE")
    }
    private suspend fun offer(kind: MallReviewKind, summary: String, slot: String, expected: String, endpoint: String,
        params: Map<String, String> = emptyMap(), body: JsonObject? = null, accepted: (JsonElement?) -> Boolean = { it == JsonPrimitive(true) },
        beforeSend: suspend () -> Unit = {}, after: suspend (JsonElement?) -> Unit) {
        requireWritable()
        val generation = operationReviewGeneration
        if (generation != reviewGeneration) return
        review?.let { repository.cancelFeatureWrite(it.ticket.id) }; review = null
        val ticket = repository.prepareFeatureWrite(identity, endpoint, params, body)
        if (!current() || generation != reviewGeneration) { repository.cancelFeatureWrite(ticket.id); guard(); return }
        review = MallReview(kind, summary, ticket, slot, expected, accepted, beforeSend, after)
    }
    /** The only path that consumes a write ticket; invoked by the visible confirmation dialog. */
    fun confirmReview() {
        val held = review ?: return
        if (busy || !current()) return
        review = null
        launch {
            try {
                requireWritable(); held.beforeSend(); guard()
                if (!host.reserve(identity.accountId, held.slot, held.expected)) throw MallFailure("WRITE_UNKNOWN")
                // Cancellation or identity change from here keeps the durable reservation.
                syncJournal(); guard()
                val reply = try { repository.confirmFeatureWrite(held.ticket.id) } catch (failure: AppFailure) {
                    // These two codes are thrown locally before dispatch; no uncertain write exists.
                    // Cancellation, transport failures and stale late replies retain the reservation.
                    if (failure.code in setOf("CONFIRMATION_EXPIRED", "CONFIRMATION_REQUIRED")) clear(held.slot)
                    throw failure
                }
                guard()
                // AppTransport preserves only success envelope code 10000. Other vendor codes
                // become SERVER_REJECTED, also used for a missing/invalid envelope code.
                // Only a parsed success envelope explicitly returning false proves rejection;
                // HTTP status, auth and local parser/size/network codes cannot release this slot.
                val definiteReject = reply.http in 200..299 && reply.ok && !reply.auth &&
                    reply.code == "10000" && reply.data == JsonPrimitive(false)
                if (definiteReject) { clear(held.slot); throw MallFailure(if (reply.auth) "AUTH" else "REQUEST") }
                if (!reply.ok || reply.auth || !held.accepted(reply.data)) throw MallFailure(if (held.slot == "order") "ORDER_UNKNOWN" else "WRITE_UNKNOWN")
                clear(held.slot); held.after(reply.data)
            } finally { repository.cancelFeatureWrite(held.ticket.id) }
        }
    }
    fun offerAdd(line: MallOrderLine) = launch {
        requireWritable(); val fresh = validateLine(line)
        val sku = fresh.skus.single { it.id == line.skuId }
        val before = MallContract.cart(read("mall_cart").data)
        val body = MallContract.addCart(line)
        val expected = if (before.any { it.product.id == line.productId && it.skuId == line.skuId }) "add:" + fingerprint(body.toString()) else
            "cart:" + cartFingerprint(before + MallCartLine("pending", fresh.product, line.skuId, sku.description, line.quantity, sku.stock, fresh.limitType, fresh.limit, fresh.remaining))
        offer(MallReviewKind.AddCart, listOf(line.name, sku.description, line.quantity.toString()).joinToString(" · "), "cart", expected, "mall_cart_add", body = body,
            accepted = { it is JsonPrimitive && !it.isString && MallContract.decimal(it.content)?.toIntOrNull()?.let { n -> n >= 0 } == true },
            beforeSend = { freshCart(before); validateLine(line) }, after = { readCart() })
    }
    fun offerCartLine(row: MallCartLine, skuId: String, count: Int) = launch {
        requireWritable(); val before = MallContract.cart(read("mall_cart").data)
        val current = before.singleOrNull { it.id == row.id && it.product.id == row.product.id && it.skuId == row.skuId } ?: throw MallFailure("STALE")
        val line = current.orderLine().copy(skuId = skuId, quantity = count); validateLine(line)
        require(current.skuId != skuId || current.quantity != count)
        offer(MallReviewKind.EditCart, listOf(row.product.name, detailSkuName(skuId), count.toString()).joinToString(" · "), "cart",
            "cart:" + cartFingerprint(before.map { if (it.id == current.id) it.copy(skuId = skuId, quantity = count) else it }),
            "mall_cart_quantity", body = MallContract.quantity(current, skuId, count),
            beforeSend = { freshCart(before); validateLine(line) }, after = { readCart() })
    }
    private fun detailSkuName(id: String) = cartEdit?.skus?.singleOrNull { it.id == id }?.description.orEmpty()
    fun offerRemove(rows: List<MallCartLine>) = launch {
        requireWritable(); val before = MallContract.cart(read("mall_cart").data)
        require(rows.isNotEmpty() && rows.map { it.id }.distinct().size == rows.size)
        val targets = rows.map { selected -> before.singleOrNull { it.id == selected.id && it.product.id == selected.product.id && it.skuId == selected.skuId } ?: throw MallFailure("STALE") }
        // Removal is SKU-addressed; do not silently remove an unselected duplicate row.
        require(before.none { row -> targets.any { it.skuId == row.skuId } && targets.none { it.id == row.id } })
        val remaining = before.filterNot { row -> targets.any { it.skuId == row.skuId } }
        offer(MallReviewKind.RemoveCart, targets.joinToString("\n") { it.product.name + " · " + it.quantity }, "cart",
            "cart:" + cartFingerprint(remaining), "mall_cart_remove", body = MallContract.removeCart(targets),
            beforeSend = { freshCart(before) }, after = { readCart() })
    }
    fun calculateCart(rows: List<MallCartLine>) = launch {
        cartQuote = null; freshCart(cart.orEmpty())
        cartQuote = MallContract.cartQuote(read("mall_cart_discount", body = MallContract.cartDiscount(rows)).data, rows)
    }
    private suspend fun readAddresses() {
        val next = MallContract.addresses(read("mall_addresses").data); addresses = next
        if (host.durableWrites) {
            val pending = host.pending(identity.accountId, "address")
            val resolved = when {
                pending?.startsWith("save:") == true -> next.count { addressFingerprint(it) == pending.removePrefix("save:") } == 1
                pending?.startsWith("default:") == true -> next.count { it.default && fingerprint(it.id) == pending.removePrefix("default:") } == 1
                pending?.startsWith("delete:") == true -> next.none { fingerprint(it.id) == pending.removePrefix("delete:") }
                else -> false
            }
            if (resolved) clear("address")
        }
        syncJournal()
        val selected = next.firstOrNull { it.id == selectedAddress?.id } ?: next.firstOrNull { it.default } ?: next.firstOrNull()
        if (selected != selectedAddress) invalidateQuote()
        selectedAddress = selected
    }
    fun addresses() = launch {
        if (regions.isEmpty()) { val next = host.regions(); guard(); regions = next }
        readAddresses()
    }
    fun selectAddress(address: MallAddress) { if (!busy && addresses.orEmpty().contains(address) && selectedAddress != address) { selectedAddress = address; invalidateQuote() } }
    fun offerSave(address: MallAddress) = launch {
        requireWritable(); val body = MallContract.addressBody(address); readAddresses()
        val previous = addresses.orEmpty().singleOrNull { it.id == address.id }
        if (address.id.isNotBlank() && previous == null) throw MallFailure("STALE")
        offer(MallReviewKind.SaveAddress, address.name + " · " + address.phone + "\n" + address.formatted, "address",
            "save:" + addressFingerprint(address), "mall_address_save", body = body,
            beforeSend = {
                val fresh = MallContract.addresses(read("mall_addresses").data)
                if (address.id.isNotBlank() && fresh.singleOrNull { it.id == address.id } != previous) throw MallFailure("STALE")
                if (address.id.isBlank() && fresh.any { addressFingerprint(it) == addressFingerprint(address) }) throw MallFailure("STALE")
            }, after = { readAddresses() })
    }
    fun offerDefault(address: MallAddress) = launch {
        requireWritable(); readAddresses()
        val current = addresses.orEmpty().singleOrNull { it.id == address.id } ?: throw MallFailure("STALE")
        if (current.default) return@launch
        offer(MallReviewKind.DefaultAddress, current.name + " · " + current.phone + "\n" + current.formatted, "address", "default:" + fingerprint(current.id),
            "mall_address_default", body = MallContract.defaultAddress(current), beforeSend = {
                if (MallContract.addresses(read("mall_addresses").data).singleOrNull { it.id == current.id } != current) throw MallFailure("STALE")
            }, after = { readAddresses() })
    }
    fun offerDelete(address: MallAddress) = launch {
        requireWritable(); readAddresses()
        val current = addresses.orEmpty().singleOrNull { it.id == address.id } ?: throw MallFailure("STALE")
        offer(MallReviewKind.DeleteAddress, current.name + " · " + current.phone + "\n" + current.formatted, "address", "delete:" + fingerprint(current.id),
            "mall_address_delete", params = mapOf("uuid" to current.id), beforeSend = {
                if (MallContract.addresses(read("mall_addresses").data).singleOrNull { it.id == current.id } != current) throw MallFailure("STALE")
            }, after = { readAddresses() })
    }
    fun checkout(lines: List<MallOrderLine>) = launch {
        requireWritable(); require(lines.isNotEmpty() && lines.all { it.quantity > 0 } && lines.map { it.productId to it.skuId }.distinct().size == lines.size)
        orderLines = lines.toList(); requestedIntegral = "0"; orderId = ""; invalidateQuote(); readAddresses(); totals()
    }
    fun integral(value: String) { if (!busy && MallContract.decimal(value) != null) { requestedIntegral = MallContract.decimal(value)!!; invalidateQuote() } }
    fun calculateOrder() = launch {
        requireWritable(); quote = null; quoteAt = null
        if (orderId.isNotBlank()) throw MallFailure("QUOTE")
        if (orderLines.isEmpty() || selectedAddress?.valid() != true) throw MallFailure("ADDRESS")
        orderLines.forEach { validateLine(it) }
        val next = MallContract.quote(read("mall_order_discount", body = MallContract.orderDiscount(orderLines, requestedIntegral)).data, orderLines)
        quote = next; quoteAt = TimeSource.Monotonic.markNow()
    }
    private fun freshQuote() {
        if (orderId.isNotBlank() || quoteAt?.elapsedNow()?.inWholeMilliseconds?.let { it in 0..120_000 } != true) throw MallFailure("QUOTE")
    }
    fun offerOrder() = launch {
        requireWritable(); freshQuote()
        val captured = quote ?: throw MallFailure("QUOTE")
        val address = selectedAddress ?: throw MallFailure("ADDRESS")
        val capturedRevision = revision
        val body = MallContract.createOrder(orderLines, address, captured)
        offer(MallReviewKind.CreateOrder, orderLines.joinToString("\n") { it.name + " · " + it.quantity } + "\n" + address.name + " · " + address.phone + "\n" + address.formatted,
            "order", fingerprint(body.toString()), "mall_order_create", body = body,
            accepted = { runCatching { MallContract.createdOrder(it) }.isSuccess }, beforeSend = {
                freshQuote(); if (revision != capturedRevision || quote != captured || selectedAddress != address) throw MallFailure("QUOTE")
                if (MallContract.addresses(read("mall_addresses").data).singleOrNull { it.id == address.id } != address) { invalidateQuote(); throw MallFailure("ADDRESS") }
                orderLines.forEach { validateLine(it) }
                if (read("mall_order_check", body = MallContract.orderCheck(orderLines, captured.integral)).data != JsonPrimitive(true)) throw MallFailure("QUOTE")
                freshQuote()
            }, after = { orderId = MallContract.createdOrder(it); invalidateQuote() })
    }
    fun ledger() = launch {
        val total = MallContract.obj(read("integral_total").data)
        totalPoints = MallContract.amount(total, "availableIntegralTotal") ?: MallContract.amount(total, "integralTotal")
        ledger = MallContract.ledger(read("integral_detail", mapOf("integralId" to MallContract.id(total, "uuid"), "page" to "1")).data)
    }
    fun orders(status: Int = 0, more: Boolean = false) = launch {
        require(status in 0..4)
        orderFilter = status
        val page = if (more && orderListFilter == status) orderPage + 1 else 1
        val next = MallContract.orders(read("mall_orders", mapOf("page" to page.toString(), "status" to status.toString())).data)
        next.forEach { row -> row.items.forEach { if (it.image.isNotBlank()) images += it.image } }
        orderList = ((if (page > 1) orderList.orEmpty() else emptyList()) + next).distinctBy { it.id }
        orderListFilter = status
        orderPage = page; orderMore = next.size >= 10
    }
    fun order(id: String) = launch {
        orderDetail = MallContract.orderDetail(id, read("mall_order_detail", mapOf("orderId" to id)).data).also { row ->
            row.order.items.forEach { if (it.image.isNotBlank()) images += it.image }
        }
    }
    fun reconcile() = launch { readCart(); readAddresses(); syncJournal() }
}
