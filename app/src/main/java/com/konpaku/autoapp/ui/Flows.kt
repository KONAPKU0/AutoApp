package com.konpaku.autoapp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.OfflineSimulation
import com.konpaku.autoapp.engine.TrialSection
import java.time.LocalDate
import kotlinx.coroutines.delay

private const val WEEK = "一二三四五六日"
private val everyDay = (1..7).toSet()
private val weekdays = (1..5).toSet()
private val weekend = setOf(6, 7)
private val presets = listOf(everyDay, weekdays, weekend)

private fun dayLabel(days: Set<Int>): String = when (days) {
    everyDay -> "每天"
    weekdays -> "工作日"
    weekend -> "周末"
    else -> days.sorted().joinToString("、", prefix = "周") { WEEK.getOrNull(it - 1)?.toString() ?: "?" }
}

@Composable
private fun currentDay(host: AutoApp, game: Game): LocalDate {
    // Refresh a screen left open overnight. The player separately fixes the day at launch.
    val settings by host.ledger.snapshot.collectAsState()
    val day by produceState(host.ledger.dateFor(game), game, settings.setting(game)) {
        while (true) {
            value = host.ledger.dateFor(game)
            delay(30_000)
        }
    }
    return day
}

@Composable
fun Flows(host: AutoApp) {
    var chooseGame by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val newFlow: () -> Unit = {
        when (host.games.size) {
            0 -> host.screen = "添加游戏"
            1 -> host.newFlow(host.games.first())
            else -> chooseGame = true
        }
    }
    LazyColumn(
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("我的流程", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold)
                TextButton(onClick = newFlow) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Text(if (host.games.isEmpty()) "添加游戏" else "新建流程")
                }
            }
        }
        if (host.flows.isEmpty()) item {
            Surface(shape = RoundedCornerShape(22.dp), color = colors.primaryContainer) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("分开录，一起跑", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("选好录制过的脚本，排好日常和活动的顺序。点一次运行，就会依次执行今天启用的脚本。")
                    Button(onClick = newFlow) { Text(if (host.games.isEmpty()) "先添加游戏" else "创建第一个流程") }
                }
            }
        }
        items(host.flows, key = { it.id }) { plan ->
            Surface(shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(plan.game.name, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    FlowRow(host, plan)
                }
            }
        }
        if (host.flows.isNotEmpty()) item {
            Caption("点流程名称调整顺序、日期或前置任务。每次由你手动启动。", Modifier.padding(4.dp))
        }
    }
    if (chooseGame) {
        AlertDialog(onDismissRequest = { chooseGame = false }, title = { Text("选择游戏") },
            text = {
                LazyColumn {
                    items(host.games, key = { it.pkg }) { game ->
                        Column(Modifier.fillMaxWidth().clickable {
                            chooseGame = false
                            host.newFlow(game)
                        }.padding(vertical = 14.dp)) {
                            Text(game.name, fontWeight = FontWeight.SemiBold)
                            Caption("${game.width} × ${game.height}  ·  ${game.dpi} DPI")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chooseGame = false }) { Text("取消") } })
    }
}

@Composable
fun FlowRow(host: AutoApp, plan: FlowPlan) {
    val today = currentDay(host,plan.game)
    val count = plan.todaysParts(today).size
    val issue = plan.problem(host.scripts,today)
    val colors = MaterialTheme.colorScheme
    val result = host.flowLast[plan.id].orEmpty()
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "编辑流程") { host.openFlow(plan) }
        .padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(plan.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(issue ?: "今天 $count 项 · 共 ${plan.parts.size} 项", style = MaterialTheme.typography.bodySmall,
                color = if (issue != null) colors.error else colors.primary)
            if (result.isNotBlank()) Caption(result)
        }
        IconButton(onClick = { host.openFlow(plan) }) {
            Icon(Icons.Default.Edit, "编辑流程「${plan.name}」", Modifier.size(18.dp))
        }
        Button(enabled = issue == null && count > 0 && !host.active && host.busy.isBlank(),
            onClick = { host.playFlow(plan) }, contentPadding = PaddingValues(horizontal = 13.dp)) {
            Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
            Text("运行")
        }
    }
}

