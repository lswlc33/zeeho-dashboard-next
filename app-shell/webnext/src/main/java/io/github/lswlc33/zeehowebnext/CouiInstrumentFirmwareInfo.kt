package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import org.json.JSONArray
import org.json.JSONObject

internal data class InstrumentFirmwareInfo(
    val installedVersion: String,
    val targetVersion: String,
    val status: InstrumentFirmwareStatus,
)

internal enum class InstrumentFirmwareStatus {
    WAITING, DOWNLOADING, UPGRADING, SUCCEEDED, FAILED, CANCELLED, UNKNOWN,
}

/** 仅投影可展示的字段，不接触签名下载地址、车机 Wi-Fi 凭据或原始响应文本。 */
private fun JSONObject.firmwareText(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
    val value = opt(key)
    when {
        value is String -> value.trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
        value is Number && value.toDouble().isFinite() -> value.toString()
        else -> null
    }
}.orEmpty()

private fun firmwareStatus(value: String): InstrumentFirmwareStatus = when (value.lowercase()) {
    "waiting" -> InstrumentFirmwareStatus.WAITING
    "downloading" -> InstrumentFirmwareStatus.DOWNLOADING
    "upgrading" -> InstrumentFirmwareStatus.UPGRADING
    "success", "succeeded" -> InstrumentFirmwareStatus.SUCCEEDED
    "failed", "error" -> InstrumentFirmwareStatus.FAILED
    "canceled", "cancelled" -> InstrumentFirmwareStatus.CANCELLED
    else -> InstrumentFirmwareStatus.UNKNOWN
}

internal fun readInstrumentFirmwareInfo(data: Any?): InstrumentFirmwareInfo? {
    val info = data as? JSONObject ?: return null
    val installed = info.firmwareText("softwareVersion", "currentVersion")
    val target = info.firmwareText("otaVersion", "targetVersion")
    val status = info.firmwareText("upgradeStatus", "status")
    if (installed.isEmpty() && target.isEmpty() && status.isEmpty()) return null
    return InstrumentFirmwareInfo(installed, target, firmwareStatus(status))
}

internal data class InstrumentFirmwareRecord(
    val version: String,
    val status: InstrumentFirmwareStatus,
    val time: String,
)

internal fun readInstrumentFirmwareRecord(row: JSONObject): InstrumentFirmwareRecord? {
    val version = row.firmwareText("version", "targetVersion", "otaVersion", "softwareVersion")
    val rawStatus = row.firmwareText("status", "upgradeStatus", "state")
    val time = row.firmwareText("finishTime", "updateTime", "updatedAt", "gmtModified",
        "createTime", "createdAt", "gmtCreate", "createDate")
    if (version.isBlank() && rawStatus.isBlank() && time.isBlank()) return null
    return InstrumentFirmwareRecord(version, firmwareStatus(rawStatus), time)
}

/** 无记录必须由明确的空列表得出，不能把空响应或未知结构解释成无记录。 */
internal fun instrumentFirmwareRecordsEmpty(data: Any?): Boolean {
    val list = when (data) {
        is JSONArray -> data
        is JSONObject -> listOf("records", "list", "rows", "data", "items", "historyList")
            .firstNotNullOfOrNull { data.opt(it) as? JSONArray }
        else -> null
    }
    return list?.length() == 0
}

/** 仅渲染现有 ota_info 的结果；导航、检查更新与车辆身份校验由调用页负责。 */
@Composable
internal fun CouiInstrumentFirmwareInfo(
    reply: CouiReply?,
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
    val info = readInstrumentFirmwareInfo(reply?.takeIf { it.ok }?.data)
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup {
            if (info == null) {
                item {
                    val message = when {
                        reply == null && loading -> R.string.cif_loading
                        reply?.ok != true -> R.string.cf_read_failed
                        else -> R.string.cif_no_info
                    }
                    BasicComponent(summary = stringResource(message))
                }
            } else {
                item {
                    CouiPropertyValueRow(stringResource(R.string.cif_installed), info.installedVersion)
                }
                item {
                    CouiPropertyValueRow(stringResource(R.string.cif_target), info.targetVersion)
                }
                item {
                    CouiPropertyValueRow(stringResource(R.string.cif_status), stringResource(info.status.label()))
                }
            }
        }
    }
}

@Composable
internal fun CouiInstrumentFirmwareRecords(
    reply: CouiReply?,
    loading: Boolean,
    rows: List<JSONObject>,
    modifier: Modifier = Modifier,
) {
    val records = rows.mapNotNull(::readInstrumentFirmwareRecord).ifEmpty {
        val single = (reply?.takeIf { it.ok }?.data as? JSONObject)?.let(::readInstrumentFirmwareRecord)
        listOfNotNull(single)
    }
    PreferenceCategory(title = stringResource(R.string.cif_records))
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup {
            if (records.isEmpty()) item {
                val message = when {
                    reply == null && loading -> R.string.cif_loading_records
                    reply?.ok != true -> R.string.cf_read_failed
                    instrumentFirmwareRecordsEmpty(reply.data) -> R.string.cif_empty_records
                    else -> R.string.cif_unknown_records
                }
                BasicComponent(summary = stringResource(message))
            }
            records.forEachIndexed { index, record ->
                item(key = index) {
                    val title = record.version.ifBlank { stringResource(R.string.cf_record, index + 1) }
                    val status = stringResource(record.status.label())
                    BasicComponent(title = title, summary = listOf(status, record.time)
                        .filter { it.isNotBlank() }.joinToString(" · "))
                }
            }
        }
    }
}

private fun InstrumentFirmwareStatus.label(): Int = when (this) {
    InstrumentFirmwareStatus.WAITING -> R.string.cif_waiting
    InstrumentFirmwareStatus.DOWNLOADING -> R.string.cif_downloading
    InstrumentFirmwareStatus.UPGRADING -> R.string.cif_upgrading
    InstrumentFirmwareStatus.SUCCEEDED -> R.string.cif_succeeded
    InstrumentFirmwareStatus.FAILED -> R.string.cif_failed
    InstrumentFirmwareStatus.CANCELLED -> R.string.cif_cancelled
    InstrumentFirmwareStatus.UNKNOWN -> R.string.cif_unknown
}
