package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val reportClock = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private fun reportDate(stamp: Long) = reportClock.format(Instant.ofEpochMilli(stamp).atZone(ZoneId.systemDefault()))

private fun elapsed(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return when {
        ms in 1..999 -> "少于 1 秒"
        seconds < 60 -> "$seconds 秒"
        else -> "${seconds / 60} 分 ${seconds % 60} 秒"
    }
}

internal val TaskState.description get() = when (this) {
    TaskState.VERIFIED -> "已验证"
    TaskState.SKIPPED -> "已跳过"
    TaskState.REVIEW -> "待核实"
    TaskState.FAILED -> "失败"
    TaskState.RUNNING -> "执行中"
    TaskState.PENDING -> "未执行"
}

@Composable
fun RunReports(host: AutoApp) {
    val ledger by host.ledger.snapshot.collectAsState()
    val scripts = host.scripts
    val known = remember(scripts) { scripts.associateBy { it.id } }
    val incidents by produceState<List<TaskRecord>>(emptyList(), scripts, host.active, host.paused, host.last) {
        value = withContext(Dispatchers.IO) {
            scripts.mapNotNull { runCatching { Reports.latest(host.store, it) }.getOrNull() }
        }
    }
    val now by produceState(Instant.now()) {
        while (true) {
            delay(30_000)
            value = Instant.now()
        }
    }
    val reports = remember(ledger.history, incidents) { Reports.group(ledger.history, incidents) }
    var errorsOnly by rememberSaveable { mutableStateOf(false) }
    var todayOnly by rememberSaveable { mutableStateOf(false) }
    var game by rememberSaveable { mutableStateOf("") }
    var chooseGame by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<TaskRecord?>(null) }
    var showTrends by rememberSaveable { mutableStateOf(false) }
    var window by rememberSaveable { mutableIntStateOf(7) }
    val games = remember(reports, host.games, host.flows) {
        reports.asReversed().flatMap { it.items }.associate { it.pkg to it.gameName } +
            host.flows.associate { it.game.pkg to it.game.name } + host.games.associate { it.pkg to it.name }
    }
    val chosen = game.takeIf { it in games }.orEmpty()
    val trends = remember(showTrends, window, games, chosen, now, ledger.history, ledger.settings) {
        if (showTrends) ledger.executionTrends(now, window, games, chosen) else emptyList()
    }
    val filtered = remember(reports, errorsOnly, todayOnly, chosen, now, ledger.settings) {
        reports.mapNotNull { report ->
            val matching = report.items.filter { item ->
                val day = if (item.planId.isEmpty()) GameDay() else ledger.settings[item.pkg] ?: GameDay()
                (chosen.isEmpty() || item.pkg == chosen) && (!todayOnly || item.date == day.dateAt(now).toString())
            }
            if (matching.isEmpty() || (errorsOnly && matching.none { it.needsAttention })) null else RunReport(matching)
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("执行记录", Modifier.weight(1f), fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge)
                    Box {
                        TextButton(onClick = { chooseGame = true }) {
                            Text(games[game] ?: "所有游戏", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 164.dp))
                            Text(" ▾")
                        }
                        DropdownMenu(expanded = chooseGame, onDismissRequest = { chooseGame = false }) {
                            DropdownMenuItem(text = { Text("所有游戏") }, onClick = { game = ""; chooseGame = false })
                            games.forEach { (pkg, title) ->
                                DropdownMenuItem(text = { Text(title) }, onClick = { game = pkg; chooseGame = false })
                            }
                        }
                    }
                }
            }
        }
        item(key = "trend-controls") {
            TrendControls(showTrends, window, ledger.history.size,
                toggle = { showTrends = !showTrends }, select = { window = it })
        }
        items(trends, key = { "trend-${it.pkg}" }) { trend ->
            TrendCard(trend) { selected = it }
        }
        if (showTrends && trends.isEmpty()) item { Text("尚无游戏或流程样本。") }
        item(key = "run-filters") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showTrends) Text("批次明细", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(todayOnly, { todayOnly = !todayOnly }, label = { Text("今日") })
                    FilterChip(errorsOnly, { errorsOnly = !errorsOnly }, label = { Text("含异常") })
                }
                Text("流程按执行批次汇总，保留当时的结果。另列每份脚本最近一次独立异常。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (filtered.isNotEmpty()) item {
            ReportInsights(host,filtered,scripts) { selected=it }
        }
        if (filtered.isNotEmpty()) item {
            val stats = remember(filtered) { filtered.taskSummary() }
            var more by rememberSaveable { mutableStateOf(false) }
            OutlinedCard(onClick={ more=!more },modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("任务统计",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                        Text(if (more) "收起" else "查看原因",color=MaterialTheme.colorScheme.primary)
                    }
                    val retained=filtered.sumOf { report -> report.items.count { !it.isLaunch && it.carried } }
                    Text("通过 ${stats.verified} · 失败 ${stats.failed} · 待核实 ${stats.review} · 跳过 ${stats.skipped-retained}" +
                        if (retained>0) " · 此前已完成 $retained" else "")
                    stats.averageMs?.let {
                        Text("平均 ${elapsed(it)} · 累计 ${elapsed(stats.totalMs)}",style=MaterialTheme.typography.bodyMedium)
                    }
                    if (more) {
                        HorizontalDivider()
                        if (stats.causes.isEmpty()) Text("此范围内没有异常")
                        stats.causes.forEach { (label,count) -> Text("$label  $count 次") }
                        Text("按当前筛选的历史任务统计，不含启动脚本。耗时取 ${stats.timed} 条有起止时间的已结束任务，包含暂停时间。单独异常只计次数。",style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (filtered.isEmpty()) item {
            Text(if (reports.isEmpty()) "还没有执行记录。运行流程后可在这里查看结果。" else "没有符合筛选条件的记录。",
                Modifier.padding(vertical = 20.dp))
        }
        items(filtered, key = { it.items.first().runId }) { run ->
            RunCard(run,ledger.records,expandedInitially = run == filtered.first(), open = { selected = it })
        }
    }
    selected?.let { item ->
        FailureDetails(host, item, known[item.scriptId]?.takeIf { it.game.pkg == item.pkg }) { selected = null }
    }
}

@Composable
private fun RunCard(run: RunReport, records: List<TaskRecord>, expandedInitially: Boolean, open: (TaskRecord) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(expandedInitially) }
    Surface(color = colors.surface, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val prefix = if (run.duration == null) "独立异常" else "${run.games} 款游戏 · ${run.items.size} 项"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(reportDate(run.start), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val duration = when {
                        run.active -> " · 运行中"
                        run.duration != null -> " · " + elapsed(run.duration)
                        else -> ""
                    }
                    Text(prefix + duration, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "查看详情") }
            }
            Text(run.items.groupingBy { if(it.carried) "此前已完成" else it.state.description }
                .eachCount().entries.joinToString("   ") { (name,count) -> "$name $count" },
                color = if (run.interrupted > 0) colors.error else colors.primary,
                style = MaterialTheme.typography.labelLarge)
            val summary = run.items.completionSummary()
            if (summary.isNotBlank()) Text("日常 · $summary",style=MaterialTheme.typography.bodySmall)
            if (expanded) for (entry in run.items) {
                HorizontalDivider(color = colors.outlineVariant)
                Text("${entry.gameName} · ${entry.planName}", color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val title = if (entry.isLaunch) "启动 · ${entry.scriptName}" else entry.scriptName
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(entry.outcomeText(entry.state.description), color = if (entry.needsAttention) colors.error else colors.primary,
                        style = MaterialTheme.typography.labelLarge)
                }
                Text(buildList {
                    if (entry.planId.isNotEmpty()) add("游戏日 ${entry.date}")
                    if (entry.rounds > 1) add("计划 ${entry.rounds} 轮")
                    if (entry.step > 0) add("第 ${entry.step} 步")
                    if (entry.optionalSteps > 0 && entry.state == TaskState.VERIFIED) add("可选跳过 ${entry.optionalSteps} 步")
                    if (entry.updatedAt > entry.startedAt) add(elapsed(entry.updatedAt - entry.startedAt))
                }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (entry.reason.isNotBlank()) Text(entry.reason, style = MaterialTheme.typography.bodyMedium)
                if (entry.state == TaskState.REVIEW) {
                    val resolution = records.lastOrNull { it.runId == entry.runId && it.sameTask(entry) }
                    if (resolution?.state == TaskState.VERIFIED && resolution.detail == TaskDetail.ASSISTED)
                        Text("此后已由用户核实完成，保留原始异常记录。", style=MaterialTheme.typography.bodySmall)
                    if (resolution?.state == TaskState.PENDING)
                        Text("此后用户已允许重试。", style=MaterialTheme.typography.bodySmall)
                }
                if (entry.needsAttention) {
                    OutlinedButton(onClick = { open(entry) }) { Text("查看现场与诊断") }
                }
            }
        }
    }
}
