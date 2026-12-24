package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.engine.*
import kotlinx.coroutines.*

/** Capture only the existing display. Neither matching nor changing the selection dispatches input. */
private suspend fun suggestedStarts(host: AutoApp, script: Script, display: Int): List<StartHint> {
    val matcher = FrameMatcher(script,host.store,host.vision,scripted = true)
    suspend fun scan(indices: List<Int>): List<StartHint> {
        check(display > 0 && display == host.displayId) { "请先启动游戏并停留于目标画面" }
        val frame = captureForEditor(host,script.game)
        return try {
            withContext(Dispatchers.Default) {
                val words = matcher.read(frame)
                check(words.none { it.score >= .70f && isLoadingLabel(it.text) }) { "游戏仍在加载，请稍后重试" }
                indices.mapNotNull { i ->
                    ensureActive()
                    val step = script.steps[i]
                    try {
                        val hit = matcher.find(step,frame,words) ?: return@mapNotNull null
                        if (!hit.positive && step.kind != Kind.IF) return@mapNotNull null
                        val type = when {
                            step.kind == Kind.IF -> if (hit.positive) "条件成立" else "否则分支"
                            matcher.evidence?.text?.isNotBlank() == true -> "文字命中"
                            else -> "图片命中"
                        }
                        val result = if (step.verifyResult) step.resultMarker(script.steps.getOrNull(i+1)) else null
                        if (result != null && matcher.arrived(result,frame,words,beforeTap=true)) null
                        else StartHint(i,hit.x,hit.y,hit.positive,hit.page,type,hit.reading?.raw)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null } // Missing assets and ambiguous targets cannot nominate a start.
                }
            }
        } finally { frame.recycle() }
    }
    val first = scan(script.steps.indices.filter { script.steps[it].possibleStart() })
    if (first.isEmpty()) return emptyList()
    delay(240)
    val next = scan(first.map { it.index })
    check(display == host.displayId && host.game == script.game) { "画面已切换，请重新查找" }
    return stableStarts(first,next)
}

