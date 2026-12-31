@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.SecureAppStore
import kotlinx.cinterop.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import platform.CoreCrypto.*
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Security.*
import platform.posix.size_tVar

// One process-wide lock also serializes multiple store instances. This app has no shared App Group store.
private val snapshotLock = NSRecursiveLock()
private val manifestMagic = byteArrayOf(0x5a, 0x43, 0x53, 1)
private val fileMagic = byteArrayOf(0x5a, 0x43, 0x46, 1)
private const val MANIFEST_BYTES = 84 // version(4), generation(16), AES-256 key(32), HMAC key(32)
private const val MAX_ENCRYPTED_BYTES = IOS_JSON_MAX_BYTES + 4 + 16 + 16 + 32

/**
 * Stores a <=1 MiB UTF-8 snapshot (including tokens) without placing a large value in Keychain.
 * The Keychain holds only an 84-byte generation/key manifest, WhenUnlockedThisDeviceOnly.
 * A protected, authenticated immutable file is written and synchronized before that single-item
 * Keychain update commits it. Precommit failures leave the previous manifest/file intact; cleanup
 * never throws after commit. Reads fail closed on locked/corrupt state, while an orphaned
 * Keychain manifest with no remaining snapshot file is cleared as an empty local store.
 */
class KeychainAppStore : SecureAppStore {
    override suspend fun read(): String? {
        currentCoroutineContext().ensureActive()
        snapshotLock.lock()
        try { currentCoroutineContext().ensureActive(); return readLocked() } finally { snapshotLock.unlock() }
    }

    override suspend fun write(value: String) {
        // No suspension or cancellation check after entry: a committed snapshot cannot be reported
        // as cancelled. The repository additionally wraps commit/publication in NonCancellable.
        currentCoroutineContext().ensureActive()
        snapshotLock.lock()
        try { currentCoroutineContext().ensureActive(); writeLocked(value) } finally { snapshotLock.unlock() }
    }

    private fun parentDirectory(): NSURL =
        NSFileManager.defaultManager.URLsForDirectory(NSApplicationSupportDirectory,
            inDomains = NSUserDomainMask).firstOrNull() as? NSURL ?: throw AppFailure("SECURE_STORE_DIRECTORY")

    private fun directory(): NSURL = iosProtectedDirectory(parentDirectory(), "coui-secure-snapshots-v1")

    private fun existingDirectoryForRead(): NSURL? = iosExistingProtectedDirectoryOrNull(parentDirectory(), "coui-secure-snapshots-v1")

    private fun readLocked(): String? {
        val dir = existingDirectoryForRead()
        val manifest = readManifestOrMigrate()
        if (manifest == null) {
            if (dir == null) return null
            val entries = snapshotFiles(dir)
            if (entries.isEmpty()) return null
            // Keychain returned errSecItemNotFound across active and all legacy groups, so
            // surviving ciphertext blobs in Application Support are cryptographically
            // unrecoverable (e.g. after re-signing, certificate renewal or device restore).
            // Quarantine the orphaned blobs out of the active directory so the app can recover.
            quarantineOrphanedBlobs(dir, entries)
            return null
        }
        try {
            val activeDir = dir ?: run {
                if (iosCanRecoverOrphanedManifest(blobExists = false, directoryEntries = 0)) {
                    deleteManifest(keychainQuery())
                    return null
                }
                throw AppFailure("SECURE_STORE_DIRECTORY")
            }
            val blobUrl = blobUrl(activeDir, manifest.generation)
            val blobPath = blobUrl.path ?: throw AppFailure("SECURE_STORE_PATH")
            val blobExists = NSFileManager.defaultManager.fileExistsAtPath(blobPath)
            if (!blobExists) {
                val entries = snapshotFiles(activeDir)
                if (iosCanRecoverOrphanedManifest(blobExists = false, directoryEntries = entries.size)) {
                    // Re-signing or uninstalling can delete Application Support while Keychain survives.
                    // Clear only the active manifest after proving that no snapshot file remains.
                    deleteManifest(keychainQuery())
                    return null
                }
                // Active generation blob is gone while stale sibling blobs remain; none can be
                // decrypted with this manifest key. Quarantine them and clear the active manifest.
                quarantineOrphanedBlobs(activeDir, entries)
                deleteManifest(keychainQuery())
                return null
            }
            val blob = iosReadBounded(blobUrl, MAX_ENCRYPTED_BYTES)
            try {
                val plaintext = decryptBlob(blob, manifest)
                try {
                    return try { plaintext.decodeToString(throwOnInvalidSequence = true) }
                        catch (_: CharacterCodingException) { throw AppFailure("SECURE_STORE_ENCODING") }
                } finally { plaintext.fill(0) }
            } finally { blob.fill(0) }
        } finally { manifest.clear() }
    }

