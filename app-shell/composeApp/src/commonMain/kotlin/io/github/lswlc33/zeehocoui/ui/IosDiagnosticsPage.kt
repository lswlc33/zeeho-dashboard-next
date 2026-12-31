package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.safeStorageDiagnostic
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.ios_accounts
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_accounts_loaded
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_accounts_pending
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_error_hidden
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_launch
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_launch_value
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_no_error
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_requests
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_request_value
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_scope
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_storage
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_vehicle
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_vehicle_missing
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_vehicle_value
import io.github.lswlc33.zeehocoui.resources.ios_diagnostic_safe_code
import io.github.lswlc33.zeehocoui.resources.ios_diagnostics
import io.github.lswlc33.zeehocoui.resources.ios_diagnostics_hint
import io.github.suqi8.coui.kmp.basic.BasicComponent
import org.jetbrains.compose.resources.stringResource

/**
 * An iOS-only, read-only diagnostics page. It deliberately exposes only bounded local state
 * and the existing allow-listed diagnostic summaries; credentials, VINs and server text stay out.
 */
@Composable
internal fun IosDiagnosticsPage(state: AppState, onBack: () -> Unit) {
    val storageCode = safeStorageDiagnostic(state.error)
    val requestSummary = safeRefreshDiagnostic(state.error, state.responses)
    val storageSummary = when {
        storageCode != null -> stringResource(Res.string.ios_diagnostic_safe_code, storageCode)
        state.error.isBlank() -> stringResource(Res.string.ios_diagnostic_no_error)
        else -> stringResource(Res.string.ios_diagnostic_error_hidden)
    }
    val requestValue = requestSummary?.let { stringResource(Res.string.ios_diagnostic_request_value, it) }
        ?: stringResource(Res.string.ios_diagnostic_no_error)

    CouiPage(
        title = stringResource(Res.string.ios_diagnostics),
        subtitle = stringResource(Res.string.ios_diagnostics_hint),
        onBack = onBack,
    ) {
        item {
            RowsCard {
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_diagnostic_launch),
                        summary = stringResource(Res.string.ios_diagnostic_launch_value),
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_diagnostic_scope),
                        summary = stringResource(Res.string.ios_diagnostics_hint),
                    )
                }
            }
        }
        item {
            RowsCard {
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_accounts),
                        summary = if (state.accountsLoaded) {
                            stringResource(Res.string.ios_diagnostic_accounts_loaded, state.accounts.size)
                        } else {
                            stringResource(Res.string.ios_diagnostic_accounts_pending)
                        },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_diagnostic_vehicle),
                        summary = if (state.vehicle != null) {
                            stringResource(Res.string.ios_diagnostic_vehicle_value)
                        } else {
                            stringResource(Res.string.ios_diagnostic_vehicle_missing)
                        },
                    )
                }
            }
        }
        item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.ios_diagnostic_storage), summary = storageSummary) }
                item { BasicComponent(title = stringResource(Res.string.ios_diagnostic_requests), summary = requestValue) }
            }
        }
    }
}
