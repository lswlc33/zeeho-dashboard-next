package io.github.lswlc33.zeehocoui.theme

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.StateFlow

/** One observable preference snapshot, updated only by an explicit appearance choice. */
public interface CouiThemePreferenceStore {
    public val preferences: StateFlow<CouiThemePreferences>
    public fun update(preferences: CouiThemePreferences)
}

/** Android uses coui_ui SharedPreferences; iOS uses a durable NSUserDefaults suite. */
@Composable
public expect fun rememberCouiThemePreferenceStore(): CouiThemePreferenceStore
