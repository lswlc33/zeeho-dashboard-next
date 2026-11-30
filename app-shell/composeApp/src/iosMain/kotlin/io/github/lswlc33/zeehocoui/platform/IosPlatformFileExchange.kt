@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFailure
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeJSON
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Explicit system JSON exchange. Construction never opens UI. */
class IosPlatformFileExchange(private val presenter: () -> UIViewController?) : PlatformFileExchange {
    // Access is on Main. Retain UIKit's weak delegate until dismissal.
    private var active: DocumentSession? = null

    override suspend fun importJson(): String? = withContext(Dispatchers.Main.immediate) {
        currentCoroutineContext().ensureActive()
        val url = awaitPicker {
            UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeJSON), asCopy = false)
                .also { it.allowsMultipleSelection = false }
        } ?: return@withContext null
        val scoped = url.startAccessingSecurityScopedResource()
        try {
            withContext(Dispatchers.Default) { readCoordinatedJson(url) }
        } finally {
            if (scoped) url.stopAccessingSecurityScopedResource()
        }
    }

    override suspend fun exportJson(suggestedName: String, json: String): Boolean =
        withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            val filename = safeJsonName(suggestedName)
            if (json.isEmpty() || json.length > IOS_JSON_MAX_BYTES) throw AppFailure("FILE_SIZE")
            val parent = NSURL.fileURLWithPath(NSTemporaryDirectory(), isDirectory = true)
            val directoryName = "coui-export-" + IosAppPlatform().randomId()
            val candidate = parent.URLByAppendingPathComponent(directoryName, isDirectory = true)
                ?: throw AppFailure("FILE_PATH")
            val bytes = json.encodeToByteArray(throwOnInvalidSequence = true)
            if (bytes.size > IOS_JSON_MAX_BYTES) {
                bytes.fill(0)
                throw AppFailure("FILE_SIZE")
            }
            val temporary: NSURL
            try {
                val directory = iosProtectedDirectory(parent, directoryName)
                temporary = directory.URLByAppendingPathComponent(filename, isDirectory = false)
                    ?: throw AppFailure("FILE_PATH")
                iosWriteProtected(temporary, bytes)
                iosSync(temporary)
            } catch (failure: Throwable) {
                iosRemoveBestEffort(candidate)
                throw failure
            } finally { bytes.fill(0) }
            // The session owns cleanup until UIKit finishes using the export source.
            awaitPicker(cleanup = { iosRemoveBestEffort(candidate) }) {
                UIDocumentPickerViewController(forExportingURLs = listOf(temporary), asCopy = true)
            } != null
        }

    private fun safeJsonName(candidate: String): String {
        if (!Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}").matches(candidate)) throw AppFailure("FILE_NAME")
        return if (candidate.endsWith(".json", ignoreCase = true)) candidate else "$candidate.json"
    }

    private suspend fun awaitPicker(
        cleanup: () -> Unit = {},
        builder: () -> UIDocumentPickerViewController,
    ): NSURL? = suspendCancellableCoroutine { continuation ->
        fun reject(code: String) {
            try { cleanup() } catch (_: Exception) { }
            continuation.resumeWithException(AppFailure(code))
        }
        if (!continuation.isActive) {
            try { cleanup() } catch (_: Exception) { }
            return@suspendCancellableCoroutine
        }
        if (active != null) {
            reject("FILE_BUSY")
            return@suspendCancellableCoroutine
        }
        val host = try { presenter() } catch (_: Exception) { null }
        if (host == null || host.view.window == null || host.presentedViewController != null ||
            host.isBeingDismissed() || host.isBeingPresented()) {
            reject("FILE_PRESENTER")
            return@suspendCancellableCoroutine
        }
        val picker = try { builder() } catch (_: Exception) {
            reject("FILE_PICKER")
            return@suspendCancellableCoroutine
        }
        val session = DocumentSession(picker, continuation, cleanup) { finished ->
            if (active === finished) active = null
        }
        active = session
        picker.delegate = session
        picker.presentationController?.delegate = session
        continuation.invokeOnCancellation {
            dispatch_async(dispatch_get_main_queue()) { session.cancelFromCaller() }
        }
        if (!continuation.isActive) {
            session.cancelFromCaller()
            return@suspendCancellableCoroutine
        }
        try {
            host.presentViewController(picker, animated = true, completion = {
                picker.presentationController?.delegate = session
            })
        } catch (_: Exception) { session.fail() }
    }
}

/** Coordinate external file providers without unwinding Kotlin failures through Objective-C. */
private suspend fun readCoordinatedJson(url: NSURL): String {
    val context = currentCoroutineContext()
    return memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        error.value = null
        var content: String? = null
        var failure: Throwable? = null
        var accessed = false
        NSFileCoordinator(filePresenter = null).coordinateReadingItemAtURL(
            url,
            options = NSFileCoordinatorReadingWithoutChanges,
            error = error.ptr,
        ) { readable ->
            accessed = true
            try {
                context.ensureActive()
                val bytes = iosReadBounded(readable ?: throw AppFailure("FILE_READ"), IOS_JSON_MAX_BYTES)
                try {
                    context.ensureActive()
                    content = try { bytes.decodeToString(throwOnInvalidSequence = true) }
                        catch (_: CharacterCodingException) { throw AppFailure("FILE_ENCODING") }
                } finally { bytes.fill(0) }
            } catch (caught: Throwable) { failure = caught }
        }
        failure?.let { throw it }
        if (!accessed || error.value != null) throw AppFailure("FILE_COORDINATION")
        content ?: throw AppFailure("FILE_READ")
    }
}

/** Delegate callbacks and coroutine cancellation are serialized onto Main. */
private class DocumentSession(
    private val picker: UIDocumentPickerViewController,
    private val continuation: CancellableContinuation<NSURL?>,
    private val cleanup: () -> Unit,
    private val released: (DocumentSession) -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
    private var finished = false
    private var cleaned = false

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        if (finished) return
        val url = didPickDocumentsAtURLs.singleOrNull() as? NSURL
        if (url == null) finishFailure("FILE_SELECTION") else finish(url)
    }

    @Suppress("DEPRECATION")
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentAtURL: NSURL) {
        finish(didPickDocumentAtURL)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) { finish(null) }
    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) { finish(null) }
    fun fail() { finishFailure("FILE_PRESENTATION") }

    fun cancelFromCaller() {
        if (finished) return
        finished = true
        // Keep the source/delegate alive until dismissal completes.
        if (picker.presentingViewController != null || picker.isBeingPresented()) {
            picker.dismissViewControllerAnimated(true, completion = { release() })
        } else { release() }
    }

    private fun finish(url: NSURL?) {
        if (finished) return
        finished = true
        release()
        continuation.resume(url)
    }

    private fun finishFailure(code: String) {
        if (finished) return
        finished = true
        release()
        continuation.resumeWithException(AppFailure(code))
    }

    private fun release() {
        if (cleaned) return
        cleaned = true
        picker.delegate = null
        picker.presentationController?.delegate = null
        released(this)
        try { cleanup() } catch (_: Exception) { }
    }
}
