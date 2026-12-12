package com.example.carwithin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * 本机车机互联宿主组件（参考 xmz28/CarWithin android-v1.1.3 PR #232/#258）。
 *
 * 每个宿主除了启动入口外，还声明手机端车联组件所要求的 CarLife 协议特征：
 * - protocolMinor      通告的 CarLife 次版本号（OPPO 4.0，小米 CarWith 4.1）
 * - defersChannels     true 表示宿主在收到车机版本协商前不监听 VIDEO..DATA 端口（小米 CarWith 必需）
 * - officialDeviceInfo true 表示 0x18003 使用官方 CarlifeDeviceInfo 字段号且 0x18052 追加 DISABLE_RESOLUTION_OPTION=1
 */
internal enum class LocalCarLifeHost(
    val title: String,
    private val packageName: String,
    val protocolMinor: Int = 0,
    val defersChannels: Boolean = false,
    val officialDeviceInfo: Boolean = false,
) {
    XIAOMI("小米 CarWith", "com.miui.carlink", protocolMinor = 1, defersChannels = true, officialDeviceInfo = true),
    OPPO("OPPO Car+", "com.oplus.ocar"),
    VIVO_JOVI("vivo Jovi InCar", "com.vivo.carlauncher"),
    BAIDU_CARLIFE("百度 CarLife+", "com.baidu.carlife"),
    HONOR("荣耀车联（实验）", "com.hihonor.auto");

    fun launch(context: Context, log: (String) -> Unit) {
        fun prepare(intent: Intent): Intent = intent.apply {
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        fun open(intent: Intent?) = intent != null && runCatching { context.startActivity(prepare(intent)) }.isSuccess
        fun action(name: String) = open(Intent(name).setPackage(packageName))
        fun component(name: String) = open(Intent().setComponent(ComponentName(packageName, name)))
        fun menu() = open(context.packageManager.getLaunchIntentForPackage(packageName))

        when (this) {
            OPPO -> {
                if (component("com.oplus.ocar.CarlifeActivity")) {
                    log("已打开 OPPO Car+，等待车机互联连接")
                    return
                }
                if (menu()) log("已打开 OPPO Car+，请进入 CarLife 连接界面")
                else log("请手动打开 OPPO Car+ 的 CarLife 连接界面")
            }
            XIAOMI -> {
                val opened = component("com.miui.carlink.castfwk.usb.CarlifeAdbActivity") ||
                    action("miui.intent.action.UCAR_CONNECT_SETTINGS") ||
                    component("com.carwith.launcher.settings.phone.UCarScreenSettingsActivity") ||
                    menu()
                if (opened) log("已打开小米 CarWith（4.1 延后通道），请进入百度 CarLife 无线连接")
                else log("请手动打开小米 CarWith 的百度 CarLife 无线连接")
            }
            VIVO_JOVI -> {
                val opened = action("vivo.carlauncher.intent.action.CARLIFE_WLAN") ||
                    component("com.vivo.connectguide.activity.connect.CarLifeWlanConnectActivity") ||
                    action("vivo.carlauncher.intent.action.WIRELESS_CONNECT_GUIDE") ||
                    menu()
                if (opened) log("已打开 vivo Jovi InCar，请点击无线连接")
                else log("请在 vivo 智能车载中手动打开无线连接")
            }
            HONOR -> {
                menu()
                log("请先连接蓝牙设备，再在荣耀车联中打开无线 WLAN 连接")
            }
            BAIDU_CARLIFE -> {
                if (component("com.baidu.carlife.CarlifeActivity") || menu()) {
                    log("已打开百度 CarLife+，等待本机连接")
                } else log("请手动打开百度 CarLife+ 后返回")
            }
        }
    }

    companion object {
        const val MODE_AUTO = "AUTO"

        @Suppress("DEPRECATION")
        fun installed(context: Context): List<LocalCarLifeHost> = installed { name ->
            try {
                context.packageManager.getPackageInfo(name, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        fun installed(hasPackage: (String) -> Boolean): List<LocalCarLifeHost> = entries.filter {
            hasPackage(it.packageName) && (it != VIVO_JOVI || hasPackage("com.baidu.carlife.vivo"))
        }

        fun parseMode(raw: String?): LocalCarLifeHost? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }

        fun resolve(preferredMode: String?, available: List<LocalCarLifeHost>): LocalCarLifeHost? {
            val preferred = parseMode(preferredMode)
            if (preferred != null) return preferred
            return available.firstOrNull { it != HONOR } ?: available.firstOrNull()
        }
    }
}
