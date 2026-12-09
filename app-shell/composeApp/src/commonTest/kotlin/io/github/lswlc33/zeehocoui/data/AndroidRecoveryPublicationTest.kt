package io.github.lswlc33.zeehocoui.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Calls the production ordering helper. Synthetic counters stand in for validated local before-images. */
class AndroidRecoveryPublicationTest {
    @Test fun freshImportValidatesCanonicalBeforeNativeReadbackAndCommitMarker() {
        val events = mutableListOf<String>()
        var recovering = true
        val canonicalAccounts = 1
        var nativeAccounts = 0
        var committed = false
        publishAndroidRecovery(true, {}, {
            events += "validate"; check(canonicalAccounts == 1); recovering = false
        }, { recovering = true; events += "reblock" }) {
            events += "native"; check(!recovering); nativeAccounts = canonicalAccounts
            events += "marker"; committed = true
        }
        assertEquals(listOf("validate", "native", "marker"), events)
        assertEquals(1, nativeAccounts); assertTrue(committed); assertFalse(recovering)
    }

    @Test fun invalidCanonicalNeverPublishesAndPreservesOriginalFailure() {
        val events = mutableListOf<String>()
        val failure = IllegalStateException("SYNTHETIC_CANONICAL_INVALID")
        val caught = assertFailsWith<IllegalStateException> {
            publishAndroidRecovery(true, {}, { events += "validate"; throw failure },
                { events += "reblock" }) { events += "native" }
        }
        assertSame(failure, caught)
        assertEquals(listOf("validate", "reblock"), events)
    }

    @Test fun nativeCommitFailureReblocksThenRollbackRestoresBeforeCanonicalAndNativeReadback() {
        val events = mutableListOf<String>()
        var canonical = 1
        var native = 0
        var recovering = true
        var journalRetained = true
        val failure = IllegalStateException("SYNTHETIC_NATIVE_FAILURE")
        assertSame(failure, assertFailsWith<IllegalStateException> {
            publishAndroidRecovery(true, {}, { events += "validate-import"; recovering = false },
                { events += "reblock"; recovering = true }) {
                check(!recovering); native = canonical; events += "native-import"; throw failure
            }
        })
        assertTrue(recovering); assertTrue(journalRetained)
        publishAndroidRecovery(true, {
            check(recovering); events += "restore-before-images"; canonical = 0
        }, {
            events += "validate-restored"; check(canonical == 0); recovering = false
        }, { recovering = true }) {
            check(!recovering); events += "native-rollback"; native = canonical; journalRetained = false
        }
        assertEquals(listOf("validate-import", "native-import", "reblock", "restore-before-images",
            "validate-restored", "native-rollback"), events)
        assertEquals(0, native); assertFalse(journalRetained); assertFalse(recovering)
    }

    @Test fun incompleteBeforeImageRestoreDoesNotReopenOrPublish() {
        val events = mutableListOf<String>()
        val failure = IllegalStateException("SYNTHETIC_RESTORE_FAILURE")
        assertSame(failure, assertFailsWith<IllegalStateException> {
            publishAndroidRecovery(true, { events += "restore"; throw failure },
                { events += "validate" }, { events += "reblock" }) { events += "native" }
        })
        assertEquals(listOf("restore", "reblock"), events)
    }

    @Test fun markerFailureReblocksAndDoesNotReportSuccess() {
        var recovering = true
        val failure = IllegalStateException("SYNTHETIC_MARKER_FAILURE")
        assertSame(failure, assertFailsWith<IllegalStateException> {
            publishAndroidRecovery(true, {}, { recovering = false }, { recovering = true }) {
                check(!recovering); throw failure
            }
        })
        assertTrue(recovering)
    }

    @Test fun ordinaryTransactionsDoNotAlterTheRecoveryGate() {
        val events = mutableListOf<String>()
        val result = publishAndroidRecovery(false, {}, { events += "validate" }, { events += "reblock" }) {
            events += "native"; 7
        }
        assertEquals(7, result); assertEquals(listOf("native"), events)
    }
}
