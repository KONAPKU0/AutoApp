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
import com.konpaku.autoapp.engine.eligibleForOptimization
import kotlinx.coroutines.*

@Composable
internal fun MaskTrialSettings(host: AutoApp) {
    var show by remember { mutableStateOf(false) }
    val idle = !host.active && host.busy.isBlank()
    TextButton(onClick = { show = true }, enabled = idle) { Text("查看优化记录或撤销自动修复") }
    if (!show) return
    val scope = rememberCoroutineScope()
    val scripts = host.scripts
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("正在读取本机记录…") }
    var rows by remember { mutableStateOf(emptyList<Pair<Script,MaskTrialRecord>>()) }
    LaunchedEffect(scripts,refresh) {
        var failed = false
        var samples = 0
        var ready = 0
        rows = withContext(Dispatchers.IO) {
            scripts.flatMap { script ->
                runCatching {
                    for (step in script.steps.filter { it.eligibleForOptimization() }) {
                        val size = host.store.iconSamples(script,step).size
                        samples += size
                        if (size >= 3) ready++
                    }
                    host.store.maskTrials(script).map { script to it }
                }
                    .getOrElse { failed = true; emptyList() }
            }
        }
        val prepared = rows.count { it.second.optimized && it.second.mask != null }
        summary = "成功样本 $samples 张 · 已收齐 $ready 步 · 已通过优化回测 $prepared 步"
        message = when {
            failed -> "部分记录无法读取，相关步骤不会试用。"
            rows.isEmpty() -> "暂无自动修复记录。"
            else -> "每次先用原规则。撤销后暂停该步试用，重新允许时须从头验证。"
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) show = false },
        title = { Text("本机自动修复") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if (summary.isNotEmpty()) item { Text(summary,style=MaterialTheme.typography.titleSmall) }
                item { Text(message,style=MaterialTheme.typography.bodySmall) }
                items(rows) { (script,record) ->
                    Column {
                        Text("${script.name} · 第 ${record.index+1} 步",style=MaterialTheme.typography.titleSmall)
                        Text(record.title,style=MaterialTheme.typography.bodyMedium)
                        if (record.optimized) {
                            Text("自动优化 · 成功样本 ${record.sampleCount} 张 · 反例 ${record.negatives} 张",
                                style=MaterialTheme.typography.bodySmall)
                            Text("回测最低匹配分 ${record.baseline}% → ${record.improved}%",
                                style=MaterialTheme.typography.bodySmall)
                        }
                        Text(when {
                            record.revoked -> "已撤销，暂停试用"
                            record.mask == null -> "上次未通过或中断，已回退"
                            record.optimized && record.successes == 0 -> "已通过历史回测，尚未用于点击"
                            else -> "点击结果已验证 ${record.successes} 次"
                        },style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=idle && !busy,onClick={
                            busy = true
                            scope.launch {
                                try {
                                    val changed = withContext(Dispatchers.IO) { host.store.changeMaskTrial(script,record) }
                                    if (changed) refresh++ else message = "记录已变化，请重新打开。"
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { message = "无法更新修复记录。" }
                                finally { busy = false }
                            }
                        }) { Text(if (record.mask == null) "允许重新试用" else "撤销并暂停试用") }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled=!busy,onClick={ show=false }) { Text("关闭") } })
}
