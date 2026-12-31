package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

// All identifiers, credentials, addresses and prices below are synthetic. No transport is compiled.
internal data class MallCall(val id: String, val values: Map<String, String>, val body: JSONObject?, val current: () -> Boolean)
internal class CouiRepository(initial: CouiState) {
    val state = MutableStateFlow(initial)
    val calls = mutableListOf<MallCall>()
    var respond: suspend (MallCall) -> CouiReply = { error("Unexpected synthetic request: " + it.id) }
    suspend fun call(id: String, values: Map<String, String> = emptyMap(), body: JSONObject? = null,
        isCurrent: () -> Boolean = { true }): CouiReply {
        val call = MallCall(id, values.toMap(), body?.let { JSONObject(it.toString()) }, isCurrent)
        calls += call
        return respond(call)
    }
    fun count(id: String) = calls.count { it.id == id }
}

private fun obj(vararg pairs: Pair<String, Any?>) = JSONObject().also { row -> pairs.forEach { row.put(it.first, it.second ?: JSONObject.NULL) } }
private fun array(vararg rows: Any?) = JSONArray().also { result -> rows.forEach { result.put(it ?: JSONObject.NULL) } }
private fun copy(row: JSONObject) = JSONObject(row.toString())
private fun decimal(value: String) = BigDecimal(value)
private fun ok(data: Any?) = CouiReply(ok = true, code = "10000", data = data, http = 200)
private fun lost() = CouiReply(code = "NETWORK", http = 0)
private fun expect(condition: Boolean, message: String) { if (!condition) throw AssertionError(message) }
private fun <T> equal(actual: T, expected: T, message: String = "value") = expect(actual == expected, message + ": expected " + expected + ", got " + actual)
private fun rejects(message: String, block: () -> Unit) {
    val failure = runCatching(block).exceptionOrNull()
    expect(failure is CouiMallFailure || failure is IllegalArgumentException, message + " must reject malformed input, got " + failure)
}
// Numeric JSON values compare by decimal value; scalar types, exact keys, nesting and array order remain strict.
private fun jsonValue(value: Any?): Any? = when (value) {
    null, JSONObject.NULL -> null
    is JSONObject -> value.keys().asSequence().toList().sorted().associateWith { jsonValue(value.opt(it)) }
    is JSONArray -> (0 until value.length()).map { jsonValue(value.opt(it)) }
    is Number -> "NUMBER:" + value.toString().toBigDecimal().stripTrailingZeros().toPlainString()
    is String -> "STRING:" + value
    is Boolean -> value
    else -> error("Unexpected JSON scalar")
}
private fun schema(actual: JSONObject, expected: String) = equal(jsonValue(actual), jsonValue(JSONObject(expected)), "captured JSON schema")

private val first = CouiMallOrderLine("7101", "Synthetic helmet", "8101", 2)
private val second = CouiMallOrderLine("7102", "Synthetic gloves", "8102", 1)
private val selection = listOf(first, second)
private val address = CouiMallAddress("5101", "Synthetic recipient", "+1234567890", "Test province", "Test city", "Test region", "Synthetic street 12", true)
private fun addressRow(value: CouiMallAddress = address) = obj("uuid" to value.id, "receiveName" to value.name,
    "receivePhone" to value.phone, "province" to value.province, "city" to value.city, "region" to value.region,
    "detailAddress" to value.detail, "defaultFlag" to if (value.default) "1" else "0")
private fun productRow(id: String = first.productId) = obj("productId" to id, "productName" to "Synthetic product " + id,
    "productDisPicUrl" to "synthetic-image-" + id, "productLabel" to "Synthetic label", "saleType" to "2",
    "salePriceCash" to "19.50", "salePriceIntegral" to 12)
private fun detailRow(id: String = first.productId) = productRow(id).also { it.remove("productId"); it.put("uuid", id) }
private fun skuRow(id: String = first.skuId) = obj("uuid" to id, "attributeValueName1" to "Synthetic size",
    "attributeValueName2" to "Synthetic color", "productUrl" to "synthetic-sku-image", "stock" to 9,
    "salePriceCash" to "19.50", "salePriceIntegral" to 12, "saleType" to "2")
private fun skusRow(productId: String = first.productId, skuId: String = first.skuId) = obj("productId" to productId,
    "saleFlag" to "1", "buyLimitType" to 1, "buyLimitNumber" to 7, "remainBuyNumber" to 6, "voList" to array(skuRow(skuId)))
private fun cartRow(line: CouiMallOrderLine = first, id: String = "9101") = productRow(line.productId)
    .put("uuid", id).put("skuId", line.skuId).put("productQuantity", line.quantity).put("stock", 9)
    .put("attributeValueName1", "Synthetic size").put("attributeValueName2", "Synthetic color")
    .put("buyLimitType", 1).put("buyLimitNumber", 7).put("remainBuyNumber", 6)
private fun cartLines() = CouiMallContract.cart(array(cartRow(), cartRow(second, "9102")))
private fun pricedRow(line: CouiMallCartLine) = obj("uuid" to line.id, "productId" to line.product.id, "skuId" to line.skuId,
    "productQuantity" to line.quantity, "cashAmount" to "17.25", "integralAmount" to 8)
private fun quoteRow(lines: List<CouiMallOrderLine> = selection) = obj("cashTotalAmount" to "51.75", "integralTotalAmount" to 24,
    "cashAmount" to "50.50", "integralAmount" to 20, "shippingCost" to "1.25", "couponDiscount" to "2.50", "integralDiscount" to "0",
    "orderDetail" to JSONArray().also { result -> lines.forEach { result.put(obj("productId" to it.productId, "skuId" to it.skuId, "productQuantity" to it.quantity)) } })

private val failures = mutableListOf<String>()
private var cases = 0
private fun test(name: String, block: () -> Unit) {
    cases += 1
    try { block(); println("PASS " + name) }
    catch (failure: Throwable) { failures += name + ": " + failure; println("FAIL " + name + ": " + failure) }
}

