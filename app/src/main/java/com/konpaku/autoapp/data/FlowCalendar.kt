package com.konpaku.autoapp.data

import java.time.LocalDate
import kotlinx.serialization.Serializable

/** All fields use the game's local day and reset hour. Empty values preserve pre-0.12 behavior. */
@Serializable
data class FlowCalendar(
    val start: String = "",
    val end: String = "",
    val monthDays: Set<Int> = emptySet(),
    val interval: Int = 1,
) {
    private fun parse(value: String) = if (value.isEmpty()) null else
        runCatching { LocalDate.parse(value) }.getOrNull()

    fun problem(): String? {
        val first = parse(start)
        val last = parse(end)
        return when {
            start.isNotEmpty() && first == null -> "开始日期无效，请用年-月-日格式"
            end.isNotEmpty() && last == null -> "结束日期无效，请用年-月-日格式"
            first != null && last != null && last < first -> "结束日期早于开始日期"
            monthDays.any { it !in 1..31 } -> "每月日期应在 1 到 31 之间"
            interval < 1 -> "间隔至少为 1 天"
            interval > 1 && first == null -> "请指定开始日期作为间隔的第一天"
            else -> null
        }
    }

    fun matches(day: LocalDate): Boolean {
        if (monthDays.isNotEmpty() && day.dayOfMonth !in monthDays) return false
        val first = parse(start)
        val last = parse(end)
        if (start.isNotEmpty() && (first == null || day < first)) return false
        if (end.isNotEmpty() && (last == null || day > last)) return false
        return interval == 1 || (interval > 1 && first != null &&
            (day.toEpochDay() - first.toEpochDay()) % interval == 0L)
    }

    fun detail(): String = listOfNotNull(
        when {
            start.isNotEmpty() && end.isNotEmpty() -> "$start 至 $end"
            start.isNotEmpty() -> "$start 起"
            end.isNotEmpty() -> "至 $end"
            else -> null
        },
        if (interval > 1) "每 $interval 天" else null,
        if (monthDays.isNotEmpty()) "每月 " + monthDays.sorted().joinToString("、") + " 日" else null,
    ).joinToString(" · ")
}

/** No automatic rollover: e.g. a rule for the 31st will not run on April 30. */
internal fun parseMonthDays(raw: String): Set<Int>? {
    if (raw.isBlank()) return emptySet()
    val days = mutableSetOf<Int>()
    for (value in raw.trim().split(Regex("[,，、 ]+"))) {
        val day = value.toIntOrNull()?.takeIf { it in 1..31 } ?: return null
        days.add(day)
    }
    return days
}
