@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import kotlinx.cinterop.*
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Security.*
import kotlin.test.*

/** Real Apple interop tests; run on a macOS host with the iOS simulator, not JVM doubles. */
class NativeStorageInteropTest {
    @Test fun securityReturnDataIsTheNativeCFBoolean() {
        withSecurityDictionary(mapOf("synthetic-marker" to "synthetic-value"), returnData = true) { query ->
            val value = CFDictionaryGetValue(query, kSecReturnData)
            assertNotNull(value)
            assertEquals(CFBooleanGetTypeID(), CFGetTypeID(value))
            assertTrue(CFEqual(kCFBooleanTrue, value))
            val synchronizable = CFDictionaryGetValue(query, kSecAttrSynchronizable)
            assertNotNull(synchronizable)
            assertEquals(CFBooleanGetTypeID(), CFGetTypeID(synchronizable))
            assertTrue(CFEqual(kCFBooleanFalse, synchronizable))
            assertEquals(3L, CFDictionaryGetCount(query))
        }
    }

    @Test fun updateDictionaryDoesNotReceiveQueryOnlyReturnFlags() {
        withSecurityDictionary(emptyMap(), query = false) { values ->
            assertNull(CFDictionaryGetValue(values, kSecReturnData))
            assertNull(CFDictionaryGetValue(values, kSecAttrSynchronizable))
        }
    }

    @Test fun securityAcceptsIsolatedAddReadUpdateRead() = memScoped {
        // Unique synthetic namespace: never query or delete the application's account manifest.
        val query = mapOf(
            sec(kSecClass) to sec(kSecClassGenericPassword),
            sec(kSecAttrService) to "io.github.lswlc33.zeehocoui.native-test." + NSUUID().UUIDString,
            sec(kSecAttrAccount) to "synthetic-only",
            sec(kSecUseAuthenticationUI) to sec(kSecUseAuthenticationUIFail),
        )
        fun read(): Pair<Int, ByteArray?> = memScoped {
            val result = alloc<CFTypeRefVar>()
            result.value = null
            val status = withSecurityDictionary(query + (sec(kSecMatchLimit) to sec(kSecMatchLimitOne)), returnData = true) {
                SecItemCopyMatching(it, result.ptr)
            }
            val data = result.value?.let { CFBridgingRelease(it) } as? NSData
            status to data?.iosBytes(128)
        }
        val first = "synthetic-first".encodeToByteArray()
        val second = "synthetic-second".encodeToByteArray()
        try {
            assertEquals(errSecItemNotFound, read().first)
            val add = withSecurityDictionary(query + mapOf(
                sec(kSecValueData) to first.iosData(),
                sec(kSecAttrAccessible) to sec(kSecAttrAccessibleWhenUnlockedThisDeviceOnly),
            )) { SecItemAdd(it, null) }
            assertEquals(errSecSuccess, add, "Isolated Keychain add returned OSStatus $add")
            val initial = read()
            assertEquals(errSecSuccess, initial.first)
            assertContentEquals(first, initial.second)
            val update = withSecurityDictionary(query) { matching ->
                withSecurityDictionary(mapOf(sec(kSecValueData) to second.iosData()), query = false) {
                    SecItemUpdate(matching, it)
                }
            }
            assertEquals(errSecSuccess, update, "Isolated Keychain update returned OSStatus $update")
            val changed = read()
            assertEquals(errSecSuccess, changed.first)
            assertContentEquals(second, changed.second)
        } finally {
            withSecurityDictionary(query) { SecItemDelete(it) }
        }
    }

    @Test fun orphanedManifestRecoveryRequiresMissingBlobAndEmptyDirectory() {
        assertTrue(iosCanRecoverOrphanedManifest(blobExists = false, directoryEntries = 0))
        assertFalse(iosCanRecoverOrphanedManifest(blobExists = true, directoryEntries = 0))
        assertFalse(iosCanRecoverOrphanedManifest(blobExists = false, directoryEntries = 1))
    }

    @Test fun protectedDirectoryAndFileCanBeCreatedAndReadBack() {
        val root = NSURL.fileURLWithPath(NSTemporaryDirectory(), isDirectory = true)
        val name = "coui-native-storage-test-" + NSUUID().UUIDString
        val directory = root.URLByAppendingPathComponent(name, isDirectory = true)!!
        try {
            val protected = iosProtectedDirectory(root, name)
            // Existing directories follow the same protection/backup-policy path on every launch.
            iosProtectedDirectory(root, name)
            val file = protected.URLByAppendingPathComponent("synthetic.bin", isDirectory = false)!!
            val bytes = "synthetic storage content".encodeToByteArray()
            iosWriteProtected(file, bytes)
            iosSync(file)
            assertContentEquals(bytes, iosReadBounded(file, IOS_JSON_MAX_BYTES))
        } finally {
            NSFileManager.defaultManager.removeItemAtURL(directory, error = null)
        }
    }
}
