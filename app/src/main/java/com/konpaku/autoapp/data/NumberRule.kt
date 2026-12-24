package com.konpaku.autoapp.data

import java.text.Normalizer
import kotlinx.serialization.Serializable

@Serializable enum class NumberPart(val title: String) { CURRENT("当前数值"), MAXIMUM("分母 / 上限") }
@Serializable enum class NumberUse(val title: String) { BRANCH("条件判断"), REPEAT("按数值循环"), SAVE("只记录变量") }
@Serializable enum class NumberMath(val title: String) {
    NONE("原值"), DIVIDE("÷ 取整"), MINUS("−"), PLUS("＋"), TIMES("×")
}
@Serializable enum class NumberTest(val symbol: String) {
    GE("≥"), GT(">"), LE("≤"), LT("<"), EQ("="), NE("≠")
}

/** An empty source reads the selected screen region. Values live for one script round. */
@Serializable
data class NumberRule(
    val name: String,
    val source: String = "",
    val part: NumberPart = NumberPart.CURRENT,
    val op: NumberMath = NumberMath.NONE,
    val operand: Int = 1,
    val use: NumberUse = NumberUse.BRANCH,
    val test: NumberTest = NumberTest.GE,
    val threshold: Int = 1,
    val limit: Int = 10,
) {
    internal fun validate() {
        require(identifier.matches(name)) { "变量名请用 1 到 24 个中英日文字、数字或下划线，不能以数字开头" }
        require(source.isEmpty() || identifier.matches(source) && source != name) { "读取变量和保存变量须使用不同名称" }
        require(operand in 0..999_999_999 && (op != NumberMath.DIVIDE || operand > 0)) { "请输入有效的运算值，除数不能为 0" }
        require(threshold in 0..999_999_999) { "比较值须为 0 到 999999999" }
        require(limit in 1..99) { "循环上限为 1 到 99 次" }
    }

    internal fun evaluate(raw: Int): NumberReading? {
        if (operand < 0 || limit !in 1..99) return null
        val value = when (op) {
            NumberMath.NONE -> raw.toLong()
            NumberMath.DIVIDE -> if (operand > 0) Math.floorDiv(raw.toLong(), operand.toLong()) else return null
            NumberMath.PLUS -> raw.toLong() + operand
            NumberMath.MINUS -> raw.toLong() - operand
            NumberMath.TIMES -> raw.toLong() * operand
        }
        if (value !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) return null
        val n = value.toInt()
        val yes = when (use) {
            NumberUse.SAVE -> true
            NumberUse.REPEAT -> n > 0
            NumberUse.BRANCH -> when (test) {
                NumberTest.GE -> n >= threshold
                NumberTest.GT -> n > threshold
                NumberTest.LE -> n <= threshold
                NumberTest.LT -> n < threshold
                NumberTest.EQ -> n == threshold
                NumberTest.NE -> n != threshold
            }
        }
        return NumberReading(raw, n, yes, if (use == NumberUse.REPEAT && yes) minOf(n, limit) else 1)
    }

    internal fun description() = when (use) {
        NumberUse.SAVE -> "记录「$name」"
        NumberUse.BRANCH -> "判断「$name」 ${test.symbol} $threshold"
        NumberUse.REPEAT -> "按「$name」循环 · 最多 $limit 次"
    }
}

internal data class NumberReading(val raw: Int, val value: Int, val yes: Boolean, val rounds: Int)

private val identifier = Regex("""[\p{L}_][\p{L}0-9_]{0,23}""")
private const val INTEGER = """(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)"""
private val quantity = Regex("""($INTEGER)(?:\s*/\s*($INTEGER))?""")

/** Reject ambiguous crops and decimal readings rather than extracting an arbitrary digit run. */
internal fun NumberPart.parseQuantity(text: String): Int? {
    val parts = quantity.matchEntire(Normalizer.normalize(text, Normalizer.Form.NFKC).trim()) ?: return null
    val first = parts.groupValues[1].replace(",", "").toIntOrNull() ?: return null
    val second = parts.groups[2]?.let { it.value.replace(",", "").toIntOrNull() ?: return null }
    return if (this == NumberPart.CURRENT) first else second
}

internal fun Step.checkNumberRule() {
    val rule = numberRule ?: return
    rule.validate()
    require(kind == Kind.IF && stableObservation && completionGuard == null && pageRoutes.isEmpty() &&
        text.isEmpty() && otherwiseText.isEmpty() && image.isEmpty() && otherwiseImage.isEmpty() &&
        variants.isEmpty() && alternate == null) { "数值判断不能混用其他条件" }
    require((rule.source.isEmpty()) == (region != null)) { "请框选一处数值或选择已有变量" }
    require(if (rule.use == NumberUse.SAVE) yes.isEmpty() && no.isEmpty() else yes.isNotEmpty()) {
        "请核对数值步骤的执行范围"
    }
}

internal fun Script.addNumberRule(index: Int, count: Int, alternate: Int, rule: NumberRule, area: Region?): Script {
    require(index in steps.indices && count in 0..(steps.size - index) &&
        alternate in 0..(steps.size - index - count)) { "步骤范围已变化" }
    fun range(start: Int, size: Int) = if (size == 0) emptyList() else selection((start until start + size).toSet())
    val action = Step(rule.description(), Kind.IF, before = steps[index].before, stableObservation = true,
        manual = true, region = area, numberRule = rule, yes = range(index, count), no = range(index + count, alternate))
    action.checkNumberRule()
    require(count == 0 || action.yes.any { it.enabled }) { "请先启用需要执行的步骤" }
    return insertSteps(index, count + alternate, listOf(action))
}
