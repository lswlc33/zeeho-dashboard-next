package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.json.JSONObject

/**
 * 签到月历：资料页与「签到」弹窗共用同一份。
 *
 * 原版签到明细就是一个弹层里的月历 + 图例，没有独立页面；这里把绘制与拼日逻辑
 * 抽出来，避免两处各写一份导致配色/顺序走偏。
 */

@Composable
internal fun SigninCalendar(days: List<Triple<String, String, Int?>>) {
    // 外边距统一 12dp（与签到面板里其它卡片一致），避免日历卡被缩窄、两边留空。
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            days.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    week.forEach { (_, day, state) ->
                        // 五态口径照原版 signDayClass：
                        // 2 未签到（灰）/ 3 已签到（绿）/ 4 可补签（蓝）/ 0、1 已签有盲盒（金）/ 其余未知（浅灰）。
                        val tone = when (state) {
                            2 -> COUITheme.colorScheme.container8
                            3 -> Color(0xFF3EAE6B)
                            4 -> Color(0xFF4A9EFF)
                            0, 1 -> Color(0xFFE8C25A)
                            else -> COUITheme.colorScheme.container8.copy(alpha = 0.5f)
                        }
                        Box(
                            modifier = Modifier.weight(1f).height(34.dp)
                                .clip(RoundedCornerShape(8.dp)).background(tone),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(day, style = COUITheme.textStyles.bodyS,
                                color = if (state == 2 || state == null) COUITheme.colorScheme.labelSecondary
                                else COUITheme.colorScheme.onPrimary)
                        }
                    }
                    repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Text(
                text = stringResource(R.string.cp_signin_hint),
                style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary,
            )
        }
    }
}

/**
 * 把签到明细摊成月历格：`beforeSignDetailVos` + `nowSignDetailVos` + `afterSignDetailVos`。
 *
 * 返回 (完整日期, 两位日号, signStatue)；`signStatue` 缺失时返回 null（画成未知态）。
 * 原版同样把三段拼起来补齐月首月末。
 */
internal fun signinCalendarDays(root: JSONObject?): List<Triple<String, String, Int?>> {
    val data = root ?: return emptyList()
    fun collect(key: String): List<Triple<String, String, Int?>> {
        val array = data.optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val row = array.optJSONObject(index) ?: return@mapNotNull null
            val date = row.optString("createDate").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val raw = row.opt("signStatue")
            val statue = (raw as? Number)?.toInt()
            Triple(date, date.takeLast(2), statue)
        }
    }
    return collect("beforeSignDetailVos") + collect("nowSignDetailVos") + collect("afterSignDetailVos")
}
