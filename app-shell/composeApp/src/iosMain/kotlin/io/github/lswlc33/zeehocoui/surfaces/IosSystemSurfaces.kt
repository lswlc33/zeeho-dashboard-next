package io.github.lswlc33.zeehocoui.surfaces

/** Swift host implements this exported protocol. No WebView or global credential bridge exists. */
public interface IosSystemSurfacesDelegate {
    public fun synchronize(payload: String): String
    public fun pollAction(): String?
}

public class IosPlatformSystemSurfaces(private val delegate: IosSystemSurfacesDelegate) : PlatformSystemSurfaces {
    override val supported: Boolean = true
    override suspend fun synchronize(payload: String): String = delegate.synchronize(payload)
    override fun pollAction(): String? = delegate.pollAction()
}
