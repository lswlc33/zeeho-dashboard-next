package io.github.lswlc33.zeehowebnext

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Link
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

internal enum class FirmwareCheckStatus { Idle, Checking, Available, Current, Unknown, Failed }

internal data class FirmwarePackageSummary(
    val name: String,
    val sizeBytes: Long?,
)

internal data class FirmwareCloudInfo(
    val present: Boolean,
    val softwareVersion: String,
    val targetVersion: String,
    val upgradeStatus: String,
    val packages: List<FirmwarePackageSummary>,
)

internal data class FirmwareMetadata(
    val infoFailed: Boolean,
    val info: FirmwareCloudInfo?,
    val contentFailed: Boolean,
    val officialPackages: List<FirmwarePackageSummary>,
)

/** checkVersion returns a boolean, not firmware metadata or an installation result. */
internal fun firmwareCheckStatus(data: Any?): FirmwareCheckStatus = when (data) {
    true -> FirmwareCheckStatus.Available
    false -> FirmwareCheckStatus.Current
    else -> FirmwareCheckStatus.Unknown
}

private fun firmwarePayload(value: Any?): JSONObject? {
    val root = value as? JSONObject ?: return null
    return root.optJSONObject("data") ?: root
}

private fun JSONObject.firmwareText(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
    val text = opt(key)?.toString()?.trim().orEmpty()
    text.takeIf { it.isNotEmpty() && it != "null" }
}.orEmpty()

private fun firmwareArrayObjects(array: JSONArray): List<JSONObject> =
    (0 until array.length()).mapNotNull(array::optJSONObject)

private fun firmwarePackageObjects(data: Any?, vararg fields: String): List<JSONObject> {
    if (data is JSONArray) return firmwareArrayObjects(data)
    val root = firmwarePayload(data) ?: return emptyList()
    val files = mutableListOf<JSONObject>()
    fields.forEach { field ->
        root.optJSONObject(field)?.let(files::add)
        root.optJSONArray(field)?.let { files += firmwareArrayObjects(it) }
    }
    if (files.isEmpty() && root.firmwareText("fileName", "filename", "firmwareName", "name").isNotEmpty()) {
        files += root
    }
    return files
}

private fun firmwarePackage(raw: JSONObject): FirmwarePackageSummary? {
    val file = raw.optJSONObject("fileInfo") ?: raw
    val name = file.firmwareText("fileName", "filename", "firmwareName", "name")
    if (name.isBlank()) return null
    val size = file.opt("fileSize") ?: file.opt("size") ?: file.opt("fileLength")
    val sizeBytes = when (size) {
        is Number -> size.toLong().takeIf { it >= 0 }
        is String -> size.toLongOrNull()?.takeIf { it >= 0 }
        else -> null
    }
    return FirmwarePackageSummary(name.substringAfterLast('/'), sizeBytes)
}

private fun firmwarePackages(
    data: Any?,
    vararg fields: String,
): List<FirmwarePackageSummary> = firmwarePackageObjects(data, *fields)
    .mapNotNull(::firmwarePackage)
    .distinctBy { it.name to it.sizeBytes }

internal fun firmwareCloudInfo(data: Any?): FirmwareCloudInfo {
    val root = firmwarePayload(data)
    return FirmwareCloudInfo(
        present = root != null && root.length() > 0,
        softwareVersion = root?.firmwareText("softwareVersion", "currentVersion").orEmpty(),
        targetVersion = root?.firmwareText("otaVersion", "targetVersion").orEmpty(),
        upgradeStatus = root?.firmwareText("upgradeStatus", "status").orEmpty(),
        packages = firmwarePackages(data, "fileInfo", "otaFileInfo", "fileInfoList"),
    )
}

internal fun firmwareOfficialPackages(data: Any?): List<FirmwarePackageSummary> =
    firmwarePackages(data, "fileInfoList")

internal fun firmwareCatalogModel(model: String): String? = when (model) {
    "AE3", "AE3PRO", "AE3I", "AE3IPRO" -> "ae3"
    "AE5", "AE5I", "AE5IPRO" -> "ae5"
    else -> null
}

