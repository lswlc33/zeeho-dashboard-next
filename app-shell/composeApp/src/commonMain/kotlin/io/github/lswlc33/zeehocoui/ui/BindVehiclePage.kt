package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** One bindCar_v3 submission. The ID number lives in this in-memory value only and never prints. */
private data class VehicleBindSubmission(
    val frameNo: String, val realName: String, val idNumber: String, val updateUserInfo: Boolean,
) {
    override fun toString(): String = "VehicleBindSubmission(redacted)"
}

internal fun vehicleManageMaskName(name: String): String =
    if (name.length <= 1) name else name.take(1) + "*".repeat(name.length - 1)

internal fun vehicleManageMaskIdNumber(idNumber: String): String =
    "*".repeat((idNumber.length - 4).coerceAtLeast(0)) + idNumber.takeLast(4)

/** Official bind page: VIN + the account's real-name identity (bindCar_v3). A conflict is reported to the
 * user and never retried; the reviewed 线上解绑申请 flow is deliberately not part of this page. */
@Composable
internal fun BindVehiclePage(repository: AppRepository, state: AppState, onBack: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val task = rememberUiTask(snackbar, state.responses)
    val busy = task.busy || state.busy
    val account = state.account
    var frame by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var idNumber by remember { mutableStateOf("") }
    // Kept in memory only (never rememberSaveable, never logged); re-read per account epoch.
    var verified by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editingIdentity by remember { mutableStateOf(false) }
    var identityRead by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<VehicleBindSubmission?>(null) }
    var identityReads by remember { mutableIntStateOf(0) }
    LaunchedEffect(account?.id, state.accountEpoch, identityReads) {
        verified = null
        identityRead = false
        val current = account ?: return@LaunchedEffect
        val identity = repository.captureFeatureIdentity()
        if (identity.accountId != current.id) return@LaunchedEffect
        val reply = try { repository.callFeature(identity, "bind_car_user") } catch (_: AppFailure) { return@LaunchedEffect }
        if (!reply.ok || reply.auth || reply.retained || reply.stale) return@LaunchedEffect
        if (!repository.featureIdentityCurrent(identity)) return@LaunchedEffect
        identityRead = true
        val row = reply.obj()
        val realName = row.text("realName").trim()
        val number = row.text("idNumber").trim().uppercase()
        if (realName.isNotEmpty() && appFeatureValidIdNumber(number)) verified = realName to number
    }
    val held = if (editingIdentity) null else verified
    val frameValue = frame.trim().uppercase()
    val realName = held?.first ?: name.trim()
    val idValue = held?.second ?: idNumber.trim().uppercase()
    val frameValid = appFeatureValidFrameNo(frameValue)
    val identityValid = held != null || appFeatureValidRealName(realName) && appFeatureValidIdNumber(idValue)
    val ready = account != null && frameValid && identityValid && !busy
    val updateUserInfo = if (held != null) false else verified == null || verified != (realName to idValue)
    val submit = { if (ready) pending = VehicleBindSubmission(frameValue, realName, idValue, updateUserInfo) }

    CouiPage(title = stringResource(Res.string.vman_bind_title), onBack = onBack, snackbarHostState = snackbar,
        overlays = {
            val draft = pending
            val notice = stringResource(if (draft?.updateUserInfo == true) Res.string.vman_bind_confirm_update
                else Res.string.vman_bind_confirm_keep)
            CouiOverlayDialog(show = draft != null, title = stringResource(Res.string.vman_bind_confirm_title),
                summary = draft?.let { stringResource(Res.string.vman_bind_confirm_body, it.frameNo, notice) },
                onDismissRequest = { pending = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { pending = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.vman_bind_submit), enabled = !busy, recommended = true) {
                        val submission = pending ?: return@DialogButtonBarAction
                        pending = null
                        task.run {
                            val result = repository.bindVehicle(submission.frameNo, submission.realName,
                                submission.idNumber, submission.updateUserInfo)
                            if (!result.reply.ok) throw AppFailure(result.reply.code.ifBlank { "BIND_FAILED" })
                            if (!result.accepted) {
                                // Conflict: the official answer names the bound phone; show guidance, never retry.
                                val detail = result.reply.message.trim().take(120)
                                    .filter { char -> char.code >= 32 && char.code != 127 }
                                snackbar.showSnackbar(getString(Res.string.vman_bind_conflict) + if (detail.isEmpty()) "" else "\n" + detail)
                                return@run
                            }
                            snackbar.showSnackbar(getString(
                                if (result.listed) Res.string.vman_bind_success else Res.string.vman_bind_success_unlisted))
                            onBack()
                        }
                    },
                )
            }
        }) {
        if (account == null) {
            item("need_account") {
                EmptyState(title = stringResource(Res.string.vman_bind_need_account),
                    modifier = Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 16.dp))
            }
        } else {
            item("vin") {
                PreferenceCategory(title = stringResource(Res.string.vman_bind_vin))
                RowsCard {
                    item {
                        InputPreference(value = frame,
                            onValueChange = { frame = it.filter(Char::isLetterOrDigit).uppercase().take(17) },
                            title = stringResource(Res.string.vman_bind_vin), hint = stringResource(Res.string.vman_bind_vin_hint),
                            maxCount = 17, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                            errorMessage = if (frame.isBlank() || frameValid) "" else stringResource(Res.string.vman_bind_invalid_vin))
                    }
                    item {
                        // No camera scanner is wired into this app yet: state that instead of pretending to scan.
                        BasicComponent(title = stringResource(Res.string.vman_bind_scan),
                            summary = stringResource(Res.string.vman_bind_scan_unavailable), enabled = false)
                    }
                }
            }
            item("identity") {
                PreferenceCategory(title = stringResource(Res.string.vman_bind_name))
                RowsCard {
                    if (held != null) {
                        item {
                            BasicComponent(title = stringResource(Res.string.vman_bind_verified,
                                vehicleManageMaskName(held.first) + " · " + vehicleManageMaskIdNumber(held.second)),
                                summary = stringResource(Res.string.vman_bind_verified_note))
                        }
                        item { BasicComponent(title = stringResource(Res.string.vman_bind_identity_edit),
                            onClick = { editingIdentity = true; name = ""; idNumber = "" }) }
                    } else {
                        item {
                            InputPreference(value = name, onValueChange = { name = it.take(20) },
                                title = stringResource(Res.string.vman_bind_name), hint = stringResource(Res.string.vman_bind_name_hint),
                                maxCount = 20,
                                errorMessage = if (name.isBlank() || appFeatureValidRealName(name.trim())) ""
                                    else stringResource(Res.string.vman_bind_invalid_name))
                        }
                        item {
                            InputPreference(value = idNumber,
                                onValueChange = { input -> idNumber = input.filter { it.isDigit() || it == 'x' || it == 'X' }.uppercase().take(18) },
                                title = stringResource(Res.string.vman_bind_id), hint = stringResource(Res.string.vman_bind_id_hint),
                                maxCount = 18, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                visualTransformation = PasswordVisualTransformation(),
                                errorMessage = if (idNumber.isBlank() || appFeatureValidIdNumber(idValue)) ""
                                    else stringResource(Res.string.vman_bind_invalid_id))
                        }
                        if (verified != null) item {
                            BasicComponent(title = stringResource(Res.string.vman_bind_identity_restore),
                                onClick = { editingIdentity = false; name = ""; idNumber = "" })
                        }
                        if (verified == null && identityRead) item {
                            BasicComponent(summary = stringResource(Res.string.vman_bind_identity_unknown))
                        }
                    }
                    item { BasicComponent(summary = stringResource(Res.string.vman_bind_id_note)) }
                }
            }
            item("submit") {
                LoadingButton(text = stringResource(Res.string.vman_bind_submit), onClick = submit,
                    enabled = ready, isLoading = busy, loadingText = stringResource(Res.string.ios_working),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    colors = ButtonDefaults.textButtonColorsPrimary())
                RowsCard {
                    item { BasicComponent(summary = stringResource(Res.string.vman_bind_tip)) }
                    item {
                        BasicComponent(title = stringResource(Res.string.ios_refresh),
                            onClick = { identityReads++ })
                    }
                }
            }
        }
    }
}
