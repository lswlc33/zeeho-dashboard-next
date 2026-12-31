package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import io.github.suqi8.coui.kmp.theme.Colors
import io.github.suqi8.coui.kmp.theme.platformDynamicColors

/**
 * 系统动态色板（Monet）的进程级缓存。
 *
 * ## 为什么要缓存
 *
 * COUI 自己的 Monet 模式（`ColorSchemeMode.MonetSystem/MonetLight/MonetDark`）在没有 keyColor 时，
 * `ThemeController.currentColors()` **每次重组**都会走 `platformDynamicColors()`：读 Settings.Secure
 * （跨进程查询）、解析 JSON、再用 materialkolor 重建整套色板，并且每帧打一条日志。
 * 这就是选中 Monet 后整页明显卡顿的根因。
 *
 * 这里改为：**系统色板只算一次**，然后把结果作为 `lightColors`/`darkColors` 交给
 * `ThemeController`（见 [rememberCouiThemeController]）：色值与库内 Monet 完全一致
 * （同一个 `platformDynamicColors`），但不再每帧重算。
 *
 * ## 何时失效
 *
 * 系统色板只随壁纸/系统主题色变化而变，App 内没有可靠信号能观测它；
 * 因此由宿主在 Activity 回到前台时清一次缓存，下次组合重新读取。
 */
internal class CouiSystemPalette(val light: Colors, val dark: Colors) {
    /** 按当前明暗取系统主色：主题色缩略图用它显示「当前系统颜色」。 */
    fun primary(dark: Boolean): Color = if (dark) this.dark.primary else this.light.primary
}

/**
 * 缓存本体：进程内一份。
 *
 * [revision] 是 Compose 状态：失效时递增，读方自动重组并重新读取系统色板。
 * 色板实例本身放在普通字段里——组合期只写普通字段，避免组合期写状态引起的额外重组。
 */
internal object CouiSystemPaletteStore {
    /** 失效计数：壁纸/系统主题色变化后 +1，读方据此重组。 */
    var revision by mutableIntStateOf(0)
        private set

    private var cached: CouiSystemPalette? = null
    private var cachedRevision: Int = -1

    /** 当前可用色板；[revision] 变化后旧缓存作废。 */
    fun cached(revision: Int): CouiSystemPalette? = if (cachedRevision == revision) cached else null

    /** 记录本次算出的色板。 */
    fun store(revision: Int, palette: CouiSystemPalette) {
        cached = palette
        cachedRevision = revision
    }

    /** 令缓存失效（下次组合重新读取系统色板）。 */
    fun invalidate() {
        cached = null
        cachedRevision = -1
        revision++
    }
}

/**
 * 取（必要时构建并缓存）系统动态色板。
 *
 * 调用点必须在组合期（它内部读 LocalContext），但结果只算一次，之后只是返回缓存实例。
 */
@Composable
internal fun rememberCouiSystemPalette(): CouiSystemPalette {
    val revision = CouiSystemPaletteStore.revision
    CouiSystemPaletteStore.cached(revision)?.let { return it }
    val fresh = CouiSystemPalette(
        light = platformDynamicColors(dark = false),
        dark = platformDynamicColors(dark = true),
    )
    CouiSystemPaletteStore.store(revision, fresh)
    return fresh
}