private fun modelContracts() {
    test("order receipts require a captured nonempty String") {
        equal(CouiMallContract.createdOrder(" SYN_ORDER_01 "), "SYN_ORDER_01")
        listOf<Any?>(true, false, 7101, 1.5, BigDecimal.TEN, obj("orderId" to "SYN_ORDER_01"), array("SYN_ORDER_01"),
            null, JSONObject.NULL, "", "  ", "null", "true", "false", "invalid/id", "x".repeat(129)).forEach { value ->
            rejects("receipt " + value) { CouiMallContract.createdOrder(value) }
        }
        equal(CouiMallContract.id(obj("uuid" to 7101), "uuid"), "7101")
        listOf<Any?>(true, false, null, obj(), array(), "bad id").forEach { value ->
            rejects("identifier " + value) { CouiMallContract.id(obj("uuid" to value), "uuid") }
        }
    }
    test("unknown and legacy prices stay unknown; stock must be exact") {
        val unknown = CouiMallContract.price(obj("price" to 0, "cashAmount" to 0))
        equal(unknown.cash, null); equal(unknown.integral, null)
        listOf<Any?>(null, true, false, -1, "NaN", "Infinity", obj(), array(), "bad").forEach { value ->
            equal(CouiMallContract.number(obj("salePriceCash" to value), "salePriceCash"), null, "invalid price")
        }
        equal(CouiMallContract.number(obj("price" to "0.00"), "price")?.signum(), 0)
        listOf<Any?>(null, true, -1, "1.2", "2147483648").forEach { value -> equal(CouiMallContract.integer(obj("stock" to value), "stock"), null) }
        equal(CouiMallContract.maximum(null, 0, null, null), null)
        equal(CouiMallContract.maximum(9, null, 7, 6), null)
        equal(CouiMallContract.maximum(9, 1, null, 6), null)
        equal(CouiMallContract.maximum(9, 1, 7, null), null)
        equal(CouiMallContract.maximum(9, 1, 7, 6), 6)
        equal(CouiMallContract.maximum(0, 0, null, null), 0)
    }
    test("media arrays unwrap to a fetchable address") {
        equal(CouiMallContract.picture("https://cdn.example/a.jpg"), "https://cdn.example/a.jpg")
        equal(CouiMallContract.picture("""[{"url":"https://cdn.example/a.jpg","type":"image","status":"success"}]"""), "https://cdn.example/a.jpg")
        equal(CouiMallContract.picture("""[{"url":""},{"url":"https://cdn.example/b.jpg"}]"""), "https://cdn.example/b.jpg")
        equal(CouiMallContract.picture("""[{"url":"synthetic-inline","type":"image"}]"""), "")
        equal(CouiMallContract.picture("[]"), "")
        equal(CouiMallContract.picture("synthetic-image-1"), "")
        equal(CouiMallContract.picture(""), "")
    }
    test("captured product/detail envelopes reject legacy or mismatched identities") {
        val page = CouiMallContract.products(obj("productCount" to 1, "productList" to array(productRow())))
        equal(page.total, 1); equal(page.products.single().id, first.productId)
        listOf<Any?>(null, array(productRow()), obj("list" to array(productRow()), "total" to 1),
            obj("productCount" to 1, "productList" to array(true))).forEach { data -> rejects("legacy page") { CouiMallContract.products(data) } }
        val detail = CouiMallContract.detail(first.productId, detailRow(), skusRow())
        equal(detail.maximum(detail.skus.single()), 6)
        rejects("mismatched detail") { CouiMallContract.detail("OTHER_PRODUCT", detailRow(), skusRow()) }
        rejects("mismatched SKU product") { CouiMallContract.detail(first.productId, detailRow(), skusRow("OTHER_PRODUCT")) }
        rejects("duplicate SKU") { CouiMallContract.detail(first.productId, detailRow(), skusRow().put("voList", array(skuRow(), skuRow()))) }
    }
    test("cart write carries the swapped sku together with the new quantity") {
        val line = cartLines().first()
        schema(CouiMallContract.quantity(line, second.skuId, 4),
            """{"productId":"${line.product.id}","skuId":"${second.skuId}","productQuantity":4,"uuid":"${line.id}"}""")
        rejects("zero quantity sku swap") { CouiMallContract.quantity(line, second.skuId, 0) }
        rejects("malformed sku swap") { CouiMallContract.quantity(line, "bad sku", 2) }
    }
    test("detail gallery reads the whole product detail sheet, not just one cover") {
        // Captured envelopes: the long sheet lives in productDetailH5, the media fields hold several
        // pictures each, and announceContent is only the return-policy notice.
        val media = """[{"url":"https://example.com/a.jpg","type":"image"},{"url":"https://example.com/b.jpg","type":"image"}]"""
        val full = detailRow()
            .put("productDetailH5", """<p><img src="https://example.com/h5-1.jpg" style="width: 100%;"><img src="https://example.com/h5-2.jpg"></p>""")
            .put("productDetPicUrl", media)
            .put("productDisPicUrl", """[{"url":"https://example.com/cover.jpg","type":"image"}]""")
            .put("announceContent", """<p><img src="https://example.com/notice.jpg"></p>""")
        equal(CouiMallContract.detail(first.productId, full, skusRow()).images,
            listOf("https://example.com/h5-1.jpg", "https://example.com/h5-2.jpg", "https://example.com/a.jpg",
                "https://example.com/b.jpg", "https://example.com/cover.jpg"), "detail gallery")
        val noticeOnly = detailRow().put("announceContent", """<p><img src="https://example.com/notice.jpg"></p>""")
        equal(CouiMallContract.detail(first.productId, noticeOnly, skusRow()).images,
            listOf("https://example.com/notice.jpg"), "announcement fallback")
    }
    test("cart quantities reject missing fractional negative and Boolean data") {
        listOf<Any?>(null, 0, -1, "1.5", "2147483648", true, false, obj()).forEach { quantity ->
            rejects("cart quantity " + quantity) { CouiMallContract.cart(array(cartRow().put("productQuantity", quantity ?: JSONObject.NULL))) }
        }
        val row = CouiMallContract.cart(array(cartRow().put("stock", JSONObject.NULL))).single()
        equal(row.maximum, null)
        listOf(0, -1, 1, Int.MAX_VALUE).forEach { value -> rejects("unknown stock quantity") { CouiMallContract.quantity(row, value) } }
        val bounded = cartLines().first()
        rejects("quantity above maximum") { CouiMallContract.quantity(bounded, 7) }
        rejects("empty removal") { CouiMallContract.removeCart(emptyList()) }
    }
    test("pricing-only cart quote keeps metadata and selection order") {
        val original = cartLines()
        val result = CouiMallContract.cartQuote(obj("cartDetailList" to array(pricedRow(original[1]), pricedRow(original[0])
            .put("productName", "untrusted replacement").put("stock", 0).put("saleType", "untrusted"))), original)
        equal(result, original.map { it.copy(product = it.product.copy(price = CouiMallPrice(decimal("17.25"), decimal("8"), it.product.price.saleType))) })
        equal(original.first().product.price.cash, decimal("19.50"), "original cart not mutated")
    }
    test("cart quote rejects duplicate missing unrelated and mismatched rows") {
        val original = cartLines()
        fun rejected(rows: JSONArray) = rejects("cart quote row set") { CouiMallContract.cartQuote(obj("cartDetailList" to rows), original) }
        rejected(array(pricedRow(original[0])))
        rejected(array(pricedRow(original[0]), pricedRow(original[0])))
        rejected(array(pricedRow(original[0]), pricedRow(original[1]), pricedRow(original[1])))
        for (field in listOf("uuid", "productId", "skuId", "productQuantity")) {
            rejected(array(pricedRow(original[0]).put(field, if (field == "productQuantity") 3 else "OTHER"), pricedRow(original[1])))
            rejected(array(pricedRow(original[0]).also { it.remove(field) }, pricedRow(original[1])))
        }
        for (field in listOf("cashAmount", "integralAmount")) for (value in listOf<Any?>(null, true, -1, "bad", obj()))
            rejected(array(pricedRow(original[0]).put(field, value ?: JSONObject.NULL), pricedRow(original[1])))
        rejects("legacy cart quote envelope") { CouiMallContract.cartQuote(array(pricedRow(original[0]), pricedRow(original[1])), original) }
        rejects("duplicate selection") { CouiMallContract.cartQuote(obj("cartDetailList" to array(pricedRow(original[0]), pricedRow(original[0]))), listOf(original[0], original[0])) }
    }
    test("order quote canonicalizes server reordering without accepting duplication") {
        val quote = CouiMallContract.quote(quoteRow(selection.reversed()), selection)
        equal(quote.detail, selection); equal(quote.cash, decimal("50.50"))
        rejects("duplicate quote row") { CouiMallContract.quote(quoteRow(listOf(first, first)), selection) }
        rejects("missing quote row") { CouiMallContract.quote(quoteRow(listOf(first)), selection) }
        rejects("unknown quote SKU") { CouiMallContract.quote(quoteRow(listOf(first, second.copy(skuId = "OTHER"))), selection) }
        rejects("quantity mismatch") { CouiMallContract.quote(quoteRow(listOf(first.copy(quantity = 1), second)), selection) }
        rejects("duplicate order selection") { CouiMallContract.quote(quoteRow(listOf(first, first)), listOf(first, first)) }
        rejects("empty order selection") { CouiMallContract.quote(quoteRow(emptyList()), emptyList()) }
        listOf("cashTotalAmount", "integralTotalAmount", "cashAmount", "integralAmount", "shippingCost", "couponDiscount", "integralDiscount").forEach { key ->
            rejects("missing quote total " + key) { CouiMallContract.quote(quoteRow().also { it.remove(key) }, selection) }
            rejects("null quote total " + key) { CouiMallContract.quote(quoteRow().put(key, JSONObject.NULL), selection) }
        }
    }
    test("captured cart mutation schemas preserve scalar types and exact keys") {
        schema(CouiMallContract.addCart(first), """{"productId":"7101","skuId":"8101","productQuantity":2}""")
        val rows = cartLines()
        schema(CouiMallContract.quantity(rows[0], 3), """{"uuid":"9101","productId":"7101","skuId":"8101","productQuantity":3}""")
        schema(CouiMallContract.removeCart(rows + rows[0]), """{"skuId":["8101","8102"]}""")
        schema(CouiMallContract.cartDiscount(rows), """{"cartDetailList":[{"productId":7101,"skuId":8101,"uuid":9101,"productQuantity":2,"saleType":"2"},{"productId":7102,"skuId":8102,"uuid":9102,"productQuantity":1,"saleType":"2"}]}""")
        rejects("zero add") { CouiMallContract.addCart(first.copy(quantity = 0)) }
        rejects("duplicate cart discount selection") { CouiMallContract.cartDiscount(listOf(rows[0], rows[0])) }
    }
    test("captured address schemas reject invalid fields and preserve numeric UUID") {
        schema(CouiMallContract.addressBody(address.copy(id = "", name = " Synthetic recipient ", detail = " Synthetic street 12 ")),
            """{"uuid":0,"receiveName":"Synthetic recipient","receivePhone":"+1234567890","province":"Test province","city":"Test city","region":"Test region","detailAddress":"Synthetic street 12","postCode":"","defaultFlag":"1"}""")
        schema(CouiMallContract.defaultAddress(address), """{"uuid":5101,"defaultFlag":"1"}""")
        val invalid = listOf(address.copy(name = " "), address.copy(phone = "abc"), address.copy(province = ""),
            address.copy(city = " "), address.copy(region = ""), address.copy(detail = "bad\nline"), address.copy(detail = "x".repeat(201)))
        invalid.forEach { value -> expect(!value.valid(), "invalid address"); rejects("invalid address body") { CouiMallContract.addressBody(value) } }
        listOf("SYNTHETIC_ID", "0", "-1", "1.2").forEach { id -> rejects("invalid address UUID") { CouiMallContract.addressBody(address.copy(id = id)) } }
    }
    test("captured order calculation check and create schemas are exact") {
        schema(CouiMallContract.orderDiscount(listOf(first), decimal("20")), """{"integralAmount":20,"integralOrder":0,"orderSource":"","orderType":"2","userCouponIds":"","orderDetail":[{"productId":"7101","skuId":"8101","productQuantity":2,"productName":"Synthetic helmet","userCouponId":0}]}""")
        schema(CouiMallContract.orderCheck(listOf(first), decimal("20")), """{"integralAmount":20,"orderId":"","version":"2","products":[{"productId":"7101","skuId":"8101","buyNumber":2}]}""")
        val quote = CouiMallContract.quote(quoteRow(listOf(first)), listOf(first))
        schema(CouiMallContract.createOrder(listOf(first), address, quote), """{"addressId":"5101","billId":"","cardNumber":"","orderSource":"","orderType":"2","receiveName":"","receivePhone":"","referralCode":"","storeId":"","userCouponIds":"","vehicleGetType":"","vehiclePayType":"","version":"2","enterSource":0,"cashAmount":50.50,"cashTotalAmount":51.75,"couponDiscount":2.50,"integralAmount":20,"integralTotalAmount":24,"orderDetail":[{"buyNumber":2,"productId":"7101","productName":"Synthetic helmet","skuId":"8101","userCouponId":0}]}""")
        rejects("invalid create address") { CouiMallContract.createOrder(listOf(first), address.copy(id = ""), quote) }
        rejects("create must use exact quoted lines") { CouiMallContract.createOrder(listOf(first.copy(quantity = 3)), address, quote) }
        rejects("negative integral") { CouiMallContract.orderDiscount(listOf(first), decimal("-1")) }
    }
}

