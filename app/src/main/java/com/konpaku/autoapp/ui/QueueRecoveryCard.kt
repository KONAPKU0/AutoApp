package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun QueueRecoveryCard(
    host: AutoApp, checkpoint: QueueCheckpoint, ready: Boolean, review: (TaskRecord) -> Unit,
) {
    var opened by remember(checkpoint) { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val available = ready && !host.preparingAlarm && !host.configuringBatch && !loading
    OutlinedCard(Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("上次托管中断",style = MaterialTheme.typography.titleMedium)
            Text(if (checkpoint.manualIntervention)
                "同一游戏已另行启动流程，原队列已停用。请核实进度后重新安排托管。"
                else "原队列还有 ${checkpoint.plans.size} 个流程待核对。开始新托管会替换此断点。",
                style = MaterialTheme.typography.bodySmall)
            Row {
                if (!checkpoint.manualIntervention) {
                    FilledTonalButton(enabled = available,onClick = { opened = true }) { Text("核对并继续队列") }
                }
                TextButton(enabled = available,onClick = {
                    loading = true
                    scope.launch {
                        try { withContext(Dispatchers.IO) { host.ledger.forgetQueue(checkpoint) } }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { host.notice = e.message ?: "无法清除断点" }
                        finally { loading = false }
                    }
                }) { Text("放弃续跑") }
            }
        }
    }
    if (!opened) return
    var recovery by remember { mutableStateOf<QueueRecovery?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(checkpoint) {
        try {
            recovery = host.previewRecovery()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "无法读取断点" }
    }
    val snapshot = recovery
    val first = snapshot?.runs?.firstOrNull()?.items?.firstOrNull()?.script
    val point = snapshot?.boundary
    val locate = point != null && first != null && host.game != first.game
    AlertDialog(
        onDismissRequest = { opened = false },
        title = { Text("核对中断队列") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(when {
                        snapshot == null -> error ?: "正在核对版本和游戏日期…"
                        snapshot.blocked -> "中断项结果不明，请先核实。不会自动重复点击。"
                        point != null -> "将从第 ${point.round}/${point.rounds} 轮第 ${point.next+1} 步继续。请先在预览定位到断点画面，返回后再核对。不能安全定位时请先核实。"
                        else -> "按原顺序继续。已验证的日常不会重跑。已执行的启动脚本不会重复，必要时请先打开游戏并定位。"
                    })
                }
                snapshot?.pending?.takeIf { point != null }?.let { pending ->
                    item {
                        TextButton(enabled = available,onClick = {
                            opened = false
                            review(pending)
                        }) { Text("改为手动核实") }
                    }
                }
                snapshot?.runs?.forEachIndexed { n, run ->
                    item { Text("${n+1} · ${run.plan.game.name} · ${run.plan.name}",style = MaterialTheme.typography.titleSmall) }
                    items(run.items) { item ->
                        val launch = if (item.part == null) "启动 · " else ""
                        Text("$launch${item.script.name} × ${item.rounds}",style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            if (snapshot != null && first != null) TextButton(enabled = available,onClick = {
                opened = false
                when {
                    snapshot.blocked -> review(requireNotNull(snapshot.pending))
                    locate -> host.open(first.game)
                    else -> host.continueQueue(snapshot)
                }
            }) { Text(when {
                snapshot.blocked -> "核实中断项"
                locate -> "打开游戏定位"
                else -> "确认续跑"
            }) }
        },
        dismissButton = { TextButton(onClick = { opened = false }) { Text("关闭") } })
}
