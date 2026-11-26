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
internal fun readInstrumentFirmwareInfo(data: Any?): InstrumentFirmwareInfo? {
    val info = data as? JSONObject ?: return null
    fun text(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
        when (val value = info.opt(key)) {
            is String -> value.trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            is Number -> value.takeIf { it.toDouble().isFinite() }?.toString()
            else -> null
        }
    }.orEmpty()
    val installed = text("softwareVersion", "currentVersion")
    val target = text("otaVersion", "targetVersion")
    val status = when (text("upgradeStatus", "status").lowercase()) {
        "waiting" -> InstrumentFirmwareStatus.WAITING
        "downloading" -> InstrumentFirmwareStatus.DOWNLOADING
        "upgrading" -> InstrumentFirmwareStatus.UPGRADING
        "success", "succeeded" -> InstrumentFirmwareStatus.SUCCEEDED
        "failed", "error" -> InstrumentFirmwareStatus.FAILED
        "canceled", "cancelled" -> InstrumentFirmwareStatus.CANCELLED
        else -> InstrumentFirmwareStatus.UNKNOWN
    }
    if (installed.isEmpty() && target.isEmpty() && status == InstrumentFirmwareStatus.UNKNOWN) return null
    return InstrumentFirmwareInfo(installed, target, status)
}

/** 仅渲染现有 ota_info 的结果；导航、检查更新与车辆身份校验由调用页负责。 */
@Composable
internal fun CouiInstrumentFirmwareInfo(
    reply: CouiReply?,
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
    val info = readInstrumentFirmwareInfo(reply?.takeIf { it.ok }?.data)
    val unavailable = stringResource(R.string.cf_not_available)
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup {
            if (info == null) {
                item {
                    val message = when {
                        loading && reply == null -> R.string.cif_loading
                        reply?.ok == false -> R.string.cf_read_failed
                        else -> R.string.cif_no_info
                    }
                    BasicComponent(summary = stringResource(message))
                }
            } else {
                item {
                    BasicComponent(title = stringResource(R.string.cif_installed),
                        summary = info.installedVersion.ifBlank { unavailable })
                }
                item {
                    BasicComponent(title = stringResource(R.string.cif_target),
                        summary = info.targetVersion.ifBlank { unavailable })
                }
                item {
                    val status = when (info.status) {
                        InstrumentFirmwareStatus.WAITING -> R.string.cif_waiting
                        InstrumentFirmwareStatus.DOWNLOADING -> R.string.cif_downloading
                        InstrumentFirmwareStatus.UPGRADING -> R.string.cif_upgrading
                        InstrumentFirmwareStatus.SUCCEEDED -> R.string.cif_succeeded
                        InstrumentFirmwareStatus.FAILED -> R.string.cif_failed
                        InstrumentFirmwareStatus.CANCELLED -> R.string.cif_cancelled
                        InstrumentFirmwareStatus.UNKNOWN -> R.string.cif_unknown
                    }
                    BasicComponent(title = stringResource(R.string.cif_status), summary = stringResource(status))
                }
            }
        }
    }
}
