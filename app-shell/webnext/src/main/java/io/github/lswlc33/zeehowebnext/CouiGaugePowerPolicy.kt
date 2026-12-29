package io.github.lswlc33.zeehowebnext

/** Persisted gauge options. Invalid saved formulas deliberately remain invalid, never fall back. */
data class GaugePreferences(
    val powerFormula: String = CouiGaugePowerPolicy.DEFAULT_POWER_FORMULA,
    val useGpsAbove45: Boolean = false,
    val gpsMode: String = CouiGaugePowerPolicy.GPS_MODE_OFF,
    val maxOutputCurrentA: Int = CouiGaugePowerPolicy.DEFAULT_MAX_OUTPUT_CURRENT_A,
    val maxRegenCurrentA: Int = CouiGaugePowerPolicy.DEFAULT_MAX_REGEN_CURRENT_A,
    val boostStyle: String = CouiGaugePowerPolicy.BOOST_STYLE_SUSTAINED,
    val nitroTimerEnabled: Boolean = false,
    val nitroCooldownSeconds: Int = CouiGaugePowerPolicy.DEFAULT_NITRO_COOLDOWN_SECONDS,
    val boostThresholdA: Int = CouiGaugePowerPolicy.DEFAULT_BOOST_THRESHOLD_A,
)

/** Pure, bounded arithmetic; no interpreter, script engine, names, functions or side effects. */
object CouiGaugePowerPolicy {
    const val DEFAULT_POWER_FORMULA = "(x - 1500)*20"
    const val DEFAULT_MAX_OUTPUT_CURRENT_A = 80
    const val DEFAULT_MAX_REGEN_CURRENT_A = 15
    const val DEFAULT_BOOST_THRESHOLD_A = 65
    const val DEFAULT_NITRO_COOLDOWN_SECONDS = 20
    val NITRO_COOLDOWN_RANGE_SECONDS = 1..120
    val CURRENT_RANGE_A = 1..500
    const val PREFERENCES_NAME = "coui-gauge"
    const val KEY_POWER_FORMULA = "power_formula"
    const val KEY_MAX_OUTPUT_CURRENT_A = "max_output_current_a"
    const val KEY_MAX_REGEN_CURRENT_A = "max_regen_current_a"
    const val KEY_BOOST_STYLE = "boost_style"
    const val KEY_BOOST_THRESHOLD_A = "boost_threshold_a"
    const val KEY_NITRO_TIMER_ENABLED = "nitro_timer_enabled"
    const val KEY_NITRO_COOLDOWN_SECONDS = "nitro_cooldown_seconds"
    const val KEY_GPS_ABOVE_45 = "gps_above_45"
    const val KEY_GPS_MODE = "gps_speed_mode"
    const val GPS_MODE_OFF = "off"
    const val GPS_MODE_ABOVE_45 = "above_45"
    const val GPS_MODE_ALWAYS = "always"
    const val BOOST_STYLE_WARP = "warp"
    const val BOOST_STYLE_AURORA = "aurora"
    const val BOOST_STYLE_SUSTAINED = "sustained"
    const val BOOST_STYLE_OFF = "off"

    fun normalizeBoostStyle(raw: String?): String = when (raw) {
        BOOST_STYLE_WARP, BOOST_STYLE_AURORA, BOOST_STYLE_SUSTAINED, BOOST_STYLE_OFF -> raw
        else -> BOOST_STYLE_SUSTAINED
    }

    fun normalizeGpsMode(raw: String?): String = when (raw) {
        GPS_MODE_ABOVE_45, GPS_MODE_ALWAYS -> raw
        else -> GPS_MODE_OFF
    }
    const val MAX_FORMULA_LENGTH = 256
    private const val MAX_NESTING = 32

    /** Syntax validation is separate from evaluation: a valid expression may be undefined at x. */
    fun isValidFormula(formula: String): Boolean = parse(formula) != null

    /** x is the original raw power value, before any protocol-specific offset is removed. */
    fun evaluate(formula: String, x: Double): Double? {
        if (!x.isFinite()) return null
        return parse(formula)?.value(x)
    }

    /** Unknown, non-finite or non-positive voltage cannot yield a usable current reading. */
    fun currentAmps(powerW: Double?, voltageV: Double?): Double? {
        if (powerW == null || !powerW.isFinite() || voltageV == null || !voltageV.isFinite() || voltageV <= 0.0) return null
        return (powerW / voltageV).takeIf { it.isFinite() }
    }

    private fun parse(formula: String): Expression? {
        if (formula.isBlank() || formula.length > MAX_FORMULA_LENGTH) return null
        return try { Parser(formula).parse() } catch (_: InvalidFormula) { null }
    }

    private class InvalidFormula : RuntimeException()

    private sealed interface Expression {
        fun value(x: Double): Double?
    }

    private data class Number(val number: Double) : Expression {
        override fun value(x: Double): Double = number
    }

    private data object Variable : Expression {
        override fun value(x: Double): Double = x
    }

    private data class Unary(val operator: Char, val operand: Expression) : Expression {
        override fun value(x: Double): Double? {
            val value = operand.value(x) ?: return null
            return (if (operator == '-') -value else value).takeIf { it.isFinite() }
        }
    }

    private data class Binary(val operator: Char, val left: Expression, val right: Expression) : Expression {
        override fun value(x: Double): Double? {
            val a = left.value(x) ?: return null
            val b = right.value(x) ?: return null
            val result = when (operator) {
                '+' -> a + b
                '-' -> a - b
                '*' -> a * b
                '/' -> if (b == 0.0) return null else a / b
                else -> return null
            }
            return result.takeIf { it.isFinite() }
        }
    }

    private class Parser(private val source: String) {
        private var index = 0
        private var nesting = 0

        fun parse(): Expression {
            val expression = sum()
            whitespace()
            if (index != source.length) throw InvalidFormula()
            return expression
        }

        private fun sum(): Expression {
            var left = product()
            while (true) {
                whitespace()
                val operator = source.getOrNull(index)
                if (operator != '+' && operator != '-') return left
                index++
                left = Binary(operator, left, product())
            }
        }

        private fun product(): Expression {
            var left = primary()
            while (true) {
                whitespace()
                val operator = source.getOrNull(index)
                if (operator != '*' && operator != '/') return left
                index++
                left = Binary(operator, left, primary())
            }
        }

        private fun primary(): Expression {
            whitespace()
            if (++nesting > MAX_NESTING) throw InvalidFormula()
            try {
                return when (val character = source.getOrNull(index)) {
                    '+', '-' -> { index++; Unary(character, primary()) }
                    '(' -> {
                        index++
                        val value = sum()
                        whitespace()
                        if (source.getOrNull(index) != ')') throw InvalidFormula()
                        index++
                        value
                    }
                    'x' -> { index++; Variable }
                    in '0'..'9', '.' -> number()
                    else -> throw InvalidFormula()
                }
            } finally { nesting-- }
        }

        private fun number(): Expression {
            val start = index
            var digits = 0
            while (source.getOrNull(index) in '0'..'9') { index++; digits++ }
            if (source.getOrNull(index) == '.') {
                index++
                while (source.getOrNull(index) in '0'..'9') { index++; digits++ }
            }
            if (digits == 0) throw InvalidFormula()
            val value = source.substring(start, index).toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw InvalidFormula()
            return Number(value)
        }

        private fun whitespace() {
            while (source.getOrNull(index)?.isWhitespace() == true) index++
        }
    }
}