private var ownerSerial = 0
private class Fixture : java.io.Closeable {
    val owner = "synthetic-account-" + (++ownerSerial)
    val account = CouiAccount(owner, "synthetic-token", "synthetic-user")
    val repository = CouiRepository(CouiState(accounts = listOf(account), currentAccountId = owner,
        selectedVin = "synthetic-vehicle", accountEpoch = 3, vehicleEpoch = 4))
    val storage = mutableMapOf<String, String>()
    val persisted = mutableListOf<Pair<String, String?>>()
    var allowJournalWrite = true
    var cartData: Any? = array()
    var addressData: Any? = array(addressRow())
    var quoteData: Any? = quoteRow(selection.reversed())
    var stock: Any? = 9
    var saleFlag = "1"
    var createReply = ok("SYN_ORDER_01")
    var addReply = ok(1)
    var quantityReply = ok(true)
    var removeReply = ok(true)
    var saveReply = ok(true)
    var checkReply = ok(true)
    var intercept: suspend (MallCall) -> CouiReply? = { null }
    private val sessions = mutableListOf<CouiMallSession>()
    init {
        repository.respond = { call -> intercept(call) ?: when (call.id) {
            "mall_addresses" -> ok(addressData)
            "mall_cart" -> ok(cartData)
            "mall_cart_count" -> ok((cartData as? JSONArray)?.length() ?: 0)
            "integral_total" -> ok(obj("availableIntegralTotal" to 60, "integralTotal" to 80, "uuid" to "6101"))
            "mall_detail" -> ok(detailRow(call.values.getValue("productId")))
            "mall_skus" -> {
                val product = call.values.getValue("productId")
                val sku = if (product == second.productId) second.skuId else first.skuId
                ok(skusRow(product, sku).put("saleFlag", saleFlag).put("voList", array(skuRow(sku).put("stock", stock ?: JSONObject.NULL))))
            }
            "mall_order_discount" -> ok(quoteData)
            "mall_order_check" -> checkReply
            "mall_order_create" -> createReply
            "mall_cart_add" -> addReply
            "mall_cart_quantity" -> quantityReply
            "mall_cart_remove" -> removeReply
            "mall_address_save" -> saveReply
            else -> error("Unexpected synthetic request: " + call.id)
        } }
    }
    fun journal() = CouiMallWriteJournal(read = { storage[it] }, write = { key, value ->
        persisted += key to value
        if (!allowJournalWrite) false else { if (value == null) storage.remove(key) else storage[key] = value; true }
    })
    fun session(journal: CouiMallWriteJournal = journal()): CouiMallSession = CouiMallSession(repository,
        CouiMallIdentity.from(repository.state.value) ?: error("Invalid fixture identity"), Dispatchers.Unconfined, journal).also { sessions += it }
    fun sharedSession(): CouiMallSession = CouiMallSession(repository,
        CouiMallIdentity.from(repository.state.value) ?: error("Invalid fixture identity"), Dispatchers.Unconfined).also { sessions += it }
    fun prepare(session: CouiMallSession) {
        session.checkout(selection)
        equal(session.failure, "", "checkout")
        session.calculateOrder()
        equal(session.failure, "", "quote"); expect(session.quote != null && !session.busy, "quote ready synchronously")
    }
    override fun close() { sessions.forEach { it.close() } }
}

