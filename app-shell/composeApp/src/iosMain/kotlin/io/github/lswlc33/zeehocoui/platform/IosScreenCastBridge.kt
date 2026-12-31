@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import platform.UIKit.UIView

/** Host-side seam for the system ReplayKit picker and its Broadcast Upload extension. */
public open class IosScreenCastDelegate {
    public open val pickerView: UIView get() = UIView()
    public open val previewView: UIView get() = UIView()
    public open val targetAvailable: Boolean get() = false
    public open fun start(): Boolean = false
    public open fun stop(): Boolean = false
    public open fun status(): Int = 0
    public open fun hasPreviewFrame(): Boolean = false
    public open fun outputState(): Int = 0
}
