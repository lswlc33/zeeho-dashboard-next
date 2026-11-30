package io.github.lswlc33.zeehowebnext

import android.app.Application

/** 新前端只初始化原生能力，不预下载网页，也不接旧面板的自更新地址。 */
class CouiApp : Application() {
    override fun onCreate() {
        super.onCreate()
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
    }
}
