package io.github.lswlc33.zeehowebnext;

import android.content.Context;

/** Compatibility callers must never republish credential-bearing launcher intents. */
final class ShortcutHelper {
    private ShortcutHelper() {}
    static void ensure(Context context) {
        CouiLauncherShortcuts.ensure(context);
    }
}