@Composable
private fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun PartRow(index: Int, plan: FlowPlan, part: FlowPart, script: Script?, eligible: Boolean, ready: Boolean, today:LocalDate,
                    saved: Boolean,
                    onMove: (Int) -> Unit, onToggle: (Boolean) -> Unit, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val name = script?.name ?: "脚本已移除"
    val state = when {
        !part.enabled -> "已停用"
        eligible && part.requiresId.isNotEmpty() -> "今天按条件运行"
        eligible -> "今天运行"
        part.requiresId.isNotEmpty() && part.eligible(today) -> "前置任务今天未安排"
        else -> "今天跳过"
    }
    Surface(shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).background(if (eligible) colors.primaryContainer else colors.surfaceVariant,
                    CircleShape), contentAlignment = Alignment.Center) {
                    Text("${index + 1}", color = if (eligible) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f).clickable(enabled = ready, onClickLabel = "更换脚本") { open("replace") }
                    .padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (part.enabled) colors.onSurface else colors.onSurfaceVariant)
                        Icon(Icons.Default.ArrowDropDown, null, tint = colors.onSurfaceVariant)
                    }
                    Text("$state · ${part.repeatCount} 次", style = MaterialTheme.typography.bodySmall,
                        color = if (eligible) colors.primary else colors.onSurfaceVariant)
                }
                Switch(checked = part.enabled, onCheckedChange = onToggle, enabled = ready,
                    modifier = Modifier.semantics { contentDescription = "启用$name" })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Caption(script?.argumentSummary(part.arguments).orEmpty(),Modifier.weight(1f))
                TextButton({open("trial")},enabled=ready && saved && script?.steps?.any { it.enabled } == true) {
                    Text(if (saved) "区间试跑 / 回测" else "保存流程后可试跑")
                }
            }
            val condition = part.conditionLabel(plan)
            if (condition.isNotEmpty()) Caption(condition, Modifier.padding(start = 4.dp, bottom = 6.dp))
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = ready, onClickLabel = "日期、次数与前置任务") {
                    open("settings")
                }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.DateRange, null, Modifier.size(18.dp), tint = colors.primary)
                    Text(dayLabel(part.days) + if (condition.isBlank()) "" else " · 有条件",
                        Modifier.padding(start = 5.dp).weight(1f, fill = false),
                        style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp), tint = colors.primary)
                }
                IconButton(onClick = { onMove(-1) }, enabled = ready && index > 0) {
                    Icon(Icons.Default.KeyboardArrowUp, "上移$name")
                }
                IconButton(onClick = { onMove(1) }, enabled = ready && index < plan.parts.lastIndex) {
                    Icon(Icons.Default.KeyboardArrowDown, "下移$name")
                }
                IconButton(onClick = { open("remove") }, enabled = ready) {
                    Icon(Icons.Default.Close, "移除$name", Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ChooseScript(plan: FlowPlan, scripts: List<Script>, launch: Boolean, replacing: Boolean,
                         close: () -> Unit, onRecord: () -> Unit, onChoose: (String) -> Unit) {
    val candidates = scripts.filter { script ->
        script.game.compatibleWith(plan.game) && script.steps.isNotEmpty() &&
            if (launch) plan.parts.none { it.scriptId == script.id } else script.id != plan.launchId
    }
    var search by rememberSaveable { mutableStateOf("") }
    var onlyShared by rememberSaveable { mutableStateOf(false) }
    val filtered = candidates.filter { (!onlyShared || it.shared) && it.name.contains(search.trim(),ignoreCase=true) }
        .sortedByDescending { it.shared }
    val colors = MaterialTheme.colorScheme
    val title = when {
        launch -> "启动后先运行"
        replacing -> "更换脚本"
        else -> "添加脚本"
    }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Caption("${plan.game.name} · ${plan.game.width} × ${plan.game.height} · ${plan.game.dpi} DPI")
            if (candidates.any { it.shared }) {
                FilterChip(selected=onlyShared,onClick={ onlyShared = !onlyShared },
                    label={ Text("只看公共步骤组") })
                Caption("流程引用同一份脚本，修改后所有引用它的流程都会更新。")
            }
            if (candidates.size > 5) {
                OutlinedTextField(search, { search = it }, singleLine = true, label = { Text("搜索脚本") },
                    leadingIcon = { Icon(Icons.Default.Search, null) })
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                if (launch) item {
                    Row(Modifier.fillMaxWidth().clickable { onChoose("") }.padding(vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("不指定，直接按顺序运行", Modifier.weight(1f), color = colors.primary)
                        if (plan.launchId.isEmpty()) Icon(Icons.Default.Check, "已选", tint = colors.primary)
                    }
                    HorizontalDivider()
                }
                items(filtered, key = { it.id }) { script ->
                    Row(Modifier.fillMaxWidth().clickable { onChoose(script.id) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(script.name, fontWeight = FontWeight.SemiBold)
                            val marker = if (plan.parts.any { it.scriptId == script.id }) " · 已在流程中" else ""
                            Caption((if (script.shared) "公共步骤组 · " else "") + "${script.steps.size} 步$marker")
                        }
                        if (launch && plan.launchId == script.id) Icon(Icons.Default.Check, "已选", tint = colors.primary)
                    }
                }
                if (filtered.isEmpty()) item {
                    Caption(when {
                        search.isNotBlank() -> "没有找到这个脚本。"
                        launch -> "没有其他可选脚本。已排入执行顺序的脚本不会重复出现在这里。"
                        else -> "暂无符合游戏和画面配置的脚本。已经指定先运行的脚本不会重复出现在这里。"
                    }, Modifier.padding(vertical = 12.dp))
                }
            }
            if (!replacing) Caption(if (launch) "录制时请先确认账号已登录，再演示如何进入主页。"
                else "录制新脚本时，先在预览里到达起始页面，再点「开始录制」。")
        }
    }, confirmButton = {
        if (!replacing) TextButton(onClick = onRecord) { Text("录制新脚本") }
    }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

@Composable
private fun WeekDays(selected: Set<Int>, preview: Boolean, choose: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        for (day in 1..7) {
            val checked = day in selected
            val symbol = WEEK[day - 1].toString()
            val label = if (preview) "预览周$symbol" else "周$symbol"
            Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(RoundedCornerShape(13.dp))
                .background(if (checked) colors.primary else colors.surfaceVariant)
                .semantics { contentDescription = label }
                .toggleable(value = checked, role = if (preview) Role.RadioButton else Role.Checkbox) { choose(day) },
                contentAlignment = Alignment.Center) {
                Text(symbol, color = if (checked) colors.onPrimary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PartSettings(part: FlowPart, name: String, plan: FlowPlan, scripts: Map<String,Script>, today: LocalDate,
                         ledger: LedgerSnapshot, close: () -> Unit, save: (FlowPart) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var days by remember(part.id) { mutableStateOf(part.days) }
    var count by rememberSaveable(part.id) { mutableStateOf(part.repeatCount.toString()) }
    val number = count.toIntOrNull() ?: 0
    var draft by remember(part.id) { mutableStateOf(part) }
    val problem = scripts[part.scriptId]?.parameterProblem(draft.arguments) ?: draft.calendar.problem() ?: if (draft.requiresId.isNotEmpty() &&
        plan.parts.takeWhile { it.id != part.id }.none { it.id == draft.requiresId }) "请选择排在此项前面的任务" else null
    AlertDialog(onDismissRequest = close, title = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("每周几执行", fontWeight = FontWeight.SemiBold)
                WeekDays(days, false) { days = if (it in days) days - it else days + it }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    presets.forEach { option ->
                        TextButton(onClick = { days = option }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Text(dayLabel(option), fontWeight = if (days == option) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
                if (days.isEmpty()) Text("至少选择一天", color = colors.error)
                HorizontalDivider()
                Text("运行次数", fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = number > 1, onClick = { count = (number - 1).toString() }) { Text("−") }
                    OutlinedTextField(count, { count = it.filter { c -> c in '0'..'9' }.take(2) },
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center))
                    OutlinedButton(enabled = number < 99, onClick = { count = (number + 1).toString() }) { Text("+") }
                }
                if (number !in 1..99) Text("请输入 1 到 99 的次数", color = colors.error)
                Caption(if (part.enabled) "手动和托管都按游戏日筛选。同一个脚本可以在不同位置设置不同条件。"
                    else "这个位置目前已停用，打开开关后才会执行。")
                scripts[part.scriptId]?.let { script ->
                    ArgumentFields(script,draft.arguments) { draft = draft.copy(arguments=it) }
                    if (part.arguments != draft.arguments && problem == null &&
                        script.effectiveArguments(part.arguments) != script.effectiveArguments(draft.arguments)) {
                        fun progress(slot:FlowPart):String {
                            val r = ledger.record(plan,today,slot,script) ?: return "本周期尚未执行"
                            return when {
                                r.state == TaskState.REVIEW -> "需先核实上次操作"
                                r.state == TaskState.VERIFIED -> "已完成"
                                r.completedRounds > 0 -> "已核实 ${r.completedRounds}/${r.rounds} 轮"
                                r.state == TaskState.FAILED -> "上次失败"
                                else -> r.branchLabel() ?: "待执行"
                            }
                        }
                        Caption("原目标${progress(part)}，新目标${progress(draft.copy(repeatCount=number.coerceIn(1,99)))}。切回原目标会恢复原进度。")
                    }
                }
                FlowConditions(draft,plan,scripts,today) { draft = it }
                if (problem != null) Text(problem, color = colors.error)
            }
        }, confirmButton = {
            TextButton(enabled = days.isNotEmpty() && number in 1..99 && problem == null, onClick = {
                save(draft.copy(days = days, repeatCount = number))
            }) { Text("确定") }
        }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

@Composable
private fun WeekPreview(host: AutoApp, plan: FlowPlan, scripts: Map<String, Script>, today: LocalDate, close: () -> Unit) {
    val weekday = today.dayOfWeek.value
    var day by rememberSaveable(plan.id) { mutableIntStateOf(weekday) }
    var week by rememberSaveable(plan.id) { mutableIntStateOf(0) }
    val date = today.plusWeeks(week.toLong()).plusDays((day - weekday).toLong())
    val parts = plan.todaysParts(date)
    val issue = plan.problem(scripts.values.toList(),date)
    val checks = remember(plan,scripts,date) { mutableStateMapOf<String,String>() }
    var checking by remember(plan,scripts,date) { mutableStateOf(false) }
    LaunchedEffect(plan,scripts,date,checking) {
        if (checking) {
            for (edge in plan.connections(scripts.values.toList(),date)) {
                checks[edge.toPartId] = OfflineSimulation(edge.previous,host.store,host.vision).handoff(edge.next)
            }
            checking = false
        }
    }
    val colors = MaterialTheme.colorScheme
    AlertDialog(onDismissRequest = close, title = { Text("一周预览") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick = { week-- }) { Text("上周") }
                TextButton(onClick = { week = 0; day = weekday }) { Text("今天") }
                TextButton(onClick = { week++ }) { Text("下周") }
            }
            WeekDays(setOf(day), true) { day = it }
            Text("$date 周${WEEK[day - 1]}" + (if (today == date) " · 今天" else "") + " · ${parts.size} 项",
                color = colors.primary, fontWeight = FontWeight.SemiBold)
            if (issue != null) Text(issue,color=colors.error)
            else if (parts.size > 1 || parts.isNotEmpty() && plan.launchId.isNotEmpty())
                TextButton({checks.clear();checking=true},enabled=!checking && !host.active) {
                    Text(if (checking) "正在检查衔接…" else "用本地样图检查衔接")
                }
            if (parts.isEmpty()) Text("这天没有要执行的脚本，不会启动游戏。")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Caption("打开游戏" + if (plan.launchId.isEmpty()) "" else " → " +
                        (scripts[plan.launchId]?.name ?: "脚本已移除"))
                }
                itemsIndexed(parts, key = { _, it -> it.id }) { i, part ->
                    if (i > 0 || plan.launchId.isNotEmpty()) Caption("↓ " + (checks[part.id] ?: "衔接未验证"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}.  ", color = colors.primary, fontWeight = FontWeight.Bold)
                        Column(Modifier.weight(1f)) {
                            Text(scripts[part.scriptId]?.name ?: "脚本已移除")
                            scripts[part.scriptId]?.argumentSummary(part.arguments)?.takeIf { it.isNotBlank() }
                                ?.let { Caption(it) }
                            if (part.requiresId.isNotEmpty()) Caption("需上方第 ${parts.indexOfFirst { it.id == part.requiresId } + 1} 项已验证")
                        }
                        Caption("× ${part.repeatCount}")
                    }
                }
            }
            Caption("样图仅检查相邻项，不操作游戏。实际顺序还取决于前置结果及当天进度。")
        }
    }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}

@Composable
fun FlowEditor(host: AutoApp, initial: FlowPlan) {
    val colors = MaterialTheme.colorScheme
    val today = currentDay(host,initial.game)
    val saved = host.flows.firstOrNull { it.id == initial.id }
    val changed = saved != initial
    val ready = host.busy.isBlank() && !host.active
    val issue = initial.problem(host.scripts,today)
    val warning = if (issue == null) initial.problem(host.scripts) else null
    val todayIds = initial.todaysParts(today).map { it.id }.toSet()
    val todayCount = todayIds.size
    val scripts = remember(host.scripts) { host.scripts.associateBy { it.id } }
    var dialog by rememberSaveable(initial.id) { mutableStateOf("") }
    var selected by rememberSaveable(initial.id) { mutableStateOf("") }
    val list = rememberLazyListState()
    var previousSize by rememberSaveable(initial.id) { mutableIntStateOf(saved?.parts?.size ?: 0) }
    LaunchedEffect(initial.id, initial.parts.size) {
        val appended = initial.parts.size > previousSize
        previousSize = initial.parts.size
        if (appended) {
            // The name, startup option and execution order heading precede the script rows.
            val index = 3 + initial.parts.lastIndex
            val viewport = list.layoutInfo
            val row = viewport.visibleItemsInfo.firstOrNull { it.index == index }
            if (row == null || row.offset + row.size > viewport.viewportEndOffset) {
                list.animateScrollToItem(index)
            }
        }
    }
    val close = { dialog = "" }
    fun update(p: FlowPlan) { host.draftFlow = p }
    fun replace(part: FlowPart) {
        update(initial.copy(parts = initial.parts.map { if (it.id == part.id) part else it }))
    }
    fun move(id: String, direction: Int) {
        val plan = host.draftFlow ?: return
        val parts = plan.parts.toMutableList()
        val index = parts.indexOfFirst { it.id == id }
        if (index < 0 || index + direction !in parts.indices) return
        parts.add(index + direction, parts.removeAt(index))
        update(plan.copy(parts = parts))
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(initial.game.name, Modifier.weight(1f), color = colors.primary, fontWeight = FontWeight.SemiBold)
                        Caption("${initial.game.width} × ${initial.game.height}")
                    }
                    OutlinedTextField(initial.name, { update(initial.copy(name = it.take(48))) },
                        Modifier.fillMaxWidth(), label = { Text("流程名称") }, singleLine = true, enabled = ready,
                        shape = RoundedCornerShape(15.dp))
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(colors.primaryContainer).clickable { dialog = "preview" }
                        .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("周${WEEK[today.dayOfWeek.value - 1]} · 今天 $todayCount 项", Modifier.weight(1f),
                            style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
                        Text("一周预览", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.primary)
                    }
                }
            }
            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Home, null, Modifier.size(21.dp), tint = colors.primary)
                        Spacer(Modifier.width(6.dp))
                        Text("启动后先运行", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Caption("可选")
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable(enabled = ready) {
                        dialog = "launch"
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (initial.launchId.isEmpty()) "未选择" else scripts[initial.launchId]?.name ?: "脚本已移除",
                            Modifier.weight(1f), fontWeight = FontWeight.Medium)
                        Text(if (initial.launchId.isEmpty()) "选择脚本" else "更换",
                            style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.primary)
                    }
                    Caption(if (initial.launchId.isEmpty()) "会自动打开游戏。留空时直接按下方顺序运行。"
                        else "自动打开游戏后，先运行一次这个脚本，再按下方顺序执行。")
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("执行顺序", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    TextButton(onClick = { dialog = "add" }, enabled = ready) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Text("添加脚本")
                    }
                }
                Caption("每个脚本都会完整运行。建议从主页录制并回到主页，方便调换顺序。", Modifier.padding(horizontal = 4.dp))
            }
            itemsIndexed(initial.parts, key = { _, part -> part.id }) { index, part ->
                Box(Modifier.animateItem()) {
                    PartRow(index, initial, part, scripts[part.scriptId], part.id in todayIds,
                        ready, today, !changed, onMove = { move(part.id, it) }, onToggle = { replace(part.copy(enabled = it)) },
                        open = { action -> selected = part.id; dialog = action })
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (initial.parts.isNotEmpty()) {
                        OutlinedButton(enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            onClick = { dialog = "add" }) {
                            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                            Text("继续添加")
                        }
                    }
                    OutlinedButton(enabled = ready, modifier = Modifier.weight(1.1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        onClick = { host.recordPart(initial, false) }) {
                        Text("录制新脚本")
                    }
                }
                if (saved != null) TextButton(onClick = { dialog = "delete" }, enabled = ready,
                    modifier = Modifier.fillMaxWidth()) {
                    Text("删除流程", color = colors.error)
                }
            }
        }
        Surface {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (issue != null) Text(issue, color = colors.error, style = MaterialTheme.typography.bodySmall)
                else if (warning != null) Caption("不影响今天运行 · $warning。请在该项启用前处理。")
                else if (todayCount == 0) Caption("今天没有要执行的脚本，游戏不会启动。")
                else if (changed) Caption("保存后即可按今天的顺序运行。")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(enabled = ready && !changed && issue == null && todayCount > 0,
                        onClick = { host.playFlow(initial) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                        Text("运行")
                    }
                    Button(enabled = ready && issue == null && changed, onClick = { host.saveFlow(initial) },
                        modifier = Modifier.weight(1.2f).heightIn(min = 48.dp)) { Text("保存流程") }
                }
            }
        }
    }
    val selectedPart = initial.parts.firstOrNull { it.id == selected }
    val selectedName = selectedPart?.let { scripts[it.scriptId]?.name } ?: "已移除的脚本"
    when (dialog) {
        "launch", "add", "replace" -> {
            val launch = dialog == "launch"
            val replacing = dialog == "replace"
            ChooseScript(initial, host.scripts, launch, replacing, close,
                onRecord = { close(); host.recordPart(initial, launch) },
                onChoose = { id ->
                    when {
                        launch -> update(initial.copy(launchId = id))
                        replacing -> selectedPart?.let { replace(it.copy(scriptId = id, arguments=if (id==it.scriptId) it.arguments else emptyMap())) }
                        else -> update(initial.copy(parts = initial.parts + FlowPart(scriptId = id)))
                    }
                    close()
                })
        }
        "settings" -> selectedPart?.let {
            PartSettings(it, selectedName, initial, scripts, today, host.ledger.snapshot.value, close,
                save = { part -> replace(part); close() })
        }
        "trial" -> selectedPart?.let { part ->
            scripts[part.scriptId]?.let { source ->
                TrialSectionDialog(host,source,TrialSection(source.steps.indexOfFirst { it.enabled },
                    source.steps.indexOfLast { it.enabled }),close,FlowTrial(initial,initial.parts.indexOf(part)))
            }
        }
        "preview" -> WeekPreview(host, initial, scripts, today, close)
        "delete", "remove" -> {
            val entire = dialog == "delete"
            val action = if (entire) "删除流程" else "移除脚本"
            val message = if (entire) "删除「${saved?.name}」？已录制的脚本仍会保留。"
                else "从流程中移除「$selectedName」？原脚本仍会保留。"
            AlertDialog(onDismissRequest = close, title = { Text(action) }, text = { Text(message) },
                confirmButton = {
                    TextButton(onClick = {
                        close()
                        if (entire) saved?.let(host::deleteFlow)
                        else update(initial.copy(parts = initial.parts.filterNot { it.id == selected }))
                    }) { Text(action, color = colors.error) }
                }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
        }
    }
}
