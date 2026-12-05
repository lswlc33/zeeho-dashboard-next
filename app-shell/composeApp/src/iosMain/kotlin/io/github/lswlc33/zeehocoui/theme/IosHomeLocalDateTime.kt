@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.ui

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.dateWithTimeIntervalSince1970

internal actual fun formatHomeLocalDateTime(timeMs: Long, pattern: String): String =
    NSDateFormatter().apply { dateFormat = pattern }
        .stringFromDate(NSDate.dateWithTimeIntervalSince1970(timeMs / 1000.0))
