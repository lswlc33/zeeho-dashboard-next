package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiMaterialSymbols
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.VolumeUp
import io.github.suqi8.coui.kmp.squircle.isSquircleEnabled
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.theme.COUITheme

// Extracted from the Android settings renderer; both platforms use these same bodies.
/** 「测试」标签标记：CarLife / 投屏 / 壁纸 / 固件更新仍在验证阶段。 */
internal val vehicleEntryBetaIds = setOf("action-carlife", "action-cast", "action-wallpaper", "action-firmware")

/**
 * 带「测试」标签的入口行。
 * 标签必须紧跟标题文字（用户 2026-12-03 要求），而 ArrowPreference 的 title 只接受字符串、
 * 没有标题槽，标签只能落到行尾，还会把箭头挤成另一套对齐。这里改用 BasicComponent 的
 * 自定义内容重载：行高、内边距、涟漪、箭头位置都由 COUI 负责，只有左侧内容换成
 * 「标题 + 标签」的行。
 */
@Composable
fun VehicleBetaEntry(
    title: String,
    summary: String?,
    enabled: Boolean,
    text: (Int, List<Any>) -> String,
    onClick: () -> Unit,
    infoHint: String? = null,
) {
    BasicComponent(
        content = {
            // COUI 把自定义内容放在行高固定、顶部对齐的区域里，不撑满就会在标题下方留出空行。
            Column(modifier = Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = COUITheme.textStyles.bodyL, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(6.dp))
                    VehicleEntryBetaTag(text)
                    if (infoHint != null) {
                        Spacer(Modifier.width(6.dp))
                        io.github.lswlc33.zeehocoui.ui.CouiInfoTooltip(title, infoHint)
                    }
                }
                // 中文 values 里投屏/壁纸/固件更新的提示串是空字符串，空串也会占一行高，
                // 必须按空白判定，否则这几行会比其它入口高出半个行距。
                if (!summary.isNullOrBlank()) {
                    Text(summary, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        },
        endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp)) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun VehicleEntryBetaTag(text: (Int, List<Any>) -> String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(COUITheme.colorScheme.primary.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text(VehicleSettingsText.cvs_entry_beta, emptyList()),
            style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

/** 附加入口只在这里选展示摘要；目的地与排序来自 Catalog。 */
internal fun vehicleEntryHint(id: String): Int? = when (id) {
    "inductive-unlock" -> VehicleSettingsText.cvs_list_inductive_hint
    "action-cast" -> VehicleSettingsText.cvs_list_cast_hint
    "action-wallpaper" -> VehicleSettingsText.cvs_list_wallpaper_hint
    "action-firmware" -> VehicleSettingsText.cvs_list_firmware_hint
    "action-audio" -> VehicleSettingsText.cv_tool_audio_hint
    "local-external-device" -> VehicleSettingsText.cvs_list_external_hint
    // CarLife 原先把桌面小组件的提示串串到自己行上，用户要求这一行不带描述。
    else -> null
}

/** 每个分组对应的图标（原版 group-head .gi 里那组线性图标）。 */
// 组图标 2026-11-28 按车主指定换 Material Symbols（车主列了九组；音效/快捷方式/行车记录仪保持 COUI 图标）。
fun vehicleSettingsGroupIcon(group: VehicleGroup) = when (group) {
    VehicleGroup.Key -> CouiMaterialSymbols.Key
    VehicleGroup.Ride -> CouiMaterialSymbols.CarGear
    VehicleGroup.Assist -> CouiMaterialSymbols.AssistantNavigation
    VehicleGroup.Safety -> CouiMaterialSymbols.ShieldLock
    VehicleGroup.Sensor -> CouiMaterialSymbols.Accessible
    VehicleGroup.Meter -> CouiMaterialSymbols.Speed4Progress
    VehicleGroup.Sound -> COUIIcons.VolumeUp
    VehicleGroup.Light -> CouiMaterialSymbols.Lightstrip
    VehicleGroup.Shortcut -> COUIIcons.Settings
    VehicleGroup.Battery -> CouiMaterialSymbols.EvStation
    VehicleGroup.Smart -> CouiMaterialSymbols.TireRepair
    VehicleGroup.Recorder -> COUIIcons.Settings
}

/**
 * 原版设置页的折叠分组卡（.group-card + .group-head）。
 *
 * COUI 的 ExpandableGroupHeader 只有标题和箭头、没有图标块与数字徽标，所以按原版 CSS 自绘：
 * 56dp 高、18dp 圆角、水平 14dp / 垂直 12dp、元素间距 10dp；图标块 32×32 圆角 10、
 * 底色是 primary 9% 混合（展开时换成 primaryContainer）；数字是透明底的 11sp tabular；
 * 箭头在展开时旋转 180°（原版 `.group-head.open .gv`）。
 */
@Composable
fun VehicleSettingsGroupHeader(
    title: String,
    count: Int?,
    expanded: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    // 点击高亮（ripple）必须跟着**卡片本来的形状**裁切。卡片开了 COUI 平滑圆角（超椭圆），
    // 只用 RoundedCornerShape 裁，圆角处仍会露出一圈方角高亮；开了 squircle 就用同一套
    // squircleClip（与 Card 的 squircleSurface 同 radius / 同 weight），形状完全对齐。
    // 注意：展开时头部不是卡片底边，底部圆角裁不裁都看不见，所以这里统一四角。
    val clipModifier = if (isSquircleEnabled()) Modifier.squircleClip(18.dp, COUIRoundCorner.Normal.Weight)
        else Modifier.clip(RoundedCornerShape(18.dp))
    // 只画头部行，卡片由调用方开——这样展开时头部与内容在同一张卡里，视觉上连成一块。
    Row(
        modifier = modifier.fillMaxWidth().height(56.dp)
            .then(clipModifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primary.copy(alpha = if (expanded) 0.18f else 0.09f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = colors.primary)
        }
        Text(title, modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyL,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        if (count != null) Text(count.toString(), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
        Icon(COUIIcons.ExpandMore, null, Modifier.size(18.dp).rotate(if (expanded) 180f else 0f),
            tint = colors.labelSecondary)
    }
}

