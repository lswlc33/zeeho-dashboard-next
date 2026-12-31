package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** Native mall contract shared by both hosts. Missing prices and limits stay unknown. */
internal class MallFailure(val reason: String) : Exception(reason)
internal data class MallCategory(val id: String, val name: String)
internal data class MallPrice(val cash: String?, val integral: String?, val saleType: String)
internal data class MallProduct(val id: String, val name: String, val image: String, val price: MallPrice, val label: String)
internal data class MallProductPage(val products: List<MallProduct>, val total: Int)
internal data class MallSku(val id: String, val first: String, val second: String, val image: String, val price: MallPrice, val stock: Int?) {
    val description get() = listOf(first, second).filter(String::isNotBlank).joinToString(" · ")
}
internal data class MallDetail(val product: MallProduct, val images: List<String>, val skus: List<MallSku>,
    val saleFlag: String, val limitType: Int?, val limit: Int?, val remaining: Int?) {
    fun maximum(sku: MallSku): Int? = MallContract.maximum(sku.stock, limitType, limit, remaining)
}
internal data class MallCartLine(val id: String, val product: MallProduct, val skuId: String, val description: String,
    val quantity: Int, val stock: Int?, val limitType: Int?, val limit: Int?, val remaining: Int?) {
    val maximum get() = MallContract.maximum(stock, limitType, limit, remaining)
    fun orderLine() = MallOrderLine(product.id, product.name, skuId, quantity)
}
internal data class MallAddress(val id: String, val name: String, val phone: String, val province: String,
    val city: String, val region: String, val detail: String, val default: Boolean, val regionName: String = "") {
    val formatted get() = listOf(regionName.ifBlank { listOf(province, city, region).joinToString("") }, detail)
        .filter(String::isNotBlank).joinToString(" ")
    fun valid() = name.trim().length in 1..40 && name.none { it.code < 32 || it.code == 127 } &&
        phone.trim().matches(Regex("[0-9+ -]{6,20}")) && listOf(province, city, region).all { it.matches(Regex("[0-9]{6}")) } &&
        detail.trim().length in 1..200 && detail.none { it.code < 32 || it.code == 127 }
}
internal data class MallOrderLine(val productId: String, val name: String, val skuId: String, val quantity: Int)
internal enum class MallOrderState { Unpaid, Unshipped, Shipped, Uncommented, Done, Unknown }
internal data class MallOrderItem(val productId: String, val name: String, val image: String, val spec: String, val quantity: Int)
internal data class MallOrder(val id: String, val state: MallOrderState, val cashTotal: String?, val cash: String?,
    val integral: String?, val deliveryCompany: String, val deliveryNo: String, val items: List<MallOrderItem>)
internal data class MallOrderDetail(val order: MallOrder, val receiveName: String, val receivePhone: String,
    val region: String, val address: String, val payNo: String, val freight: String?, val createDate: String,
    val payTime: String, val deliveryTime: String, val receiptTime: String)
internal data class MallLedgerRow(val name: String, val date: String, val amount: String)
internal data class MallQuote(val cashTotal: String, val integralTotal: String, val cash: String, val integral: String,
    val shipping: String, val coupon: String, val integralDiscount: String, val detail: List<MallOrderLine>)
internal enum class MallScreen { Browse, Detail, Cart, Addresses, Checkout, Ledger, Order, MyOrders, OrderDetail }
internal data class MallDestination(val screen: MallScreen, val id: String = "")
internal data class MallNavigation(val entries: List<MallDestination> = listOf(MallDestination(MallScreen.Browse))) {
    init { require(entries.isNotEmpty() && entries.first().screen == MallScreen.Browse) }
    val current get() = entries.last()
    fun push(screen: MallScreen, id: String = ""): MallNavigation {
        require(screen !in setOf(MallScreen.Detail, MallScreen.OrderDetail) || MallContract.validId(id))
        val next = MallDestination(screen, id)
        return if (next == current) this else copy(entries = entries + next)
    }
    fun back(): MallNavigation? = if (entries.size > 1) copy(entries = entries.dropLast(1)) else null
}

