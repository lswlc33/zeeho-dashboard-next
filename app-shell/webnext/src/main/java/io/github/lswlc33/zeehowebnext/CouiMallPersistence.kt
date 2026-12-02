package io.github.lswlc33.zeehowebnext

import android.content.Context

internal fun mallWriteJournal(context: Context): CouiMallWriteJournal {
    val prefs = context.applicationContext.getSharedPreferences("coui_mall_pending_writes_v1", Context.MODE_PRIVATE)
    return CouiMallWriteJournal(
        read = { key -> prefs.getString(key, null) },
        write = { key, value ->
            val editor = prefs.edit()
            if (value == null) editor.remove(key) else editor.putString(key, value)
            editor.commit()
        },
    )
}
