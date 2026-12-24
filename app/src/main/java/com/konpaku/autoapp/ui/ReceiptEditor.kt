package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.engine.ReceiptPoint
import kotlinx.coroutines.*

/** Only the pending completion rule is mutable here. The target and its gesture stay in Player. */
@Composable
internal fun ReceiptEditor(host: AutoApp, point: ReceiptPoint, close: () -> Unit) {
    val parts = remember(point) {
        (listOf(point.marker) + point.marker.more).map { ResultDraft(it) }.toMutableStateList()
    }
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf(point.marker.all) }
    var keep by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    val valid = parts.all { it.valid && it.build() != null }
    fun save() {
        if (!valid || saving) return
        val result = requireNotNull(parts.first().build()).copy(
            all = all && parts.size > 1, more = parts.drop(1).map { requireNotNull(it.build()) })
        val refs = listOf(result) + result.more
        val files = parts.flatMap { it.rule.draftImages.entries }.filter { entry ->
            refs.any { it.image == entry.key || entry.key in it.imageGroup?.assets.orEmpty() }
        }
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    for ((name,data) in files) host.store.snapshot(point.script,name,data)
                }
                host.repairReceipt(point,result,keep)
                close()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { issue = e.message ?: "完成条件未通过" }
            finally { saving = false }
        }
    }
    FullEditorDialog(close = { if (!saving) close() }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !saving,onClick = close) { Text("取消") }
            Text("核对已点击的步骤",Modifier.weight(1f),style = MaterialTheme.typography.titleMedium)
            Button(onClick = { save() }, enabled = !saving && valid) {
                Text(if (saving) "核对中" else if (keep) "保存并继续" else "仅本次继续")
            }
        }
        if (issue.isNotBlank()) Text(issue,Modifier.padding(horizontal = 12.dp),color = MaterialTheme.colorScheme.error)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(point.address.label(point.script) + " · " + point.step.name)
            Text("已发送点击。连续两帧核对新条件后继续，仅复查结果，不会再次点击。")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("同时保存到原脚本",Modifier.weight(1f))
                Switch(checked = keep,onCheckedChange = { keep = it },enabled = !saving)
            }
            if (!saving) DeltaPicker(host,point.block,point.address.index,null,parts.size,valid) { selected, append ->
                if (!append) parts.clear()
                parts.addAll(selected)
                all = parts.size > 1
            }
            if (parts.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (all) "全部满足" else "任一满足",Modifier.weight(1f))
                Switch(checked = all,onCheckedChange = { all = it },enabled = !saving)
            }
            parts.forEachIndexed { n, item ->
                RulePanel(host,point.block,point.address.index,point.step.copy(outcome = item.build()),
                    item.rule,true,true,"完成条件 ${n+1}", { parts[n] = item.copy(rule = it) }) {
                    SenseChips(item.sense) { parts[n] = item.copy(sense = it) }
                    if (parts.size > 1) TextButton(enabled = !saving, onClick = { parts.removeAt(n) }) {
                        Text("移除此条件")
                    }
                }
            }
            if (parts.size < 4) TextButton(enabled = !saving,onClick = { parts.add(ResultDraft(null)) }) {
                Text("＋ 添加完成条件")
            }
        }
    }
}
