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
internal data class CouiMallDetail(val product: CouiMallProduct, val description: String, val detailImage: String,
    val skus: List<CouiMallSku>, val saleFlag: String, val limitType: Int?, val limit: Int?, val remaining: Int?) {
    fun maximum(sku: CouiMallSku): Int? = CouiMallContract.maximum(sku.stock, limitType, limit, remaining)
}
internal data class CouiMallCartLine(val id: String, val product: CouiMallProduct, val skuId: String, val description: String,
    val quantity: Int, val stock: Int?, val limitType: Int?, val limit: Int?, val remaining: Int?) {
    val maximum: Int? get() = CouiMallContract.maximum(stock, limitType, limit, remaining)
    fun orderLine() = CouiMallOrderLine(product.id, product.name, skuId, quantity)
}
internal data class CouiMallAddress(val id: String, val name: String, val phone: String, val province: String,
    val city: String, val region: String, val detail: String, val default: Boolean) {
    val formatted: String get() = listOf(province, city, region, detail).filter(String::isNotBlank).joinToString(" ")
    fun valid(): Boolean = name.trim().isNotEmpty() && phone.matches(Regex("[0-9+ -]{6,20}")) &&
        listOf(province, city, region, detail).all { it.trim().isNotEmpty() && it.length <= 200 && it.none { char -> char.code < 32 } }
}
internal data class CouiMallOrderLine(val productId: String, val name: String, val skuId: String, val quantity: Int)
internal data class CouiMallIdentity(val accountId: String, val accountEpoch: Long, val vehicleEpoch: Long, val vehicle: String,
    val accountToken: String = "", val accountUserId: String = "") {
    companion object {
        fun from(state: CouiState): CouiMallIdentity? = state.account?.takeUnless {
            state.demo || it.id.isBlank() || it.token.isBlank() || it.userid.isBlank() || it.id in state.failedAccountIds
        }?.let { CouiMallIdentity(it.id, state.accountEpoch, state.vehicleEpoch, state.selectedVin, it.token, it.userid) }
    }
}
internal enum class CouiMallScreen { Browse, Detail, Cart, Addresses, Checkout, Ledger, Order }
internal data class CouiMallDestination(val screen: CouiMallScreen, val productId: String = "")

internal data class CouiMallQuote(val cashTotal: BigDecimal, val integralTotal: BigDecimal, val cash: BigDecimal,
    val integral: BigDecimal, val shipping: BigDecimal, val coupon: BigDecimal, val integralDiscount: BigDecimal,
    val detail: List<CouiMallOrderLine>)

internal object CouiMallContract {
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
        text(row, "productDisPicUrl").ifBlank { text(row, "productUrl") }, price(row), text(row, "productLabel"))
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
                text(sku, "productUrl"), price(sku), integer(sku, "stock"))
        }
        require(skus.map { it.id }.distinct().size == skus.size)
        return CouiMallDetail(product(row, "uuid"), text(row, "announceContent"), text(row, "productDetPicUrl"), skus,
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
            text(row, "city"), text(row, "region"), text(row, "detailAddress"), text(row, "defaultFlag") == "1")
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
        return addCart(row.orderLine().copy(quantity = value)).put("uuid", row.id)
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
