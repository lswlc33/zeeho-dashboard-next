package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.TextStyles

/**
 * MiSans 字体接入：零 APK 体积，运行时按系统字体名解析。
 *
 * 背景：旧网页用 CDN 的 MiSans（`misans@4.1.0` 的 Medium/Bold 两个 CSS 分片），新 COUI 前端是
 * 系统默认字体。MiSans 的官方许可（hyperos.mi.com/font）明确禁止单独分发字体软件或其副本、
 * 禁止对字体二次开发，所以**不能**把 ttf 塞进 APK——既不合规，也会把 APK 从 3.5MB 涨到 10MB+。
 *
 * 做法：Android 的 `Typeface.create(name, style)` 能按名字取系统已装字体，Compose 的
 * `Font(DeviceFontFamilyName("名字"))` 把它包装成 [FontFamily]。命中就用系统里的 MiSans；
 * 没命中时这个 Font 的加载策略是 `OptionalLocal`，`resolve` 返回 null，Compose 依次尝试列表里
 * 下一个 Font，全都失败则自动回退到平台默认字体（见 ui-text 的
 * `FontListFontFamilyTypefaceAdapter.firstImmediatelyAvailable` 末尾「fall back to platform
 * font」），既不抛异常也不触发文本重排。
 *
 * 为什么不用 `Typeface.create("misans", ...)` + `FontFamily(typeface)`：
 * `Typeface.create` 对未知名字返回 `Typeface.DEFAULT` 而不是 null，无法判断是否真的命中；
 * 而 `FontFamily(typeface)` 是 `Blocking` 策略，会把「系统默认」静默当成「MiSans」并终止回退链。
 * 用 `Font(DeviceFontFamilyName)` 才能拿到「存在即用、不存在跳过」的语义。
 *
 * 系统字体名来自实测的 HyperOS `/system/etc/fonts.xml`（家族名 -> MiSansVF_Overlay.ttf）：
 * - `mipro` —— 400 映射 wght 330、700 映射 wght 380，HyperOS 界面实际在用的 MiSans 族
 * - `miui`  —— 同样的映射（老叫法）
 * - `misans` —— 部分 MIUI/HyperOS 版本才有，放在最后按需尝试
 * 顺序即优先级。AOSP 或其它 ROM 上这三个名字都不存在，结果就是纯系统默认字体，
 * 与接入前完全一致（无风险降级）。
 *
 * 设备实测（2026-11-25，`dumpsys font` + `/system/etc/fonts.xml`）：
 * 某些非 HyperOS 的 Redmi 机型系统里没有 `mipro`/`miui`/`misans`，`dumpsys font` 的
 * Named Family 只有 11 个（sans-serif/serif/... all Roboto），此时本类返回的 family 会全部
 * 落到平台默认字体，不会报错。
 */
internal object CouiFonts {

    /**
     * 按优先级尝试的系统字体族名，全部缺失时由 Compose 回退到平台默认字体。
     * 顺序有意义：`mipro` 是 HyperOS 当前主用名，`miui` 兼容老版本。
     */
    private val systemFamilyNames = arrayOf("mipro", "miui", "misans")

    /**
     * 每个族名登记的 [FontWeight]。COUI 的 `textStyles` 只用 Medium(500) 与 SemiBold(600)，
     * 加上 Normal(400)/Bold(700) 兜住其它调用点。命中的都是同一个可变字体 MiSansVF，
     * 实重由系统按 wght 轴渲染，不会产生假粗体。
     */
    private val weights = arrayOf(
        FontWeight.Normal,
        FontWeight.Medium,
        FontWeight.SemiBold,
        FontWeight.Bold,
    )

    /**
     * MiSans 的 [FontFamily]，懒加载单例。
     *
     * 构造只创建 Font 描述符，真正查系统字体是在首次排版解析时（`OptionalLocal` 的
     * `loadBlocking`），所以这里不持有 Context、不会泄漏，也不在主线程做重活。
     */
    private val misansFamily: FontFamily by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val fonts = buildList {
            for (name in systemFamilyNames) {
                val deviceName = DeviceFontFamilyName(name)
                for (weight in weights) {
                    add(Font(familyName = deviceName, weight = weight, style = FontStyle.Normal))
                }
            }
        }
        FontFamily(fonts)
    }

    /**
     * 全局字体族：优先系统 MiSans，缺失时自动回退平台默认字体。
     */
    fun family(): FontFamily = misansFamily

    /**
     * 把 MiSans 灌进 COUI 的整套文字样式，供 `COUITheme(textStyles = ...)` 使用。
     *
     * 为什么必须走 `textStyles` 而不是 `LocalTextStyle`：COUI 的 `Text`（含 MarqueeText 等）
     * 读取的是 COUI 私有的 `LocalTextStyles`，并在每个重载里 `merge` 一份 bodyXL 样式，
     * androidx 的 `LocalTextStyle` 完全不参与。`COUITheme` 内部会
     * `LocalTextStyles provides <传入的 TextStyles>`，所以只有从这个入口灌才覆盖全部页面，
     * 包括那些显式传 `style = COUITheme.textStyles.bodyS` 的调用点。
     *
     * 实现：先取当前生效的 [TextStyles]（保留字号/行高/字重），再把每个槽位的 [TextStyle]
     * 单独 `copy(fontFamily = ...)`。COUI 的 `TextStyles.copy(...)` 只接受 20 个整条 TextStyle，
     * 没有独立的 fontFamily 参数，所以只能逐槽位派生——这样字号/行高/字重全部原样保留。
     *
     * 用法（主代理接线，只需一处）：`COUITheme(controller = controller, textStyles = CouiFonts.textStyles())`。
     * 注意 COUI 源码里 `COUITheme` 会 `updateTextStylesFrom(传入, 当前)`，所以传入值只作覆盖源。
     */
    @Composable
    fun textStyles(): TextStyles {
        val base = COUITheme.textStyles
        return remember(base, misansFamily) {
            base.copy(
                displayL = base.displayL.withFamily(),
                display = base.display.withFamily(),
                displayM = base.displayM.withFamily(),
                displayS = base.displayS.withFamily(),
                displayXS = base.displayXS.withFamily(),
                headlineL = base.headlineL.withFamily(),
                headlineM = base.headlineM.withFamily(),
                headlineS = base.headlineS.withFamily(),
                headlineXS = base.headlineXS.withFamily(),
                bodyXL = base.bodyXL.withFamily(),
                bodyL = base.bodyL.withFamily(),
                bodyM = base.bodyM.withFamily(),
                bodyS = base.bodyS.withFamily(),
                bodyXS = base.bodyXS.withFamily(),
                buttonL = base.buttonL.withFamily(),
                buttonM = base.buttonM.withFamily(),
                buttonS = base.buttonS.withFamily(),
                description = base.description.withFamily(),
                caption = base.caption.withFamily(),
                tag = base.tag.withFamily(),
            )
        }
    }

    /** 给单个 [TextStyle] 换字体，供个别不想走全局样式的调用点使用。 */
    fun on(style: TextStyle): TextStyle = style.withFamily()

    private fun TextStyle.withFamily(): TextStyle = copy(fontFamily = misansFamily)
}
