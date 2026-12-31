package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File

/** 仅供独立 .rootprobe：host 使用 adb root 执行 READY 中的生产 daemon 命令。 */
class RootSupervisorHandshakeInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val output = Bundle()
        try {
            val context = targetContext
            check(context.packageName.endsWith(".rootprobe")) { "Only the isolated .rootprobe variant is allowed" }
            NativeStore.setBackgroundEnabled(context, false)
            RootSupervisor.initialize(context)
            RootSupervisor.check(context)
            val control = File(context.noBackupFilesDir, "root-supervisor.json")
            val readyDeadline = SystemClock.elapsedRealtime() + 5_000L
            fun currentPolicy(): Boolean = runCatching {
                val policy = JSONObject(control.readText())
                policy.optInt("protocol") == RootSupervisorProtocol.VERSION && policy.optInt("pid") == Process.myPid()
                    && policy.optString("package") == context.packageName && policy.optString("reason") == "background_disabled"
            }.getOrDefault(false)
            while (!currentPolicy() && SystemClock.elapsedRealtime() < readyDeadline) Thread.sleep(50L)
            check(currentPolicy()) { "Current process policy was not written" }
            val apk = context.applicationInfo.sourceDir
            val uid = Process.myUid()
            val directory = File(context.getExternalFilesDir(null), "root-handshake").apply { mkdirs() }
            val result = File(directory, "result.json")
            result.delete()
            val ready = JSONObject().put("state", "READY").put("package", context.packageName).put("uid", uid)
                .put("apk", apk).put("control", control.absolutePath)
                .put("socket", RootSupervisorProtocol.socketName(uid)).put("protocol", RootSupervisorProtocol.VERSION)
                .put("command", RootSupervisorProtocol.launch(context.packageName, uid, apk, control.absolutePath,
                    File(context.noBackupFilesDir, "root-supervisor-start.log").absolutePath))
            val readyFile = File(directory, "ready.json")
            File(directory, "ready.tmp").apply { writeText(ready.toString()); check(renameTo(readyFile)) }
            sendStatus(0, Bundle().apply { putString("stream", "READY " + readyFile.absolutePath) })
            val deadline = SystemClock.elapsedRealtime() + 30_000L
            var status = JSONObject(RootSupervisor.status(context))
            while (!status.optBoolean("running") && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(100L)
                status = JSONObject(RootSupervisor.status(context))
            }
            check(status.optBoolean("rootGranted")) { "Root peer was not verified: $status" }
            check(status.optBoolean("enabled")) { "Root grant did not enable supervisor: $status" }
            check(status.optBoolean("running")) { "No acknowledged root handshake: $status" }
            check(!status.optBoolean("active")) { "Background monitoring must remain off: $status" }
            check(status.optString("reason") == "background_disabled") { "Incorrect paused reason: $status" }
            result.writeText(JSONObject().put("state", "PASS").put("status", status).toString())
            output.putString("stream", "PASS real root app_process handshake; background disabled; " + result.absolutePath)
            finish(0, output)
        } catch (failure: Throwable) {
            if (targetContext.packageName.endsWith(".rootprobe")) {
                val directory = File(targetContext.getExternalFilesDir(null), "root-handshake").apply { mkdirs() }
                File(directory, "result.json").writeText(JSONObject().put("state", "FAIL").put("error", failure.toString()).toString())
            }
            output.putString("stream", "FAIL root handshake: $failure")
            finish(1, output)
        }
    }
}