    private fun writeLocked(value: String) {
        val plaintext = value.encodeToByteArray(throwOnInvalidSequence = true)
        if (plaintext.isEmpty() || plaintext.size > IOS_JSON_MAX_BYTES) {
            plaintext.fill(0)
            throw AppFailure("SECURE_STORE_SIZE")
        }
        var old: Manifest? = null
        var next: Manifest? = null
        var newUrl: NSURL? = null
        var committed = false
        try {
            val dir = directory()
            old = readManifestOrMigrate()
            if (old == null) {
                val orphaned = snapshotFiles(dir)
                if (orphaned.isNotEmpty()) quarantineOrphanedBlobs(dir, orphaned)
            }
            // A missing/corrupt active generation must not be silently overwritten either.
            if (old != null) {
                val active = iosReadBounded(blobUrl(dir, old.generation), MAX_ENCRYPTED_BYTES)
                try { decryptBlob(active, old).fill(0) } finally { active.fill(0) }
            }
            next = Manifest(iosSecureRandom(16), iosSecureRandom(32), iosSecureRandom(32))
            val candidate = blobUrl(dir, next.generation)
            if (NSFileManager.defaultManager.fileExistsAtPath(candidate.path ?: throw AppFailure("SECURE_STORE_PATH"))) {
                // Do not assign newUrl: rollback must never delete a pre-existing generation.
                throw AppFailure("SECURE_STORE_GENERATION")
            }
            newUrl = candidate
            val blob = encryptBlob(plaintext, next)
            try { iosWriteProtected(newUrl, blob) } finally { blob.fill(0) }
            iosSync(newUrl)
            iosSync(dir)
            val manifestBytes = next.encode()
            try { commitManifest(manifestBytes, replacing = old != null) } finally { manifestBytes.fill(0) }
            committed = true // sole transaction commit point: SecItemUpdate / first SecItemAdd succeeded
            // Nothing below this point is allowed to turn success into an apparent rollback.
            try { snapshotFiles(dir).filter { it.lastPathComponent != newUrl.lastPathComponent }.forEach(::iosRemoveBestEffort) }
            catch (_: Exception) { }
        } finally {
            if (!committed) newUrl?.let(::iosRemoveBestEffort)
            plaintext.fill(0)
            old?.clear()
            next?.clear()
        }
    }

    /** Only .bin generation blobs participate in snapshot accounting; ignore OS hidden files such as .DS_Store. */
    private fun snapshotFiles(dir: NSURL): List<NSURL> =
        files(dir).filter { it.lastPathComponent?.endsWith(".bin") == true }

    private fun quarantineOrphanedBlobs(dir: NSURL, entries: List<NSURL>) {
        val manager = NSFileManager.defaultManager
        val archive = try { iosProtectedDirectory(parentDirectory(), "coui-secure-snapshots-quarantine-v1") } catch (_: Exception) { null }
        for (entry in entries) {
            val name = entry.lastPathComponent ?: continue
            val destination = archive?.URLByAppendingPathComponent(name, isDirectory = false)
            val moved = destination != null && runCatching {
                iosRemoveBestEffort(destination)
                manager.moveItemAtURL(entry, toURL = destination, error = null)
            }.getOrDefault(false)
            if (!moved) iosRemoveBestEffort(entry)
        }
        try { iosSync(dir) } catch (_: Exception) { }
    }