private fun orderContracts() {
    test("addresses render the service region name while the write keeps the raw codes") {
        val row = addressRow().put("province", "320000").put("city", "320400").put("region", "320404")
            .put("cityAddressName", "Synthetic province Synthetic city Synthetic district")
        val parsed = CouiMallContract.addresses(array(row)).single()
        equal(parsed.regionName, "Synthetic province Synthetic city Synthetic district", "region name")
        equal(parsed.formatted, "Synthetic province Synthetic city Synthetic district Synthetic street 12", "formatted address")
        equal(CouiMallContract.addressBody(parsed).optString("province"), "320000", "write keeps the raw province code")
        val codesOnly = CouiMallContract.addresses(array(addressRow().put("province", "320000").put("city", "320400").put("region", "320404"))).single()
        equal(codesOnly.formatted, "320000320400320404 Synthetic street 12", "codes are only the fallback")
    }
    test("order list maps status codes and unwraps the item pictures") {
        val item = obj("productId" to "7101", "productName" to "Synthetic helmet",
            "productPictureUrl" to array(obj("url" to "https://synthetic.example/1.jpg", "type" to "image")).toString(),
            "attributeValue1" to "Synthetic size", "buyNumber" to 2)
        val row = obj("orderId" to "SYN-1", "orderStatus" to "3", "cashTotalAmount" to "69.00", "cashAmount" to "43.00",
            "integralAmount" to 2600, "deliveryCompany" to "Synthetic express", "deliveryNo" to "SYN-NO",
            "orderDetailList" to array(item))
        val parsed = CouiMallContract.orders(array(row)).single()
        equal(parsed.id, "SYN-1", "order id")
        equal(parsed.state, CouiMallOrderState.Shipped, "captured status 3")
        expect(parsed.cash?.compareTo(decimal("43.00")) == 0, "cash amount")
        expect(parsed.integral?.compareTo(decimal("2600")) == 0, "integral amount")
        equal(parsed.items.single().image, "https://synthetic.example/1.jpg", "item picture")
        equal(parsed.items.single().quantity, 2, "item quantity")
        equal(CouiMallContract.orders(array(obj("orderId" to "SYN-2", "orderStatus" to "9"))).single().state,
            CouiMallOrderState.Unknown, "unmapped status stays unknown")
        rejects("order item without a quantity") {
            CouiMallContract.orders(array(obj("orderId" to "SYN-3", "orderStatus" to "1",
                "orderDetailList" to array(obj("productId" to "7101")))))
        }
    }
    test("order detail prefers its timestamps and refuses another order id") {
        val row = obj("uuid" to "SYN-1", "orderStatus" to "3", "cashTotalAmount" to "69.00", "cashAmount" to "43.00",
            "integralAmount" to 2600, "receiveName" to "Synthetic recipient", "receivePhone" to "+1234567890",
            "cityAddressName" to "Synthetic province Synthetic city Synthetic district", "detailAddress" to "Synthetic street 12",
            "payTime" to "2026-03-16 20:27:25", "deliveryTime" to "2026-03-17 09:00:00",
            "receiptTime" to "2026-03-18 09:00:00", "commentTime" to "2026-03-19 09:00:00",
            "createDate" to "2026-03-16 20:26:30",
            "orderDetail" to array(obj("productId" to "7101", "productName" to "Synthetic helmet",
                "attributeValue1" to "Synthetic size", "buyNumber" to 1)))
        val parsed = CouiMallContract.orderDetail("SYN-1", row)
        equal(parsed.order.state, CouiMallOrderState.Done, "comment time wins over the bare status")
        equal(parsed.region, "Synthetic province Synthetic city Synthetic district", "readable region")
        equal(parsed.address, "Synthetic street 12", "street")
        equal(parsed.payTime, "2026-03-16 20:27:25", "pay time")
        equal(CouiMallContract.orderState("3", payTime = "2026-03-16 20:27:25"), CouiMallOrderState.Unshipped, "paid but not shipped")
        equal(CouiMallContract.orderState("1"), CouiMallOrderState.Unpaid, "unpaid code")
        rejects("detail for another id") { CouiMallContract.orderDetail("SYN-2", row) }
        rejects("detail without an envelope") { CouiMallContract.orderDetail("SYN-1", array()) }
    }
}

