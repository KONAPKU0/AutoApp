package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.ai.AssistOptions
import com.konpaku.autoapp.ai.RecordingLedger
import com.konpaku.autoapp.ai.SEQUENCE_NOTE
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.storedAdvice
import kotlinx.coroutines.*

@Composable
internal fun RecordingBudget(host: AutoApp, options: AssistOptions, change: (AssistOptions) -> Unit) {
    var ledger by remember { mutableStateOf<RecordingLedger?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(host) {
        val loaded = withContext(Dispatchers.IO) { host.assistant.recordingLedger.also { runCatching { it.refresh() } } }
        ledger = loaded
        while (isActive) {
            delay(60_000)
            withContext(Dispatchers.IO) { runCatching { loaded.refresh() } }
        }
    }
    val cap = options.dailyRequests.coerceIn(0, 100)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("每日上限 $cap 次", Modifier.weight(1f))
        TextButton(enabled = cap > 0, onClick = { change(options.copy(dailyRequests = cap - 1)) }) { Text("−1") }
        TextButton(enabled = cap < 100, onClick = { change(options.copy(dailyRequests = cap + 1)) }) { Text("+1") }
        TextButton(enabled = cap > 0, onClick = { change(options.copy(dailyRequests = 0)) }) { Text("禁用") }
    }
    val store = ledger ?: return
    val row by store.usage.collectAsState()
    Text("今日已请求 ${row.requests} 次 · 已报告 ${row.tokens} tokens · 缓存命中 ${row.hits} 次",
        style = MaterialTheme.typography.bodyMedium)
    Text("按手机日期统计。失败、转文字重试和测试连接都计入请求。达到上限后只用缓存与本地结果。清除缓存不会重置额度或删除步骤提示。",
        style = MaterialTheme.typography.bodySmall)
    OutlinedButton(enabled = row.entries > 0, onClick = {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { store.clear() }.isSuccess }
            host.notice = if (ok) "建议缓存已清除" else "清除缓存失败"
        }
    }) { Text("清除建议缓存（${row.entries}）") }
}

internal fun Script.hasSequenceNotes() = steps.any { it.aiNote?.text?.startsWith(SEQUENCE_NOTE) == true }

@Composable
internal fun SequenceNotes(script: Script, ready: Boolean, edit: (Int) -> Unit) {
    val hints = remember(script) {
        script.steps.mapIndexedNotNull { i, step ->
            step.storedAdvice().takeIf { it.startsWith(SEQUENCE_NOTE) }?.let {
                i to it.removePrefix(SEQUENCE_NOTE).substringBefore(" · ")
            }
        }
    }
    if (hints.isEmpty()) return
    var expanded by rememberSaveable(script.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
            TextButton(onClick = { expanded = !expanded }) {
                Text("整段录制建议 · ${hints.size} 项 · " + if (expanded) "收起" else "展开")
            }
            if (expanded) {
                Text("根据录制时的顺序判断，未自动添加循环、分支或跳过操作。", style = MaterialTheme.typography.bodySmall)
                hints.forEach { (i, message) ->
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Text("第 ${i + 1} 步 · ${script.steps[i].name}")
                    Text(message, style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = ready, onClick = { edit(i) }) { Text("核对这一步") }
                }
            }
        }
    }
}
