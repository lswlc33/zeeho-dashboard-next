package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.DeviceHostSnapshot
import io.github.lswlc33.zeehocoui.ui.GaugeReadings
import kotlinx.coroutines.*
import java.util.UUID

private const val CHANNEL = "twin_gauge"
private const val NOTIFICATION = 1018
private const val OPEN = "io.github.lswlc33.zeehocoui.OPEN_GAUGE."

class CouiGaugeService : Service() {
    companion object {
        internal fun isGaugeTap(action: String?): Boolean {
            val run = CouiGaugeRun.active ?: return false
            val notice = run.notification ?: return false
            return action == OPEN + notice.id && run.current()
        }

        internal fun allowed(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)!!
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onDestroy() {
        CouiGaugeRun.active?.notification?.serviceStopped(this)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val run = CouiGaugeRun.active
        val notice = run?.notification
        if (notice == null || intent?.action != notice.id) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (!run.current() || !allowed(this)) {
            run.clearNotification()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        notice.post(this)
        return START_NOT_STICKY
    }
}

/** One authenticated link owns one notification. A disconnect retires it, not the retry loop. */
internal class CouiGaugeNotification(
    private val app: Context,
    private val run: CouiGaugeRun,
    private val scope: CoroutineScope,
) {
    val id = UUID.randomUUID().toString()
    private val manager = app.getSystemService(NotificationManager::class.java)!!
    private val strings = app.withCouiAppLocale()
    private val tap = PendingIntent.getActivity(app, NOTIFICATION,
        Intent(app, CouiMainActivity::class.java).setAction(OPEN + id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private var updates: Job? = null
    private var foreground: Service? = null
    private var starting = false

    fun visible(): Boolean = run.current() && CouiGaugeService.allowed(app) &&
        manager.activeNotifications.any { it.id == NOTIFICATION && it.notification.contentIntent == tap }

    fun start() {
        if (foreground != null || starting) return
        starting = true
        manager.createNotificationChannel(NotificationChannel(CHANNEL, strings.getString(R.string.cg_title),
            NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        try {
            app.startForegroundService(Intent(app, CouiGaugeService::class.java).setAction(id))
        } catch (_: IllegalStateException) {
            // Android can disallow starting a new foreground service after a background reconnect.
            post(null)
        } catch (_: SecurityException) {
            post(null)
        }
    }

    fun serviceStopped(service: Service) {
        if (foreground !== service) return
        foreground = null
        run.clearNotification()
    }

    fun close() {
        updates?.cancel()
        foreground?.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        foreground?.stopSelf()
        manager.cancel(NOTIFICATION)
        tap.cancel()
    }

    fun post(service: Service?) {
        starting = false
        foreground = service
        updates?.cancel()
        updates = scope.launch {
            var last: Card? = null
            var types = 0
            var posted = 0L
            run.state.collect {
                if (last != null) delay(210L - (SystemClock.elapsedRealtime() - posted))
                if (!run.current()) return@collect
                val snapshot = run.state.value
                val next = card(snapshot)
                val nextTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    (if (usesGps(snapshot)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
                if (next == last && types == nextTypes) return@collect
                val value = notification(next)
                val active = foreground
                val promote = last == null || Build.VERSION.SDK_INT >= 29 && types != nextTypes
                if (active == null || !promote || !active.promote(value, nextTypes)) manager.notify(NOTIFICATION, value)
                types = nextTypes
                posted = SystemClock.elapsedRealtime()
                last = next
            }
        }
    }

    private fun Service.promote(value: Notification, types: Int): Boolean {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, value, types)
            else startForeground(NOTIFICATION, value)
            return true
        } catch (_: SecurityException) {
            // A background service cannot always reacquire the location service type.
        } catch (_: IllegalStateException) {
            // Foreground startup was denied between the request and onStartCommand.
        }
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
        foreground = null
        return false
    }

    private fun usesGps(snapshot: DeviceHostSnapshot) = snapshot.gpsMode != CouiGaugePowerPolicy.GPS_MODE_OFF &&
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
        (Build.VERSION.SDK_INT < 29 || app.getSystemService(LocationManager::class.java)!!.isLocationEnabled)

    private data class Card(val chip: String, val title: String, val summary: String, val details: String)

    private fun card(snapshot: DeviceHostSnapshot): Card = with(strings) {
        val data = GaugeReadings(snapshot)
        val source = getString(when {
            data.gps -> R.string.cg_speed_gps
            snapshot.gauge.text("state") == "expired" -> R.string.cg_expired
            snapshot.gauge.text("state") == "awaiting_sample" -> R.string.cg_waiting_sample
            snapshot.gauge.text("state") == "unconfirmed" -> R.string.cg_unconfirmed
            else -> R.string.cg_speed_vehicle
        })
        val mode = getString(when (data.mode) {
            GaugeReadings.Mode.Eco -> R.string.cg_live_eco
            GaugeReadings.Mode.Sport -> R.string.cg_live_sport
            GaugeReadings.Mode.Street -> R.string.cg_live_street
            GaugeReadings.Mode.Assist -> R.string.cg_live_assist
            null -> R.string.cg_unknown
        })
        val gear = listOfNotNull(data.gear, mode).joinToString(" · ")
        val speed = data.speed?.plus(" km/h") ?: getString(R.string.cg_unknown)
        val chip = data.speed?.plus("km/h") ?: "—"
        val title = "$speed  ·  $gear"
        val wheels = listOf(
            getString(R.string.cg_live_tire, getString(R.string.cg_tire_front), data.frontPressure, data.frontTemperature),
            getString(R.string.cg_live_tire, getString(R.string.cg_tire_rear), data.rearPressure, data.rearTemperature),
        )
        val lights = CouiGaugePolicy.lightIndicators(data.metric("lightRaw")).map {
            getString(when (it) {
                1 -> R.string.cg_light_left
                2 -> R.string.cg_light_right
                3 -> R.string.cg_light_hazard
                8 -> R.string.cg_light_low
                else -> R.string.cg_light_high
            })
        }
        val details = buildList {
            addAll(wheels)
            add(getString(R.string.cg_live_battery, data.soc, data.temperature))
            add(listOf(data.voltageText, data.currentText, data.powerText).joinToString("  ·  "))
            add((listOf(source) + lights).joinToString("  ·  "))
        }.joinToString("\n")
        Card(chip, title, listOf(data.soc, data.frontPressure, data.rearPressure).joinToString("  ·  "), details)
    }

    private fun notification(card: Card): Notification {
        val builder = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_gauge_car)
            .setContentIntent(tap)
            .setSubText(strings.getString(R.string.cg_title))
            .setContentTitle(card.title)
            .setContentText(card.summary)
            .setStyle(Notification.BigTextStyle().bigText(card.details))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (Build.VERSION.SDK_INT >= 36) LiveUpdate.request(builder, manager, card.chip)
        return builder.build()
    }

    private object LiveUpdate {
        fun request(builder: Notification.Builder, manager: NotificationManager, speed: String) {
            try {
                if (manager.canPostPromotedNotifications()) {
                    builder.setShortCriticalText(speed).setRequestPromotedOngoing(true)
                }
            } catch (_: LinkageError) {
                // Some Android 16 builds lack the QPR promotion methods; the regular ongoing card is complete.
            } catch (_: RuntimeException) {
                // A rejected promotion must not prevent the regular notification from posting.
            }
        }
    }
}
