package com.example.carwithin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import io.github.lswlc33.zeehowebnext.R
import rikka.shizuku.Shizuku

internal enum class AmapAccess(val title: Int) {
    AMAP_SHIZUKU(R.string.cl_amap_shizuku),
    AMAP_ROOT(R.string.cl_amap_root);

    companion object {
        fun forProtocol(id: String) = entries.firstOrNull { it.name == id }
    }
}

/** A single, explicit choice. No probing su on startup or escalation on denial. */
internal class AmapConnection(
    private val context: Context,
    private val access: AmapAccess,
    private val connected: (IBinder) -> Unit,
    private val fail: (Int) -> Unit,
) : ServiceConnection {
    private val main = Handler(Looper.getMainLooper())
    private val timeout = Runnable { fail(R.string.cl_amap_bind) }
    private val shizukuArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context, AmapDisplay::class.java))
            .daemon(false).processNameSuffix("amap_display").version(2)
    }
    private var closed = false
    private var binding = false
    private val permission = Shizuku.OnRequestPermissionResultListener { request, result ->
        if (request != REQUEST || closed) return@OnRequestPermissionResultListener
        if (result == PackageManager.PERMISSION_GRANTED) bindShizuku()
        if (result != PackageManager.PERMISSION_GRANTED) fail(R.string.cl_amap_denied)
    }

    fun start() {
        main.postDelayed(timeout, 60_000)
        if (access == AmapAccess.AMAP_ROOT) {
            Shell.getShell { shell ->
                main.post {
                    if (closed) return@post
                    if (!shell.isRoot) {
                        fail(R.string.cl_amap_no_root)
                        return@post
                    }
                    binding = true
                    RootService.bind(Intent(context, AmapRootService::class.java), this)
                }
            }
            return
        }
        try {
            when {
                !Shizuku.pingBinder() || Shizuku.getVersion() < 13 -> fail(R.string.cl_amap_unavailable)
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> bindShizuku()
                Shizuku.shouldShowRequestPermissionRationale() -> fail(R.string.cl_amap_denied)
                else -> {
                    Shizuku.addRequestPermissionResultListener(permission, main)
                    Shizuku.requestPermission(REQUEST)
                }
            }
        } catch (_: RuntimeException) {
            fail(R.string.cl_amap_unavailable)
        }
    }

    private fun bindShizuku() {
        binding = true
        try {
            Shizuku.bindUserService(shizukuArgs, this)
        } catch (_: RuntimeException) {
            fail(R.string.cl_amap_disconnected)
        }
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (closed) return
        main.removeCallbacks(timeout)
        connected(service)
    }

    override fun onServiceDisconnected(name: ComponentName) {
        if (!closed) fail(R.string.cl_amap_disconnected)
    }

    fun close() {
        closed = true
        main.removeCallbacks(timeout)
        if (access == AmapAccess.AMAP_ROOT) {
            if (binding) RootService.unbind(this)
            return
        }
        Shizuku.removeRequestPermissionResultListener(permission)
        if (binding && Shizuku.pingBinder()) {
            runCatching { Shizuku.unbindUserService(shizukuArgs, this, true) }
        }
    }

    private companion object { const val REQUEST = 7412 }
}