private fun firmwareCheckIdentity(state: CouiState) = listOf(
    state.accountEpoch, state.vehicleEpoch, state.currentAccountId, state.account?.token,
    state.selectedVin, state.vehicle?.ownerAccountId,
    state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }?.token,
)

private suspend fun readFirmwareEndpoint(
    repository: CouiRepository,
    endpoint: String,
    isCurrent: () -> Boolean,
): CouiReply? = try {
    repository.call(endpoint, isCurrent = isCurrent)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

@Composable
internal fun CouiFirmwareCheckPage(
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (String) -> Unit = {},
) {
    val state by repository.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val identity = firmwareCheckIdentity(state)
    val logScope = remember(identity) {
        AppLog.account(context, state.vehicle?.ownerAccountId.orEmpty(), "", "firmware-check")
    }
    val hasVehicle = state.account != null && state.vehicle != null
    var request by remember(identity) { mutableIntStateOf(0) }
    var status by remember(identity) { mutableStateOf(FirmwareCheckStatus.Idle) }
    var metadata by remember(identity) { mutableStateOf<FirmwareMetadata?>(null) }
    val catalogModel = firmwareCatalogModel(meterVehicleModel(state))

    // No automatic request on entry. Leaving the page or changing identity cancels the read.
    LaunchedEffect(identity, request) {
        if (request == 0) return@LaunchedEffect
        if (!hasVehicle) {
            AppLog.networkAction(logScope, "firmware_check", "skipped")
            return@LaunchedEffect
        }
        val isCurrent = { firmwareCheckIdentity(repository.state.value) == identity }
        AppLog.networkAction(logScope, "firmware_check", "started")
        try {
            val (infoReply, contentReply) = coroutineScope {
                val info = async { readFirmwareEndpoint(repository, "ota_info", isCurrent) }
                val content = async { readFirmwareEndpoint(repository, "ota_content", isCurrent) }
                info.await() to content.await()
            }
            if (!isCurrent()) {
                AppLog.networkAction(logScope, "firmware_check", "discarded")
                return@LaunchedEffect
            }
            val info = infoReply?.takeIf { it.ok }?.let { firmwareCloudInfo(it.data) }
            metadata = FirmwareMetadata(
                infoFailed = infoReply?.ok != true,
                info = info,
                contentFailed = contentReply?.ok != true,
                officialPackages = contentReply?.takeIf { it.ok }?.let { firmwareOfficialPackages(it.data) }.orEmpty(),
            )

            val checkStatus = when {
                infoReply?.ok != true -> FirmwareCheckStatus.Failed
                info?.softwareVersion.isNullOrBlank() -> FirmwareCheckStatus.Unknown
                else -> {
                    val reply = repository.call("ota_check_version",
                        mapOf("targetVersion" to info.softwareVersion), isCurrent = isCurrent)
                    if (!isCurrent()) {
                        AppLog.networkAction(logScope, "firmware_check", "discarded")
                        return@LaunchedEffect
                    }
                    if (reply.ok) firmwareCheckStatus(reply.data) else FirmwareCheckStatus.Failed
                }
            }
            status = checkStatus
            AppLog.networkAction(logScope, "firmware_check", when (status) {
                FirmwareCheckStatus.Available -> "available"
                FirmwareCheckStatus.Current -> "current"
                FirmwareCheckStatus.Unknown -> "unknown"
                else -> "failed"
            })
        } catch (cancelled: CancellationException) {
            AppLog.networkAction(logScope, "firmware_check", "cancelled")
            throw cancelled
        } catch (_: Exception) {
            AppLog.networkAction(logScope, "firmware_check", "failed")
            if (isCurrent()) status = FirmwareCheckStatus.Failed
        }
    }

    CouiFirmwareCheckScreen(
        hasVehicle = hasVehicle,
        status = status,
        metadata = metadata,
        showAdvanced = !ae3MeterModel(state) || ae3MeterVehicle(state),
        onCheck = {
            AppLog.networkAction(logScope, "firmware_check", "clicked")
            if (hasVehicle && status != FirmwareCheckStatus.Checking) {
                metadata = null
                status = FirmwareCheckStatus.Checking
                request++
            } else {
                AppLog.networkAction(logScope, "firmware_check", "skipped")
            }
        },
        onBack = onBack,
        modifier = modifier,
        onOpen = onOpen,
        catalogModel = catalogModel,
        onOpenCatalog = { model ->
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wintsa123.github.io/zeeho-3d-models/firmware/?model=$model")))
            }
        },
    )
}

