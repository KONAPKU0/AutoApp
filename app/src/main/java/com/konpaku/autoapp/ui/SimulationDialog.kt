package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.StepAddress
import com.konpaku.autoapp.engine.*
import kotlinx.coroutines.*

@Composable
internal fun SimulationDialog(host: AutoApp, script: Script, close: () -> Unit, edit: (StepAddress,Boolean) -> Unit,
                              compare: (StepAddress) -> Unit) {
    var cycle by remember(script.id) { mutableIntStateOf(0) }
    var job by remember(script,cycle) { mutableStateOf<Job?>(null) }
    var report by remember(script,cycle) { mutableStateOf<SimulationReport?>(null) }
    var done by remember(script,cycle) { mutableIntStateOf(0) }
    var total by remember(script,cycle) { mutableIntStateOf(0) }
    var message by remember(script,cycle) { mutableStateOf("读取本地素材…") }
    var issuesOnly by rememberSaveable(script.id) { mutableStateOf(false) }
    var paths by rememberSaveable(script.id) { mutableStateOf(false) }
    var scenes by rememberSaveable(script.id) { mutableStateOf(false) }
    var scenario by rememberSaveable(script.id) { mutableStateOf(PathScenario.RECORDED) }
    val ready = !host.active && host.busy.isBlank()
    LaunchedEffect(script,cycle) {
        job = currentCoroutineContext().job
        try {
            val runner = OfflineSimulation(script,host.store,host.vision,host.ledger.snapshot.value.history)
            report = runner.run { count,size,row ->
                withContext(Dispatchers.Main.immediate) {
                    done = count
                    total = size
                    message = row.address.label(script)
                }
            }
        } catch (e: CancellationException) {
            message = "已取消模拟，本次没有生成完整报告。"
            throw e
        } catch (_: Exception) {
            message = "模拟未完成，请检查本地素材和脚本设置。"
        } finally { job = null }
    }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val current = report
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("模拟运行",Modifier.weight(1f),style=type.titleLarge,fontWeight=FontWeight.Bold)
            val running = job
            if (running != null) TextButton({ running.cancel() }) { Text("取消模拟") }
            else TextButton({ cycle++ },enabled=ready) { Text("重新模拟") }
            TextButton(close) { Text("关闭") }
        }
        Text("只读本机截图，不启动游戏或发送触控。保存修改后自动重算。",
            style=type.bodySmall,color=colors.onSurfaceVariant,modifier=Modifier.padding(horizontal=16.dp))
        if (current == null) {
            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if (job != null) {
                    if (total == 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        LinearProgressIndicator(progress={ done.toFloat()/total },modifier=Modifier.fillMaxWidth())
                        Text("已检查 $done / $total 项",style=type.titleMedium)
                    }
                }
                Text(message)
            }
        } else {
            val shown = if (issuesOnly) current.rows.filter { it.attention } else current.rows
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(!scenes && !paths && !issuesOnly,{ scenes=false; paths=false; issuesOnly=false },{ Text("全部 ${current.rows.size}") })
                FilterChip(!scenes && !paths && issuesOnly,{ scenes=false; paths=false; issuesOnly=true },{ Text("需核对 ${current.failures+current.checks}") })
                FilterChip(paths && !scenes,{ scenes=false; paths=true },{ Text("路径推演") })
                FilterChip(scenes,{ scenes=true },{ Text("页面关系") })
            }
            if (scenes) {
                val graph = current.graph
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(16.dp),
                    verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    item {
                        Text("识别出 ${graph.pages.size} 个页面 · ${graph.edges.size} 项有画面依据",style=type.titleMedium)
                        Text("按录制画面的文字和布局归组。至少需要两个不同位置的标志。页面相似不能证明操作成功，不改变点击位置。",style=type.bodySmall)
                    }
                    items(graph.edges) { edge ->
                        val row=edge.row
                        val step=row.address.step(script)
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                Text(row.address.label(script)+" · "+step.name,style=type.titleSmall)
                                Text(graph.label(edge.from)+"  →  "+graph.label(edge.to),color=colors.primary)
                                if (step.kind.isTap()) {
                                    val around=row.origin?.neighbours(step.x*1000/script.game.width,step.y*1000/script.game.height).orEmpty()
                                    if (around.isNotEmpty()) Text("点击附近 · "+around.joinToString("、"),style=type.bodySmall)
                                }
                                if (edge.from!=null && edge.from==edge.to && row.attention)
                                    Text("前后页面相似，请检查局部状态变化或加载过渡。",color=colors.error)
                                TextButton({ edit(row.address,false) },enabled=ready) { Text("查看这一步") }
                            }
                        }
                    }
                }
            } else if (paths) {
                val path = remember(current,scenario) { script.simulatePath(current,scenario,host.vision.adaptiveWaitSeconds) }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    PathScenario.entries.forEach { option ->
                        FilterChip(option==scenario,{ scenario=option },{ Text(option.title) })
                    }
                }
                key(scenario) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(16.dp),
                        verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        item {
                            Text(path.summary,style=type.titleMedium)
                            Text("仅推演控制流，跳过不计成功。假设场景不验证截图，异常注入首个适用步骤。",style=type.bodySmall)
                        }
                        items(path.events) { event ->
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(event.round + event.address.label(script) + " · " + event.address.step(script).name,style=type.titleSmall)
                                    Text(event.detail)
                                    TextButton({ edit(event.address,false) },enabled=ready) { Text("编辑这一步") }
                                }
                            }
                        }
                    }
                }
            } else LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(16.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {
                    Surface(color=colors.primaryContainer,contentColor=colors.onPrimaryContainer,
                        shape=RoundedCornerShape(20.dp),modifier=Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text("脚本健康报告",style=type.titleMedium,fontWeight=FontWeight.Bold)
                            Text("录制命中 ${current.matched} · 待核对 ${current.checks} · 未通过 ${current.failures}")
                            if (current.skipped + current.controls > 0)
                                Text("命中跳过条件 ${current.skipped} · 流程指令 ${current.controls}",style=type.bodySmall)
                            Text(if (current.tested == 0) "暂无可独立计分的历史样本"
                                else "历史画面命中 ${current.passed}/${current.tested}",style=type.bodyMedium)
                            if (current.incidents > 0) Text("关联 ${current.incidents} 张异常现场，单独分析，不计入命中率。",
                                style=type.bodySmall)
                            Text("截图逐步核对，不重复计分。循环各轮与异常走向见「路径推演」。截图无法证明实际执行成功。",
                                style=type.bodySmall)
                        }
                    }
                }
                if (current.warnings.isNotEmpty()) item {
                    var expanded by remember(current) { mutableStateOf(false) }
                    Column {
                        TextButton({ expanded = !expanded }) {
                            Text(if (expanded) "收起结构提示" else "查看 ${current.warnings.size} 条结构提示")
                        }
                        if (expanded) current.warnings.forEach { Text(it,style=type.bodySmall) }
                    }
                }
                if (shown.isEmpty()) item {
                    Text(if (current.rows.isEmpty()) "没有启用步骤" else "没有待核对的画面，请留意结构提示。")
                }
                items(shown,key={ it.address }) { row ->
                    SimulationCard(script,row,ready,edit,compare)
                }
            }
        }
    }
}

