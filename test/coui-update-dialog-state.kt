package io.github.lswlc33.zeehowebnext
import android.content.ClipboardManager
// Real production state; only Compose state delegates and Android boundaries are replaced offline.
fun main() {
    RuntimeRegressions.resetUpdates()
    val host=RuntimeRegressions.nativeHost()
    val state=CouiUpdateDialogsState(host)
    fun fresh() = RuntimeRegressions.metadata(2)
    fun idle() { check(state.notes==null && state.choice==null && !DialogCoordinator.busy()) }
    state.choose(fresh()); val notes=state.notes!!
    check(state.choice==null && !UpdateChecker.downloadInProgress() && DialogCoordinator.showing("update"))
    state.choose(fresh()); check(state.notes===notes)
    state.confirm(notes); val selection=state.choice!!
    check(state.notes==null && DialogCoordinator.showing("update-source") && !UpdateChecker.downloadInProgress())
    state.confirm(notes); check(state.choice===selection)
    state.dismiss(notes); check(state.choice===selection)
    state.dismiss(selection); idle()
    state.select(selection,"github"); check(!UpdateChecker.downloadInProgress())
    state.choose(fresh()); val stale=state.notes!!
    RemoteSources.epoch++; state.confirm(stale); idle()
    state.choose(fresh()); state.confirm(state.notes!!); val staleSource=state.choice!!
    RemoteSources.epoch++; state.select(staleSource,"github"); idle()
    state.choose(fresh(),copy=true); check(state.notes==null)
    val copies=ClipboardManager.copies; val copyChoice=state.choice!!
    state.select(copyChoice,"github"); idle()
    check(ClipboardManager.copies==copies+1 && !UpdateChecker.downloadInProgress())
    state.select(copyChoice,"github"); check(ClipboardManager.copies==copies+1)
    state.choose(fresh()); state.confirm(state.notes!!,copy=true)
    state.select(state.choice!!,"github"); idle()
    check(ClipboardManager.copies==copies+2 && !UpdateChecker.downloadInProgress())
    val busy=DialogCoordinator.acquireWithoutPage(host,"fixture",{})
    state.choose(fresh()); check(state.notes==null)
    DialogCoordinator.release(busy)
    state.choose(fresh()); state.dispose(); idle()
    state.choose(fresh()); val destroyNotes=state.notes!!
    android.app.Application.INSTANCE.callback.onActivityDestroyed(host); idle()
    state.confirm(destroyNotes); check(state.choice==null && !UpdateChecker.downloadInProgress())
    println("PASS production Kotlin state: notes/confirm/cancel/stale epochs/copy/repeat/busy/dispose/destroy")
}
