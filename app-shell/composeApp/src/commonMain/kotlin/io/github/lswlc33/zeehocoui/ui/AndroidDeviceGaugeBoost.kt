package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private val sustainedRayDirections = List(64) { i ->
    val angle = (i.toDouble() / 64.0) * 2.0 * PI + (i % 3) * 0.02
    Offset(cos(angle).toFloat(), sin(angle).toFloat())
}
private val warpRayDirections = List(84) { i ->
    val angle = (i.toDouble() / 84.0) * 2.0 * PI + (i % 5) * 0.015
    Offset(cos(angle).toFloat(), sin(angle).toFloat())
}

// Slant the complete reading, not the glyphs inside COUI’s fixed-width rolling cells.
private val nitroReadoutSlant = Modifier.drawWithCache {
    val slope = 0.22f
    val shear = Matrix()
    shear[1, 0] = -slope
    shear[3, 0] = size.height * slope / 2f
    onDrawWithContent {
        withTransform({ transform(shear) }) { this@onDrawWithContent.drawContent() }
    }
}

internal data class BoostHudMetrics(
    val currentA: Double?,
    val maxOutputCurrentA: Int,
    val voltageV: Double?,
    val powerW: Double? = null,
    val speedKph: Double? = null,
    val isGps: Boolean = false,
    val socText: String = "",
)

/**
 * 100% opaque fullscreen EV Boost racing takeover HUD.
 * - Reads real hardware display corner radius (Android 12+ WindowInsets.getRoundedCorner)
 * - Completely replaces the normal dashboard cards (no bleed-through)
 * - Renders dedicated high-contrast racing HUD (huge italic glowing speed, power kW bar, auxiliary metrics)
 * - Three distinct visual styles:
 *   1. "warp"      : Hyper Warp Burst (Xiaomi SU7 / Zeekr FR style — 84 exponential warp rays, rotating tri-layer plasma rounded bezel, sonic shockwave)
 *   2. "aurora"    : Cyber Aurora Wave (Taycan / NIO style — deep midnight canvas, liquid aurora bezel glow, 3 white-core expanding shockwave rings)
 *   3. "sustained" : Molten Racing Sustain (initial white-hot launch blast + sustained pulsing magma bezel & rising ember sparks while above threshold)
 */