    private fun files(dir: NSURL): List<NSURL> =
        NSFileManager.defaultManager.contentsOfDirectoryAtURL(dir, includingPropertiesForKeys = null,
            options = NSDirectoryEnumerationSkipsHiddenFiles, error = null)?.map { it as? NSURL ?: throw AppFailure("SECURE_STORE_DIRECTORY") }
            ?: throw AppFailure("SECURE_STORE_DIRECTORY")

    private fun blobUrl(dir: NSURL, generation: ByteArray): NSURL =
        dir.URLByAppendingPathComponent(generation.hex() + ".bin", isDirectory = false)
            ?: throw AppFailure("SECURE_STORE_PATH")

    private class Manifest(val generation: ByteArray, val encryptionKey: ByteArray, val authenticationKey: ByteArray) {
        fun encode(): ByteArray = manifestMagic + generation + encryptionKey + authenticationKey
        fun clear() { generation.fill(0); encryptionKey.fill(0); authenticationKey.fill(0) }
    }

    private fun readManifest(): Manifest? = readManifest(keychainQuery())

    private fun readManifest(query: Map<String, Any>): Manifest? = memScoped {
        val result = alloc<CFTypeRefVar>()
        result.value = null
        val status = withSecurityDictionary(query + mapOf(
            sec(kSecMatchLimit) to sec(kSecMatchLimitOne)
        ), returnData = true) { SecItemCopyMatching(it, result.ptr) }
        val objectValue = result.value?.let { CFBridgingRelease(it) }
        if (status == errSecItemNotFound) return@memScoped null
        if (status != errSecSuccess) throw AppFailure("SECURE_STORE_KEYCHAIN_READ_$status")
        val bytes = (objectValue as? NSData)?.iosBytes(MANIFEST_BYTES) ?: throw AppFailure("SECURE_STORE_MANIFEST")
        try {
            if (bytes.size != MANIFEST_BYTES || !bytes.copyOfRange(0, 4).contentEquals(manifestMagic)) {
                throw AppFailure("SECURE_STORE_MANIFEST")
            }
            Manifest(bytes.copyOfRange(4, 20), bytes.copyOfRange(20, 52), bytes.copyOfRange(52, 84))
        } finally { bytes.fill(0) }
    }

    /**
     * Keep the active manifest in the app's implicit default Keychain group. That group is
     * owned by this bundle and does not need an extra keychain-access-groups entitlement;
     * requiring a custom group here made a valid re-signed app fail with errSecMissingEntitlement.
     * Older builds used either the temporary private group or the widgets group. They are read
     * only as migration sources, then copied and verified in the default group before deletion.
     */
    private fun readManifestOrMigrate(): Manifest? {
        readManifest()?.let { return it }
        migrateLegacyManifest(legacyPrivateKeychainQueryOrNull())?.let { return it }
        return migrateLegacyManifest(legacyWidgetKeychainQueryOrNull())
    }

    private fun migrateLegacyManifest(query: Map<String, Any>?): Manifest? {
        if (query == null) return null
        val legacy = try {
            readManifest(query)
        } catch (failure: AppFailure) {
            // A previous private-group item may be present while the current signing profile
            // does not grant that obsolete group. It cannot be read or migrated in this build;
            // continue with the default group instead of blocking the first screen with -34018.
            if (failure.code == "SECURE_STORE_KEYCHAIN_READ_-34018") return null
            throw failure
        } ?: return null
        val bytes = legacy.encode()
        var targetItemAdded = false
        var verified = false
        try {
            commitManifest(bytes, replacing = false, query = keychainQuery())
            targetItemAdded = true
            val migrated = readManifest(keychainQuery())
            if (migrated == null || !migrated.encode().contentEquals(bytes)) {
                throw AppFailure("SECURE_STORE_MIGRATION_VERIFY")
            }
            verified = true
            // Active default-group manifest is already committed and verified; legacy cleanup failure must not fail the read.
            deleteManifestBestEffort(query)
            return migrated
        } finally {
            // Only remove an item this migration successfully added. A duplicate/add
            // failure may refer to another writer's item and must never be deleted.
            if (targetItemAdded && !verified) deleteManifestBestEffort(keychainQuery())
            bytes.fill(0)
            legacy.clear()
        }
    }

