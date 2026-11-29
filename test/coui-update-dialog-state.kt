package io.github.lswlc33.zeehowebnext

import android.app.Application
import android.content.ClipboardManager
import android.os.Handler

// Real production state; only Compose state delegates and Android boundaries are replaced offline.
fun main() {
    RuntimeRegressions.resetUpdates()
    val host = RuntimeRegressions.nativeHost()
    val state = CouiUpdateDialogsState(host)
    val callbacks = Application.INSTANCE.callback
    fun fresh() = RuntimeRegressions.metadata(2)
    fun idle() {
        check(state.notes == null && state.choice == null && state.selectedSourceId == null && !DialogCoordinator.busy())
    }
    fun openPicker(metadata: UpdateChecker.Metadata = fresh()): CouiUpdateDialogsState.Choice {
        state.choose(metadata)
        state.confirm(state.notes!!)
        return state.choice!!
    }
    val copies = ClipboardManager.copies
    state.choose(fresh())
    val notes = state.notes!!
    check(state.choice == null && !UpdateChecker.downloadInProgress() && DialogCoordinator.showing("update"))
    state.choose(fresh())
    check(state.notes === notes)
    state.dismiss(notes)
    idle()
    state.confirm(notes)
    idle()

    state.choose(fresh())
    val confirmed = state.notes!!
    state.confirm(confirmed)
    val picker = state.choice!!
    check(picker.metadata === confirmed.metadata && state.notes == null && DialogCoordinator.showing("update-source"))
    state.confirm(confirmed)
    state.dismiss(confirmed)
    state.choose(fresh())
    check(state.choice === picker && state.selectedSourceId == null)
    state.actOnSource(picker, copy = true)
    state.actOnSource(picker, copy = false)
    state.selectSource(picker, "invalid")
    check(state.choice === picker && state.selectedSourceId == null)
    state.selectSource(picker, "origin")
    state.selectSource(picker, "ghfast")
    check(state.choice === picker && state.selectedSourceId == "ghfast")
    check(ClipboardManager.copies == copies && !UpdateChecker.downloadInProgress())
    callbacks.onActivityPaused(host)
    state.actOnSource(picker, copy = true)
    check(ClipboardManager.copies == copies && state.choice === picker)
    callbacks.onActivityResumed(host)
    state.actOnSource(picker, copy = true)
    idle()
    check(ClipboardManager.copies == copies + 1 && ClipboardManager.lastText.endsWith("/ghfast/app/zhbnext.apk"))
    state.actOnSource(picker, copy = true)
    check(ClipboardManager.copies == copies + 1 && !UpdateChecker.downloadInProgress())

    val cancelled = openPicker()
    state.selectSource(cancelled, "ghfast")
    state.dismiss(cancelled)
    idle()
    val reopened = openPicker()
    state.selectSource(cancelled, "ghfast")
    check(state.selectedSourceId == null)
    state.dismiss(reopened)
    val staleNotes = fresh().let { state.choose(it); state.notes!! }
    RemoteSources.epoch++
    state.confirm(staleNotes)
    idle()
    val stalePicker = openPicker()
    state.selectSource(stalePicker, "ghfast")
    RemoteSources.epoch++
    state.actOnSource(stalePicker, copy = true)
    idle()
    check(ClipboardManager.copies == copies + 1)

    val downloadPicker = openPicker()
    state.selectSource(downloadPicker, "ghfast")
    state.actOnSource(downloadPicker, copy = false)
    val token = RuntimeRegressions.update("activeDownload")!!
    check(RuntimeRegressions.get(token.javaClass, token, "sourceId") == "ghfast")
    check((RuntimeRegressions.get(token.javaClass, token, "url") as String).endsWith("/ghfast/app/zhbnext.apk"))
    check(state.choice == null && DialogCoordinator.showing("update-download"))
    state.actOnSource(downloadPicker, copy = false)
    state.choose(fresh())
    check(RuntimeRegressions.update("activeDownload") === token && state.notes == null)
    state.cancel()
    val worker = RuntimeRegressions.get(token.javaClass.superclass, token, "thread") as Thread
    worker.join(3000)
    check(!worker.isAlive)
    Handler.drain()
    state.poll()
    idle()

    val busy = DialogCoordinator.acquireWithoutPage(host, "fixture") {}
    state.choose(fresh())
    check(state.notes == null)
    DialogCoordinator.release(busy)
    state.choose(fresh())
    state.dispose()
    idle()

    val cardMetadata = fresh()
    check(state.startFromCard(cardMetadata, "cf"))
    val cardToken = RuntimeRegressions.update("activeDownload")!!
    check(state.cardOwned && state.notes == null && state.choice == null && DialogCoordinator.showing("update-download"))
    check(RuntimeRegressions.get(cardToken.javaClass, cardToken, "sourceId") == "cf")
    check((RuntimeRegressions.get(cardToken.javaClass, cardToken, "url") as String).endsWith("/cf/app/zhbnext.apk"))
    val cardWorker = RuntimeRegressions.get(cardToken.javaClass.superclass, cardToken, "thread") as Thread
    cardWorker.join(3000)
    check(!cardWorker.isAlive)
    Handler.drain()
    state.poll()
    check(state.cardError.isNotBlank() && state.cardProgress < -1f && !state.cardOwned && !DialogCoordinator.busy())
    state.clearCardError()
    check(state.cardError.isBlank())
    val cardGeneration = RuntimeRegressions.get(cardToken.javaClass, cardToken, "generation") as Int
    RuntimeRegressions.update("nativeError", UpdateChecker.PendingError(cardMetadata, "late verification failure", cardGeneration))
    state.poll()
    check(state.cardError == "late verification failure" && state.error.isBlank() && !state.cardOwned)
    state.clearCardError()
    RuntimeRegressions.update("nativeError", UpdateChecker.PendingError(fresh(), "unrelated failure"))
    state.poll()
    check(state.cardError.isBlank() && state.error == "unrelated failure")
    state.error = ""

    check(state.startFromCard(fresh(), "cf"))
    val cancelledCard = RuntimeRegressions.update("activeDownload")!!
    state.cancel()
    check(state.downloadBusy && state.cardProgress < -1f)
    val cancelledWorker = RuntimeRegressions.get(cancelledCard.javaClass.superclass, cancelledCard, "thread") as Thread
    cancelledWorker.join(3000)
    check(!cancelledWorker.isAlive)
    // The UI cleanup is delayed by one poll: busy must still be observable, then recover.
    state.poll()
    check(state.downloadBusy)
    Handler.drain()
    state.poll()
    check(!state.downloadBusy && !state.cardOwned && state.cardProgress < -1f)
    RuntimeRegressions.update("nativeError", UpdateChecker.PendingError(cardMetadata, "stale failure", cardGeneration))
    state.poll()
    check(state.cardError.isBlank() && state.error.isBlank())

    val destroyPicker = openPicker()
    state.selectSource(destroyPicker, "ghfast")
    callbacks.onActivityDestroyed(host)
    idle()
    state.actOnSource(destroyPicker, copy = false)
    check(!UpdateChecker.downloadInProgress())
    println("PASS production Kotlin state: legacy dialogs and direct card download/error ownership")
}