@Composable
internal fun TrialSectionDialog(host: AutoApp, script: Script, initial: TrialSection, close: () -> Unit) {
    var start by remember { mutableStateOf((initial.first+1).toString()) }
    var end by remember { mutableStateOf((initial.last+1).toString()) }
    var matched by remember { mutableStateOf<Int?>(null) }
    var real by remember { mutableStateOf(false) }
    var append by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<StartHint>>(emptyList()) }
    var sourceDisplay by remember { mutableIntStateOf(-1) }
    var report by remember { mutableStateOf<SimulationReport?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val first = (start.toIntOrNull() ?: 0) - 1
    val last = (end.toIntOrNull() ?: 0) - 1
    val section = TrialSection(first,last,append,real)
    val valid = runCatching { section.validate(script) }.isSuccess
    val ready = job == null
    var confirm by remember { mutableStateOf(false) }
    fun chooseStart(i: Int, display: Int?) {
        start = (i+1).toString()
        if (last < i) end = start
        matched = display
        report = null
        candidates = emptyList()
        status = if (display != null) "已选建议起点 · 执行时重新识别" else ""
    }
    fun read(history: Boolean) {
        if (!ready) return
        report = null
        candidates = emptyList()
        status = if (history) "正在检查本地历史画面" else "两帧查找可能的起点，不点击游戏"
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (history) {
                    val result = OfflineSimulation(script,host.store,host.vision,host.ledger.snapshot.value.history,section)
                        .run { n,total,_ -> withContext(Dispatchers.Main.immediate) { status = "本地回测 $n / $total" } }
                    report = result
                    status = "命中 ${result.matched} · 需核对 ${result.checks} · 未通过 ${result.failures} · 独立样本 ${result.passed}/${result.tested}"
                } else {
                    sourceDisplay = host.displayId
                    candidates = suggestedStarts(host,script,sourceDisplay)
                    status = if (candidates.isEmpty()) "未找到两帧都命中的起点，可手动选择。"
                        else "两帧都命中 ${candidates.size} 项，请选起点。只按原坐标点击的步骤不参与推荐。"
                }
            } catch (e: CancellationException) { status="已取消"; throw e }
            catch (e: Exception) { status = e.message ?: "检查未完成" }
            finally { job = null }
        }
        job?.start()
    }
    val result = report
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("区间试跑",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            if (!ready) TextButton({ job?.cancel() }) { Text("取消检查") }
            TextButton(close) { Text("关闭") }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal=16.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(start,{ start=it.filter(Char::isDigit).take(6); matched=null; report=null; status="" },
                        Modifier.weight(1f),label={Text("起点步号")},enabled=ready,singleLine=true)
                    OutlinedTextField(end,{ end=it.filter(Char::isDigit).take(6); report=null; status="" },
                        Modifier.weight(1f),label={Text("终点步号")},enabled=ready,singleLine=true)
                }
                Text(if (valid) "${script.steps[first].name} → ${script.steps[last].name}"
                    else "起点和终点需启用，终点不能早于起点。",style=MaterialTheme.typography.bodyMedium)
                Row {
                    TextButton({ read(false) },enabled=ready) { Text("当前画面找起点") }
                    TextButton({ read(true) },enabled=ready && valid) { Text("区间历史回测") }
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(real,{real=it},enabled=ready)
                    Text("按正式策略试跑 · 包含连点、重试、超时跳转")
                }
                Text("查找和回测不点击游戏。回测包含分支内部的画面，不能证明真实运行路径。",
                    style=MaterialTheme.typography.bodySmall)
                if (status.isNotBlank()) Text(status, color=MaterialTheme.colorScheme.primary)
                if (candidates.isNotEmpty() || result != null)
                    TextButton({ candidates=emptyList(); report=null; status="" }) { Text("返回步骤列表") }
            }
            when {
                result != null -> {
                    items(result.warnings) { Text(it,color=MaterialTheme.colorScheme.error) }
                    items(result.rows) { row ->
                        HorizontalDivider()
                        Text("${row.address.label(script)} · ${row.address.step(script).name}")
                        Text("${row.status.title} · ${row.source.detail}",style=MaterialTheme.typography.bodySmall)
                        row.result?.let { Text("结果 · ${it.detail}",style=MaterialTheme.typography.bodySmall) }
                        row.witnesses.forEach { Text("${it.source} · ${it.probe.detail}",style=MaterialTheme.typography.bodySmall) }
                    }
                }
                candidates.isNotEmpty() -> items(candidates) { hint ->
                    TextButton({ chooseStart(hint.index,sourceDisplay) },enabled=ready) {
                        Text("${hint.index+1} · ${script.steps[hint.index].name} · ${hint.label}")
                    }
                }
                else -> itemsIndexed(script.steps) { i,step ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("${i+1}  ${step.name}",Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis,
                            color=if (i in section.indices && step.enabled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton({ chooseStart(i,null) },enabled=ready && step.enabled) { Text("起点") }
                        TextButton({ end=(i+1).toString();status="" },enabled=ready && step.enabled) { Text("终点") }
                    }
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Checkbox(append,{append=it},enabled=ready)
            Text("终点后续录",Modifier.weight(1f))
            Button({ confirm=true },enabled=ready && valid) { Text("运行区间") }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = {confirm=false},title={Text("实际运行第 $start 至 $end 步？")},
        text={Text((if(real) "会真实执行区间内的点击次数、间隔和超时处理，可能多次提交操作。跳出区间即结束。不执行外部回主页脚本或重启游戏，不计入日常完成。"
            else "区间调试会执行所选分支和循环。每个点击步骤只点一次，不自动重试，超时暂停，不计入日常完成。")+
            if (append) "核验终点后开始录制，新步骤插入第 $end 步之后。"
            else "执行完终点会暂停，点继续即结束，不会运行后续步骤。")},
        confirmButton={ TextButton({ confirm=false;close();host.trySection(script,section,matched) }) { Text("开始") } },
        dismissButton={ TextButton({confirm=false}) { Text("返回") } })
}
