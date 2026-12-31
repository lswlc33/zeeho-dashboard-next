package io.github.lswlc33.zeehowebnext

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList

/** 新前端只初始化原生能力，不预下载网页，也不接旧面板的自更新地址。 */
class CouiApp : Application() {
    // The process can be started in the background well before the launcher is opened.
    internal var appInitNs = 0L
        private set

    override fun onCreate() {
        val started = System.nanoTime()
        super.onCreate()
        LocaleList.setDefault(appLocales)
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = getSystemService(LocaleManager::class.java)
            if (manager.applicationLocales != appLocales) manager.applicationLocales = appLocales
        }
        val migrationStale = FullMigrationArchive.staleStages(cacheDir)
        AppLog.initialize(this)
        Notify.ensureChannels(this)
        BackgroundProtection.initialize(this)
        CouiLauncherShortcuts.ensure(this)
        Thread({
            if (!FullMigrationArchive.clearStages(migrationStale)) android.util.Log.w("Migration", "Private staging cleanup incomplete")
            PanelStore.warmBatteryDisplay(this)
            NativeStore.snapshot(this)
        }, "coui-init").start()
        appInitNs = System.nanoTime() - started
    }
}

private val appLocales = LocaleList.forLanguageTags("zh-CN")

internal fun Context.withCouiAppLocale(): Context =
    createConfigurationContext(Configuration().apply { setLocales(appLocales) })
