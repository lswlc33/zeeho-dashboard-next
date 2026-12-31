package io.github.lswlc33.zeehowebnext

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/** Captured native mall JSON contracts. Unknown/malformed data never becomes a zero price. */
internal class CouiMallFailure(val reason: String) : Exception(reason)
internal data class CouiMallCategory(val id: String, val name: String)
internal data class CouiMallPrice(val cash: BigDecimal?, val integral: BigDecimal?, val saleType: String)
internal data class CouiMallProduct(val id: String, val name: String, val image: String, val price: CouiMallPrice, val label: String)
internal data class CouiMallProductPage(val products: List<CouiMallProduct>, val total: Int)
internal data class CouiMallSku(val id: String, val first: String, val second: String, val image: String, val price: CouiMallPrice, val stock: Int?) {
    val description: String get() = listOf(first, second).filter(String::isNotBlank).joinToString(" · ")
}
internal data class CouiMallDetail(val product: CouiMallProduct, val images: List<String>,
    val skus: List<CouiMallSku>, val saleFlag: String, val limitType: Int?, val limit: Int?, val remaining: Int?) {
    fun maximum(sku: CouiMallSku): Int? = CouiMallContract.maximum(sku.stock, limitType, limit, remaining)
}
internal data class CouiMallCartLine(val id: String, val product: CouiMallProduct, val skuId: String, val description: String,
    val quantity: Int, val stock: Int?, val limitType: Int?, val limit: Int?, val remaining: Int?) {
    val maximum: Int? get() = CouiMallContract.maximum(stock, limitType, limit, remaining)
    fun orderLine() = CouiMallOrderLine(product.id, product.name, skuId, quantity)
}
internal data class CouiMallAddress(val id: String, val name: String, val phone: String, val province: String,
    val city: String, val region: String, val detail: String, val default: Boolean, val regionName: String = "") {
    /** The captured service returns provinces/cities/districts as 6-digit codes, so the readable
     *  name comes from its own cityAddressName field; codes stay untouched for the write payload. */
    val formatted: String get() = listOf(regionName.ifBlank { listOf(province, city, region).filter(String::isNotBlank).joinToString("") }, detail)
        .filter(String::isNotBlank).joinToString(" ")
    fun valid(): Boolean = name.trim().isNotEmpty() && phone.matches(Regex("[0-9+ -]{6,20}")) &&
        listOf(province, city, region, detail).all { it.trim().isNotEmpty() && it.length <= 200 && it.none { char -> char.code < 32 } }
}
internal data class CouiMallOrderLine(val productId: String, val name: String, val skuId: String, val quantity: Int)
/** Fulfilment states are derived from the order's own timestamps when the detail sheet is loaded;
 *  the list endpoint only carries orderStatus, which is mapped as captured (1..5). */
internal enum class CouiMallOrderState { Unpaid, Unshipped, Shipped, Uncommented, Done, Unknown }
internal data class CouiMallOrderItem(val productId: String, val name: String, val image: String, val spec: String, val quantity: Int)
internal data class CouiMallOrder(val id: String, val state: CouiMallOrderState, val cashTotal: BigDecimal?,
    val cash: BigDecimal?, val integral: BigDecimal?, val deliveryCompany: String, val deliveryNo: String,
    val items: List<CouiMallOrderItem>)
internal data class CouiMallOrderDetail(val order: CouiMallOrder, val receiveName: String, val receivePhone: String,
    val region: String, val address: String, val payNo: String, val freight: BigDecimal?, val createDate: String,
    val payTime: String, val deliveryTime: String, val receiptTime: String)
internal data class CouiMallIdentity(val accountId: String, val accountEpoch: Long, val vehicleEpoch: Long, val vehicle: String,
    val accountToken: String = "", val accountUserId: String = "") {
    companion object {
        fun from(state: CouiState): CouiMallIdentity? = state.account?.takeUnless {
            state.demo || it.id.isBlank() || it.token.isBlank() || it.userid.isBlank() || it.id in state.failedAccountIds
        }?.let { CouiMallIdentity(it.id, state.accountEpoch, state.vehicleEpoch, state.selectedVin, it.token, it.userid) }
    }
}
internal enum class CouiMallScreen { Browse, Detail, Cart, Addresses, Checkout, Ledger, Order, MyOrders, OrderDetail }
internal data class CouiMallDestination(val screen: CouiMallScreen, val productId: String = "")

