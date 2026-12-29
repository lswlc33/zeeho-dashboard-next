package io.github.lswlc33.zeehowebnext

import kotlin.math.abs

object CouiGaugePowerPolicyContract {
    @JvmStatic
    fun main(args: Array<String>) {
        var checks = 0
        fun equal(expected: Double?, actual: Double?, label: String) {
            checks++
            check(if (expected == null) actual == null else actual != null && abs(expected - actual) <= 0.00000001) {
                "$label: expected=$expected actual=$actual"
            }
        }
        fun valid(formula: String, expected: Boolean) {
            checks++
            check(CouiGaugePowerPolicy.isValidFormula(formula) == expected) { "syntax: $formula" }
        }
        val p = CouiGaugePowerPolicy
        for (style in listOf(null, "unknown", "off", "warp", "aurora", "sustained")) {
            checks++
            val expected = if (style == null || style == "unknown") "sustained" else style
            check(p.normalizeBoostStyle(style) == expected) { "nitro style: $style" }
        }
        checks++
        check(p.DEFAULT_NITRO_COOLDOWN_SECONDS == 20 && p.NITRO_COOLDOWN_RANGE_SECONDS == 1..120)
        equal(0.0, p.evaluate(p.DEFAULT_POWER_FORMULA, 1500.0), "default zero")
        equal(1000.0, p.evaluate(p.DEFAULT_POWER_FORMULA, 1550.0), "default positive")
        equal(-1000.0, p.evaluate(p.DEFAULT_POWER_FORMULA, 1450.0), "default regeneration")
        equal(7.0, p.evaluate("1+2*3", 42.0), "precedence")
        equal(9.0, p.evaluate("(1+2)*3", 42.0), "parentheses")
        equal(2.0, p.evaluate("12/3/2", 42.0), "left division")
        equal(5.0, p.evaluate("10-3-2", 42.0), "left subtraction")
        equal(-5.0, p.evaluate("-(x+2)", 3.0), "unary parentheses")
        equal(3.0, p.evaluate("--x", 3.0), "double minus")
        equal(5.0, p.evaluate("x--2", 3.0), "subtract negative")
        equal(0.0, p.evaluate("x + -2", 2.0), "unary plus minus")
        equal(7.0, p.evaluate(" ( x / 2.5 ) + .5 + 1. ", 13.75), "decimal whitespace custom")
        equal(200.0, p.evaluate("x*.2", 1000.0), "custom scaling")
        equal(42.0, p.evaluate("42", 10.0), "constant")
        equal(null, p.evaluate("x", Double.NaN), "NaN raw input")
        equal(null, p.evaluate("42", Double.POSITIVE_INFINITY), "nonfinite raw input even constant")
        equal(null, p.evaluate("x*2", Double.MAX_VALUE), "overflow")
        equal(null, p.evaluate("(x*2)/2", Double.MAX_VALUE), "intermediate overflow")
        equal(null, p.evaluate("1/0", 1.0), "zero divisor")
        equal(null, p.evaluate("0/0", 1.0), "zero over zero")
        equal(null, p.evaluate("1/-0", 1.0), "negative zero divisor")
        equal(null, p.evaluate("x/(x-1500)", 1500.0), "input dependent zero")
        equal(1501.0, p.evaluate("x/(x-1500)", 1501.0), "input dependent valid divisor")
        equal(null, p.evaluate("x/0.0000000000000000000000000000000000000001", Double.MAX_VALUE), "division overflow")
        for (formula in listOf("", " ", ".", "..2", "1..2", "1 2", "xx", "X", "y", "2x", "2(x)", "x(2)", "()", "(x", "x)", "x+", "*x", "x/**2", "x^2", "x%2", "1e2", "NaN", "Infinity", "sqrt(x)", "Math.sin(x)", "x=2", "x;1", "x//2", "x/*2*/", "x[0]", "{x}", "alert(1)")) {
            valid(formula, false)
            equal(null, p.evaluate(formula, 1500.0), "invalid $formula")
        }
        valid(p.DEFAULT_POWER_FORMULA, true)
        valid("x/(x-1500)", true)
        valid("1/0", true) // Valid syntax, undefined runtime result must remain unknown.
        valid("(".repeat(40) + "x" + ")".repeat(40), false)
        valid("-".repeat(40) + "x", false)
        valid("x".repeat(p.MAX_FORMULA_LENGTH + 1), false)
        equal(null, p.evaluate("(".repeat(40) + "x" + ")".repeat(40), 1.0), "bounded nesting")
        val nearLengthLimit = "1+".repeat(127) + "1"
        equal(128.0, p.evaluate(nearLengthLimit, 1.0), "bounded long valid sum")
        equal(10.0, p.currentAmps(720.0, 72.0), "power over voltage")
        equal(-10.0, p.currentAmps(-720.0, 72.0), "regeneration current")
        equal(0.0, p.currentAmps(0.0, 72.0), "zero power")
        for (voltage in listOf<Double?>(null, 0.0, -0.0, -72.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            equal(null, p.currentAmps(720.0, voltage), "invalid voltage $voltage")
        }
        for (power in listOf<Double?>(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            equal(null, p.currentAmps(power, 72.0), "invalid power $power")
        }
        equal(null, p.currentAmps(Double.MAX_VALUE, Double.MIN_VALUE), "current overflow")
        checks++
        check(GaugePreferences() == GaugePreferences("(x - 1500)*20", false))
        println("Gauge power policy: $checks checks passed")
    }
}
