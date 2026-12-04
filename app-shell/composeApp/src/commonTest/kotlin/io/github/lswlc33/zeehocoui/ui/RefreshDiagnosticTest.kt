package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply
import kotlin.test.*

class RefreshDiagnosticTest {
    @Test fun optionalReadFailureIsIdentifiedWithoutExposingServerText() {
        val replies = mapOf(
            "vehicle_home" to AppReply(ok=true,code="10000",http=200),
            "ota_records" to AppReply(code="SERVER_REJECTED",http=200,message="synthetic private response"),
        )
        assertEquals("ota_records: SERVER_REJECTED (HTTP 200)",safeRefreshDiagnostic("SERVER_REJECTED",replies))
        assertNull(safeRefreshDiagnostic("STORAGE_WRITE",replies))
        assertNull(safeRefreshDiagnostic("",replies))
    }
    @Test fun arbitraryResponseKeysAndErrorCodesCannotLeakThroughDiagnostics() {
        val replies = mapOf(
            "synthetic private endpoint" to AppReply(code="SERVER_REJECTED",http=200),
            "vehicle_home" to AppReply(code="synthetic private error",message="synthetic private message",http=999999),
        )
        assertEquals("vehicle_home: READ_FAILED (HTTP 0)",safeRefreshDiagnostic("synthetic private error",replies))
        assertNull(safeRefreshDiagnostic("SERVER_REJECTED",mapOf("synthetic private endpoint" to AppReply(code="SERVER_REJECTED"))))
    }
}
