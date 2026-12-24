package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import kotlinx.coroutines.delay

private val endClock = DateTimeFormatter.ofPattern("HH:mm")
private fun durationLabel(ms: Long): String {
    val seconds = (ms + 999L) / 1_000L
    return when {
        seconds < 60 -> "$seconds 秒"
        seconds < 3600 -> "${seconds / 60} 分" + if (seconds % 60 > 0) " ${seconds % 60} 秒" else ""
        else -> "${seconds / 3600} 小时 ${seconds / 60 % 60} 分"
    }
}

@Composable
internal fun TodayScreen(host: AutoApp, check: (TaskRecord) -> Unit) {
    val ledger by host.ledger.snapshot.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    val now by produceState(Instant.now(),host.active,refresh) {
        while (true) {
            value = Instant.now()
            delay(if (host.active) 5_000L else 30_000L)
        }
    }
    val board = remember(ledger,host.flows,host.scripts,now) { todayBoard(ledger,host.flows,host.scripts,now) }
    val colors = MaterialTheme.colorScheme
    var detail by remember { mutableStateOf<TaskRecord?>(null) }
    var chooseRecording by remember { mutableStateOf(false) }
    if (chooseRecording) QuickRecording(host) { chooseRecording=false }
    var opened by rememberSaveable { mutableStateOf("") }
    var problemsOnly by rememberSaveable { mutableStateOf(false) }
    val issueRows=board.rows.filter { it.attention }
    val filterIssues=problemsOnly && issueRows.isNotEmpty()
    val ready = !host.active && host.busy.isBlank() && !host.configuringBatch && !host.preparingAlarm
    fun run() {
        if (!ready) return
        try {
            val runs = host.ledger.planBatch(host.flows,host.scripts,BatchMode.REMAINING)
            require(board.matches(runs)) { "游戏日期或任务已变化，已刷新，请重新查看" }
            host.runBatch(runs)
        } catch (e: Exception) {
            refresh++
            host.notice = e.message ?: "无法开始托管"
        }
    }
    val primary = when {
        host.active -> if (host.game == null) "执行中" else "查看游戏画面"
        board.canContinueOthers -> "执行其他游戏"
        board.checks.isNotEmpty() -> "核实任务结果"
        board.waitingOnly || board.total > 0 && board.remaining == 0 -> "查看执行报告"
        board.remaining > 0 -> "执行剩余日常"
        host.games.isEmpty() -> "添加第一款游戏"
        host.scripts.isEmpty() -> "录制第一个脚本"
        host.flows.isEmpty() -> "编排第一个流程"
        board.selected == 0 -> "选择托管流程"
        else -> "查看托管安排"
    }
    val action: () -> Unit = {
        when {
            host.active -> { if (host.game != null) host.screen = "预览" }
            board.canContinueOthers -> run()
            board.checks.isNotEmpty() -> check(board.checks.first())
            board.waitingOnly || board.total > 0 && board.remaining == 0 -> host.screen = "执行报告"
            board.remaining > 0 -> run()
            host.games.isEmpty() -> host.screen = "添加游戏"
            host.scripts.isEmpty() -> chooseRecording = true
            host.flows.isEmpty() -> host.screen = "流程"
            else -> host.screen = "托管"
        }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=16.dp,vertical=8.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        item {
            TodayHeader(board,primary,ready || host.active && host.game != null,action)
        }
        if (issueRows.isNotEmpty()) item {
            OutlinedCard(onClick={problemsOnly=!problemsOnly},modifier=Modifier.widthIn(max=680.dp).fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("需要处理 · ${issueRows.size} 项",style=MaterialTheme.typography.titleMedium,
                        color=colors.error)
                    val issue=issueRows.first()
                    Text("${issue.plan.game.name} · ${issue.title}"+
                        (issue.record?.step?.takeIf { it>0 }?.let { " · 第 $it 步" } ?: ""),maxLines=2)
                    Text(if(filterIssues) "收起待办，显示全部游戏" else "展开全部待办与异常现场",color=colors.primary)
                }
            }
        }
        if (filterIssues) items(issueRows.size) { i ->
            val row=issueRows[i]
            Column {
                Text(row.plan.game.name,style=MaterialTheme.typography.labelLarge)
                TodayLine(row,ready,inspect={ detail=it },check=check)
            }
        }
        ledger.checkpoint?.takeUnless { host.active }?.let { ticket ->
            item { QueueRecoveryCard(host,ticket,ready,check) }
        }
        if (!host.active && host.scripts.isNotEmpty()) item {
            QuickActions(host,ledger,ready,{ chooseRecording=true }) { detail=it }
        }
        item { VersionReviewCard(host) }
        item {
            Row(Modifier.widthIn(max=680.dp).fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                TextButton({ host.screen = "流程" }) { Text("编排流程") }
                TextButton({ host.screen = "脚本" }) { Text("脚本库") }
                TextButton({ host.screen = "执行报告" }) { Text("执行报告") }
            }
        }
        board.latest?.takeIf { !host.active }?.let { run ->
            item {
                Surface(onClick = { host.screen = "执行报告" },color=colors.surface,
                    shape=RoundedCornerShape(18.dp),modifier=Modifier.widthIn(max=680.dp).fillMaxWidth()) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        val end = endClock.format(Instant.ofEpochMilli(run.end).atZone(ZoneId.systemDefault()))
                        Text("最近一次 · $end 结束" + (run.duration?.takeIf { it > 0 }?.let { " · 用时 ${durationLabel(it)}" } ?: ""),
                            style=MaterialTheme.typography.labelLarge,color=colors.onSurfaceVariant)
                        val summary = run.items.batchCaption().ifBlank { "本次未完成日常" }
                        Text(summary +
                            if (run.interrupted > 0) "  ·  异常 ${run.interrupted} 项" else "",
                            style=MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        if (!filterIssues && board.games.isNotEmpty()) item {
            Row(Modifier.widthIn(max=680.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("今日游戏",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                TextButton({ host.screen="托管" }) { Text("管理托管") }
            }
        }
        if (!filterIssues) board.games.forEach { group ->
            val pkg = group.game.pkg
            val expanded = if (opened.isEmpty()) board.games.size == 1 && group.total<=8 else opened == pkg
            item(key = "game-$pkg") {
                TodayGameCard(host,group,expanded) { opened = if (expanded) "-" else pkg }
            }
            if (expanded) items(group.rows.size) { i ->
                val row = group.rows[i]
                TodayLine(row,ready,inspect = { detail = it },check = check)
            } else group.issue?.record?.let { failure ->
                item {
                    Row(Modifier.widthIn(max=680.dp).fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                        TextButton({ detail = failure }) { Text("查看异常现场") }
                        if (failure.state == TaskState.REVIEW)
                            TextButton({ check(failure) }, enabled=ready) { Text("核实结果") }
                    }
                }
            }
        }
    }
    detail?.let { record ->
        val script = host.scripts.singleOrNull { it.id == record.scriptId && it.game.pkg == record.pkg }
        FailureDetails(host,record,script) { detail = null }
    }
}

@Composable
private fun TodayHeader(board: TodayBoard, primary: String, enabled: Boolean, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(color=colors.primaryContainer,contentColor=colors.onPrimaryContainer,shape=RoundedCornerShape(26.dp),
        modifier=Modifier.widthIn(max=680.dp).fillMaxWidth()) {
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(15.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Text("今日日常",style=type.titleMedium)
                    val title = when {
                        board.selected == 0 -> "还没有托管流程"
                        board.total == 0 -> "今天没有安排"
                        board.checks.isNotEmpty() -> "待核实 ${board.checks.size} 项"
                        board.waitingOnly -> "已暂缓 ${board.waiting} 项"
                        board.remaining == 0 && board.failures == 0 -> "全部已验证"
                        board.remaining == 0 -> "请检查启动异常"
                        else -> "还剩 ${board.remaining} 项"
                    }
                    Text(title,style=type.headlineSmall,fontWeight=FontWeight.Bold)
                    val info = when {
                        board.selected == 0 -> "选择流程后，可在这里一键执行。"
                        board.total == 0 -> "已按各游戏的重置时间和执行日期筛选。"
                        board.canContinueOthers -> "待核实的游戏将保留，其余游戏按顺序运行。"
                        board.checks.isNotEmpty() -> "确认上次结果后才能继续。"
                        board.waitingOnly -> board.waitingNote ?: "等待前置任务"
                        board.failures > 0 -> "${board.failures} 项异常，展开游戏查看原因"
                        board.remaining == 0 -> "${board.games.size} 款游戏 · 已验证 ${board.verified} 项"
                        board.remainingMs == null -> "已验证 ${board.verified} 项 · 暂无完整耗时记录"
                        else -> "已验证 ${board.verified} 项 · 预计还需 ${durationLabel(board.remainingMs)}"
                    }
                    Text(info,style=type.bodySmall)
                }
                if (board.total > 0) Box(Modifier.size(82.dp),contentAlignment=Alignment.Center) {
                    CircularProgressIndicator(progress={ board.verified.toFloat()/board.total },
                        modifier=Modifier.fillMaxSize(),color=colors.primary,strokeWidth=7.dp,
                        trackColor=colors.onPrimaryContainer.copy(alpha=.12f))
                    Text("${board.verified}/${board.total}",style=type.titleSmall,maxLines=1,fontWeight=FontWeight.Bold)
                }
            }
            Button(action,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=50.dp)) {
                Text(primary,style=type.titleMedium)
            }
        }
    }
}

private val TodayTask.caption: String get() = when (state) {
    TaskState.VERIFIED -> record?.outcomeText("已验证") ?: "已验证"
    TaskState.PENDING -> "待执行"
    TaskState.SKIPPED -> record?.outcomeText("已跳过") ?: "已跳过"
    TaskState.FAILED -> record?.outcomeText("失败") ?: "失败"
    TaskState.REVIEW -> "待核实"
    TaskState.RUNNING -> record?.step?.takeIf { it>0 }?.let { "第 $it 步" } ?: "执行中"
}

@Composable
private fun TodayGameCard(host: AutoApp, group: TodayGame, expanded: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick=toggle,color=colors.surface,shape=RoundedCornerShape(20.dp),
        modifier=Modifier.widthIn(max=680.dp).fillMaxWidth()) {
        Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            GameIcon(host,group.game.pkg)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(group.game.name,maxLines=1,overflow=TextOverflow.Ellipsis,
                    style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                val next = group.next
                Text(next?.let { "${it.caption} · ${it.title}" } ?: "已全部验证",
                    style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis,
                    color=if (next?.attention == true) colors.error else colors.onSurfaceVariant)
            }
            Text("${group.done}/${group.total}",color=colors.primary,style=MaterialTheme.typography.titleSmall)
            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                if (expanded) "收起任务" else "展开任务",tint=colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun TodayLine(row: TodayTask, ready: Boolean, inspect: (TaskRecord)->Unit, check: (TaskRecord)->Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(color=colors.surface,shape=RoundedCornerShape(14.dp),modifier=Modifier.widthIn(max=680.dp).fillMaxWidth()) {
        Column(Modifier.padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            val detail = when {
                row.part == null -> " · 启动"
                row.part.weeklyReset == 0 -> ""
                else -> " · " + resetLabel(row.part.weeklyReset) +
                    (row.record?.takeIf { it.date != row.date.toString() }?.let { " · ${it.date}" } ?: "")
            }
            Text(row.plan.name + detail,style=type.labelMedium,color=colors.onSurfaceVariant)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(row.title + if (row.rounds > 1) " × ${row.rounds}" else "",style=type.titleSmall,modifier=Modifier.weight(1f))
                Text(row.caption,style=type.labelLarge,color=if (row.attention) colors.error else colors.primary)
            }
            if (row.record?.branchLabel() != null)
                Text(row.record.reason,style=type.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
            else if (row.deferred && row.state != TaskState.VERIFIED)
                Text("等待前置任务",style=type.bodySmall)
            row.record?.takeIf { it.needsAttention }?.let { record ->
                if (record.reason.isNotBlank()) Text(record.reason,style=type.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                Row {
                    TextButton({ inspect(record) }) { Text("查看异常现场") }
                    if (row.state == TaskState.REVIEW) TextButton({ check(record) },enabled=ready) { Text("核实结果") }
                }
            }
        }
    }
}
