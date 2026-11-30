package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager

/** Static XML entries are generic. Retire only the four old credential-bearing dynamic IDs. */
internal object CouiLauncherShortcuts {
    @JvmStatic fun ensure(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        try {
            val legacy = listOf("unlock", "lock", "horn", "seat")
            manager.removeDynamicShortcuts(legacy)
            manager.disableShortcuts(legacy, context.getString(R.string.launcher_shortcut_retired))
        } catch (_: RuntimeException) { /* Unsupported launcher / locked user; app remains usable. */ }
    }

    fun take(intent: Intent?): CouiShortcutRequest? = try {
        CouiShortcutCommands.parse(intent?.action)?.let(::CouiShortcutRequest)
    } catch (_: RuntimeException) { null }

    @JvmStatic fun forwardLegacy(context: Context, action: String?): Intent {
        val command = when (action) {
            "horn" -> "find"
            "lock", "unlock", "seat" -> action
            else -> null
        }
        return Intent(context, CouiMainActivity::class.java)
            .setAction(command?.let { CouiShortcutCommands.PREFIX + it } ?: Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
