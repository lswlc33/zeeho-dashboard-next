package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * One node of the bundled province / city / district table used by the mall address sheet, so the user
 * picks a region by name and the sheet keeps the six-digit code the service stores.
 */
internal data class CouiMallRegion(val code: String, val name: String, val children: List<CouiMallRegion> = emptyList())

/**
 * Region table loaded from assets/mall_region_cn.json once per process.
 *
 * The file is the national administrative division list (31 provinces, 342 cities, 3056 districts) from
 * modood/Administrative-divisions-of-China (WTFPL), trimmed to the name and the six-digit code per level.
 * Hong Kong, Macao and Taiwan are not part of that list, so an address holding one of those codes keeps
 * its raw value until the user picks another region.
 */
internal object CouiMallRegions {
    private const val ASSET = "mall_region_cn.json"

    @Volatile
    private var cached: List<CouiMallRegion>? = null

    fun all(context: Context): List<CouiMallRegion> = cached ?: synchronized(this) {
        cached ?: read(context).also { cached = it }
    }

    private fun read(context: Context): List<CouiMallRegion> = runCatching {
        context.assets.open(ASSET).bufferedReader().use { reader -> parse(JSONArray(reader.readText())) }
    }.getOrElse { emptyList() }

    fun parse(array: JSONArray): List<CouiMallRegion> = List(array.length()) { index -> node(array.getJSONObject(index)) }

    private fun node(row: JSONObject): CouiMallRegion {
        val children = row.optJSONArray("k")
        return CouiMallRegion(row.optString("c"), row.optString("n"),
            if (children == null) emptyList() else List(children.length()) { index -> node(children.getJSONObject(index)) })
    }
}

/** A municipality stores "市辖区" as the city level; show the province name there instead. */
internal fun CouiMallRegion.label(parent: CouiMallRegion?): String =
    if (name == "市辖区" && parent != null) parent.name else name
