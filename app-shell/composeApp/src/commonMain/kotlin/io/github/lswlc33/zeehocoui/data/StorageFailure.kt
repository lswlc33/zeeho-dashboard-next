package io.github.lswlc33.zeehocoui.data

// Only fixed implementation stages and numeric OSStatus values may cross the UI boundary.
// Never expose exception.message, NSError descriptions, paths, account IDs or snapshot contents.
private val storageStages = setOf(
    "SECURE_STORE_DIRECTORY", "SECURE_STORE_PATH", "SECURE_STORE_BRIDGE",
    "SECURE_STORE_MANIFEST", "SECURE_STORE_MANIFEST_MISSING", "SECURE_STORE_ENCODING",
    "SECURE_STORE_SIZE", "SECURE_STORE_FORMAT", "SECURE_STORE_INTEGRITY", "SECURE_STORE_CRYPTO",
    "SECURE_STORE_GENERATION", "SECURE_STORE_LEGACY_GROUP", "SECURE_STORE_MIGRATION_VERIFY",
    "FILE_PATH", "FILE_DIRECTORY", "FILE_PROTECTION",
    "FILE_BACKUP_POLICY", "FILE_OPEN", "FILE_READ", "FILE_SIZE", "FILE_WRITE", "FILE_SYNC",
    "SNAPSHOT_FIELDS", "SNAPSHOT_VERSION",
    "STORAGE_RECOVERY", "STORAGE_SOURCE", "STORAGE_JOURNAL", "STORAGE_BRIDGE",
    "STORAGE_SIZE", "STORAGE_READBACK", "STORAGE_ENCODING", "STORAGE_IO", "STORAGE_ACCESS",
    "NATIVE_BRIDGE_TRANSACTION",
)
private val keychainStatus = Regex("SECURE_STORE_KEYCHAIN_(READ|WRITE)_-?[0-9]{1,10}")

internal fun safeStorageDiagnostic(error: String): String? {
    val code = error.removePrefix("STORAGE_READ:")
    return code.takeIf { it in storageStages || (keychainStatus.matches(it) && it.substringAfterLast('_').toIntOrNull() != null) }
}

internal fun storageReadFailureCode(failure: Exception): String {
    val stage = (failure as? AppFailure)?.code?.let(::safeStorageDiagnostic)
    return if (stage == null) "STORAGE_READ" else "STORAGE_READ:$stage"
}
