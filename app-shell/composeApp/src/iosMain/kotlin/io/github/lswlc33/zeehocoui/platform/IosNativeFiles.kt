@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFailure
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.Foundation.*
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.fsync
import platform.posix.memcpy
import platform.posix.open

internal const val IOS_JSON_MAX_BYTES: Int = 1_048_576

/** A re-sign/uninstall can leave the Keychain manifest while deleting its private snapshot file. */
internal fun iosCanRecoverOrphanedManifest(blobExists: Boolean, directoryEntries: Int): Boolean =
    !blobExists && directoryEntries == 0

internal fun ByteArray.iosData(): NSData = if (isEmpty()) NSData() else usePinned {
    NSData.dataWithBytes(it.addressOf(0), size.convert())
}

internal fun NSData.iosBytes(maxBytes: Int): ByteArray {
    if (length > maxBytes.toULong()) throw AppFailure("SECURE_STORE_SIZE")
    val result = ByteArray(length.toInt())
    if (result.isNotEmpty()) result.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return result
}

/** File URL is never included in errors: provider URLs and names may carry account information. */
internal fun iosReadBounded(url: NSURL, maxBytes: Int): ByteArray {
    val stream = NSInputStream(uRL = url) ?: throw AppFailure("FILE_OPEN")
    val buffer = ByteArray(8192)
    val chunks = mutableListOf<ByteArray>()
    var total = 0
    try {
        stream.open()
        while (true) {
            val read = buffer.usePinned { stream.read(it.addressOf(0).reinterpret(), buffer.size.convert()) }
            if (read < 0) throw AppFailure("FILE_READ")
            if (read == 0L) break
            if (read > buffer.size || total.toLong() + read > maxBytes) throw AppFailure("FILE_SIZE")
            total += read.toInt()
            chunks += buffer.copyOf(read.toInt())
        }
        return ByteArray(total).also { output ->
            var offset = 0
            for (chunk in chunks) { chunk.copyInto(output, offset); offset += chunk.size }
        }
    } finally {
        stream.close()
        buffer.fill(0)
        chunks.forEach { it.fill(0) }
    }
}

internal fun iosProtectedDirectory(parent: NSURL, name: String): NSURL {
    val url = parent.URLByAppendingPathComponent(name, isDirectory = true) ?: throw AppFailure("FILE_PATH")
    val manager = NSFileManager.defaultManager
    if (!manager.createDirectoryAtURL(url, withIntermediateDirectories = true,
            attributes = mapOf(NSFileProtectionKey to NSFileProtectionComplete), error = null)) {
        throw AppFailure("FILE_DIRECTORY")
    }
    // Reapply protection to preexisting directories, not only newly created ones.
    if (!manager.setAttributes(mapOf(NSFileProtectionKey to NSFileProtectionComplete),
            ofItemAtPath = url.path ?: throw AppFailure("FILE_PATH"), error = null)) {
        throw AppFailure("FILE_PROTECTION")
    }
    if (!url.setResourceValue(NSNumber.numberWithBool(true), forKey = NSURLIsExcludedFromBackupKey, error = null)) {
        throw AppFailure("FILE_BACKUP_POLICY")
    }
    return url
}

/** Read-only directory lookup: never mutates file protection or backup xattrs on an existing directory. */
internal fun iosExistingProtectedDirectoryOrNull(parent: NSURL, name: String): NSURL? {
    val url = parent.URLByAppendingPathComponent(name, isDirectory = true) ?: throw AppFailure("FILE_PATH")
    val path = url.path ?: throw AppFailure("FILE_PATH")
    return if (NSFileManager.defaultManager.fileExistsAtPath(path)) url else null
}

internal fun iosWriteProtected(url: NSURL, bytes: ByteArray) {
    if (!bytes.iosData().writeToURL(url,
            options = NSDataWritingAtomic or NSDataWritingFileProtectionComplete, error = null)) {
        throw AppFailure("FILE_WRITE")
    }
    if (!url.setResourceValue(NSNumber.numberWithBool(true), forKey = NSURLIsExcludedFromBackupKey, error = null)) {
        throw AppFailure("FILE_BACKUP_POLICY")
    }
}

/** Called before the Keychain commit, so any synchronization failure preserves the old snapshot. */
internal fun iosSync(url: NSURL) {
    val path = url.path ?: throw AppFailure("FILE_PATH")
    val descriptor = open(path, O_RDONLY)
    if (descriptor < 0) throw AppFailure("FILE_SYNC")
    try {
        if (fsync(descriptor) != 0) throw AppFailure("FILE_SYNC")
    } finally { close(descriptor) }
}

internal fun iosRemoveBestEffort(url: NSURL) {
    // Cleanup cannot turn a completed commit/export into an apparent failure.
    try { NSFileManager.defaultManager.removeItemAtURL(url, error = null) } catch (_: Exception) { }
}
