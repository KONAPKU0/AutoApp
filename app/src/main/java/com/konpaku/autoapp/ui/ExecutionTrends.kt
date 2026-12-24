package com.konpaku.autoapp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun TrendControls(
    open: Boolean, window: Int, retained: Int, toggle: () -> Unit, select: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("长期验收 · 近 $window 天", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(if (open) "收起" else "查看趋势", color = colors.primary)
        }
        if (open) Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (n in listOf(7, 30)) FilterChip(
                    selected = window == n, onClick = { select(n) }, label = { Text("近 $n 天") }
                )
            }
            Text("按游戏重置时间计算，一天一格。优先标出待核实和失败。重试不增加天数，仍保留最初的中断记录。",
                style = MaterialTheme.typography.bodySmall)
            Text("全自动仅表示当天留存的流程记录均为自动完成。未核对当天计划，缺少记录的日期无法判定。",
                style = MaterialTheme.typography.bodySmall)
            val limitNote = if (retained >= TASK_HISTORY_LIMIT) "已达上限，部分日期的记录可能不完整。"
                else "仅统计原始结果，单独试跑不计入。"
            Text("所有游戏共保留 $retained / $TASK_HISTORY_LIMIT 条流程记录，包含启动。$limitNote",
                style = MaterialTheme.typography.bodySmall,
                color = if (retained >= TASK_HISTORY_LIMIT) colors.error else colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun TrendCard(trend: ExecutionTrend, open: (TaskRecord) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    val days = trend.days
    var detail by rememberSaveable(trend.pkg, days.size) { mutableStateOf(false) }
    if (detail) DailyAttempts(trend, close = { detail = false }, open = open)
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(trend.name, style = styles.titleMedium, fontWeight = FontWeight.SemiBold)
            val zone = trend.clock.zone.ifBlank { "手机时区" }
            Text("${days.first().date} 至 ${days.last().date} · $zone ${trend.clock.resetHour}:00 重置",
                color = colors.onSurfaceVariant, style = styles.bodySmall)
            if (trend.coveredDays == 0) {
                Text("这 ${days.size} 天没有留存的流程记录。", style = styles.bodyMedium)
            } else {
                Text("有记录 ${trend.coveredDays}/${days.size} 天 · 有任务结果 ${trend.observedDays} 天 · 全自动 ${trend.automaticDays} 天",
                    style = styles.bodyMedium)
                DayGrid(days)
                val signals = days.map { it.signal }.distinct().sorted()
                Text(signals.joinToString("   ") { "${it.symbol} ${it.label}" },
                    color = colors.onSurfaceVariant, style = styles.bodySmall)
                HorizontalDivider()
                Text("任务记录 ${trend.taskCounts.values.sum()} 条，另有启动 ${trend.launches} 条",
                    style = styles.titleSmall)
                if (trend.taskCounts.isNotEmpty()) {
                    Text(trend.taskCounts.toSortedMap().entries.joinToString(" · ") { (signal, count) ->
                        "${signal.label} $count"
                    }, style = styles.bodyMedium)
                    Text("每次重试单列。仅有启动、跳过或未结束任务的日期不计入有任务结果的天数。",
                        style = styles.bodySmall, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = { detail = true }) { Text("逐日查看记录") }
                trend.interrupted?.let { top ->
                    val record = top.latestAtStep
                    val title = if (record.isLaunch) "启动 · ${record.scriptName}" else record.scriptName
                    val step = if (record.step > 0) "第 ${record.step} 步" else "未记录步骤"
                    HorizontalDivider()
                    Text("最常中断 · $title", style = styles.titleSmall)
                    Text("按受影响天数排序，共 ${top.scriptDays} 天、${top.scriptAttempts} 次。\n$step · ${top.stepDays} 天、${top.stepAttempts} 次",
                        style = styles.bodyMedium)
                    TextButton(onClick = { open(record) }) { Text("查看该处最近一次中断 · ${record.date}") }
                }
            }
        }
    }
}

/** Keep every retry visible, including an older failure followed by a later success. */
@Composable
private fun DailyAttempts(trend: ExecutionTrend, close: () -> Unit, open: (TaskRecord) -> Unit) {
    val zone = trend.clock.zone.takeIf { it.isNotBlank() }?.let { ZoneId.of(it) } ?: ZoneId.systemDefault()
    val time = remember(zone) { DateTimeFormatter.ofPattern("HH:mm").withZone(zone) }
    AlertDialog(onDismissRequest = close, title = { Text("${trend.name} · 逐日记录") },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (day in trend.days.asReversed()) {
                    item { Text("${day.date} · ${day.signal.label}", style = MaterialTheme.typography.titleSmall) }
                    for (row in day.entries.sortedByDescending { it.startedAt }) item {
                        val started = time.format(Instant.ofEpochMilli(row.startedAt))
                        val title = listOf(started, row.planName, if (row.isLaunch) "启动" else "", row.scriptName)
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        val step = if (row.step > 0) " · 第 ${row.step} 步" else ""
                        val result = row.outcomeText(row.state.description) +
                            if (row.optionalSteps > 0) " · 可选跳过 ${row.optionalSteps} 步" else ""
                        if (row.needsAttention) TextButton(onClick = { close(); open(row) }) {
                            Text("$title$step · $result · 查看原因")
                        } else Text("$title · $result", style = MaterialTheme.typography.bodyMedium)
                    }
                    item { HorizontalDivider() }
                }
            }
        })
}

/** Dates run oldest to newest. Text and accessibility descriptions also convey the status. */
@Composable
private fun DayGrid(days: List<TrendDay>) {
    val colors = MaterialTheme.colorScheme
    val columns = when {
        LocalDensity.current.fontScale > 1.7f -> 4
        LocalDensity.current.fontScale > 1.25f -> 5
        else -> 7
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (week in days.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (day in week) {
                val color = when (day.signal) {
                    DaySignal.REVIEW, DaySignal.FAILED -> colors.errorContainer
                    DaySignal.AUTOMATIC -> colors.primaryContainer
                    DaySignal.ASSISTED, DaySignal.CONDITION -> colors.tertiaryContainer
                    DaySignal.MISSING -> colors.surface
                    else -> colors.surfaceVariant
                }
                Surface(modifier = Modifier.weight(1f).clearAndSetSemantics {
                    contentDescription = "${day.date}，${day.signal.label}，${day.entries.size} 条记录"
                }, color = color, shape = RoundedCornerShape(8.dp)) {
                    Column(Modifier.padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val date = if (day.date.dayOfMonth == 1) "${day.date.monthValue}/1" else day.date.dayOfMonth.toString()
                        Text(date, style = MaterialTheme.typography.labelSmall)
                        Text(day.signal.symbol, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            repeat(columns - week.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