    private fun commitManifest(bytes: ByteArray, replacing: Boolean, query: Map<String, Any> = keychainQuery()) {
        val values = mapOf(sec(kSecValueData) to bytes.iosData(),
            sec(kSecAttrAccessible) to sec(kSecAttrAccessibleWhenUnlockedThisDeviceOnly))
        val status = if (replacing) withSecurityDictionary(query) { matching ->
            withSecurityDictionary(values, query = false) { SecItemUpdate(matching, it) }
        } else withSecurityDictionary(query + values) { SecItemAdd(it, null) }
        // Duplicate/add or missing/update is a race/error, never an unconditional overwrite.
        if (status != errSecSuccess) throw AppFailure("SECURE_STORE_KEYCHAIN_WRITE_$status")
    }

    private fun deleteManifest(query: Map<String, Any>) {
        val status = withSecurityDictionary(query) { SecItemDelete(it) }
        if (status != errSecSuccess && status != errSecItemNotFound) {
            throw AppFailure("SECURE_STORE_KEYCHAIN_MIGRATION_$status")
        }
    }

    private fun deleteManifestBestEffort(query: Map<String, Any>) {
        try { deleteManifest(query) } catch (_: Exception) { }
    }

    private fun infoKeychainAccessGroup(key: String, suffix: String, error: String): String {
        val value = NSBundle.mainBundle.objectForInfoDictionaryKey(key) as? String
        if (value.isNullOrBlank() || value.indexOf('$') >= 0 || !value.endsWith(suffix)) {
            throw AppFailure(error)
        }
        return value
    }

    private fun infoKeychainAccessGroupOrNull(key: String, suffix: String): String? {
        val value = NSBundle.mainBundle.objectForInfoDictionaryKey(key) as? String
        return value?.takeIf { it.isNotBlank() && it.indexOf('$') < 0 && it.endsWith(suffix) }
    }

    private fun legacyPrivateKeychainQueryOrNull(): Map<String, Any>? =
        infoKeychainAccessGroupOrNull("ZeehoLegacyPrivateKeychainAccessGroup", "io.github.lswlc33.zeehocoui.private")
            ?.let(::legacyKeychainQuery)

    private fun keychainQuery(): Map<String, Any> = mapOf(
        sec(kSecClass) to sec(kSecClassGenericPassword),
        sec(kSecAttrService) to "io.github.lswlc33.zeehocoui.snapshot.v1",
        sec(kSecAttrAccount) to "active-generation",
        sec(kSecUseAuthenticationUI) to sec(kSecUseAuthenticationUIFail)
    )

    private fun legacyWidgetKeychainQuery(): Map<String, Any> = legacyKeychainQuery(infoKeychainAccessGroup(
        "ZeehoWidgetKeychainAccessGroup", "io.github.lswlc33.zeehocoui.widgets", "SECURE_STORE_LEGACY_GROUP"))

    private fun legacyWidgetKeychainQueryOrNull(): Map<String, Any>? =
        infoKeychainAccessGroupOrNull("ZeehoWidgetKeychainAccessGroup", "io.github.lswlc33.zeehocoui.widgets")
            ?.let(::legacyKeychainQuery)

    /** Build a query for a legacy explicit access group only. Never use this for active data. */
    private fun legacyKeychainQuery(accessGroup: String): Map<String, Any> = mapOf(
        sec(kSecClass) to sec(kSecClassGenericPassword),
        sec(kSecAttrService) to "io.github.lswlc33.zeehocoui.snapshot.v1",
        sec(kSecAttrAccount) to "active-generation",
        sec(kSecAttrAccessGroup) to accessGroup,
        sec(kSecUseAuthenticationUI) to sec(kSecUseAuthenticationUIFail)
    )

    private fun encryptBlob(plaintext: ByteArray, manifest: Manifest): ByteArray {
        val iv = iosSecureRandom(16)
        try {
            val cipher = aes(kCCEncrypt, plaintext, manifest.encryptionKey, iv)
            try {
                val authenticated = fileMagic + iv + cipher
                return authenticated + hmac(authenticated, manifest.authenticationKey)
            } finally { cipher.fill(0) }
        } finally { iv.fill(0) }
    }

