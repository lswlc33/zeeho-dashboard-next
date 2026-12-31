package io.github.lswlc33.zeehocoui.ui

/** Local host time zone. UI formatting only; no samples or repository state are created. */
internal expect fun formatHomeLocalDateTime(timeMs: Long, pattern: String): String