@Composable
internal fun CouiFirmwareCheckScreen(
    hasVehicle: Boolean,
    status: FirmwareCheckStatus,
    metadata: FirmwareMetadata?,
    showAdvanced: Boolean,
    onCheck: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (String) -> Unit = {},
    catalogModel: String? = null,
    onOpenCatalog: (String) -> Unit = {},
) {
    val message = when {
        !hasVehicle -> R.string.fwc_no_vehicle
        status == FirmwareCheckStatus.Checking -> R.string.fwc_checking
        status == FirmwareCheckStatus.Available -> R.string.fwc_available
        status == FirmwareCheckStatus.Current -> R.string.fwc_current
        status == FirmwareCheckStatus.Unknown -> R.string.fwc_unknown
        status == FirmwareCheckStatus.Failed -> R.string.fwc_failed
        else -> R.string.fwc_hint
    }
    val metadataLines = metadata?.let { value ->
        buildList {
            if (value.infoFailed) add(stringResource(R.string.fwc_info_failed))
            else if (value.info?.present != true) add(stringResource(R.string.fwc_info_missing))
            value.info?.let { info ->
                if (info.softwareVersion.isNotBlank()) add(stringResource(R.string.fwc_cloud_version, info.softwareVersion))
                if (info.targetVersion.isNotBlank()) add(stringResource(R.string.fwc_target_version, info.targetVersion))
                if (info.upgradeStatus.isNotBlank()) add(stringResource(R.string.fwc_upgrade_status, info.upgradeStatus))
                info.packages.forEach { add(stringResource(R.string.fwc_instrument_package, it.name, firmwarePackageSize(it))) }
            }
            if (value.contentFailed) add(stringResource(R.string.fwc_content_failed))
            else if (value.officialPackages.isEmpty()) add(stringResource(R.string.fwc_no_official_packages))
            value.officialPackages.forEach { add(stringResource(R.string.fwc_official_package, it.name, firmwarePackageSize(it))) }
            if (value.officialPackages.isNotEmpty()) add(stringResource(R.string.fwc_package_scope))
        }.joinToString("\n")
    }.orEmpty()

    CouiPage(
        title = stringResource(R.string.cv_tool_firmware), onBack = onBack, modifier = modifier,
        actions = {
            catalogModel?.let { model ->
                IconButton(onClick = { onOpenCatalog(model) }) {
                    Icon(COUIIcons.Link, stringResource(R.string.fwc_catalog))
                }
            }
            if (showAdvanced) IconButton(onClick = { onOpen("ota_push") }) {
                Icon(CouiMaterialSymbols.Settings, stringResource(R.string.fwc_advanced))
            }
        },
    ) {
        item(key = "firmware_check_result") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(R.string.fwc_check), summary = stringResource(message))
            }
        }
        if (metadataLines.isNotEmpty()) item(key = "firmware_cloud_metadata") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(R.string.fwc_cloud_info), summary = metadataLines)
            }
        }
        item(key = "firmware_check_action") {
            Button(
                onClick = onCheck,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                enabled = hasVehicle && status != FirmwareCheckStatus.Checking,
                colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false,
            ) { Text(stringResource(if (status == FirmwareCheckStatus.Checking) R.string.fwc_checking else R.string.fwc_check)) }
        }
    }
}

private fun firmwarePackageSize(value: FirmwarePackageSummary): String =
    value.sizeBytes?.let { " · $it B" }.orEmpty()