private fun sessionContracts() {
    test("session consumes pricing-only cart quote and clears stale quote on rejection") {
        Fixture().use { f ->
            val rows = cartLines()
            f.cartData = array(cartRow(), cartRow(second, "9102"))
            var response: Any? = obj("cartDetailList" to array(pricedRow(rows[1]), pricedRow(rows[0])))
            f.intercept = { if (it.id == "mall_cart_discount") ok(response) else null }
            val session = f.session(); session.cart(); session.calculateCart(rows)
            equal(session.failure, "")
            equal(session.cart, rows, "verified cart metadata retained")
            equal(session.cartQuote, rows.map { it.copy(product = it.product.copy(price = CouiMallPrice(decimal("17.25"), decimal("8"), it.product.price.saleType))) })
            response = obj("cartDetailList" to array(pricedRow(rows[0]), pricedRow(rows[0])))
            session.calculateCart(rows)
            equal(session.failure, "MALFORMED"); equal(session.cartQuote, null, "invalid repricing must not leave old quote usable")
        }
    }
    test("ledger accepts signed entries and does not append ignored page results") {
        Fixture().use { f ->
            val batch = array(obj("name" to "Synthetic purchase", "integralScore" to "-7"), obj("name" to "Synthetic reward", "integralScore" to "12.5"))
            f.intercept = { if (it.id == "integral_detail") ok(batch) else null }
            val session = f.session(); session.ledger()
            equal(session.failure, ""); equal(session.ledger?.size, 2); equal(session.totalPoints, decimal("60"))
            expect(!session.ledgerMore, "captured endpoint has no verified pagination")
            session.ledger(more = true)
            equal(session.ledger?.size, 2, "same server batch must not duplicate entries")
        }
    }
    test("ledger rejects malformed or legacy rows instead of displaying invented data") {
        listOf<Any?>(array(obj("integralScore" to 7)), array(obj("name" to "Synthetic row")),
            array(obj("name" to "Synthetic row", "integralScore" to JSONObject.NULL)),
            array(obj("name" to "Synthetic row", "integralScore" to true)), obj("records" to array()), null).forEach { response ->
            Fixture().use { f ->
                f.intercept = { if (it.id == "integral_detail") ok(response) else null }
                val session = f.session(); session.ledger()
                equal(session.failure, "MALFORMED"); equal(session.ledger, null)
            }
        }
    }
    test("identity includes account and vehicle epochs plus captured credentials") {
        Fixture().use { f ->
            val state = f.repository.state.value
            val identity = CouiMallIdentity.from(state)!!
            listOf(state.copy(demo = true), state.copy(failedAccountIds = setOf(f.owner)), state.copy(currentAccountId = "missing"),
                state.copy(accounts = listOf(f.account.copy(token = ""))), state.copy(accounts = listOf(f.account.copy(userid = ""))))
                .forEach { equal(CouiMallIdentity.from(it), null) }
            listOf(state.copy(accountEpoch = 10), state.copy(vehicleEpoch = 10), state.copy(selectedVin = "synthetic-other-vehicle"),
                state.copy(accounts = listOf(f.account.copy(token = "synthetic-replacement-token"))),
                state.copy(accounts = listOf(f.account.copy(userid = "synthetic-replacement-user"))))
                .forEach { expect(CouiMallIdentity.from(it) != identity, "identity change must invalidate session") }
        }
    }
    test("lost create response blocks resubmission checkout and reconstructed sessions") {
        Fixture().use { f ->
            f.createReply = lost()
            val session = f.session(); f.prepare(session); session.createOrder()
            equal(f.repository.count("mall_order_create"), 1)
            expect(session.orderUncertain, "lost response locks order"); equal(session.failure, "ORDER_UNKNOWN")
            session.createOrder(); session.checkout(selection); session.calculateOrder()
            equal(f.repository.count("mall_order_create"), 1, "same session duplicate create")
            session.close()
            val reopened = f.session(f.journal())
            expect(reopened.orderUncertain, "persisted guard survives new journal and page")
            reopened.checkout(selection); reopened.createOrder(); reopened.reconcileWrites()
            equal(f.repository.count("mall_order_create"), 1, "navigation must not permit retry")
            expect(reopened.orderUncertain, "cart/address readback cannot clear uncertain order")
            equal(reopened.failure, "ORDER_UNKNOWN")
        }
    }
    test("default shared in-memory guard survives a new page session") {
        Fixture().use { f ->
            f.createReply = lost()
            val firstPage = f.sharedSession(); f.prepare(firstPage); firstPage.createOrder(); firstPage.close()
            val nextPage = f.sharedSession()
            expect(nextPage.orderUncertain, "default journal must share account reservation")
            nextPage.checkout(selection); nextPage.createOrder()
            equal(f.repository.count("mall_order_create"), 1)
        }
    }
    test("Boolean numeric object and null create responses remain uncertain") {
        listOf<Any?>(true, 7101, obj("orderId" to "SYN_ORDER_01"), null).forEach { response ->
            Fixture().use { f ->
                f.createReply = ok(response)
                val session = f.session(); f.prepare(session); session.createOrder(); session.createOrder()
                equal(session.orderId, ""); expect(session.orderUncertain, "untyped create receipt locked")
                equal(f.repository.count("mall_order_create"), 1)
            }
        }
    }
    test("successful create adopts canonical quote exactly once and clears reservation") {
        Fixture().use { f ->
            val session = f.session(); f.prepare(session)
            equal(session.quote!!.detail, selection)
            session.createOrder(); equal(session.orderId, "SYN_ORDER_01")
            expect(!session.orderUncertain && f.storage.isEmpty(), "confirmed receipt clears guard")
            session.createOrder(); equal(f.repository.count("mall_order_create"), 1)
            equal(session.failure, "QUOTE")
            val created = f.repository.calls.single { it.id == "mall_order_create" }.body!!
            equal(created.getJSONArray("orderDetail").getJSONObject(0).optString("productId"), first.productId)
        }
    }
    test("local create body validation runs before uncertain reservation") {
        Fixture().use { f ->
            val session = f.session(); f.prepare(session)
            // Deliberately corrupt a returned local snapshot to exercise fail-closed preflight; no server write occurs.
            @Suppress("UNCHECKED_CAST")
            val snapshot = session.quote!!.detail as MutableList<CouiMallOrderLine>
            snapshot.removeAt(1)
            session.createOrder()
            equal(session.failure, "MALFORMED")
            expect(!session.orderUncertain && f.storage.isEmpty() && f.persisted.isEmpty(), "invalid body must not poison guard")
            equal(f.repository.count("mall_order_check"), 0); equal(f.repository.count("mall_order_create"), 0)
            f.prepare(session); session.createOrder(); equal(session.orderId, "SYN_ORDER_01")
        }
    }
    test("changed address or denied final check prevents sending create") {
        Fixture().use { f ->
            val session = f.session(); f.prepare(session)
            f.addressData = array(addressRow(address.copy(detail = "Synthetic moved street 44")))
            session.createOrder(); equal(session.failure, "ADDRESS")
            equal(f.repository.count("mall_order_create"), 0); expect(f.storage.isEmpty(), "address preflight leaves journal clear")
        }
        Fixture().use { f ->
            val session = f.session(); f.prepare(session); f.checkReply = ok(false)
            session.createOrder(); equal(session.failure, "QUOTE")
            equal(f.repository.count("mall_order_create"), 0); expect(f.storage.isEmpty(), "declined check leaves journal clear")
        }
    }
    test("busy create suppresses duplicate submit without timing or sleeps") {
        Fixture().use { f ->
            val response = CompletableDeferred<CouiReply>()
            f.intercept = { if (it.id == "mall_order_create") response.await() else null }
            val session = f.session(); f.prepare(session); session.createOrder()
            expect(session.busy && session.orderUncertain, "request suspended after reservation")
            session.createOrder(); session.checkout(selection)
            equal(f.repository.count("mall_order_create"), 1)
            response.complete(ok("SYN_ORDER_BUSY"))
            equal(session.orderId, "SYN_ORDER_BUSY"); expect(!session.busy && !session.orderUncertain, "valid completion releases busy and guard")
        }
    }
    test("lost new cart add stays locked until exact successful readback") {
        Fixture().use { f ->
            f.addReply = lost()
            val session = f.session(); session.addToCart(first)
            equal(f.repository.count("mall_cart_add"), 1); expect(session.writeUncertain, "lost add locks cart")
            session.addToCart(first); equal(f.repository.count("mall_cart_add"), 1)
            val reopened = f.session(); expect(reopened.writeUncertain, "new page reads persisted cart guard")
            reopened.cart(); expect(reopened.writeUncertain, "absent row cannot prove rollback")
            f.cartData = array(cartRow(first.copy(quantity = 1)))
            reopened.cart(); expect(reopened.writeUncertain, "wrong quantity cannot unlock")
            f.cartData = array(cartRow(first.copy(skuId = "OTHER_SKU")))
            reopened.cart(); expect(reopened.writeUncertain, "wrong SKU cannot unlock")
            f.cartData = obj("list" to array(cartRow()))
            reopened.cart(); expect(reopened.writeUncertain, "malformed successful read cannot unlock")
            f.cartData = array(cartRow(id = "9199"))
            reopened.cart(); expect(!reopened.writeUncertain && f.storage.isEmpty(), "exact product/SKU/quantity readback unlocks despite new row ID")
        }
    }
    test("ambiguous existing-line add remains locked even after plausible readback") {
        Fixture().use { f ->
            f.cartData = array(cartRow()); f.addReply = lost()
            val session = f.session(); session.addToCart(first)
            f.cartData = array(cartRow(first.copy(quantity = 4)))
            session.reconcileWrites()
            expect(session.writeUncertain, "uncaptured additive semantics cannot be inferred")
            equal(session.failure, "WRITE_UNKNOWN"); session.addToCart(first)
            equal(f.repository.count("mall_cart_add"), 1)
        }
    }
    test("lost quantity write unlocks only the entire desired cart") {
        Fixture().use { f ->
            f.cartData = array(cartRow(), cartRow(second, "9102")); f.quantityReply = lost()
            val session = f.session(); session.cartQuantity(cartLines()[0], 3)
            expect(session.writeUncertain, "quantity lost response locked")
            f.cartData = array(cartRow(first.copy(quantity = 3)))
            session.cart(); expect(session.writeUncertain, "matching edited row alone cannot unlock missing other row")
            f.cartData = array(cartRow(second, "9102"), cartRow(first.copy(quantity = 3)))
            session.cart(); expect(!session.writeUncertain, "exact desired cart unlocks independent of server order")
            equal(f.repository.count("mall_cart_quantity"), 1)
        }
    }
    test("lost removal unlocks only after removed row is absent and other rows match") {
        Fixture().use { f ->
            f.cartData = array(cartRow(), cartRow(second, "9102")); f.removeReply = lost()
            val session = f.session(); session.removeCart(listOf(cartLines()[0]))
            session.cart(); expect(session.writeUncertain, "unchanged cart does not prove removal")
            f.cartData = array(cartRow(second, "9102")); session.cart()
            expect(!session.writeUncertain, "exact removal readback unlocks")
            equal(f.repository.count("mall_cart_remove"), 1)
        }
    }
    test("lost address save blocks cross-slot writes until unique exact readback") {
        Fixture().use { f ->
            f.addressData = array(); f.saveReply = lost()
            val draft = address.copy(id = "", name = " Synthetic recipient ", detail = " Synthetic street 12 ")
            val session = f.session(); session.saveAddress(draft)
            expect(session.writeUncertain, "save response lost locked"); equal(f.repository.count("mall_address_save"), 1)
            val reopened = f.session(); reopened.saveAddress(draft); reopened.addToCart(first); reopened.checkout(selection)
            equal(f.repository.count("mall_address_save"), 1); equal(f.repository.count("mall_cart_add"), 0)
            reopened.addresses(); expect(reopened.writeUncertain, "missing saved address remains uncertain")
            f.addressData = array(addressRow(address.copy(detail = "Synthetic near match 99")))
            reopened.addresses(); expect(reopened.writeUncertain, "near-match address cannot unlock")
            f.addressData = array(addressRow(), addressRow(address.copy(id = "5102")))
            reopened.addresses(); expect(reopened.writeUncertain, "two matching addresses cannot confirm exactly one save")
            f.addressData = array(addressRow()); reopened.addresses()
            expect(!reopened.writeUncertain && f.storage.isEmpty(), "unique normalized successful readback unlocks")
            expect(f.persisted.none { (key, value) -> (key + value).contains("Synthetic recipient") || (key + value).contains(f.owner) || (key + value).contains(f.account.token) }, "journal stores no raw identity address or credentials")
        }
    }
    test("definite server rejection releases reservation and permits explicit retry") {
        listOf(CouiReply(code = "40001", http = 400), CouiReply(code = "10000", data = false, http = 200)).forEach { rejection ->
            Fixture().use { f ->
                f.addReply = rejection
                val session = f.session(); session.addToCart(first)
                expect(!session.writeUncertain && f.storage.isEmpty(), "definite rejection releases guard")
                session.addToCart(first); equal(f.repository.count("mall_cart_add"), 2)
            }
        }
        Fixture().use { f ->
            f.addReply = CouiReply(code = "SERVER", http = 503)
            val session = f.session(); session.addToCart(first); session.addToCart(first)
            expect(session.writeUncertain, "5xx may follow committed write")
            equal(f.repository.count("mall_cart_add"), 1)
        }
    }
    test("reservation storage failure prevents sending any write") {
        Fixture().use { f ->
            f.allowJournalWrite = false
            val session = f.session(); session.addToCart(first)
            equal(session.failure, "WRITE_UNKNOWN"); equal(f.repository.count("mall_cart_add"), 0)
        }
    }
    test("invalid stock quantities and addresses never send mutations") {
        for (stock in listOf<Any?>(null, -1, true, "1.5", 0, 1)) Fixture().use { f ->
            f.stock = stock
            val session = f.session(); session.addToCart(first)
            equal(session.failure, "STOCK"); equal(f.repository.count("mall_cart_add"), 0); expect(f.storage.isEmpty(), "stock preflight")
        }
        Fixture().use { f ->
            val session = f.session(); session.addToCart(first.copy(quantity = 0))
            equal(f.repository.count("mall_cart_add"), 0)
            session.saveAddress(address.copy(phone = "invalid")); equal(f.repository.count("mall_address_save"), 0)
            session.checkout(listOf(first.copy(quantity = 0))); equal(f.repository.count("mall_order_create"), 0)
            expect(f.storage.isEmpty(), "invalid input leaves guard clear")
        }
    }
    test("closing page cancels pending read and ignores late replies") {
        Fixture().use { f ->
            val response = CompletableDeferred<CouiReply>()
            f.intercept = { if (it.id == "mall_cart") response.await() else null }
            val session = f.session(); session.cart(); expect(session.busy, "read suspended")
            session.close(); response.complete(ok(array(cartRow())))
            equal(session.cart, null); equal(f.repository.count("mall_cart_count"), 0)
            expect(!session.active() && f.storage.isEmpty(), "cancelled read has no write reservation")
        }
    }
    test("identity switches discard late reads and stop follow-up requests") {
        for (change in 0..4) Fixture().use { f ->
            val response = CompletableDeferred<CouiReply>()
            f.intercept = { if (it.id == "mall_cart") response.await() else null }
            val session = f.session(); session.cart()
            val previous = f.repository.state.value
            f.repository.state.value = when (change) {
                0 -> previous.copy(accountEpoch = 99)
                1 -> previous.copy(vehicleEpoch = 99)
                2 -> previous.copy(selectedVin = "synthetic-other-vehicle")
                3 -> previous.copy(accounts = listOf(f.account.copy(token = "synthetic-new-token")))
                else -> previous.copy(accounts = listOf(f.account.copy(userid = "synthetic-new-user")))
            }
            response.complete(ok(array(cartRow())))
            equal(session.cart, null); equal(f.repository.count("mall_cart_count"), 0)
            val count = f.repository.calls.size; session.addresses(); equal(f.repository.calls.size, count)
            expect(!session.active(), "changed identity inactive")
        }
    }
    test("cancellation before send leaves no guard; cancellation after send preserves it") {
        Fixture().use { f ->
            val response = CompletableDeferred<CouiReply>()
            f.intercept = { if (it.id == "mall_detail") response.await() else null }
            val session = f.session(); session.addToCart(first); session.close(); response.complete(ok(detailRow()))
            equal(f.repository.count("mall_cart_add"), 0); expect(f.storage.isEmpty(), "cancelled preflight is safe to retry")
        }
        Fixture().use { f ->
            val response = CompletableDeferred<CouiReply>()
            f.intercept = { if (it.id == "mall_cart_add") response.await() else null }
            val session = f.session(); session.addToCart(first)
            equal(f.repository.count("mall_cart_add"), 1); expect(session.writeUncertain, "reservation precedes write")
            expect(f.repository.calls.last().current(), "write captured live identity")
            session.close(); response.complete(ok(1))
            expect(!f.repository.calls.last().current(), "cancelled request callback now stale")
            val reopened = f.session(); reopened.addToCart(first)
            expect(reopened.writeUncertain, "cancel cannot undo server-side write")
            equal(f.repository.count("mall_cart_add"), 1)
        }
    }
    test("identity changed during create cannot adopt receipt or permit duplicate create") {
        Fixture().use { f ->
            val response = CompletableDeferred<CouiReply>()
            f.intercept = { if (it.id == "mall_order_create") response.await() else null }
            val session = f.session(); f.prepare(session); session.createOrder()
            val old = f.repository.state.value
            f.repository.state.value = old.copy(vehicleEpoch = old.vehicleEpoch + 1)
            response.complete(ok("SYN_ORDER_LATE"))
            equal(session.orderId, "")
            val nextPage = f.session(); expect(nextPage.orderUncertain, "account guard survives vehicle epoch change")
            nextPage.checkout(selection); nextPage.createOrder()
            equal(f.repository.count("mall_order_create"), 1)
        }
    }
    test("journal reservations isolate accounts and cannot overwrite another pending slot") {
        val storage = mutableMapOf<String, String>()
        fun journal() = CouiMallWriteJournal({ storage[it] }, { key, value -> if (value == null) storage.remove(key) else storage[key] = value; true })
        val firstJournal = journal()
        expect(firstJournal.begin("synthetic-owner-one", "cart", "cart:synthetic-fingerprint"), "first reservation")
        expect(!journal().begin("synthetic-owner-one", "order", "synthetic-other"), "same owner cross-slot guard")
        expect(journal().begin("synthetic-owner-two", "order", "synthetic-other"), "independent owner can reserve")
        equal(journal().pending("synthetic-owner-one", "cart"), "cart:synthetic-fingerprint")
        expect(firstJournal.clear("synthetic-owner-one", "cart"), "clear persisted reservation")
        expect(journal().begin("synthetic-owner-one", "address", "synthetic-next"), "explicitly cleared owner can write")
        expect(storage.keys.none { it.contains("synthetic-owner") }, "storage keys hash owners")
    }
}

fun main() {
    modelContracts()
    orderContracts()
    sessionContracts()
    expect(failures.isEmpty(), failures.joinToString("\n", "Mall contract failures:\n"))
    println("PASS " + cases + " offline mall model/session contract cases (synthetic data; no network/build/device)")
}
