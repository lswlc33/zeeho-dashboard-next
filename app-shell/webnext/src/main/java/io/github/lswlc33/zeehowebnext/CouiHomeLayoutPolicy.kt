package io.github.lswlc33.zeehowebnext

internal object CouiHomeLayoutPolicy {
    data class Hero(val readoutHeight: Float, val artHeight: Float, val tireReserve: Float) {
        val stageHeight get() = artHeight + tireReserve
    }

    private fun scale(fontScale: Float) = fontScale.takeIf { it.isFinite() }?.coerceIn(1f, 2f) ?: 1f

    fun hero(hasTireReadings: Boolean, fontScale: Float): Hero {
        val scale = scale(fontScale)
        // 胎压只增加底部空间，不重排读数或车图。车轮落在气泡上缘附近。
        return Hero(108f + (scale - 1f) * 77f, 132f + (scale - 1f) * 90f,
            if (hasTireReadings) 22f * scale else 0f)
    }

    fun heroArtWidthFraction(contentWidth: Float, fontScale: Float): Float {
        // 只在有足够横向空间时放大；窄屏或大字体仍给两侧读数让位。
        val effectiveWidth = contentWidth / scale(fontScale)
        return when {
            effectiveWidth >= 300f -> 0.64f
            effectiveWidth >= 260f -> 0.56f
            else -> 0.46f
        }
    }

    fun duoHeight(cardWidth: Float, fontScale: Float): Float =
        cardWidth * (1.04f + (scale(fontScale) - 1f) * 0.12f)

    enum class BatteryTone { Unknown, Charging, Normal, Low, Critical }

    fun batteryTone(soc: Double?, charging: Boolean): BatteryTone = when {
        soc == null || soc !in 0.0..100.0 -> BatteryTone.Unknown
        charging -> BatteryTone.Charging
        soc >= 30.0 -> BatteryTone.Normal
        soc >= 20.0 -> BatteryTone.Low
        else -> BatteryTone.Critical
    }

    fun showBatteryInfo(demo: Boolean, hasLocalSessions: Boolean, charging: Boolean): Boolean =
        !demo && (hasLocalSessions || charging)
}
