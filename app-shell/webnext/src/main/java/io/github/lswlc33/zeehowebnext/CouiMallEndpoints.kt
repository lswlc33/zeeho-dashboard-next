package io.github.lswlc33.zeehowebnext

/** Endpoint paths and methods observed in the sanitized mall captures. Standard app signing applies. */
internal object CouiMallEndpoints {
    private const val ROOT = "/v1.0/mall/cfmotoservermall"
    private fun e(id: String, path: String, method: String = "GET", query: Map<String, String> = emptyMap()) =
        CouiEndpoint(id, ROOT + path, method, query = query)
    val all = listOf(
        e("mall_categories", "/surrMall/productCategorys", query = mapOf("channel" to "1")),
        e("mall_products", "/surrMall/products/category", query = mapOf("channel" to "1", "page" to "1", "pageSize" to "20", "productCategoryId" to "{productCategoryId}")),
        e("mall_detail", "/mallProduct/productDetail", query = mapOf("productId" to "{productId}")),
        e("mall_skus", "/mallProduct/productCheckInfo", query = mapOf("productId" to "{productId}")),
        e("mall_cart", "/cart/cartListInfo_v2"),
        e("mall_cart_count", "/cart/productCountsInCart"),
        e("mall_cart_add", "/mallRight/cart_v2", "POST"),
        e("mall_cart_quantity", "/cart/cartProductQuantity", "PUT"),
        e("mall_cart_remove", "/cart/cartInfo", "PUT"),
        e("mall_cart_discount", "/app/coupon/calculateCartDiscount", "POST"),
        e("mall_addresses", "/addresses"),
        e("mall_address_save", "/address/one", "POST"),
        e("mall_address_default", "/address/default", "PUT"),
        e("mall_address_delete", "/address/one", "DELETE", query = mapOf("uuid" to "{uuid}")),
        e("mall_order_discount", "/app/coupon/calculateOrderDiscount", "POST"),
        e("mall_order_check", "/order/check", "POST"),
        e("mall_order_create", "/order/one", "POST"),
        // Captured order browsing: the list is paged by the status tab, the detail sheet is keyed by order id.
        e("mall_orders", "/orders", query = mapOf("page" to "{page}", "pageSize" to "10", "status" to "{status}")),
        e("mall_order_detail", "/mallProduct/order/{orderId}"),
    )
    val writes = setOf("mall_cart_add", "mall_cart_quantity", "mall_cart_remove", "mall_address_save", "mall_address_default", "mall_address_delete", "mall_order_create")
}