@Composable
internal fun DeviceGaugeBoostOverlay(
    style: String,
    metrics: BoostHudMetrics,
    onPreviewFinished: (() -> Unit)? = null,
) {
    val preview = onPreviewFinished != null
    val cornerRadiusPx = rememberScreenCornerRadiusPx()
    val progress = remember(style) { Animatable(0f) }
    val previewAlpha = remember(style) { Animatable(1f) }
    val infiniteTransition = rememberInfiniteTransition(label = "boost_loop")
    // Twenty turns keep the fractional speeds of all particles seamless at the loop boundary.
    val turns by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 20f,
        animationSpec = infiniteRepeatable(tween(32_000, easing = LinearEasing)),
        label = "boost_bezel_spin",
    )
    val sustainWave by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "boost_sustain_wave",
    )

    // Only the settings preview ends on a timer. Live playback belongs to the current gate.
    LaunchedEffect(style, preview) {
        progress.animateTo(1f, tween(1_300, easing = LinearEasing))
        if (onPreviewFinished == null) return@LaunchedEffect
        kotlinx.coroutines.delay(1_900L)
        previewAlpha.animateTo(0f, tween(200))
        onPreviewFinished()
    }

    val p = progress.value
    val masterAlpha = (p / 0.08f).coerceAtMost(1f) * previewAlpha.value
    val burstIntensity = when {
        p < 0.12f -> p / 0.12f
        style == "sustained" -> (1f - p) / 0.88f
        else -> 1f
    }
    val launchFlash = if (p < 0.14f) sin((p / 0.14f) * PI).toFloat().coerceIn(0f, 1f) else 0f
    val pulse = 0.72f + 0.28f * sustainWave

    val effectiveSpeedKph = if (preview) {
        42.0 + 52.0 * (1f - (1f - p).pow(2.2f))
    } else metrics.speedKph
    val speedDisplay = effectiveSpeedKph?.roundToInt()?.toString() ?: "--"
    val currentA = metrics.currentA?.let { amps ->
        if (!preview) return@let amps
        val peak = maxOf(amps, metrics.maxOutputCurrentA * 0.95)
        amps + (peak - amps) * p * (0.8 + 0.2 * sustainWave)
    }
    val powerW = if (preview) metrics.voltageV?.let { v -> currentA?.times(v) } else metrics.powerW
    val currentFraction = currentA?.let { (it / metrics.maxOutputCurrentA).coerceIn(0.0, 1.0).toFloat() } ?: 0f
    val powerKwText = powerW?.let { androidDeviceNumber(it / 1000.0, 1, "kW") } ?: "-- kW"

    val bgBaseColor = when (style) {
        "aurora" -> Color(0xFF020714)
        "sustained" -> Color(0xFF0B0202)
        else -> Color(0xFF02040B)
    }
    val accentPrimary = when (style) {
        "aurora" -> Color(0xFF00F0FF)
        "sustained" -> Color(0xFFFF4D2E)
        else -> Color(0xFF00E5FF)
    }
    val accentSecondary = when (style) {
        "aurora" -> Color(0xFF00FFA3)
        "sustained" -> Color(0xFFFFAA00)
        else -> Color(0xFFFF2D55)
    }

    val clickModifier = Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = onPreviewFinished ?: {},
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = masterAlpha }
            .background(bgBaseColor)
            .then(clickModifier),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.46f
            val maxR = hypot(w.toDouble(), h.toDouble()).toFloat() * 0.68f
            val cr = CornerRadius(cornerRadiusPx, cornerRadiusPx)

            // 1. Deep radial core ambient glow behind the speed HUD
            val coreColor = when (style) {
                "aurora" -> Color(0xFF0A3870)
                "sustained" -> Color(0xFF6E1108)
                else -> Color(0xFF1A0F4A)
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = 0.72f * pulse),
                        coreColor.copy(alpha = 0.22f),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = w * 0.78f,
                ),
                radius = w * 0.78f,
                center = Offset(cx, cy),
            )

            // 2. Style-specific full-canvas kinetic motion graphics
            when (style) {
                "aurora" -> {
                    // Liquid aurora diagonal curtains
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFF00FFA3).copy(alpha = 0.22f * pulse),
                                Color(0xFF00B8FF).copy(alpha = 0.14f),
                                Color(0xFF6B38FF).copy(alpha = 0.26f * pulse),
                            ),
                            start = Offset(0f, h * (0.2f + 0.15f * sin(turns * 2.0 * PI).toFloat())),
                            end = Offset(w, h * (0.8f - 0.15f * cos(turns * 2.0 * PI).toFloat())),
                        ),
                    )
                    // 3 high-contrast white-core expanding energy shockwave rings
                    for (ring in 0 until 3) {
                        val rp = ((turns * 0.8f - ring * 0.28f) % 1f).coerceIn(0f, 1f)
                        if (turns * 0.8f >= ring * 0.28f) {
                            val eased = rp.pow(1.45f)
                            val radius = maxR * (0.10f + eased * 0.98f)
                            val rAlpha = (sin(rp * PI).toFloat() * 0.92f).coerceIn(0f, 0.95f)
                            drawCircle(
                                color = Color(0xFF00E5FF).copy(alpha = rAlpha * 0.45f),
                                radius = radius,
                                center = Offset(cx, cy),
                                style = Stroke(width = (18f + eased * 18f).dp.toPx()),
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = rAlpha * 0.85f),
                                radius = radius,
                                center = Offset(cx, cy),
                                style = Stroke(width = (2.5f + eased * 2.5f).dp.toPx()),
                            )
                        }
                    }
                    // Subtle high-speed lateral horizon rails
                    val railAlpha = 0.45f * pulse
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, Color(0xFF00FFA3).copy(alpha = railAlpha), Color.Transparent),
                        ),
                        start = Offset(0f, cy - 118.dp.toPx()),
                        end = Offset(w, cy - 118.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, Color(0xFF00E5FF).copy(alpha = railAlpha), Color.Transparent),
                        ),
                        start = Offset(0f, cy + 128.dp.toPx()),
                        end = Offset(w, cy + 128.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                    )
                }

                "sustained" -> {
                    // Launch blast radial streaks during first 1.3s
                    if (burstIntensity > 0.03f) {
                        val rayCount = 64
                        for (i in 0 until rayCount) {
                            val direction = sustainedRayDirections[i]
                            val phase = ((p * (2.2f + (i % 4) * 0.45f) + i * 0.13f) % 1f)
                            val expPhase = phase.pow(2.0f)
                            val innerR = maxR * (0.14f + expPhase * 0.60f)
                            val len = maxR * (0.10f + expPhase * 0.30f)
                            val outerR = (innerR + len).coerceAtMost(maxR * 1.15f)
                            val cosA = direction.x
                            val sinA = direction.y
                            val startPt = Offset(cx + cosA * innerR, cy + sinA * innerR)
                            val endPt = Offset(cx + cosA * outerR, cy + sinA * outerR)
                            val c = if (i % 2 == 0) Color(0xFFFF5500) else Color(0xFFFFCC33)
                            val a = (burstIntensity * sin(phase * PI).toFloat() * 0.95f).coerceIn(0f, 1f)
                            drawLine(
                                brush = Brush.linearGradient(
                                    listOf(Color.Transparent, c.copy(alpha = a), Color.White.copy(alpha = a * 0.9f)),
                                    start = startPt, end = endPt,
                                ),
                                start = startPt, end = endPt,
                                strokeWidth = (2.0f + expPhase * 4.5f).dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                    // Continuous high-speed rising molten ember streaks along left & right sides
                    val emberCount = 28
                    for (i in 0 until emberCount) {
                        val side = if (i % 2 == 0) 0 else 1
                        val lane = ((i / 2) % 7) / 7f
                        val x = if (side == 0) w * (0.04f + lane * 0.16f) else w * (0.96f - lane * 0.16f)
                        val phase = ((turns * (1.2f + (i % 3) * 0.45f) + i * 0.19f) % 1f)
                        val yEnd = h * (1.05f - phase * 1.15f)
                        val len = (36f + phase * 70f).dp.toPx()
                        val a = (sin(phase * PI).toFloat() * 0.85f * pulse).coerceIn(0f, 0.95f)
                        drawLine(
                            brush = Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = a), Color(0xFFFF5E00).copy(alpha = a), Color.Transparent),
                                startY = yEnd, endY = yEnd + len,
                            ),
                            start = Offset(x, yEnd),
                            end = Offset(x, yEnd + len),
                            strokeWidth = (2.2f + (i % 3) * 1.1f).dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }

                else -> {
                    // Style 1 ("warp"): 84 layered exponential 3D hyperspace streaks with hot white cores
                    val rayCount = 84
                    for (i in 0 until rayCount) {
                        val direction = warpRayDirections[i]
                        val speedMul = 1f + (i % 6) * 0.2f
                        val phase = ((turns * speedMul + i * 0.113f) % 1f)
                        val expPhase = phase.pow(2.15f)
                        val innerR = maxR * (0.14f + expPhase * 0.58f)
                        val streakLen = maxR * (0.09f + expPhase * 0.34f)
                        val outerR = (innerR + streakLen).coerceAtMost(maxR * 1.15f)
                        val cosA = direction.x
                        val sinA = direction.y
                        val startPt = Offset(cx + cosA * innerR, cy + sinA * innerR)
                        val endPt = Offset(cx + cosA * outerR, cy + sinA * outerR)
                        val rayColor = when (i % 4) {
                            0 -> Color(0xFF00F0FF)
                            1 -> Color(0xFFFF2D55)
                            2 -> Color(0xFF9D4EDD)
                            else -> Color(0xFFFF8C00)
                        }
                        val rayAlpha = (burstIntensity * sin(phase * PI).toFloat()).coerceIn(0f, 1f)
                        // Outer colored neon trail
                        drawLine(
                            brush = Brush.linearGradient(
                                colors = listOf(Color.Transparent, rayColor.copy(alpha = rayAlpha * 0.92f), Color.White.copy(alpha = rayAlpha)),
                                start = startPt, end = endPt,
                            ),
                            start = startPt, end = endPt,
                            strokeWidth = (2.0f + expPhase * 5.0f).dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                    // Dual sonic boom rings during launch
                    for (rIdx in 0 until 2) {
                        val rp = ((p * 2.1f - rIdx * 0.35f).coerceIn(0f, 1f))
                        if (rp in 0.01f..0.98f) {
                            val rad = maxR * (0.12f + rp.pow(1.4f) * 1.02f)
                            val a = (sin(rp * PI).toFloat() * 0.85f).coerceIn(0f, 0.9f)
                            drawCircle(
                                color = (if (rIdx == 0) Color(0xFF00F0FF) else Color(0xFFFF2D55)).copy(alpha = a * 0.5f),
                                radius = rad,
                                center = Offset(cx, cy),
                                style = Stroke(width = 14.dp.toPx()),
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = a * 0.85f),
                                radius = rad,
                                center = Offset(cx, cy),
                                style = Stroke(width = 2.5.dp.toPx()),
                            )
                        }
                    }
                }
            }

            // 3. Hardware-rounded tri-layer plasma bezel strictly fixed to physical screen corners
            // (animates gradient direction only — never rotates the rounded rectangle itself).
            val phaseRad = turns * 2.0 * PI
            val gradDx = cos(phaseRad).toFloat() * w * 0.6f
            val gradDy = sin(phaseRad).toFloat() * h * 0.6f
            val bezelColors = when (style) {
                "aurora" -> listOf(Color(0xFF00F0FF), Color(0xFF00FFA3), Color(0xFF2D5BFF), Color(0xFF8A2BE2))
                "sustained" -> listOf(Color(0xFFFF2200), Color(0xFFFF7B00), Color(0xFFFFD000), Color(0xFFFF0044))
                else -> listOf(Color(0xFF00F0FF), Color(0xFF8A2BE2), Color(0xFFFF2D55), Color(0xFFFF9500))
            }
            val flowBrush = Brush.linearGradient(
                colors = bezelColors,
                start = Offset(cx - gradDx, cy - gradDy),
                end = Offset(cx + gradDx, cy + gradDy),
            )
            // Layer A: wide soft atmospheric bleed hugging the hardware corners
            val outerStroke = 32.dp.toPx()
            drawRoundRect(
                brush = flowBrush,
                topLeft = Offset(outerStroke * 0.35f, outerStroke * 0.35f),
                size = Size(w - outerStroke * 0.7f, h - outerStroke * 0.7f),
                cornerRadius = cr,
                alpha = (0.34f * pulse).coerceIn(0f, 0.52f),
                style = Stroke(width = outerStroke),
            )
            // Layer B: crisp saturated mid plasma ring
            val midStroke = 9.dp.toPx()
            drawRoundRect(
                brush = flowBrush,
                topLeft = Offset(midStroke * 0.5f, midStroke * 0.5f),
                size = Size(w - midStroke, h - midStroke),
                cornerRadius = cr,
                alpha = (0.88f * pulse).coerceIn(0f, 1f),
                style = Stroke(width = midStroke),
            )
            // Layer C: razor-sharp white-hot core rim
            val coreStroke = 2.dp.toPx()
            drawRoundRect(
                color = Color.White.copy(alpha = (0.82f * pulse).coerceIn(0f, 0.92f)),
                topLeft = Offset(coreStroke * 0.5f, coreStroke * 0.5f),
                size = Size(w - coreStroke, h - coreStroke),
                cornerRadius = cr,
                style = Stroke(width = coreStroke),
            )

            // 4. Initial launch flash (horizontal white-core anamorphic flare)
            if (launchFlash > 0.01f) {
                val flareH = 44.dp.toPx() * (0.4f + launchFlash * 0.6f)
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color.Transparent,
                            accentPrimary.copy(alpha = 0.8f * launchFlash),
                            Color.White.copy(alpha = 0.98f * launchFlash),
                            accentSecondary.copy(alpha = 0.8f * launchFlash),
                            Color.Transparent,
                        ),
                    ),
                    topLeft = Offset(0f, cy - flareH / 2f),
                    size = Size(w, flareH),
                )
            }
        }

        // 5. Dedicated Fullscreen Racing HUD (replaces underlying cards completely)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(40.dp, 40.dp, 40.dp, 40.dp))),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Nitro badge
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(Res.string.device_parity_cgs_nitro_category),
                    style = COUITheme.textStyles.headlineL.copy(
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Black,
                        fontStyle = FontStyle.Italic,
                        letterSpacing = 6.sp,
                        shadow = Shadow(color = accentPrimary.copy(alpha = 0.9f), blurRadius = 28f),
                    ),
                    color = Color.White,
                )
                Box(
                    Modifier
                        .width(124.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, accentPrimary, accentSecondary, Color.Transparent))),
                )
            }

            // Center giant glowing speed + live power output
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RollingMetric(
                    text = speedDisplay,
                    rollOnesDigit = false,
                    modifier = nitroReadoutSlant,
                    style = COUITheme.textStyles.headlineL.copy(
                        fontSize = 116.sp,
                        lineHeight = 116.sp,
                        fontWeight = FontWeight.Black,
                        fontStyle = FontStyle.Normal,
                        shadow = Shadow(color = accentPrimary.copy(alpha = 0.85f), blurRadius = 36f),
                    ),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.device_parity_cg_speed_unit),
                        style = COUITheme.textStyles.bodyL.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            fontStyle = FontStyle.Italic,
                            letterSpacing = 2.sp,
                        ),
                        color = Color.White.copy(alpha = 0.78f),
                    )
                    if (metrics.isGps) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(accentPrimary.copy(alpha = 0.25f))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "GPS",
                                style = COUITheme.textStyles.bodyXS.copy(fontWeight = FontWeight.Bold),
                                color = accentPrimary,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(28.dp))

                // Live power readout + full-width energy bar
                RollingMetric(
                    text = powerKwText,
                    modifier = nitroReadoutSlant,
                    rollOnesDigit = false,
                    style = COUITheme.textStyles.headlineM.copy(
                        fontSize = 30.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontStyle = FontStyle.Normal,
                        shadow = Shadow(color = accentSecondary.copy(alpha = 0.85f), blurRadius = 20f),
                    ),
                    color = accentSecondary,
                )
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier
                        .fillMaxWidth(0.84f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.White.copy(alpha = 0.14f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(currentFraction)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Brush.horizontalGradient(listOf(accentPrimary, accentSecondary, Color.White))),
                    )
                }
            }

            // Bottom auxiliary racing telemetry strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .padding(horizontal = 6.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BoostHudStat(
                    label = stringResource(Res.string.device_parity_cg_soc),
                    value = if (preview) "92 %" else metrics.socText,
                    rollOnesDigit = true,
                )
                BoostHudStat(
                    label = stringResource(Res.string.device_parity_cg_voltage),
                    value = androidDeviceNumber(metrics.voltageV, 1, "V"),
                )
                BoostHudStat(
                    label = stringResource(Res.string.device_parity_cg_current_calculated),
                    value = androidDeviceNumber(currentA, 1, "A"),
                )
            }
        }
    }
}

@Composable
private fun RowScope.BoostHudStat(label: String, value: String, rollOnesDigit: Boolean = false) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = COUITheme.textStyles.bodyXS,
            color = Color.White.copy(alpha = 0.58f),
        )
        RollingMetric(
            text = value,
            rollOnesDigit = rollOnesDigit,
            modifier = nitroReadoutSlant,
            style = COUITheme.textStyles.bodyL.copy(
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontStyle = FontStyle.Normal,
            ),
            color = Color.White,
        )
    }
}
