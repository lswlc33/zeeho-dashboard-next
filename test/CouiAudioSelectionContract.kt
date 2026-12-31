package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.net.Uri
import java.util.concurrent.CancellationException
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

// The runner inserts the production picker callback, load effect and Send enabled expression below.
private class SelectionRepository(var identity: List<String> = listOf("synthetic-account", "synthetic-owner"))
private fun mediaIdentity(repository: SelectionRepository): List<String> = repository.identity
private object Dispatchers { val IO = Any() }
private val selectionWorkers = mutableListOf<() -> Unit>()
private suspend fun <T> withContext(context: Any, block: () -> T): T = suspendCoroutine { continuation ->
    selectionWorkers += { continuation.resume(block()) }
}
private suspend fun LaunchedEffect(block: suspend () -> Unit) = block()
private object CouiMediaTransfer {
    data class SelectedAudio(val fileName: String, val valid: Boolean = true)
    val inspections = mutableMapOf<Uri, Continuation<SelectedAudio>>()
    suspend fun inspect(context: Context, uri: Uri): SelectedAudio = suspendCoroutine { inspections[uri] = it }
    fun finish(uri: Uri) { inspections.remove(uri)!!.resume(SelectedAudio("synthetic.mp3")) }
}
private object CouiAudioClip {
    data class Pcm(val durationMs: Long = 1)
    fun decode(context: Context, picked: CouiAudioUpload.Picked): Pcm? = null
    fun peaks(pcm: Pcm): List<Float> = emptyList()
}
private class AudioSelectionHarness {
    val context = Context()
    val repository = SelectionRepository()
    val identity = mediaIdentity(repository)
    var pickerIdentity: List<String>? = identity
    var selectedUri: Uri? = null
    var selectedFile: CouiMediaTransfer.SelectedAudio? = null
    var audioPick: CouiAudioUpload.Picked? = null
    var uploadConfirmation: Any? = null
    var audioSourceGeneration = 0L
    var audioSourceLoading = false
    var audioUploadError = ""
    var audioName = "synthetic"
    var clipPcm: CouiAudioClip.Pcm? = null
    var clipPeaks: List<Float> = emptyList()
    var clipStart = 0f
    var clipEnd = 1f
    var clipBusy = false
    var clipError = 0
    var busy = false
    var audioUploadBusy = false
    val canSend: Boolean get() = /* PRODUCTION_SEND_ENABLED */
    fun choose(uri: Uri?) {
        pickerIdentity = identity
        /* PRODUCTION_PICKER_CALLBACK */
    }
    suspend fun load() {
        LaunchedEffect {
            /* PRODUCTION_SOURCE_LOAD */
        }
    }
    fun startLoad() {
        val job: suspend () -> Unit = { load() }
        job.startCoroutine(object : Continuation<Unit> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Unit>) { result.getOrThrow() }
        })
    }
}
internal fun runAudioSelectionContract() {
    var checks = 0
    fun verify(value: Boolean, label: String) { checks++; check(value) { label } }
    fun worker(index: Int = 0) { selectionWorkers.removeAt(index).invoke() }
    val page = AudioSelectionHarness()
    val a = Uri()
    val b = Uri()
    page.choose(a); page.startLoad(); CouiMediaTransfer.finish(a); worker(); worker()
    val first = page.audioPick
    verify(first != null && page.canSend, "A is uploadable only after its load completes")
    page.choose(b)
    verify(page.audioPick == null && page.selectedFile == null, "selecting B clears A synchronously before suspension")
    verify(page.audioSourceLoading && !page.canSend, "Send cannot upload A during B source load")
    page.startLoad(); CouiMediaTransfer.finish(b); worker(); worker()
    verify(page.canSend && page.audioPick !== first, "B becomes uploadable after its own load completes")

    // A remains suspended in inspect while B finishes first; its late result must not replace B.
    page.choose(a); page.startLoad()
    page.choose(b); page.startLoad(); CouiMediaTransfer.finish(b); worker(); worker()
    val latest = page.audioPick
    CouiMediaTransfer.finish(a)
    verify(page.audioPick === latest && page.canSend, "stale A inspection cannot overwrite B or restore its loading state")

    // Repeat with A suspended in byte loading rather than inspection.
    page.choose(a); page.startLoad(); CouiMediaTransfer.finish(a)
    page.choose(b); page.startLoad(); CouiMediaTransfer.finish(b)
    worker(1); worker(1)
    val latestBytes = page.audioPick
    worker()
    verify(page.audioPick === latestBytes && page.canSend, "stale A byte load cannot overwrite B")
    verify(selectionWorkers.isEmpty() && CouiMediaTransfer.inspections.isEmpty(), "all deterministic source loads settle")
    println("Audio selection race contract: $checks checks passed (production callback/effect, deterministic A/B scheduling)")
}