    private fun decryptBlob(blob: ByteArray, manifest: Manifest): ByteArray {
        if (blob.size < 68 || blob.size > MAX_ENCRYPTED_BYTES ||
            (blob.size - 4 - 16 - 32) % 16 != 0 || !blob.copyOfRange(0, 4).contentEquals(fileMagic)) {
            throw AppFailure("SECURE_STORE_FORMAT")
        }
        val authenticated = blob.copyOfRange(0, blob.size - 32)
        val expected = hmac(authenticated, manifest.authenticationKey)
        var different = 0
        for (i in expected.indices) different = different or (expected[i].toInt() xor blob[blob.size - 32 + i].toInt())
        expected.fill(0)
        authenticated.fill(0)
        if (different != 0) throw AppFailure("SECURE_STORE_INTEGRITY")
        val cipher = blob.copyOfRange(20, blob.size - 32)
        val iv = blob.copyOfRange(4, 20)
        try {
            val plain = aes(kCCDecrypt, cipher, manifest.encryptionKey, iv)
            if (plain.isEmpty() || plain.size > IOS_JSON_MAX_BYTES) {
                plain.fill(0)
                throw AppFailure("SECURE_STORE_SIZE")
            }
            return plain
        } finally { cipher.fill(0); iv.fill(0) }
    }

    private fun aes(operation: CCOperation, source: ByteArray, key: ByteArray, iv: ByteArray): ByteArray = memScoped {
        val output = ByteArray(source.size + 16)
        val moved = alloc<size_tVar>()
        moved.value = 0uL
        try {
            val status = key.usePinned { k -> iv.usePinned { v -> source.usePinned { s -> output.usePinned { o ->
                CCCrypt(operation, kCCAlgorithmAES, kCCOptionPKCS7Padding, k.addressOf(0), key.size.convert(),
                    v.addressOf(0), s.addressOf(0), source.size.convert(), o.addressOf(0), output.size.convert(), moved.ptr)
            } } } }
            if (status != kCCSuccess || moved.value == 0uL || moved.value > output.size.toULong()) {
                throw AppFailure("SECURE_STORE_CRYPTO")
            }
            output.copyOf(moved.value.toInt())
        } finally { output.fill(0) }
    }

    private fun hmac(bytes: ByteArray, key: ByteArray): ByteArray {
        val output = ByteArray(32)
        key.usePinned { k -> bytes.usePinned { b -> output.usePinned { o ->
            CCHmac(kCCHmacAlgSHA256, k.addressOf(0), key.size.convert(), b.addressOf(0), bytes.size.convert(), o.addressOf(0))
        } } }
        return output
    }
}

private fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

// Security constants are CFString pointers, NOT Objective-C dictionary keys until converted.
internal fun sec(value: CFStringRef?): String {
    if (value == null) throw AppFailure("SECURE_STORE_BRIDGE")
    val bytes = ByteArray(256)
    return bytes.usePinned {
        if (!CFStringGetCString(value, it.addressOf(0), bytes.size.toLong(), kCFStringEncodingUTF8)) {
            throw AppFailure("SECURE_STORE_BRIDGE")
        }
        it.addressOf(0).toKString()
    }
}

/** Security validates CFBoolean's type ID, not NSNumber.boolValue. Kotlin Boolean in a bridged
 * Map is KotlinBoolean/NSNumber, so insert the constant after bridging and never rebox it. */
internal inline fun <T> withSecurityDictionary(
    values: Map<String, Any>, returnData: Boolean = false, query: Boolean = true, block: (CFDictionaryRef) -> T,
): T {
    val retained = CFBridgingRetain(values) ?: throw AppFailure("SECURE_STORE_BRIDGE")
    try {
        val dictionary = CFDictionaryCreateMutableCopy(kCFAllocatorDefault, 0, retained.reinterpret())
            ?: throw AppFailure("SECURE_STORE_BRIDGE")
        try {
            if (query) CFDictionarySetValue(dictionary, kSecAttrSynchronizable, kCFBooleanFalse)
            if (returnData) CFDictionarySetValue(dictionary, kSecReturnData, kCFBooleanTrue)
            return block(dictionary)
        } finally { CFRelease(dictionary) }
    } finally { CFRelease(retained) }
}
