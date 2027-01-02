package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSProcessInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Swift host implements this exported protocol. No WebView or global credential bridge exists. */
public interface IosSystemSurfacesDelegate {
    public fun synchronize(payload: String): String
    public fun presentation(payload: String): String
    public fun pollAction(): String?
    public fun appGroupIdentifier(): String
}

public class IosPlatformSystemSurfaces(private val delegate: IosSystemSurfacesDelegate) : PlatformSystemSurfaces {
    override val supported: Boolean = true
    override suspend fun synchronize(payload: String): String = withContext(Dispatchers.Main.immediate) {
        // CoreLocation changes and the accompanying runtime receipt must run in order.
        delegate.synchronize(payload)
    }
    override suspend fun presentation(payload: String): String = withContext(Dispatchers.Default) {
        delegate.presentation(payload)
    }
    override fun uptimeMs(): Long = (NSProcessInfo.processInfo.systemUptime * 1000).toLong()
    override fun allowsSeat(vin: String): Boolean {
        val key = "zeehocoui.local.seat_visibility.v1." + vin.trim().uppercase()
        val mode = NSUserDefaults.standardUserDefaults.stringForKey(key).orEmpty()
        return !CouiVehicleSettingPolicy.SeatVisibility.fromKey(mode).hidesOpenAction
    }
    override fun pollAction(): String? = delegate.pollAction()
}
