package io.github.lswlc33.zeehocoui.surfaces

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Swift host implements this exported protocol. No WebView or global credential bridge exists. */
public interface IosSystemSurfacesDelegate {
    public fun synchronize(payload: String): String
    public fun pollAction(): String?
    public fun appGroupIdentifier(): String
}

public class IosPlatformSystemSurfaces(private val delegate: IosSystemSurfacesDelegate) : PlatformSystemSurfaces {
    override val supported: Boolean = true
    override suspend fun synchronize(payload: String): String = withContext(Dispatchers.Main.immediate) {
        // CoreLocation changes and the accompanying runtime receipt must run in order.
        delegate.synchronize(payload)
    }
    override fun pollAction(): String? = delegate.pollAction()
}
