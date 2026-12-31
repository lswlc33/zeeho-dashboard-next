package io.github.lswlc33.zeehocoui.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal actual fun formatHomeLocalDateTime(timeMs: Long, pattern: String): String =
    SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timeMs))
