package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.*

/** 独立真值表：只依赖生产模型 ThemeShopModel.kt，不依赖 Compose/网络。运行入口见 test/coui-theme-shop-contract.mjs。 */

private fun obj(vararg values: Pair<String, JsonElement>): JsonObject = JsonObject(mapOf(*values))
private fun num(value: Number): JsonElement = JsonPrimitive(value)
private fun str(value: String): JsonElement = JsonPrimitive(value)
private fun check(condition: Boolean, label: String) { if (!condition) error("FAILED: " + label) }
private fun json(raw: String): JsonElement = Json.parseToJsonElement(raw)

fun main() {
    // 作用域过滤：2 过滤，1/3 保留
    check(!androidThemeDashboardVisible(obj("themeScope" to num(2))), "scope 2 hidden")
    check(androidThemeDashboardVisible(obj("themeScope" to num(1))), "scope 1 shown")
    check(androidThemeDashboardVisible(obj("themeScope" to num(3))), "scope 3 shown")
    check(androidThemeDashboardVisible(obj("themeScope" to str("3"))), "scope 3 string shown")
    val listed = obj("list" to JsonArray(listOf(
        obj("themeId" to num(1), "themeScope" to num(1), "salePrice" to num(0)),
        obj("themeId" to num(2), "themeScope" to num(2), "salePrice" to num(0)),
        obj("themeId" to num(3), "themeScope" to num(3), "salePrice" to num(9.9)),
        obj("themeId" to str("not-a-number"), "themeScope" to num(1)),
    )))
    check(androidThemeRows(listed).mapNotNull(::androidThemeId) == listOf(1L, 3L), "rows keep only dashboard scope")

    // 价格与可应用性
    val free = obj("themeId" to num(4), "themeScope" to num(1), "salePrice" to num(0))
    val paid = obj("themeId" to num(5), "themeScope" to num(1), "salePrice" to num(19.9), "purchased" to JsonPrimitive(false))
    val bought = obj("themeId" to num(6), "themeScope" to num(1), "salePrice" to num(19.9), "purchased" to str("true"))
    check(androidThemeFree(free) && androidThemeApplicable(free), "free theme applicable")
    check(!androidThemeApplicable(paid), "unpurchased paid theme is preview only")
    check(androidThemeApplicable(bought), "purchased theme applicable")
    check(androidThemePrice(obj("activityPrice" to num(9.9), "salePrice" to num(19.9), "originalPrice" to num(29.9))) == 9.9, "activity price wins")
    check(androidThemePrice(obj("salePrice" to num(19.9), "originalPrice" to num(29.9))) == 19.9, "sale price next")
    check(androidThemeDiscount(obj("activityPrice" to num(9.9), "originalPrice" to num(29.9))) == 20.0, "discount = original - activity")
    check(androidThemePriceText(10.0) == "10" && androidThemePriceText(9.9) == "9.9", "price text")
    check(androidThemeUseFlag(obj("useFlag" to str("1"))) && !androidThemeUseFlag(obj("useFlag" to num(0))), "useFlag parse")
    check(androidThemeNewFlag(obj("newFlag" to JsonPrimitive(true))), "newFlag parse")

    // 只取仪表侧素材
    val detail = obj(
        "listImageUrl" to str("https://cdn.example.com/list.png"),
        "detailImages" to json("[\"https://cdn.example.com/a.png\",\"https://cdn.example.com/b.png\"]"),
        "appThemeImage" to str("https://cdn.example.com/app.png"),
        "appDetailImages" to json("[\"https://cdn.example.com/app-detail.png\"]"),
        "appThemeResource" to str("https://cdn.example.com/resource.zip"),
        "dashVideoCover" to str("https://cdn.example.com/cover.png"),
    )
    val images = androidThemeImages(detail)
    check(images.size == 3, "three dashboard images")
    check(images.none { it.contains("app") }, "app side images never rendered")
    check(androidThemeVideoCover(detail) == "https://cdn.example.com/cover.png", "video cover")
    check(androidThemeImages(obj("listImageUrl" to str("http://cdn.example.com/x.png"))).isEmpty(), "http rejected")
    check(androidThemeImages(obj("listImageUrl" to str("https://user:pass@cdn.example.com/x.png"))).isEmpty(), "credentials rejected")
    check(androidThemeImages(obj("listImageUrl" to str("https://localhost/x.png"))).isEmpty(), "localhost rejected")

    // 富文本 / 评分 / 销量
    check(androidThemeIntro(obj("richTextContent" to str("<p>霓虹 <b>仪表</b></p><script>x()</script>"))) == "霓虹 仪表", "rich text stripped")
    check(androidThemeIntro(obj("richTextContentH5" to str("https://example.com/h5"))).isEmpty(), "h5 url not rendered")
    check(androidThemeIntro(obj("themeIntro" to str("复古仪表"))) == "复古仪表", "themeIntro fallback")
    val ratings = androidThemeRatings(obj("serviceEvaluate" to str("""[{"code":"1","codename":"综合","grade":"4.8"}]""")))
    check(ratings.size == 1 && ratings[0].name == "综合" && ratings[0].grade == "4.8", "rating parse")
    check(androidThemeSales(obj("salesCount" to num(321))) == 321, "sales count")

    // 进度
    check(androidThemeProgress(obj("progress" to num(40), "message" to str("下发中"))) == (40 to "下发中"), "progress flat")
    check(androidThemeProgress(obj("data" to obj("progress" to num(150))))!!.first == 100, "progress clamp")
    check(androidThemeProgress(obj("message" to str("wait"))) == null, "progress missing is unknown")
    check(androidThemeProgress(JsonPrimitive("x")) == null, "progress wrong shape")

    // 回读
    val used = obj("themeId" to num(7), "useFlag" to JsonPrimitive(true))
    check(androidThemeApplied(obj("dashThemeUseFlag" to num(1)), listOf(used), 7L), "apply verified by useFlag")
    check(!androidThemeApplied(obj("dashThemeUseFlag" to num(1)), emptyList(), 8L), "home flag alone does not verify target theme")
    check(!androidThemeApplied(obj("dashThemeUseFlag" to num(0)), emptyList(), 9L), "unknown apply rejected")
    check(androidThemeApplied(obj("dashThemeUseFlag" to num(0)), emptyList(), 0L), "restore verified")
    check(!androidThemeApplied(obj(), emptyList(), 0L), "restore requires flag 0")
    check(!androidThemeApplied(obj("dashThemeUseFlag" to num(1)), listOf(used), 0L), "restore rejected while a theme is in use")

    // 门控
    check(androidThemeShopGate(3, "1", true), "gen3 supported")
    check(!androidThemeShopGate(3, "0", true), "explicit themeShopFlag=0 hides")
    check(!androidThemeShopGate(2, "1", true), "gen2 hidden")
    check(!androidThemeShopGate(1, "1", true), "gen1 hidden")
    check(!androidThemeShopGate(-1, "1", true), "unknown generation hidden")
    check(!androidThemeShopGate(3, "1", false), "no vehicle hidden")

    // 详情包裹
    check(androidThemeId(androidMediaDetailOrSelf(obj("detail" to obj("themeId" to num(10))))!!) == 10L, "detail unwrapped")
    println("theme-shop truth table: OK")
}
