// COUI 2.1.0 的 popup registry 是 internal；将兼容代码限制在本文件，升级库时单独复核。
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import io.github.suqi8.coui.kmp.utils.COUIPopupUtils
import io.github.suqi8.coui.kmp.utils.LocalDialogStates
import io.github.suqi8.coui.kmp.utils.LocalRootDialogStates

/**
 * 保留根 Scaffold 的模态层级，同时给每个封装独立的登记所有权。
 *
 * COUI 2.1.0 的 DialogLayout.onDispose 仅置 showState=false，删除依赖根 host 的
 * AnimatedVisibility 内容退出；页面跳转会取消原面板的动画协程，不能再依赖那条删除路径。
 * 直接改为页面 host 又会让首页悬浮底栏盖在模态层上，因此在原 registry 前加一层转发，
 * 正常关闭仍走库动画；调用点被移除则立即移除它实际添加的项，不能清空其他页面的弹层。
 */
@Composable
internal fun CouiOverlayLifetime(content: @Composable () -> Unit) {
    val rootStates = LocalRootDialogStates.current ?: LocalDialogStates.current
    val ownedStates = remember(rootStates) { CouiOwnedDialogStates(rootStates) }
    DisposableEffect(ownedStates) {
        onDispose { ownedStates.release() }
    }
    CompositionLocalProvider(LocalRootDialogStates provides ownedStates, content = content)
}

/** 根 host 仍读取原列表；本转发列表只记录经本组件新增的对象引用。 */
internal class CouiOwnedDialogStates(
    private val rootStates: MutableList<COUIPopupUtils.DialogState>,
) : AbstractMutableList<COUIPopupUtils.DialogState>() {
    private val owned = mutableSetOf<COUIPopupUtils.DialogState>()

    override val size: Int get() = rootStates.size

    override fun get(index: Int): COUIPopupUtils.DialogState = rootStates[index]

    override fun add(index: Int, element: COUIPopupUtils.DialogState) {
        rootStates.add(index, element)
        owned.add(element)
    }

    override fun set(index: Int, element: COUIPopupUtils.DialogState): COUIPopupUtils.DialogState {
        val previous = rootStates.set(index, element)
        owned.remove(previous)
        owned.add(element)
        return previous
    }

    override fun removeAt(index: Int): COUIPopupUtils.DialogState = rootStates.removeAt(index).also {
        owned.remove(it)
    }

    fun release() {
        // 库可能先触发 DialogLayout.onDispose，也可能后触发；两种顺序都必须幂等。
        owned.forEach { it.showState.value = false }
        rootStates.removeAll { it in owned }
        owned.clear()
    }
}
