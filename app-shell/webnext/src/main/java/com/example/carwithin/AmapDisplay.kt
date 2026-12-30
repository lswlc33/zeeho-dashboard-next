package com.example.carwithin

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import com.topjohnwu.superuser.ipc.RootService
import rikka.shizuku.ShizukuApiConstants
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

internal const val AMAP_PACKAGE = "com.autonavi.amapauto"
internal const val AMAP_WIDTH = 1280
internal const val AMAP_HEIGHT = 720
private const val DESCRIPTOR = "com.example.carwithin.AmapDisplay"
internal const val OPEN = IBinder.FIRST_CALL_TRANSACTION
internal const val VISIBLE = OPEN + 1
internal const val TOUCH = OPEN + 2
internal const val CLOSE = OPEN + 3

// DisplayManager creation flags and Display.getFlags() use different bit positions.
private const val VD_OWN_DISPLAY_GROUP = 1 shl 11
private const val VD_ALWAYS_UNLOCKED = 1 shl 12
private const val DISPLAY_OWN_GROUP = 1 shl 8

internal fun amapDisplayFlags(sdk: Int, canStayUnlocked: Boolean): Int {
    // Only the private map display is independent of the phone keyguard.
    val mode = if (sdk >= 33 && canStayUnlocked) VD_OWN_DISPLAY_GROUP or VD_ALWAYS_UNLOCKED
        else DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
    return mode or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
        (1 shl 6) or (1 shl 8) or // SUPPORTS_TOUCH, DESTROY_CONTENT_ON_REMOVAL
        (if (sdk >= 31) 1 shl 10 else 0) or // TRUSTED
        (if (sdk >= 34) 1 shl 14 else 0) // OWN_FOCUS
}

internal fun IBinder.amapCall(code: Int, write: Parcel.() -> Unit = {}): Boolean {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    try {
        data.writeInterfaceToken(DESCRIPTOR)
        data.write()
        check(transact(code, data, reply, 0))
        reply.readException()
        return reply.readInt() == 1
    } finally {
        data.recycle()
        reply.recycle()
    }
}

class AmapRootService : RootService() {
    private val endpoint by lazy { AmapDisplay(this) }
    override fun onBind(intent: Intent): IBinder = endpoint
    override fun onDestroy() = endpoint.close()
}

/** Shizuku UserService and libsu share this endpoint. No package, shell command,
 * display ID or arbitrary InputEvent is accepted from a client. */
class AmapDisplay(private val context: Context) : Binder(), IBinder.DeathRecipient {
    private var screen: VirtualDisplay? = null
    private var displayWakeLock: PowerManager.WakeLock? = null
    private var owner: IBinder? = null
    private var downAt = 0L
    private val displayField by lazy { ActivityManager.RunningTaskInfo::class.java.getField("displayId") }
    private val input by lazy { context.getSystemService(InputManager::class.java) }
    private val setDisplay by lazy { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }
    private val inject by lazy {
        InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    @Synchronized
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == ShizukuApiConstants.USER_SERVICE_TRANSACTION_destroy && context !is AmapRootService) {
            close()
            exitProcess(0)
        }
        if (code !in OPEN..CLOSE) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val caller = getCallingUid()
        check(caller == context.applicationInfo.uid)
        val token = clearCallingIdentity()
        try {
            val ok = when (code) {
                OPEN -> open(data, caller)
                VISIBLE -> visible()
                TOUCH -> touch(data.readInt(), data.readFloat(), data.readFloat())
                else -> { close(); true }
            }
            requireNotNull(reply).writeNoException()
            reply.writeInt(if (ok) 1 else 0)
        } catch (failure: Exception) {
            throw IllegalStateException("AMap display $code: ${failure.javaClass.simpleName}")
        } finally {
            restoreCallingIdentity(token)
        }
        return true
    }

    private fun open(data: Parcel, caller: Int): Boolean {
        check(screen == null)
        val client = requireNotNull(data.readStrongBinder())
        client.linkToDeath(this, 0)
        owner = client
        val surface = Surface.CREATOR.createFromParcel(data)
        // DisplayManager validates the owning package against the process UID.
        val displayContext = when (Process.myUid()) {
            2000 -> context.createPackageContext("com.android.shell", 0)
            0 -> context
            else -> error("Expected root or shell")
        }
        val flags = amapDisplayFlags(
            Build.VERSION.SDK_INT,
            displayContext.checkSelfPermission("android.permission.ADD_ALWAYS_UNLOCKED_DISPLAY") == PackageManager.PERMISSION_GRANTED,
        )
        val display = try {
            displayContext.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "AMap Auto", AMAP_WIDTH, AMAP_HEIGHT, 160, surface, flags,
            ) ?: return false
        } finally {
            surface.release()
        }
        screen = display
        val id = display.display.displayId
        check(id > 0)
        val launch = ProcessBuilder(
            "/system/bin/am", "start", "--user", (caller / 100000).toString(), "--display", id.toString(),
            "-a", Intent.ACTION_MAIN, "-c", Intent.CATEGORY_LAUNCHER, "-p", AMAP_PACKAGE,
        ).redirectErrorStream(true).start()
        try {
            if (!launch.waitFor(8, TimeUnit.SECONDS)) return false
            if (launch.exitValue() != 0 || launch.inputStream.bufferedReader().use { it.readText() }.contains("Error:")) return false
        } finally {
            launch.destroy()
        }
        if (flags and VD_OWN_DISPLAY_GROUP != 0 && display.display.flags and DISPLAY_OWN_GROUP != 0) {
            // The two-argument overload can keep the phone awake too. Scope this to the map group.
            val power = displayContext.getSystemService(PowerManager::class.java)
            displayWakeLock = try {
                val create = PowerManager::class.java.getMethod(
                    "newWakeLock", Int::class.javaPrimitiveType, String::class.java, Int::class.javaPrimitiveType,
                )
                @Suppress("DEPRECATION")
                val lock = create.invoke(power, PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "CarWithin:AMap", id) as PowerManager.WakeLock
                lock.apply { acquire() }
            } catch (failure: Exception) {
                Log.w("AmapDisplay", "No display-specific wake lock: ${failure.javaClass.simpleName}")
                null
            }
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun visible(): Boolean {
        val display = screen?.display ?: return false
        if (!display.isValid) return false
        val task = context.getSystemService(ActivityManager::class.java).getRunningTasks(32)
            .firstOrNull { displayField.getInt(it) == display.displayId }
        return task?.topActivity?.packageName == AMAP_PACKAGE
    }

    private fun touch(action: Int, x: Float, y: Float): Boolean {
        val display = screen?.display ?: return false
        if (!display.isValid || display.displayId <= 0 || x !in 0f..1f || y !in 0f..1f) return false
        val now = SystemClock.uptimeMillis()
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (!visible()) return false
                downAt = now
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (downAt == 0L) return false
            else -> return false
        }
        val event = MotionEvent.obtain(downAt, now, action, x * (AMAP_WIDTH - 1), y * (AMAP_HEIGHT - 1), 0)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) downAt = 0
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            setDisplay.invoke(event, display.displayId)
            return inject.invoke(input, event, 0) == true
        } finally {
            event.recycle()
        }
    }

    override fun binderDied() = close()

    @Synchronized
    fun close() {
        owner?.unlinkToDeath(this, 0)
        owner = null
        displayWakeLock?.release()
        displayWakeLock = null
        screen?.release()
        screen = null
        downAt = 0L
    }
}
