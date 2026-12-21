package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.recorder.RecordingPlan
import com.konpaku.autoapp.recorder.recordingPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun RecordingAdvice(host: AutoApp, script: Script, ready: Boolean) {
    val plan by produceState<RecordingPlan?>(null,script,ready) {
        value=null
        if (ready) value=withContext(Dispatchers.IO) {
            runCatching {
                script.recordingPlan(host.store.raw(script)) { name -> host.store.file(script,name).length()>0L }
            }.getOrNull()
        }
    }
    val advice = plan ?: return
    if (ready && advice.series.isNotEmpty()) SeriesAdvice(host, script, advice.series)
    var open by remember(script) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    OutlinedButton(onClick={open=true},enabled=ready,modifier=Modifier.fillMaxWidth()) {
        Text("录制建议  ·  ${advice.proposals.size} 项可选  ·  ${advice.findings.size} 项提示")
    }
    if (!open || !ready) return
    var selected by remember(advice) { mutableStateOf(emptySet<Int>()) }
    val preview by remember(advice,selected) {
        derivedStateOf { if (selected.isEmpty()) null else runCatching { advice.applyTo(script,selected) }.getOrNull() }
    }
    val title = MaterialTheme.typography.titleSmall
    val small = MaterialTheme.typography.bodySmall
    AlertDialog(onDismissRequest={open=false},title={Text("录制建议")},
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        text={
            LazyColumn(Modifier.heightIn(max=480.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                item {
                    Text("完成标志",style=title)
                    Text(advice.finish)
                    Spacer(Modifier.height(10.dp))
                    if (advice.proposals.isEmpty()) {
                        Text("暂时没有可直接应用的改动。只有录到可区分的状态，才会建议自动跳过。",style=small)
                    } else {
                        Text("勾选后再应用。保留原始录制，修改可在脚本编辑页的「历史」中撤销。",style=small)
                    }
                }
                itemsIndexed(advice.proposals) { i, item ->
                    val checked = i in selected
                    Surface(shape=MaterialTheme.shapes.medium,
                        color=if (checked) colors.primaryContainer else colors.surface) {
                        Row(Modifier.fillMaxWidth().toggleable(checked,onValueChange={
                            selected=if(it) selected+i else selected-i
                        }).padding(10.dp),verticalAlignment=Alignment.Top) {
                            Checkbox(checked,onCheckedChange=null)
                            Spacer(Modifier.width(10.dp))
                            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                Text("第 ${item.index+1} 步 · ${item.title}",style=title)
                                Text(item.detail)
                                Text(item.replacement.joinToString(" → ") { it.name },style=small)
                            }
                        }
                    }
                }
                if (advice.findings.isNotEmpty()) item { Text("请核对",style=title,color=colors.error) }
                items(advice.findings) { Text(it,style=small) }
            }
        },
        confirmButton={
            if (advice.proposals.isNotEmpty()) TextButton(enabled=preview!=null,onClick={
                val revised = preview ?: return@TextButton
                host.applyRecordingAdvice(script,revised)
                open=false
            }) { Text(preview?.let { "应用 ${selected.size} 项 · 共 ${it.steps.size} 步" } ?: "请先勾选") }
        },
        dismissButton={TextButton(onClick={open=false}){Text("关闭")}})
}