internal object MallContract {
    fun validId(value: String) = value.matches(Regex("[A-Za-z0-9_-]{1,128}"))
    fun text(row: JsonObject, key: String): String = (row[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    fun obj(data: JsonElement?): JsonObject = data as? JsonObject ?: throw MallFailure("MALFORMED")
    fun objects(data: JsonElement?): List<JsonObject> {
        val rows = data as? JsonArray ?: throw MallFailure("MALFORMED")
        require(rows.size <= 2000)
        return rows.map(::obj)
    }
    fun id(row: JsonObject, key: String): String = text(row, key).takeIf(::validId) ?: throw MallFailure("MALFORMED")
    /** Decimal strings avoid binary rounding and preserve all server digits in outbound JSON. */
    fun decimal(raw: String, signed: Boolean = false): String? {
        val value = raw.trim()
        if (value.length > 40 || !value.matches(Regex(if (signed) "-?[0-9]+(?:[.][0-9]+)?" else "[0-9]+(?:[.][0-9]+)?"))) return null
        val negative = value.startsWith('-')
        val unsigned = value.removePrefix("-")
        val whole = unsigned.substringBefore('.').trimStart('0').ifBlank { "0" }
        val fraction = unsigned.substringAfter('.', "").trimEnd('0')
        val normalized = whole + if (fraction.isNotEmpty()) "." + fraction else ""
        return if (negative && normalized != "0") "-" + normalized else normalized
    }
    fun amount(row: JsonObject, key: String) = decimal(text(row, key))
    fun integer(row: JsonObject, key: String) = amount(row, key)?.toIntOrNull()?.takeIf { it >= 0 }
    private fun numericId(value: String): JsonPrimitive {
        require(value.matches(Regex("[1-9][0-9]{0,18}")) && value.toLongOrNull() != null)
        return JsonPrimitive(value.toLong())
    }
    fun number(value: String): JsonPrimitive = Json.parseToJsonElement(decimal(value) ?: throw MallFailure("MALFORMED")).jsonPrimitive
    fun price(row: JsonObject) = MallPrice(amount(row, "salePriceCash"), amount(row, "salePriceIntegral"), text(row, "saleType"))
    fun pictures(raw: String): List<String> {
        val value = raw.trim()
        val candidates = if (value.startsWith('[')) runCatching {
            (Json.parseToJsonElement(value) as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { row -> text(row, "url") } }.orEmpty()
        }.getOrDefault(emptyList()) else listOf(value)
        return candidates.filter { it.length <= 4096 && (it.startsWith("https://", true) || it.startsWith("http://", true)) }.distinct().take(20)
    }
    fun richImages(html: String) = Regex("(?is)<img[^>]*?src\\s*=\\s*['\"]([^'\"]+)['\"]").findAll(html.take(512_000))
        .map { it.groupValues[1].replace("&amp;", "&").trim() }.flatMap { pictures(it).asSequence() }.distinct().take(20).toList()
    private fun product(row: JsonObject, key: String = "productId") = MallProduct(id(row, key), text(row, "productName"),
        pictures(text(row, "productDisPicUrl")).firstOrNull() ?: pictures(text(row, "productUrl")).firstOrNull()
            ?: richImages(text(row, "announceContent")).firstOrNull().orEmpty(), price(row), text(row, "productLabel"))
    fun categories(data: JsonElement?) = objects(data).map { MallCategory(id(it, "productCategoryId"), text(it, "categoryName")) }.distinctBy { it.id }
    fun products(data: JsonElement?): MallProductPage {
        val row = obj(data)
        val products = objects(row["productList"]).map { product(it) }
        require(products.size <= 20)
        return MallProductPage(products, integer(row, "productCount") ?: throw MallFailure("MALFORMED"))
    }
    fun detail(productId: String, data: JsonElement?, checks: JsonElement?): MallDetail {
        val row = obj(data); val check = obj(checks)
        require(id(row, "uuid") == productId && id(check, "productId") == productId)
        val skus = objects(check["voList"]).map { sku -> MallSku(id(sku, "uuid"), text(sku, "attributeValueName1"),
            text(sku, "attributeValueName2"), pictures(text(sku, "productUrl")).firstOrNull().orEmpty(), price(sku), integer(sku, "stock")) }
        require(skus.map { it.id }.distinct().size == skus.size)
        val gallery = (richImages(text(row, "productDetailH5")) + pictures(text(row, "productDetPicUrl")) +
            pictures(text(row, "productDisPicUrl"))).distinct().ifEmpty { richImages(text(row, "announceContent")) }.take(20)
        return MallDetail(product(row, "uuid"), gallery, skus, text(check, "saleFlag"), integer(check, "buyLimitType"),
            integer(check, "buyLimitNumber"), integer(check, "remainBuyNumber"))
    }
    fun cart(data: JsonElement?): List<MallCartLine> = objects(data).map { row -> MallCartLine(id(row, "uuid"), product(row), id(row, "skuId"),
        listOf(text(row, "attributeValueName1"), text(row, "attributeValueName2")).filter(String::isNotBlank).joinToString(" · "),
        integer(row, "productQuantity")?.takeIf { it > 0 } ?: throw MallFailure("MALFORMED"), integer(row, "stock"),
        integer(row, "buyLimitType"), integer(row, "buyLimitNumber"), integer(row, "remainBuyNumber")) }.also { rows ->
        require(rows.map { it.id }.distinct().size == rows.size)
    }
    fun cartQuote(data: JsonElement?, expected: List<MallCartLine>): List<MallCartLine> {
        require(expected.isNotEmpty() && expected.map { it.id }.distinct().size == expected.size)
        val rows = objects(obj(data)["cartDetailList"])
        require(rows.size == expected.size && rows.map { id(it, "uuid") }.distinct().size == rows.size)
        val priced = rows.associateBy { id(it, "uuid") }
        return expected.map { line ->
            val row = priced[line.id] ?: throw MallFailure("MALFORMED")
            require(id(row, "productId") == line.product.id && id(row, "skuId") == line.skuId && integer(row, "productQuantity") == line.quantity)
            line.copy(product = line.product.copy(price = MallPrice(amount(row, "cashAmount") ?: throw MallFailure("MALFORMED"),
                amount(row, "integralAmount") ?: throw MallFailure("MALFORMED"), line.product.price.saleType)))
        }
    }
    fun addresses(data: JsonElement?) = objects(data).map { row -> MallAddress(id(row, "uuid"), text(row, "receiveName"), text(row, "receivePhone"),
        text(row, "province"), text(row, "city"), text(row, "region"), text(row, "detailAddress"), text(row, "defaultFlag") == "1", text(row, "cityAddressName")) }
        .also { rows -> require(rows.map { it.id }.distinct().size == rows.size) }
    fun maximum(stock: Int?, limitType: Int?, limit: Int?, remaining: Int?): Int? = when {
        stock == null || limitType == null -> null
        limitType == 0 -> stock
        limit == null || remaining == null -> null
        else -> minOf(stock, limit, remaining)
    }
    fun addCart(line: MallOrderLine) = buildJsonObject {
        require(line.quantity > 0 && validId(line.productId) && validId(line.skuId))
        put("productId", line.productId); put("skuId", line.skuId); put("productQuantity", line.quantity)
    }
    fun quantity(row: MallCartLine, skuId: String, count: Int) = buildJsonObject {
        require(count > 0 && validId(skuId))
        put("productId", row.product.id); put("skuId", skuId); put("productQuantity", count); put("uuid", row.id)
    }
    fun removeCart(rows: List<MallCartLine>) = buildJsonObject {
        require(rows.isNotEmpty()); put("skuId", JsonArray(rows.map { JsonPrimitive(it.skuId) }.distinct()))
    }
    fun addressBody(address: MallAddress) = buildJsonObject {
        require(address.valid())
        put("uuid", if (address.id.isBlank()) JsonPrimitive(0) else numericId(address.id))
        put("receiveName", address.name.trim()); put("receivePhone", address.phone.trim()); put("province", address.province)
        put("city", address.city); put("region", address.region); put("detailAddress", address.detail.trim())
        put("postCode", ""); put("defaultFlag", if (address.default) "1" else "0")
    }
    fun defaultAddress(address: MallAddress) = buildJsonObject { put("defaultFlag", "1"); put("uuid", numericId(address.id)) }
    fun cartDiscount(rows: List<MallCartLine>) = buildJsonObject {
        require(rows.isNotEmpty() && rows.map { it.id }.distinct().size == rows.size)
        put("cartDetailList", JsonArray(rows.map { row -> buildJsonObject {
            put("productId", numericId(row.product.id)); put("skuId", numericId(row.skuId)); put("uuid", numericId(row.id))
            put("productQuantity", row.quantity); put("saleType", row.product.price.saleType)
        } }))
    }
    fun orderDiscount(lines: List<MallOrderLine>, integral: String) = buildJsonObject {
        require(lines.isNotEmpty() && lines.map { it.productId to it.skuId }.distinct().size == lines.size)
        put("integralAmount", number(integral)); put("integralOrder", 0); put("orderSource", ""); put("orderType", "2"); put("userCouponIds", "")
        put("orderDetail", JsonArray(lines.map { line -> JsonObject(addCart(line) + mapOf("productName" to JsonPrimitive(line.name), "userCouponId" to JsonPrimitive(0))) }))
    }
    fun orderCheck(lines: List<MallOrderLine>, integral: String) = buildJsonObject {
        put("integralAmount", number(integral)); put("orderId", ""); put("version", "2")
        put("products", JsonArray(lines.map { line -> buildJsonObject { put("productId", line.productId); put("skuId", line.skuId); put("buyNumber", line.quantity) } }))
    }
    fun quote(data: JsonElement?, expected: List<MallOrderLine>): MallQuote {
        val row = obj(data)
        require(expected.isNotEmpty() && expected.map { it.productId to it.skuId }.distinct().size == expected.size)
        val lines = objects(row["orderDetail"]).map { line ->
            val target = expected.singleOrNull { it.productId == id(line, "productId") && it.skuId == id(line, "skuId") } ?: throw MallFailure("MALFORMED")
            require(integer(line, "productQuantity") == target.quantity); target
        }
        require(lines.size == expected.size && lines.toSet() == expected.toSet())
        fun required(key: String) = amount(row, key) ?: throw MallFailure("MALFORMED")
        return MallQuote(required("cashTotalAmount"), required("integralTotalAmount"), required("cashAmount"), required("integralAmount"),
            required("shippingCost"), required("couponDiscount"), required("integralDiscount"), expected.toList())
    }
    fun createOrder(lines: List<MallOrderLine>, address: MallAddress, quote: MallQuote) = buildJsonObject {
        require(address.id.isNotBlank() && address.valid() && lines == quote.detail)
        put("addressId", address.id)
        listOf("billId", "cardNumber", "orderSource", "receiveName", "receivePhone", "referralCode", "storeId", "userCouponIds", "vehicleGetType", "vehiclePayType").forEach { put(it, "") }
        put("orderType", "2"); put("version", "2"); put("enterSource", 0)
        put("cashAmount", number(quote.cash)); put("cashTotalAmount", number(quote.cashTotal)); put("couponDiscount", number(quote.coupon))
        put("integralAmount", number(quote.integral)); put("integralTotalAmount", number(quote.integralTotal))
        put("orderDetail", JsonArray(lines.map { line -> buildJsonObject {
            put("buyNumber", line.quantity); put("productId", line.productId); put("productName", line.name); put("skuId", line.skuId); put("userCouponId", 0)
        } }))
    }
    fun createdOrder(data: JsonElement?): String = (data as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        ?.takeIf { validId(it) && it !in setOf("true", "false", "null") } ?: throw MallFailure("ORDER_UNKNOWN")
    fun ledger(data: JsonElement?): List<MallLedgerRow> = objects(if (data is JsonObject) data["list"] else data).map { row ->
        val name = text(row, "name").takeIf(String::isNotBlank) ?: throw MallFailure("MALFORMED")
        MallLedgerRow(name, text(row, "myDateStr").ifBlank { text(row, "createDateStr") }, decimal(text(row, "integralScore"), true) ?: throw MallFailure("MALFORMED"))
    }
    fun orderState(status: String, pay: String = "", delivery: String = "", receipt: String = "", comment: String = "") = when {
        comment.isNotBlank() -> MallOrderState.Done
        receipt.isNotBlank() -> MallOrderState.Uncommented
        delivery.isNotBlank() -> MallOrderState.Shipped
        pay.isNotBlank() -> MallOrderState.Unshipped
        else -> when (status.trim()) { "1" -> MallOrderState.Unpaid; "2" -> MallOrderState.Unshipped; "3" -> MallOrderState.Shipped
            "4" -> MallOrderState.Uncommented; "5" -> MallOrderState.Done; else -> MallOrderState.Unknown }
    }
    private fun order(row: JsonObject, detail: Boolean = false): MallOrder {
        val lines = objects(row["orderDetail"] ?: row["orderDetailList"] ?: JsonArray(emptyList())).map { line ->
            MallOrderItem(id(line, "productId"), text(line, "productName"), pictures(text(line, "productPictureUrl")).firstOrNull().orEmpty(),
                listOf(text(line, "attributeValue1"), text(line, "attributeValue2")).filter(String::isNotBlank).joinToString(" · "),
                integer(line, "buyNumber")?.takeIf { it > 0 } ?: throw MallFailure("MALFORMED"))
        }
        val orderId = text(row, "orderId").ifBlank { text(row, "uuid") }.takeIf(::validId) ?: throw MallFailure("MALFORMED")
        val state = if (detail) orderState(text(row, "orderStatus"), text(row, "payTime"), text(row, "deliveryTime"), text(row, "receiptTime"), text(row, "commentTime"))
            else orderState(text(row, "orderStatus"))
        return MallOrder(orderId, state, amount(row, "cashTotalAmount"), amount(row, "cashAmount"), amount(row, "integralAmount"),
            text(row, "deliveryCompany"), text(row, "deliveryNo"), lines)
    }
    fun orders(data: JsonElement?) = objects(data).map { order(it) }.also { require(it.size <= 10) }
    fun orderDetail(orderId: String, data: JsonElement?): MallOrderDetail {
        val row = obj(data); require(id(row, "uuid") == orderId)
        return MallOrderDetail(order(row, true), text(row, "receiveName"), text(row, "receivePhone"), text(row, "cityAddressName"), text(row, "detailAddress"),
            text(row, "payNo"), amount(row, "freightPrice"), text(row, "createDate"), text(row, "payTime"), text(row, "deliveryTime"), text(row, "receiptTime"))
    }
}
