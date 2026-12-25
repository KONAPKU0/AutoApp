package com.konpaku.autoapp.data

import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.Serializable

/** Monday = 1 ... Sunday = 7, the ISO weekday returned by LocalDate. */
@Serializable
data class FlowPart(
    val scriptId: String,
    val enabled: Boolean = true,
    val days: Set<Int> = (1..7).toSet(),
    val repeatCount: Int = 1,
    val id: String = UUID.randomUUID().toString(),
    val calendar: FlowCalendar = FlowCalendar(),
    // Flow position, not script ID: the same recording can be scheduled in multiple places.
    val requiresId: String = "",
    // Zero resets daily. Other values use the game's business day, Monday = 1.
    val weeklyReset: Int = 0,
    val arguments: Map<String,String> = emptyMap(),
) {
    fun periodStart(day: LocalDate): LocalDate = if (weeklyReset !in 1..7) day
        else day.minusDays(((day.dayOfWeek.value - weeklyReset + 7) % 7).toLong())

    fun eligible(date: LocalDate): Boolean = enabled && date.dayOfWeek.value in days && calendar.matches(date)
}

@Serializable
data class FlowPlan(
    val game: Game,
    val name: String,
    val id: String = UUID.randomUUID().toString(),
    val launchId: String = "",
    val parts: List<FlowPart> = emptyList(),
    val version: Int = 1,
) {
    fun todaysParts(date: LocalDate = LocalDate.now()): List<FlowPart> {
        val planned = mutableSetOf<String>()
        return parts.filter { part ->
            part.eligible(date) && (part.requiresId.isEmpty() || part.requiresId in planned) && planned.add(part.id)
        }
    }

    fun uses(scriptId: String): Boolean = launchId == scriptId || parts.any { it.scriptId == scriptId }

    /** Structural checks always apply. A saved inactive row may need new inputs before its next day. */
    fun problem(scripts: List<Script>, date: LocalDate? = null, storageOnly: Boolean = false): String? {
        if (version != 1 || !id.matches(Regex("[a-zA-Z0-9_-]{1,120}"))) return "流程版本或编号无效"
        if (name.isBlank()) return "请填写流程名称"
        if (parts.isEmpty()) return "请至少添加一个要执行的脚本"
        if (parts.distinctBy { it.id }.size != parts.size) return "顺序列表编号重复，请重新添加"
        val eligible = date?.let { todaysParts(it).mapTo(hashSetOf()) { part -> part.id } }
        val byId = scripts.associateBy { it.id }
        fun checkScript(id: String, label: String): String? {
            val script = byId[id] ?: return "${label}脚本不存在，请重新选择"
            if (!game.compatibleWith(script.game)) return "${label}的游戏或画面配置不同"
            if (script.steps.none { it.enabled }) return "「${script.name}」还没有可执行的步骤"
            return null
        }
        if (launchId.isNotEmpty() && (eligible == null || eligible.isNotEmpty())) {
            checkScript(launchId,"启动")?.let { return it }
            if (!storageOnly) byId.getValue(launchId).parameterProblem(emptyMap())?.let { return "启动脚本使用默认值，$it" }
        }
        val earlier = mutableSetOf<String>()
        parts.forEachIndexed { index, part ->
            val label = "第 ${index + 1} 项"
            if (part.id.isBlank() || part.id == "@launch") return "${label}的编号无效"
            if (part.requiresId.isNotEmpty() && part.requiresId !in earlier)
                return "${label}的前置任务已移除或排在后面，请调整顺序或条件"
            earlier.add(part.id)
            part.calendar.problem()?.let { return "${label}的$it" }
            if (part.scriptId == launchId)
                return "启动脚本只能放在最前面"
            if (part.days.isEmpty() || part.days.any { it !in 1..7 }) return "请为${label}选择执行星期"
            if (part.repeatCount !in 1..99) return "${label}的运行次数应为 1 到 99"
            if (part.weeklyReset !in 0..7) return "${label}的重置日无效"
            if (eligible == null || part.id in eligible) {
                checkScript(part.scriptId, label)?.let { return it }
                if (!storageOnly) byId.getValue(part.scriptId).parameterProblem(part.arguments)?.let { return "$label · $it" }
            }
        }
        return null
    }

    /** Snapshot the local day at start. A midnight rollover must not reorder an active run. */
    fun queue(scripts: List<Script>, date: LocalDate = LocalDate.now()): List<Pair<Script, Int>> {
        problem(scripts,date)?.let { throw IllegalArgumentException(it) }
        val selected = todaysParts(date)
        if (selected.isEmpty()) return emptyList()
        val byId = scripts.associateBy { it.id }
        return buildList {
            if (launchId.isNotEmpty()) add(byId.getValue(launchId) to 1)
            for (part in selected) add(part.bind(byId.getValue(part.scriptId)) to part.repeatCount)
        }
    }
}

fun Game.compatibleWith(other: Game) =
    pkg == other.pkg && width == other.width && height == other.height && dpi == other.dpi