@Composable
private fun SimulationCard(script: Script,row: SimulationRow, ready: Boolean,edit: (StepAddress,Boolean)->Unit,
                           compare:(StepAddress)->Unit) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val step = row.address.step(script)
    val color = when (row.status) {
        SimulationStatus.FAILED -> colors.error
        SimulationStatus.CHECK -> colors.tertiary
        else -> colors.primary
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(row.address.label(script) + " · " + step.kind.caption(),style=type.labelMedium,color=colors.onSurfaceVariant)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(step.name,Modifier.weight(1f),style=type.titleMedium,fontWeight=FontWeight.SemiBold)
                Text(row.status.title,style=type.labelLarge,color=color)
            }
            Text(row.source.detail,style=type.bodyMedium)
            row.result?.let { Text(it.detail,style=type.bodyMedium) }
            for (note in row.notes) Text(note,style=type.bodySmall,color=colors.onSurfaceVariant)
            for (witness in row.witnesses) {
                Text(witness.source + " · " + witness.probe.detail,style=type.bodySmall,
                    color=if (witness.probe.status == SimulationStatus.FAILED) colors.error else colors.onSurfaceVariant)
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (step.kind.isTap() || step.kind==Kind.WAIT_IMAGE || step.kind==Kind.WAIT_TEXT)
                    TextButton({ compare(row.address) },enabled=ready) { Text("对照画面修复") }
                TextButton({ edit(row.address,false) },enabled=ready) { Text("编辑这一步") }
                if (step.kind.canReidentify)
                    TextButton({ edit(row.address,true) },enabled=ready) { Text("重新识别") }
            }
        }
    }
}