internal data class CouiMallQuote(val cashTotal: BigDecimal, val integralTotal: BigDecimal, val cash: BigDecimal,
    val integral: BigDecimal, val shipping: BigDecimal, val coupon: BigDecimal, val integralDiscount: BigDecimal,
    val detail: List<CouiMallOrderLine>)

internal object CouiMallContract {
    /** A detail sheet is a long stack of pictures; keep the gallery bounded so one product cannot exhaust memory. */
    private const val MAX_DETAIL_IMAGES = 20

    fun quote(data: Any?, expected: List<CouiMallOrderLine>): CouiMallQuote {
        val row = data as? JSONObject ?: throw CouiMallFailure("MALFORMED")
        fun required(key: String) = number(row, key) ?: throw CouiMallFailure("MALFORMED")
        val details = objects(row.opt("orderDetail")).map { detail ->
            val productId = id(detail, "productId"); val skuId = id(detail, "skuId")
            val line = expected.singleOrNull { it.productId == productId && it.skuId == skuId } ?: throw CouiMallFailure("MALFORMED")
            require(integer(detail, "productQuantity") == line.quantity)
            line
        }
        require(expected.isNotEmpty() && expected.map { it.productId to it.skuId }.distinct().size == expected.size)
        require(details.size == expected.size && details.toSet() == expected.toSet())
        return CouiMallQuote(required("cashTotalAmount"), required("integralTotalAmount"), required("cashAmount"),
            required("integralAmount"), required("shippingCost"), required("couponDiscount"), required("integralDiscount"), expected.toList())
    }
    fun createOrder(lines: List<CouiMallOrderLine>, address: CouiMallAddress, quote: CouiMallQuote): JSONObject {
        require(address.id.isNotBlank() && address.valid() && lines == quote.detail)
        return JSONObject().put("addressId", address.id).put("billId", "").put("cardNumber", "").put("orderSource", "")
            .put("orderType", "2").put("receiveName", "").put("receivePhone", "").put("referralCode", "").put("storeId", "")
            .put("userCouponIds", "").put("vehicleGetType", "").put("vehiclePayType", "").put("version", "2").put("enterSource", 0)
            .put("cashAmount", quote.cash).put("cashTotalAmount", quote.cashTotal).put("couponDiscount", quote.coupon)
            .put("integralAmount", quote.integral).put("integralTotalAmount", quote.integralTotal)
            .put("orderDetail", JSONArray().also { array -> lines.forEach { line -> array.put(JSONObject()
                .put("buyNumber", line.quantity).put("productId", line.productId).put("productName", line.name)
                .put("skuId", line.skuId).put("userCouponId", 0)) } })
    }
    fun createdOrder(data: Any?): String = (data as? String)?.trim()
        ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) && it !in setOf("true", "false", "null") }
        ?: throw CouiMallFailure("ORDER_UNKNOWN")

    fun text(row: JSONObject, key: String): String = row.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim().orEmpty()

    /**
     * Announcement bodies are CMS rich text. The detail page shows a paragraph and one picture, so
     * tags, entities and layout-only blank lines are folded into readable plain text here instead of
     * rendering markup verbatim.
     */
    fun richText(html: String): String {
        if (html.isBlank()) return ""
        var body = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        body = body.replace(Regex("(?i)<br\\s*/?>|</p\\s*>|</div\\s*>|</li\\s*>|</tr\\s*>|</h[1-6]\\s*>"), "\n")
        body = body.replace(Regex("(?s)<[^>]*>"), " ")
        val decoded = StringBuilder(body.length)
        var index = 0
        while (index < body.length) {
            val ch = body[index]
            if (ch == '&') {
                val end = body.indexOf(';', index + 1)
                if (end in (index + 2)..(index + 10)) {
                    val replacement = decodeEntity(body.substring(index + 1, end))
                    if (replacement != null) {
                        decoded.append(replacement)
                        index = end + 1
                        continue
                    }
                }
            }
            decoded.append(ch)
            index++
        }
        return decoded.toString().lines()
            .map { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
            .filter(String::isNotEmpty)
            .joinToString("\n")
    }

    /** First image embedded in the announcement; the fallback picture when no detail image is set. */
    fun richImage(html: String): String = richImages(html).firstOrNull().orEmpty()

    /** Announcement bodies stack several pictures into one long detail sheet, so every source is kept in order. */
    fun richImages(html: String): List<String> =
        Regex("(?is)<img[^>]*?src\\s*=\\s*['\"]([^'\"]+)['\"]").findAll(html)
            .map { it.groupValues[1].trim() }.filter { it.startsWith("http", true) }.distinct().toList()

    /**
     * Product pictures arrive as a serialized media array (`[{"url":"https://…","type":"image"}]`)
     * rather than a bare address, so the raw field has to be unwrapped before it can be fetched.
     */
    fun picture(raw: String): String = pictures(raw).firstOrNull().orEmpty()

    /** The same media field can carry several pictures; the detail sheet keeps every one of them. */
    fun pictures(raw: String): List<String> {
        val value = raw.trim()
        if (!value.startsWith("[")) return listOfNotNull(value.takeIf { it.startsWith("http", true) })
        val array = runCatching { JSONArray(value) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { text(it, "url") }?.takeIf { it.startsWith("http", true) }
        }.distinct()
    }

    private fun decodeEntity(entity: String): String? = when (entity.lowercase()) {
        "nbsp" -> " "
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "mdash" -> "\u2014"
        "ndash" -> "\u2013"
        "hellip" -> "\u2026"
        else -> when {
            entity.startsWith("#x", ignoreCase = true) -> entity.drop(2).toIntOrNull(16)?.let(::codePoint)
            entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let(::codePoint)
            else -> null
        }
    }

    private fun codePoint(code: Int): String? = if (code in 1..0x10FFFF) String(Character.toChars(code)) else null
    fun id(row: JSONObject, key: String): String = row.opt(key)?.takeIf { it is String || it is Number }?.toString()?.trim()
        ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
        ?: throw CouiMallFailure("MALFORMED")
    fun number(row: JSONObject, key: String): BigDecimal? = text(row, key).toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
    fun integer(row: JSONObject, key: String): Int? = number(row, key)?.let { runCatching { it.intValueExact() }.getOrNull() }
    fun objects(data: Any?): List<JSONObject> {
        val array = data as? JSONArray ?: throw CouiMallFailure("MALFORMED")
        return (0 until array.length()).map { array.optJSONObject(it) ?: throw CouiMallFailure("MALFORMED") }
    }
    private fun objectData(data: Any?): JSONObject = data as? JSONObject ?: throw CouiMallFailure("MALFORMED")
    fun price(row: JSONObject) = CouiMallPrice(number(row, "salePriceCash"), number(row, "salePriceIntegral"), text(row, "saleType"))
    private fun product(row: JSONObject, identityKey: String = "productId") = CouiMallProduct(id(row, identityKey), text(row, "productName"),
        picture(text(row, "productDisPicUrl")).ifBlank { picture(text(row, "productUrl")) }
            .ifBlank { richImage(text(row, "announceContent")) }, price(row), text(row, "productLabel"))
    fun categories(data: Any?): List<CouiMallCategory> = objects(data).map { CouiMallCategory(id(it, "productCategoryId"), text(it, "categoryName")) }.distinctBy { it.id }
    fun products(data: Any?): CouiMallProductPage {
        val row = objectData(data)
        val products = objects(row.opt("productList")).map { product(it) }
        val count = integer(row, "productCount") ?: throw CouiMallFailure("MALFORMED")
        return CouiMallProductPage(products, count)
    }
    fun detail(productId: String, data: Any?, checkData: Any?): CouiMallDetail {
        val row = objectData(data); val check = objectData(checkData)
        require(id(row, "uuid") == productId && id(check, "productId") == productId)
        val skus = objects(check.opt("voList")).map { sku ->
            CouiMallSku(id(sku, "uuid"), text(sku, "attributeValueName1"), text(sku, "attributeValueName2"),
                picture(text(sku, "productUrl")), price(sku), integer(sku, "stock"))
        }
        require(skus.map { it.id }.distinct().size == skus.size)
        val announcement = text(row, "announceContent")
        // The detailed sheet is image-only. The long description lives in productDetailH5, while the
        // media fields hold several pictures each; the announcement is only the return-policy notice,
        // so it stays a last-resort fallback.
        val gallery = (richImages(text(row, "productDetailH5"))
            + pictures(text(row, "productDetPicUrl"))
            + pictures(text(row, "productDisPicUrl")))
            .filter(String::isNotBlank).distinct()
            .ifEmpty { richImages(announcement) }
            .take(MAX_DETAIL_IMAGES)
        return CouiMallDetail(product(row, "uuid"), gallery, skus,
            text(check, "saleFlag"), integer(check, "buyLimitType"), integer(check, "buyLimitNumber"), integer(check, "remainBuyNumber"))
    }
    fun cart(data: Any?): List<CouiMallCartLine> = objects(data).map { row ->
        CouiMallCartLine(id(row, "uuid"), product(row), id(row, "skuId"),
            listOf(text(row, "attributeValueName1"), text(row, "attributeValueName2")).filter(String::isNotBlank).joinToString(" · "),
            integer(row, "productQuantity")?.takeIf { it > 0 } ?: throw CouiMallFailure("MALFORMED"),
            integer(row, "stock"), integer(row, "buyLimitType"), integer(row, "buyLimitNumber"), integer(row, "remainBuyNumber"))
    }
    /** Discount rows contain pricing only; preserve the verified cart metadata and canonical selection order. */
    fun cartQuote(data: Any?, expected: List<CouiMallCartLine>): List<CouiMallCartLine> {
        require(expected.isNotEmpty() && expected.map { it.id }.distinct().size == expected.size)
        val rows = objects(objectData(data).opt("cartDetailList"))
        require(rows.size == expected.size && rows.map { id(it, "uuid") }.distinct().size == rows.size)
        val priced = rows.associateBy { id(it, "uuid") }
        return expected.map { line ->
            val row = priced[line.id] ?: throw CouiMallFailure("MALFORMED")
            require(id(row, "productId") == line.product.id && id(row, "skuId") == line.skuId && integer(row, "productQuantity") == line.quantity)
            val cash = number(row, "cashAmount") ?: throw CouiMallFailure("MALFORMED")
            val points = number(row, "integralAmount") ?: throw CouiMallFailure("MALFORMED")
            line.copy(product = line.product.copy(price = CouiMallPrice(cash, points, line.product.price.saleType)))
        }
    }
    fun addresses(data: Any?): List<CouiMallAddress> = objects(data).map { row ->
        CouiMallAddress(id(row, "uuid"), text(row, "receiveName"), text(row, "receivePhone"), text(row, "province"),
            text(row, "city"), text(row, "region"), text(row, "detailAddress"), text(row, "defaultFlag") == "1",
            text(row, "cityAddressName"))
    }
    fun orders(data: Any?): List<CouiMallOrder> = objects(data).map { row ->
        order(row, text(row, "orderStatus"))
    }
    fun orderDetail(orderId: String, data: Any?): CouiMallOrderDetail {
        val row = data as? JSONObject ?: throw CouiMallFailure("MALFORMED")
        val id = id(row, "uuid")
        if (id.isNotBlank() && id != orderId) throw CouiMallFailure("MALFORMED")
        val payTime = text(row, "payTime"); val deliveryTime = text(row, "deliveryTime")
        val receiptTime = text(row, "receiptTime"); val commentTime = text(row, "commentTime")
        return CouiMallOrderDetail(
            order(row, text(row, "orderStatus"), payTime, deliveryTime, receiptTime, commentTime),
            text(row, "receiveName"), text(row, "receivePhone"), text(row, "cityAddressName"),
            text(row, "detailAddress"), text(row, "payNo"), number(row, "freightPrice"), text(row, "createDate"),
            payTime, deliveryTime, receiptTime,
        )
    }
    private fun order(row: JSONObject, status: String, payTime: String = "", deliveryTime: String = "",
        receiptTime: String = "", commentTime: String = ""): CouiMallOrder {
        val items = objects(row.opt("orderDetail") ?: row.opt("orderDetailList") ?: JSONArray()).map { line ->
            CouiMallOrderItem(id(line, "productId"), text(line, "productName"), pictures(text(line, "productPictureUrl")).firstOrNull().orEmpty(),
                listOf(text(line, "attributeValue1"), text(line, "attributeValue2")).filter(String::isNotBlank).joinToString(" · "),
                integer(line, "buyNumber")?.takeIf { it > 0 } ?: throw CouiMallFailure("MALFORMED"))
        }
        // List rows carry orderId, the detail sheet carries uuid; either one has to be a usable id.
        val orderId = text(row, "orderId").ifBlank { text(row, "uuid") }.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
            ?: throw CouiMallFailure("MALFORMED")
        return CouiMallOrder(orderId, orderState(status, payTime, deliveryTime, receiptTime, commentTime),
            number(row, "cashTotalAmount"), number(row, "cashAmount"), number(row, "integralAmount"),
            text(row, "deliveryCompany"), text(row, "deliveryNo"), items)
    }
    /** Timestamps are the only trustworthy signal once the detail sheet is loaded; the bare status
     *  code is used for list rows, where the capture returned 3 for a fully received order. */
    fun orderState(status: String, payTime: String = "", deliveryTime: String = "", receiptTime: String = "",
        commentTime: String = ""): CouiMallOrderState {
        if (commentTime.isNotBlank()) return CouiMallOrderState.Done
        if (receiptTime.isNotBlank()) return CouiMallOrderState.Uncommented
        if (deliveryTime.isNotBlank()) return CouiMallOrderState.Shipped
        if (payTime.isNotBlank()) return CouiMallOrderState.Unshipped
        return when (status.trim()) {
            "1" -> CouiMallOrderState.Unpaid
            "2" -> CouiMallOrderState.Unshipped
            "3" -> CouiMallOrderState.Shipped
            "4" -> CouiMallOrderState.Uncommented
            "5" -> CouiMallOrderState.Done
            else -> CouiMallOrderState.Unknown
        }
    }
    fun maximum(stock: Int?, limitType: Int?, limit: Int?, remaining: Int?): Int? {
        if (stock == null) return null
        if (limitType == null) return null
        if (limitType == 0) return stock
        if (limit == null || remaining == null) return null
        return minOf(stock, limit, remaining)
    }
    fun addCart(line: CouiMallOrderLine): JSONObject {
        require(line.quantity > 0)
        return JSONObject().put("productId", line.productId).put("skuId", line.skuId).put("productQuantity", line.quantity)
    }
    fun quantity(row: CouiMallCartLine, value: Int): JSONObject {
        require(value > 0 && row.maximum?.let { value <= it } == true)
        return quantity(row, row.skuId, value)
    }
    /** The same write also swaps the SKU: the captured body carries uuid + skuId + quantity together. */
    fun quantity(row: CouiMallCartLine, skuId: String, value: Int): JSONObject {
        require(value > 0 && skuId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        return JSONObject().put("productId", row.product.id).put("skuId", skuId)
            .put("productQuantity", value).put("uuid", row.id)
    }
    fun removeCart(rows: List<CouiMallCartLine>): JSONObject {
        require(rows.isNotEmpty())
        return JSONObject().put("skuId", JSONArray().also { ids -> rows.map { it.skuId }.distinct().forEach(ids::put) })
    }
    fun addressBody(address: CouiMallAddress): JSONObject {
        require(address.valid())
        val uuid = if (address.id.isBlank()) 0L else address.id.toLongOrNull()?.takeIf { it > 0 } ?: throw CouiMallFailure("MALFORMED")
        return JSONObject().put("uuid", uuid).put("receiveName", address.name.trim()).put("receivePhone", address.phone.trim())
            .put("province", address.province.trim()).put("city", address.city.trim()).put("region", address.region.trim())
            .put("detailAddress", address.detail.trim()).put("postCode", "").put("defaultFlag", if (address.default) "1" else "0")
    }
    fun defaultAddress(address: CouiMallAddress): JSONObject = JSONObject().put("defaultFlag", "1")
        .put("uuid", address.id.toLongOrNull()?.takeIf { it > 0 } ?: throw CouiMallFailure("MALFORMED"))
    fun cartDiscount(rows: List<CouiMallCartLine>): JSONObject = JSONObject().put("cartDetailList", JSONArray().also { array ->
        require(rows.isNotEmpty() && rows.map { it.id }.distinct().size == rows.size)
        rows.forEach { line ->
            fun numeric(value: String) = value.toLongOrNull()?.takeIf { it > 0 } ?: throw CouiMallFailure("MALFORMED")
            array.put(JSONObject().put("productId", numeric(line.product.id)).put("skuId", numeric(line.skuId))
                .put("uuid", numeric(line.id)).put("productQuantity", line.quantity).put("saleType", line.product.price.saleType))
        }
    })
    fun orderDiscount(lines: List<CouiMallOrderLine>, integralAmount: BigDecimal): JSONObject {
        require(lines.isNotEmpty() && lines.all { it.quantity > 0 } && integralAmount.signum() >= 0 &&
            lines.map { it.productId to it.skuId }.distinct().size == lines.size)
        return JSONObject().put("integralAmount", integralAmount).put("integralOrder", 0).put("orderSource", "").put("orderType", "2")
            .put("userCouponIds", "").put("orderDetail", JSONArray().also { array -> lines.forEach { line ->
                array.put(addCart(line).put("productName", line.name).put("userCouponId", 0))
            } })
    }
    fun orderCheck(lines: List<CouiMallOrderLine>, integralAmount: BigDecimal): JSONObject = JSONObject()
        .put("integralAmount", integralAmount).put("orderId", "").put("version", "2")
        .put("products", JSONArray().also { array -> lines.forEach { array.put(JSONObject().put("productId", it.productId)
            .put("skuId", it.skuId).put("buyNumber", it.quantity)) } })
}
