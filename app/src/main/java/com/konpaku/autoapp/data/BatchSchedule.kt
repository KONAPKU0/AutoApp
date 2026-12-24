package com.konpaku.autoapp.data

import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
internal enum class ScheduleMode(val label: String) {
    OFF("关闭"), REMIND("仅提醒"), AUTO("自动运行")
}

@Serializable
internal data class BatchSchedule(
    val mode: ScheduleMode = ScheduleMode.OFF,
    val hour: Int = 8,
    val minute: Int = 0,
    val days: Set<Int> = (1..7).toSet(),
    val catchUpMinutes: Int = 0,
) {
    init {
        require(catchUpMinutes in 0..240)
        require(hour in 0..23 && minute in 0..59)
        require(days.isNotEmpty() && days.all { it in 1..7 })
    }

    // Follow the phone's wall clock. During a DST gap shift forward by the gap,
    // during an overlap use the first occurrence only. Each game's day is evaluated later.
    fun next(after: Instant, zone: ZoneId, consumedDay: String = ""): Instant? {
        if (mode == ScheduleMode.OFF) return null
        val today = after.atZone(zone).toLocalDate()
        for (offset in 0L..14L) {
            val date = today.plusDays(offset)
            if (date.dayOfWeek.value !in days || date.toString() == consumedDay) continue
            val slot = date.atTime(hour, minute).atZone(zone)
            if (slot.toLocalDate() == date && slot.toInstant() > after) return slot.toInstant()
        }
        return null
    }
}

internal enum class AlarmDecision { IGNORE, REPLAN, MISSED, REMIND, RUN }

@Serializable
internal data class AlarmTicket(
    val rule: BatchSchedule = BatchSchedule(),
    val id: String = "",
    val due: Long = 0,
    val zoneId: String = "",
    val exact: Boolean = false,
    val consumedDay: String = "",
    val retryAt: Long = 0L,
    val wakes: List<BranchWake> = emptyList(),
    val branchOnly: Boolean = false,
) {
    /** Only the exact ledger entries from a completed scheduled run are eligible. */
    fun rechecks(now: Instant): List<BranchWake> =
        if (branchOnly) wakes.filter { it.at <= now.toEpochMilli() } else emptyList()

    fun plan(schedule: BatchSchedule, now: Instant, zone: ZoneId, canExact: Boolean,
             consumed: String = if (schedule == rule) consumedDay else ""): AlarmTicket {
        val next = schedule.next(now, zone, consumed) ?: return AlarmTicket(rule = schedule)
        val future = if (schedule != rule || schedule.mode != ScheduleMode.AUTO || zone.id != zoneId) emptyList()
            else wakes.filter { it.at > now.toEpochMilli() && Instant.ofEpochMilli(it.at).atZone(zone).dayOfWeek.value in schedule.days }
        val deadline = future.minOfOrNull { it.at } ?: Long.MAX_VALUE
        val branch = deadline < next.toEpochMilli()
        return AlarmTicket(schedule, UUID.randomUUID().toString(), minOf(next.toEpochMilli(),deadline), zone.id,
            canExact && schedule.mode == ScheduleMode.AUTO, consumed,wakes=future,branchOnly=branch)
    }

    val alarmAt: Long get() = maxOf(due, retryAt)

    /** The ID changes for each re-arm. The slot deadline remains relative to the original due time. */
    fun whenIdle(now: Instant, zone: ZoneId): AlarmTicket? {
        if (rule.catchUpMinutes <= 0 || !exact || decision(id, now, zone, true) != AlarmDecision.RUN) return null
        val retry = now.plusSeconds(60)
        if (retry.toEpochMilli() > due + rule.catchUpMinutes * 60_000L ||
            retry.atZone(zone).toLocalDate() != Instant.ofEpochMilli(due).atZone(zone).toLocalDate()) return null
        return copy(id=UUID.randomUUID().toString(),retryAt=retry.toEpochMilli())
    }

    fun decision(received: String?, now: Instant, zone: ZoneId, canExact: Boolean): AlarmDecision {
        if (rule.mode == ScheduleMode.OFF || id.isBlank() || id != received || due <= 0) return AlarmDecision.IGNORE
        val whenDue = Instant.ofEpochMilli(due)
        val date = whenDue.atZone(zone).toLocalDate()
        if (retryAt > 0 && now.toEpochMilli() < retryAt) return AlarmDecision.IGNORE
        if (zone.id != zoneId || now < whenDue) return AlarmDecision.REPLAN
        if (branchOnly) {
            if (rule.mode != ScheduleMode.AUTO || date.dayOfWeek.value !in rule.days ||
                wakes.none { it.at == due }) return AlarmDecision.REPLAN
        } else if (date.toString() == consumedDay || rule.next(whenDue.minusMillis(1), zone) != whenDue)
            return AlarmDecision.REPLAN
        if (now.atZone(zone).toLocalDate() != date) return AlarmDecision.MISSED
        if (rule.mode != ScheduleMode.AUTO || !exact || !canExact) return AlarmDecision.REMIND
        return if (now > whenDue.plusSeconds(if (rule.catchUpMinutes == 0) 600 else rule.catchUpMinutes * 60L)) AlarmDecision.MISSED else AlarmDecision.RUN
    }
}

/** Same ordering, status checks and local-day rules as the manual unfinished-only button. */
internal fun DailyLedger.scheduledQueue(flows: List<FlowPlan>, scripts: List<Script>,
                                       grant: AlarmTicket? = null): List<BatchRun> {
    val wakes = grant?.rechecks(Instant.now()).orEmpty()
    if (grant?.branchOnly == true && wakes.isEmpty()) return emptyList()
    return planBatch(flows, scripts, BatchMode.REMAINING, wakes)
}

/** A later game or segment must never be charged to an obsolete game-day ledger. */
internal fun DailyLedger.checkScheduledDay(run: BatchRun) {
    check(run.mode == BatchMode.REMAINING && dateFor(run.plan.game) == run.date) {
        "游戏已跨刷新时间，请核对新的未完成任务"
    }
}
