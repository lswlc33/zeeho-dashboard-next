package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.safeStorageDiagnostic
import io.github.lswlc33.zeehocoui.resources.*
import kotlin.test.*

class StorageFailureUiTest {
    @Test fun signingAndLockedKeychainErrorsHaveDifferentRecoveryAdvice() {
        assertEquals(Res.string.ios_error_storage_signing, errorResource("STORAGE_READ:SECURE_STORE_KEYCHAIN_READ_-34018"))
        assertEquals(Res.string.ios_error_storage_locked, errorResource("STORAGE_READ:SECURE_STORE_KEYCHAIN_READ_-25308"))
        assertEquals(Res.string.ios_error_storage, errorResource("STORAGE_READ:SECURE_STORE_KEYCHAIN_READ_-50"))
        assertEquals(Res.string.ios_error_storage, errorResource("STORAGE_READ:FILE_BACKUP_POLICY"))
    }

    @Test fun diagnosticOnlyAllowsKnownStagesAndNumericStatus() {
        assertEquals("FILE_BACKUP_POLICY", safeStorageDiagnostic("STORAGE_READ:FILE_BACKUP_POLICY"))
        assertEquals("SECURE_STORE_KEYCHAIN_READ_-50", safeStorageDiagnostic("STORAGE_READ:SECURE_STORE_KEYCHAIN_READ_-50"))
        assertEquals("STORAGE_SOURCE", safeStorageDiagnostic("STORAGE_READ:STORAGE_SOURCE"))
        assertEquals("STORAGE_RECOVERY", safeStorageDiagnostic("STORAGE_READ:STORAGE_RECOVERY"))
        assertEquals("SECURE_STORE_LEGACY_GROUP", safeStorageDiagnostic("STORAGE_READ:SECURE_STORE_LEGACY_GROUP"))
        for (error in listOf("synthetic private path", "SECURE_STORE_synthetic_private",
            "SECURE_STORE_UNKNOWN", "SECURE_STORE_KEYCHAIN_READ_-50 synthetic private path",
            "SECURE_STORE_KEYCHAIN_READ_9999999999")) assertNull(safeStorageDiagnostic(error))
    }
}
