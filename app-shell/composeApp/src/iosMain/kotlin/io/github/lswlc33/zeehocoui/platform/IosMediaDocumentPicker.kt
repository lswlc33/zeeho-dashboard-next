@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.UIKit.*
import platform.Foundation.NSURL
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.UniformTypeIdentifiers.UTType
import kotlin.coroutines.resume

/** Presents a single bounded document selection using the active Compose host controller. */
internal class IosMediaDocumentPicker(private val presenter: () -> UIViewController?) {
    private var active: MediaDocumentSession? = null

    suspend fun pick(types: List<UTType>): NSURL? = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            if (!continuation.isActive || active != null) {
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            val host = try { presenter() } catch (_: Exception) { null }
            if (host == null || host.view.window == null || host.presentedViewController != null ||
                host.isBeingDismissed() || host.isBeingPresented()) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            val picker = try {
                UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true).apply {
                    allowsMultipleSelection = false
                }
            } catch (_: Exception) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            val session = MediaDocumentSession(picker, continuation) { finished ->
                if (active === finished) active = null
            }
            active = session
            picker.delegate = session
            continuation.invokeOnCancellation {
                dispatch_async(dispatch_get_main_queue()) { session.cancelFromCaller() }
            }
            if (!continuation.isActive) {
                session.cancelFromCaller()
                return@suspendCancellableCoroutine
            }
            try {
                host.presentViewController(picker, animated = true) {
                    session.attachPresentationDelegate()
                }
            } catch (_: Exception) {
                session.finish(null)
            }
        }
    }
}

/** UIKit keeps delegates weak; retain the active session until picker dismissal/cancel. */
private class MediaDocumentSession(
    private val picker: UIDocumentPickerViewController,
    private val continuation: CancellableContinuation<NSURL?>,
    private val released: (MediaDocumentSession) -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
    private var finished = false
    private var cleaned = false

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        finish(didPickDocumentsAtURLs.singleOrNull() as? NSURL)
    }

    @Suppress("DEPRECATION")
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentAtURL: NSURL) {
        finish(didPickDocumentAtURL)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = finish(null)

    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) = finish(null)

    fun attachPresentationDelegate() {
        if (!finished) picker.presentationController?.delegate = this
    }

    fun cancelFromCaller() {
        if (finished) return
        finished = true
        if (picker.presentingViewController != null || picker.isBeingPresented()) {
            picker.dismissViewControllerAnimated(true) { release() }
        } else release()
    }

    fun finish(url: NSURL?) {
        if (finished) return
        finished = true
        release()
        if (continuation.isActive) continuation.resume(url)
    }

    private fun release() {
        if (cleaned) return
        cleaned = true
        picker.delegate = null
        picker.presentationController?.delegate = null
        released(this)
    }
}
