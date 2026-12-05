package io.github.lswlc33.zeehowebnext

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppPlatform
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppTransport
import io.github.lswlc33.zeehocoui.data.SecureAppStore
import io.github.lswlc33.zeehocoui.platform.PlatformFileExchange
import io.github.lswlc33.zeehocoui.ui.ZeehoCouiApp
import java.io.File
import java.security.MessageDigest
import java.util.UUID

private const val PARITY_PACKAGE = "io.github.lswlc33.zeehocoui.sharedparity20261205"

/** Explicit -I probe only: no production application startup, workers, or real sessions. */
class CouiSharedParityRenderApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        check(packageName == PARITY_PACKAGE) { "Shared parity probe requires its isolated app ID" }
        check(checkSelfPermission("android.permission.INTERNET") == PackageManager.PERMISSION_DENIED) {
            "Shared parity probe must not have INTERNET permission"
        }
    }
}

/**
 * Renders the unchanged production roots with empty accounts and rejecting transports.
 * Launch with --es host shared or --es host native; no fixture accounts or vehicles exist.
 * The native repository requires filesystem-backed storage, so it gets a fresh private
 * cache subtree and memory-only preferences on every Activity instance.
 */
class CouiSharedParityRenderActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(FreshParityContext(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        // Do not restore navigation or text from an earlier screenshot run.
        super.onCreate(null)
        check(packageName == PARITY_PACKAGE)
        check(checkSelfPermission("android.permission.INTERNET") == PackageManager.PERMISSION_DENIED)
        val host = intent.getStringExtra("host") ?: "shared"
        require(host == "shared" || host == "native") { "host must be shared or native" }
        title = "OFFLINE TEST - Shared parity ($host)"
        enableEdgeToEdge()
        when (host) {
            "shared" -> {
                val repository = AppRepository(
                    store = object : SecureAppStore {
                        override suspend fun read(): String? = null
                        override suspend fun write(value: String) = Unit
                    },
                    platform = object : AppPlatform {
                        override fun nowMillis(): Long = System.currentTimeMillis()
                        override fun randomId(): String = UUID.randomUUID().toString()
                        override fun digest(algorithm: String, bytes: ByteArray): ByteArray =
                            MessageDigest.getInstance(algorithm).digest(bytes)
                    },
                    transport = AppTransport { throw AppFailure("OFFLINE") },
                )
                val files = object : PlatformFileExchange {
                    override suspend fun importJson(): String? = null
                    override suspend fun exportJson(suggestedName: String, json: String): Boolean = false
                }
                setContent { ZeehoCouiApp(repository = repository, files = files) }
            }
            "native" -> {
                val repository = CouiRepository(this, CouiTransport { throw IllegalStateException("OFFLINE") })
                setContent {
                    LaunchedEffect(repository) { repository.initialize() }
                    CouiDashboard(repository = repository, onDarkChanged = { dark ->
                        val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                            else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                    })
                }
            }
        }
    }
}

/** Never reads the installed app's account files or persisted preferences. */
private class FreshParityContext(base: Context) : ContextWrapper(base) {
    private val root = File(base.cacheDir, "shared-parity-" + UUID.randomUUID()).apply {
        check(mkdirs()) { "Cannot create private parity scratch directory" }
    }
    private val preferences = mutableMapOf<String, SharedPreferences>()
    override fun getApplicationContext(): Context = this
    override fun getFilesDir(): File = File(root, "files").apply { check(isDirectory || mkdirs()) }
    override fun getCacheDir(): File = File(root, "cache").apply { check(isDirectory || mkdirs()) }
    override fun getNoBackupFilesDir(): File = File(root, "no-backup").apply { check(isDirectory || mkdirs()) }
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        synchronized(preferences) { preferences.getOrPut(name) { MemoryParityPreferences() } }
}

/** Test-private preferences; edits disappear with this Activity's context. */
private class MemoryParityPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()
    private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    override fun getAll(): MutableMap<String, *> = values.toMutableMap()
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<*>)?.filterIsInstance<String>()?.toMutableSet() ?: defValues?.toMutableSet()
    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners.add(listener)
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        listeners.remove(listener)
    }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val edits = mutableMapOf<String, Any?>()
        private var clearAll = false
        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { if (key != null) edits[key] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { if (key != null) edits[key] = values?.toSet() }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { if (key != null) edits[key] = value }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { if (key != null) edits[key] = value }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { if (key != null) edits[key] = value }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { if (key != null) edits[key] = value }
        override fun remove(key: String?): SharedPreferences.Editor = apply { if (key != null) edits[key] = null }
        override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
        override fun commit(): Boolean {
            val changed = if (clearAll) values.keys.toMutableSet() else mutableSetOf()
            if (clearAll) values.clear()
            edits.forEach { (key, value) ->
                if (values[key] != value) changed.add(key)
                if (value == null) values.remove(key) else values[key] = value
            }
            changed.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@MemoryParityPreferences, key) } }
            return true
        }
        override fun apply() { commit() }
    }
}
