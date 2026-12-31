package io.github.lswlc33.zeehocoui.profile

import kotlinx.serialization.json.*

private var checks = 0
private fun verify(value: Boolean, label: String) { checks++; check(value) { label } }

fun main() {
    val listPayload = buildJsonObject {
        put("bpictures", "[{\"type\":\"image\",\"url\":\"https://synthetic.example/list-a.jpg\"},{\"url\":\"https://synthetic.example/list-hidden.jpg\",\"show\":false}]")
    }
    verify(profileSocialPictures(listPayload) == listOf("https://synthetic.example/list-a.jpg"), "list bpictures JSON string is decoded and hidden image omitted")

    val detailPayload = buildJsonObject {
        put("pictureUrls", buildJsonArray {
            add(buildJsonObject { put("url", "https://synthetic.example/detail-a.webp") })
            add(buildJsonObject { put("url", "https://synthetic.example/detail-b.png"); put("show", 1) })
        })
    }
    verify(profileSocialPictures(detailPayload) == listOf("https://synthetic.example/detail-a.webp", "https://synthetic.example/detail-b.png"), "detail pictureUrls array preserves image order")
    verify(profileSocialPictures(buildJsonObject { put("pictureUrls", buildJsonArray { add("https://synthetic.example/direct.webp") }) }) == listOf("https://synthetic.example/direct.webp"), "direct string URL entries are accepted")

    verify(profileSocialPictures(buildJsonObject { put("bpictures", "[]"); put("coverPictureUrl", "https://synthetic.example/cover.jpg") }) == listOf("https://synthetic.example/cover.jpg"), "cover is used when image list is empty")
    verify(profileSocialPictures(buildJsonObject { put("pictureUrls", "null"); put("coverPictureUrl", "javascript:synthetic") }).isEmpty(), "unsafe cover is rejected")

    val listRow = buildJsonObject { put("bpictures", "[]"); put("content", "synthetic post") }
    val detail = Json.parseToJsonElement("""{"uid":"synthetic-user","data":{"pictureUrls":[{"url":"https://synthetic.example/detail.jpg"}]}}""")
    val merged = profileSocialPostDetail(listRow, detail, "synthetic-user")
    verify(profileSocialPictures(merged) == listOf("https://synthetic.example/detail.jpg"), "matching owner's detail images override list projection")
    val mismatched = Json.parseToJsonElement("""{"uid":"other-synthetic-user","data":{"pictureUrls":[{"url":"https://synthetic.example/private.jpg"}]}}""")
    verify(profileSocialPictures(profileSocialPostDetail(listRow, mismatched, "synthetic-user")).isEmpty(), "other owner's detail payload is ignored")
    println("PASS synthetic image projection: $checks checks")
}
