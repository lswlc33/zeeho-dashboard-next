package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONObject

/** 来自旧面板已虚拟化样例，仅供查看界面；此凭据不会发给网络或写入原生会话。 */
internal object CouiDemo {
    const val ACCOUNT_ID = "coui_demo"
    fun read(context: Context): CouiState {
        check(BuildConfig.DEBUG && context.packageName.endsWith(".uiprobe"))
        val root = context.assets.open("coui_demo.json").use { input ->
            JSONObject(String(input.takeBoundedBytes(1024 * 1024), Charsets.UTF_8))
        }
        val replies = root.keys().asSequence().mapNotNull { id ->
            root.optJSONObject(id)?.let { envelope -> id to CouiReply(
                ok = envelope.optString("code") == "10000", code = envelope.optString("code"),
                message = "", data = envelope.opt("data").takeUnless { it == JSONObject.NULL },
                http = 200,
            ) }
        }.toMap()
        val rows = replies["vehicle_list"]?.array()?.couiObjects().orEmpty()
        val vehicles = rows.mapNotNull { row ->
            row.optString("vinNo").takeIf { it.isNotBlank() }?.let { CouiVehicle(it, row.optString("vehicleName"), ACCOUNT_ID, row) }
        }
        val home = replies["vehicle_home"]?.obj()
        val selected = home?.optString("vinNo")?.takeIf { vin -> vehicles.any { it.vin == vin } }
            ?: vehicles.firstOrNull()?.vin.orEmpty()
        return CouiState(
            accounts = listOf(CouiAccount(ACCOUNT_ID, "", home?.optString("bindingUserId").orEmpty(), context.getString(R.string.coui_demo))),
            currentAccountId = ACCOUNT_ID, vehicles = vehicles, selectedVin = selected,
            responses = replies, demo = true,
        )
    }
}
