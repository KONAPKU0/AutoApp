package com.konpaku.autoapp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only explicit selections are persisted. A newly created flow never joins a batch silently. */
@Composable
fun BatchScreen(host: AutoApp, initialCheck: TaskRecord? = null, onReport: (() -> Unit)? = null) {
    val ledger = host.ledger
    val snapshot by ledger.snapshot.collectAsState()
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val time by produceState(Instant.now()) {
        while (true) {
            delay(30_000)
            value = Instant.now()
        }
    }
    var saving by remember { mutableStateOf(false) }
    var editingDay by remember { mutableStateOf<Game?>(null) }
    var review by remember { mutableStateOf(initialCheck?.takeIf { it.state == TaskState.REVIEW }) }
    var rerun by remember { mutableStateOf<List<BatchRun>?>(null) }
    var preview by remember { mutableStateOf<List<BatchRun>?>(null) }
    val ready = host.busy.isBlank() && !host.active && !saving
    val ordered = snapshot.ordered(host.flows)
    val ids = ordered.map { it.id }
    val selected = snapshot.selected.intersect(ids.toSet())
    val scripts = host.scripts.associateBy { it.id }
    val dates = ordered.associate { it.id to snapshot.setting(it.game).dateAt(time) }
    val gamesToAdd = host.games.filter { game -> ordered.none { it.game.pkg == game.pkg } }
    val today = ordered.filter { it.id in selected }.flatMap { plan ->
        val day = dates.getValue(plan.id)
        plan.todaysParts(day).map { snapshot.record(plan, day, it,scripts[it.scriptId])?.state ?: TaskState.PENDING }
    }
    val finished = today.count { it == TaskState.VERIFIED }
    val startup = ordered.filter { it.id in selected && it.launchId.isNotEmpty() &&
        it.todaysParts(dates.getValue(it.id)).isNotEmpty() }
        .mapNotNull { snapshot.record(it, dates.getValue(it.id), null,scripts[it.launchId])?.state }
    val errors = (today + startup).count { it == TaskState.FAILED }
    val uncertain = (today + startup).count { it == TaskState.REVIEW }

    fun save(block: () -> Unit) {
        if (host.active || saving || host.busy.isNotBlank()) return
        saving = true
        scope.launch {
            host.configuringBatch = true
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                host.notice = e.message ?: "无法保存托管设置"
            } finally {
                host.configuringBatch = false
                saving = false
            }
        }
    }
    fun start(mode: BatchMode) {
        if (!ready) return
        try {
            val runs = ledger.planBatch(host.flows, host.scripts, mode)
            when {
                runs.isEmpty() -> host.notice = when (mode) {
                    BatchMode.FAILED -> "没有可重试的失败任务"
                    BatchMode.REMAINING -> "当前没有可执行的剩余任务，请查看完成、暂缓和前置状态"
                    BatchMode.ALL -> "已选流程今天没有要执行的任务"
                }
                mode == BatchMode.ALL && runs.any { run -> run.items.any { item ->
                    item.part != null && snapshot.record(run.plan,run.date,item.part,item.script)?.state == TaskState.VERIFIED
                } } -> rerun = runs
                else -> host.runBatch(runs)
            }
        } catch (e: Exception) {
            host.notice = e.message ?: "无法开始托管"
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Surface(color = colors.primaryContainer, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("今日托管", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold)
                            if (onReport != null) TextButton(onClick = onReport) { Text("执行报告") }
                        }
                        Text("已验证 $finished / ${today.size} 项", style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(
                            progress = { if (today.isEmpty()) 0f else finished.toFloat() / today.size },
                            modifier = Modifier.fillMaxWidth())
                        Text("失败 $errors 项  ·  待核实 $uncertain 项  ·  已选 ${selected.size} 个流程",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("一次只运行一个游戏。先释放当前虚拟屏，再启动下一款。「继续未完成」跳过当前日或周内已验证的任务。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            snapshot.checkpoint?.takeUnless { host.active }?.let { ticket ->
                item { QueueRecoveryCard(host,ticket,ready) { review = it } }
            }
            item { ScheduleCard(host, ready, selected.size, time) }
            if (ordered.isNotEmpty()) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("运行顺序", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold)
                    TextButton(enabled = ready && selected.isNotEmpty(), onClick = {
                        try {
                            preview = ledger.planBatch(host.flows,host.scripts,BatchMode.REMAINING)
                        } catch (e: Exception) {
                            host.notice = e.message ?: "无法预览队列"
                        }
                    }) { Text("队列预览") }
                    TextButton(enabled = ready, onClick = {
                        val all = if (selected.size == ids.size) emptySet() else ids.toSet()
                        save { ledger.configure(ids, all) }
                    }) { Text(if (selected.size == ids.size) "取消全选" else "全选") }
                }
            }
            itemsIndexed(ordered, key = { _, plan -> "plan-" + plan.id }) { index, plan ->
                val date = dates.getValue(plan.id)
                val parts = plan.todaysParts(date)
                val day = snapshot.setting(plan.game)
                val issue = plan.problem(host.scripts,date)
                fun move(to: Int) {
                    if (to !in ids.indices) return
                    val reordered = ids.toMutableList().apply { add(to, removeAt(index)) }
                    save { ledger.configure(reordered, selected) }
                }
                Surface(shape = RoundedCornerShape(18.dp), color = colors.surface,
                    border = BorderStroke(1.dp, if (plan.id in selected) colors.primary else colors.outlineVariant)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = plan.id in selected, enabled = ready, onCheckedChange = { checked ->
                                save { ledger.configure(ids, if (checked) selected + plan.id else selected - plan.id) }
                            })
                            Column(Modifier.weight(1f)) {
                                Text("${index + 1}  ${plan.game.name}", style = MaterialTheme.typography.labelMedium,
                                    color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(plan.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { move(index - 1) }, enabled = ready && index > 0) {
                                Icon(Icons.Default.KeyboardArrowUp, "上移${plan.name}")
                            }
                            IconButton(onClick = { move(index + 1) }, enabled = ready && index < ids.lastIndex) {
                                Icon(Icons.Default.KeyboardArrowDown, "下移${plan.name}")
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${date.monthValue}月${date.dayOfMonth}日 周${"一二三四五六日"[date.dayOfWeek.value - 1]}  ·  " +
                                "${day.zone.ifBlank { "手机时区" }} ${day.resetHour} 时刷新",
                                Modifier.weight(1f).padding(start = 6.dp),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            TextButton(enabled = ready, onClick = { editingDay = plan.game }) { Text("设置") }
                        }
                        HorizontalDivider()
                        if (issue != null) Text(issue, Modifier.padding(6.dp), color = colors.error)
                        plan.parts.filter { it.eligible(date) && it.requiresId.isNotEmpty() && it !in parts }.forEach { row ->
                            val parent = plan.parts.find { it.id==row.requiresId }
                            Text("「${scripts[row.scriptId]?.name ?: "任务"}」暂不执行 · 前置「${scripts[parent?.scriptId]?.name ?: "任务"}」今天未安排",
                                Modifier.padding(6.dp),style=MaterialTheme.typography.bodySmall)
                        }
                        if (parts.isEmpty()) {
                            Text("今天没有启用的任务", Modifier.padding(8.dp), color = colors.onSurfaceVariant)
                        } else {
                            if (plan.launchId.isNotEmpty()) {
                                val startup = snapshot.record(plan,date,null,scripts[plan.launchId])
                                BatchTaskLine("启动 · " + (scripts[plan.launchId]?.name ?: "缺少脚本"),
                                    startup, ready) { review = it }
                            }
                            parts.forEach { part ->
                                val name = scripts[part.scriptId]?.name ?: "缺少脚本"
                                val dependency = plan.parts.firstOrNull { it.id == part.requiresId }
                                val title = buildString {
                                    append(name)
                                    scripts[part.scriptId]?.argumentSummary(part.arguments)?.takeIf { it.isNotBlank() }
                                        ?.let { append(" · $it") }
                                    if (part.weeklyReset != 0) append(" · " + resetLabel(part.weeklyReset))
                                    if (part.repeatCount > 1) append(" × ${part.repeatCount}")
                                    if (dependency != null) append(" · 需「${scripts[dependency.scriptId]?.name ?: "前置任务"}」已验证")
                                }
                                BatchTaskLine(title,
                                    snapshot.record(plan,date,part,scripts[part.scriptId]),ready) { review = it }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(listOfNotNull(if (day.skipGameOnError) "启动失败或维护可跳过" else "维护时暂停",
                                if (day.deferFromHome) "缺少主页入口可暂缓" else null).joinToString(" · "),
                                Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                            TextButton(enabled = ready, onClick = { host.openFlow(plan) }) { Text("编辑流程") }
                        }
                    }
                }
            }
            if (gamesToAdd.isNotEmpty()) item {
                Text("为其他游戏创建流程", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
                Text("单个脚本也能组成流程。添加后勾选，才会参与托管。", style = MaterialTheme.typography.bodySmall)
            }
            items(gamesToAdd, key = { "new-" + it.pkg }) { game ->
                OutlinedButton(enabled = ready, modifier = Modifier.fillMaxWidth(),
                    onClick = { host.newFlow(game) }) { Text("添加 ${game.name}") }
            }
            if (host.games.isEmpty()) item {
                Button(enabled = ready, onClick = { host.screen = "添加游戏" }) { Text("先添加游戏") }
            }
        }
        if (ordered.isNotEmpty()) Surface(tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                val enabled = ready && today.isNotEmpty()
                Button(enabled = enabled, onClick = { start(BatchMode.REMAINING) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (selected.isEmpty()) "请先勾选流程" else "继续未完成")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(enabled = enabled, onClick = { start(BatchMode.ALL) }) { Text("运行全部") }
                    TextButton(enabled = enabled, onClick = { start(BatchMode.FAILED) }) { Text("只重试失败") }
                }
            }
        }
    }

    preview?.let { runs ->
        AlertDialog(onDismissRequest = { preview = null }, title = { Text("继续未完成 · 队列预览") },
            text = {
                if (runs.isEmpty()) Text("当前没有可执行的剩余任务，请查看完成、暂缓和前置状态。")
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text("${runs.distinctBy { it.plan.game.pkg }.size} 款游戏 · ${runs.size} 个流程 · " +
                            "跳过已验证的 ${runs.sumOf { it.skipped.size }} 项", style = MaterialTheme.typography.bodySmall)
                    }
                    itemsIndexed(runs) { index, run ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${index+1}. ${run.plan.game.name} · ${run.plan.name}",fontWeight=FontWeight.Bold)
                            Text("游戏日 ${run.date}",color=colors.primary,style=MaterialTheme.typography.bodySmall)
                            run.items.forEach { item ->
                                val required = run.plan.parts.find { it.id == item.part?.requiresId }
                                Text(buildString {
                                    if (item.part == null) append("启动 · ")
                                    append(item.script.name)
                                    item.script.argumentSummary(item.part?.arguments.orEmpty()).takeIf { it.isNotBlank() }
                                        ?.let { append(" · $it") }
                                    if (item.rounds > 1) append(" × ${item.rounds}")
                                    if (item.script.recovery.maxMinutes > 0) append(" · 最长 ${item.script.recovery.maxMinutes} 分钟")
                                    if (required != null) append(" · 需「${scripts[required.scriptId]?.name ?: "前置任务"}」已验证")
                                }, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    item { Text("预览不会启动游戏。运行时按最新的游戏日期和验证记录重新计算。",
                        style=MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("完成") } })
    }
    editingDay?.let { game ->
        DaySettings(game, snapshot.setting(game), ready, { editingDay = null }) { updated ->
            save { ledger.setDay(game, updated) }
            editingDay = null
        }
    }
    review?.let { task ->
        AlertDialog(onDismissRequest = { review = null }, title = { Text("核实「${task.scriptName}」") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val inputs = task.effectiveInputs ?: task.positionArguments
                    if (inputs.isNotEmpty()) Text(inputs.entries.joinToString(" · ",prefix="核实目标 · ") { "${it.key} = ${it.value}" })
                    Text(task.reason.ifBlank { "上次未能确认操作结果。" })
                    if (task.completedRounds in 1 until task.rounds)
                        Text("已核实 ${task.completedRounds}/${task.rounds} 轮。如有托管断点，可先从今日页核对并保留进度。")
                    if (task.step > 0 && task.rounds==1)
                        Text("如需从已识别的页面续跑，请先去「执行报告 → 查看现场与诊断」检查断点。")
                    Text("请在游戏中核实领取和消耗情况。若允许重试，下次托管会从这个脚本的第一步开始。")
                    TextButton(enabled = ready, onClick = {
                        save { ledger.resolve(task, false) }
                        review = null
                    }) { Text("我已核实，可以重试") }
                }
            },
            confirmButton = { TextButton(enabled = ready, onClick = {
                save { ledger.resolve(task, true) }
                review = null
            }) { Text("已确认完成") } },
            dismissButton = { TextButton(onClick = { review = null }) { Text("暂不处理") } })
    }
    rerun?.let { runs ->
        AlertDialog(onDismissRequest = { rerun = null }, title = { Text("重新运行已完成的任务？") },
            text = { Text("所选流程包含当前日或周内已验证的任务。选择「运行全部」会再次执行这些脚本。") },
            confirmButton = { TextButton(enabled = ready, onClick = {
                rerun = null
                try {
                    ledger.validate(runs, host.flows, host.scripts)
                    host.runBatch(runs)
                } catch (e: Exception) { host.notice = e.message ?: "请重新选择" }
            }) { Text("运行全部") } },
            dismissButton = { TextButton(onClick = { rerun = null }) { Text("取消") } })
    }
}

@Composable
private fun BatchTaskLine(title: String, task: TaskRecord?, ready: Boolean, review: (TaskRecord) -> Unit) {
    val state = task?.state ?: TaskState.PENDING
    val colors = MaterialTheme.colorScheme
    val result = when (state) {
        TaskState.PENDING -> "待执行"
        TaskState.RUNNING -> if ((task?.step ?: 0) > 0) "第 ${task?.step} 步" else "执行中"
        TaskState.VERIFIED -> task?.outcomeText("已验证") ?: "已验证"
        TaskState.FAILED -> task?.outcomeText("失败") ?: "失败"
        TaskState.REVIEW -> "待核实"
        TaskState.SKIPPED -> task?.outcomeText("跳过") ?: "跳过"
    }
    val color = when (state) {
        TaskState.VERIFIED, TaskState.RUNNING -> colors.primary
        TaskState.REVIEW, TaskState.FAILED -> colors.error
        else -> colors.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (task != null && (state == TaskState.FAILED || state == TaskState.REVIEW || task.branchLabel() != null)) {
                Text(task.reason, style = MaterialTheme.typography.bodySmall, color = color,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (task != null && state == TaskState.REVIEW) {
            TextButton(enabled = ready, onClick = { review(task) }) { Text("核实结果") }
        } else Text(result, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun DaySettings(game: Game, day: GameDay, ready: Boolean, close: () -> Unit, save: (GameDay) -> Unit) {
    var zone by remember { mutableStateOf(day.zone) }
    var hour by remember { mutableStateOf(day.resetHour.toString()) }
    var skip by remember { mutableStateOf(day.skipGameOnError) }
    var defer by remember { mutableStateOf(day.deferFromHome) }
    val zoneValid = zone.isBlank() || runCatching { ZoneId.of(zone.trim()) }.isSuccess
    val valid = (hour.toIntOrNull() ?: -1) in 0..23 && zoneValid
    AlertDialog(onDismissRequest = close, title = { Text(game.name) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("此游戏的全部流程共用下列设置。刷新时间决定当天日期和星期，不会定时启动。")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("手机" to "", "中国" to "Asia/Shanghai", "日本" to "Asia/Tokyo").forEach { (label, id) ->
                    FilterChip(selected = zone == id, onClick = { zone = id }, label = { Text(label) })
                }
            }
            OutlinedTextField(zone, { zone = it.take(64) }, singleLine = true, isError = !zoneValid,
                label = { Text("时区（留空跟随手机）") })
            OutlinedTextField(hour, { hour = it.filter { c -> c in '0'..'9' }.take(2) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text("每日刷新整点（0 至 23）") })
            if (!valid) Text("请填写有效时区和刷新整点", color = MaterialTheme.colorScheme.error)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("启动失败等异常时跳过本游戏", Modifier.weight(1f))
                Switch(checked = skip, onCheckedChange = { skip = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("主页缺少入口时先处理其他游戏", Modifier.weight(1f))
                Switch(checked=defer,onCheckedChange={defer=it})
            }
            Text("需在预览中设为主页。仅托管脚本首个目标按默认策略超时、尚未触控且连续两次确认主页时生效。当前任务记为失败，本游戏剩余任务留待重试。已发送的操作不会因这个设置自动跳过。",
                style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(enabled = valid && ready, onClick = {
        save(GameDay(zone.trim(), hour.toInt(), skip, defer))
    }) { Text("保存") } }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
