package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.engine.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SeriesAdvice(host: AutoApp, script: Script, choices: List<RecordedSeries>) {
    var selected by remember(choices) { mutableIntStateOf(-1) }
    OutlinedButton(onClick = { selected = 0 }, modifier = Modifier.fillMaxWidth()) {
        Text("智能循环 · 发现 ${choices.size} 组相似操作")
    }
    val series = choices.getOrNull(selected) ?: return
    val close = { selected = -1 }
    var limit by remember(series) { mutableIntStateOf(series.rounds) }
    var exit by remember(series) { mutableStateOf("") }
    var pending by remember(series) { mutableStateOf(false) }
    var verdict by remember(series) { mutableStateOf<LoopIntent?>(null) }
    var offline by remember(series) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val safe = verdict == null || verdict == series.goal || verdict == LoopIntent.UNKNOWN
    val result by key(series, limit, exit) {
        produceState<Result<Script>?>(null) {
            value = withContext(Dispatchers.Default) {
                runCatching { series.applyTo(script, limit, exit) }
            }
        }
    }
    val preview = result?.getOrNull()
    AlertDialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("智能循环 · ${selected + 1}/${choices.size}") },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    if (choices.size > 1) Row {
                        TextButton(enabled = selected > 0 && !pending, onClick = { selected-- }) { Text("上一组") }
                        TextButton(enabled = selected < choices.lastIndex && !pending, onClick = { selected++ }) { Text("下一组") }
                    }
                    Text("第 ${series.start+1} 至 ${series.start+series.body.size} 步 · ${series.goal.title}",
                        style = MaterialTheme.typography.titleSmall)
                    Text("各轮保留原位置、延时和结果检查。点击只用精确文字，不回退到图片，不重试。找不到目标或结果未确认就暂停。")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = limit > 2, onClick = { limit-- }) { Text("减少") }
                        Text("最多 $limit / ${series.rounds} 轮")
                        TextButton(enabled = limit < series.rounds, onClick = { limit++ }) { Text("增加") }
                    }
                    if (limit < series.rounds)
                        Text("应用时将移除最后 ${series.rounds-limit} 轮，可在历史中撤销。", color = MaterialTheme.colorScheme.error)
                    Text("达到上限后核对最后一步结果，再继续后续步骤。")
                }
                if (series.goal == LoopIntent.CLAIM) item {
                    Text("提前结束条件", style = MaterialTheme.typography.titleSmall)
                    for ((value, title) in listOf("" to "只按轮次", ALL_CLAIMED to "已全部领取", NONE_AVAILABLE to "暂无可领取奖励")) {
                        FilterChip(selected = exit == value, onClick = { exit = value }, label = { Text(title) })
                        Spacer(Modifier.height(2.dp))
                    }
                    if (exit.isNotEmpty()) Text("每轮开始前，全屏连续两次看到下列任一完整文字且无领取按钮才结束。\n" +
                        exit.replace("|", " / "), style = MaterialTheme.typography.bodySmall)
                }
                item {
                    if (host.assistant.canExplainLoop) {
                        Text("只发送通用操作名、位置是否变化和轮数。", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled = !pending && verdict == null, onClick = {
                            pending = true
                            offline = false
                            scope.launch {
                                try {
                                    verdict = withContext(Dispatchers.IO) { host.assistant.explainLoop(script.game, series) }
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { offline = true }
                                finally { pending = false }
                            }
                        }) { Text(if (pending) "分析中…" else "DeepSeek 分析意图") }
                    }
                    if (offline) Text("云端分析暂不可用，保留本地建议。")
                    verdict?.let { Text("DeepSeek · ${it.title}") }
                    if (!safe) Text("分析结果有风险或与本地不一致，请保留原步骤。", color = MaterialTheme.colorScheme.error)
                    if (result?.isFailure == true) Text("步骤发生变化或缺少验证条件，无法应用。")
                }
                items(limit) { n ->
                    Text("第 ${n+1} 轮", style = MaterialTheme.typography.titleSmall)
                    series.body.subList(n * series.width, (n+1) * series.width).forEachIndexed { i, step ->
                        Text("${series.start+n*series.width+i+1} · ${step.text} (${step.x}, ${step.y}) → 核对「${step.outcome?.text}」",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !pending && safe && preview != null, onClick = {
                host.applyRecordingAdvice(script, preview ?: return@TextButton)
                close()
            }) { Text("应用 $limit 轮") }
        },
        dismissButton = { TextButton(onClick = close) { Text("保留原步骤") } })
}
