package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Revision
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.guardRange
import com.konpaku.autoapp.data.validPair
import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.data.changesTo
import com.konpaku.autoapp.engine.normalized
import com.konpaku.autoapp.engine.supportsCompletion
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun StepMenu(step: Step, index: Int, size: Int, enabled: Boolean, onChoice: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = enabled, onClick = { expanded = true }) {
            Icon(Icons.Default.MoreVert, "第 ${index + 1} 步更多操作")
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            val actions = buildList {
                add("step" to "编辑步骤")
                if (step.completionGuard != null) add("doneGuard" to "查看已完成判断")
                else {
                    if (step.supportsCompletion()) add("doneGuard" to "已完成时跳过")
                    if (step.kind != Kind.STOP && step.pageRoutes.isEmpty()) add("timeout" to "超时处理")
                }
                add("bulk" to "从这里多选 / 粘贴")
                if (step.enabled) {
                    add("until" to "运行到这里")
                    add("extend" to "运行到这里并续录")
                }
                add("toggle" to if (step.enabled) "停用" else "启用")
                if (step.enabled) add("from" to "从这里运行")
                add("condition" to "设为条件分支")
                add("insert" to "在此之前录制")
                add("replace" to "局部重新录制")
                add("copy" to "复制为停用副本")
                if (index > 0) add("up" to "上移")
                if (index + 1 < size) add("down" to "下移")
                add("drop" to "删除")
            }
            actions.forEach { (command, title) ->
                DropdownMenuItem(text = {
                    Text(title, color = if (command == "drop") MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface)
                }, onClick = {
                    expanded = false
                    onChoice(command)
                })
            }
        }
    }
}

@Composable
internal fun RangeCount(label: String, current: Int, min: Int, max: Int, update: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton(onClick = { update(current - 1) }, enabled = current > min) { Text("−") }
        Text("$current 步")
        TextButton(onClick = { update(current + 1) }, enabled = current < max) { Text("＋") }
    }
}

private fun alreadyClaimed(text: String) = when (normalized(text)) {
    "领取" -> "已领取"
    "一键领取", "领取全部", "全部领取" -> "已全部领取"
    "領取" -> "已領取"
    "一鍵領取", "領取全部", "全部領取" -> "已全部領取"
    "受取", "受け取る" -> "受取済"
    "一括受取", "一括受け取り" -> "すべて受取済み"
    "claim", "collect" -> "Claimed"
    "claimall", "collectall" -> "All claimed"
    else -> ""
}

@Composable
internal fun EditRange(host: AutoApp, script: Script, index: Int, condition: Boolean, dismiss: () -> Unit) {
    val step = script.steps.getOrNull(index) ?: return
    val max = script.steps.size - index
    var count by remember { mutableIntStateOf(1) }
    var alternate by remember { mutableIntStateOf(0) }
    var yes by remember { mutableStateOf(step.text) }
    var no by remember { mutableStateOf(alreadyClaimed(step.text)) }
    val primary = script.steps.subList(index, index + count)
    val alternative = script.steps.subList(index + count, index + count + alternate)
    val valid = !condition || (validPair(yes, no) && primary.any { it.enabled })
    var issue by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (condition) "设为条件分支" else "局部重新录制") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (condition) {
                    Text("仅匹配一个条件时执行对应步骤。两者都未找到时等待，保存后可单独设置此分支的超时处理。")
                    OutlinedTextField(yes, { yes = it.take(80) }, label = { Text("条件一 · 页面文字") }, singleLine = true)
                } else {
                    Text("进入预览后到达原步骤的起始画面，再开始录制。结束录制后用新内容替换所选步骤。")
                }
                RangeCount("从第 ${index + 1} 步起", count, 1, max) {
                    count = it
                    alternate = minOf(alternate, max - count)
                }
                Text(primary.joinToString(" → ") { it.name }, color = MaterialTheme.colorScheme.primary)
                if (condition) {
                    HorizontalDivider()
                    OutlinedTextField(no, { no = it.take(80) }, label = { Text("条件二 · 页面文字") }, singleLine = true)
                    RangeCount("取后续步骤", alternate, 0, max - count) { alternate = it }
                    Text(alternative.joinToString(" → ") { it.name }.ifBlank { "匹配时跳过本段" },
                        color = MaterialTheme.colorScheme.primary)
                    if (!valid) Text("两组文字须明确且互不重叠。条件一至少包含一个已启用的步骤。", style = MaterialTheme.typography.bodySmall)
                }
                if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = {
            if (condition) {
                val changed = script.guardRange(index, count, yes, no, alternate)
                val failure = runCatching { checkScript(changed, 1, null) }.exceptionOrNull()
                if (failure != null) {
                    issue = failure.message ?: "无法保存条件"
                    return@TextButton
                }
                host.saveEdit(changed)
            } else host.recordEdit(script, index, count)
            dismiss()
        }) { Text(if (condition) "保存分支" else "进入预览") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable
internal fun Versions(host: AutoApp, script: Script, undo: Boolean, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var issue by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val versions by produceState<List<Revision>?>(null, script) {
        value = withContext(Dispatchers.IO) { host.store.revisions(script) }
    }
    var selected by remember { mutableStateOf<Revision?>(null) }
    val current = if (undo) versions?.firstOrNull() else selected
    val format = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()) }
    AlertDialog(onDismissRequest = { if (!loading) dismiss() },
        title = { Text(when { undo -> "撤销上一次修改"; selected != null -> "恢复此版本"; else -> "历史版本" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    versions == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    versions.isNullOrEmpty() -> Text("还没有修改记录。每次修改前会自动保存脚本与素材，保留最近 12 个版本。")
                    current != null -> {
                        Text("将恢复「${current.name}」的 ${current.count} 个步骤及关联素材。当前版本也会保存到历史。")
                        Text(format.format(Instant.ofEpochMilli(current.time)), style = MaterialTheme.typography.labelLarge)
                        val preview by produceState<List<String>?>(null, script, current) {
                            value = withContext(Dispatchers.IO) {
                                runCatching { script.changesTo(host.store.revisionScript(script, current)) }
                                    .getOrElse { listOf("无法读取此版本的变动") }
                            }
                        }
                        val changes = preview
                        if (changes == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if (changes.isEmpty()) Text("步骤设置相同，素材内容可能不同")
                        else LazyColumn(Modifier.heightIn(max = 210.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(changes) { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    else -> {
                        Text("保留最近 12 个版本。点选查看并恢复。", style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.heightIn(max = 340.dp)) {
                            items(versions.orEmpty(), key = { it.time }) { revision ->
                                TextButton(onClick = { selected = revision }, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(revision.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(format.format(Instant.ofEpochMilli(revision.time)) + "  ·  ${revision.count} 步",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
                if (issue.isNotBlank()) Text(issue, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (current != null) TextButton(enabled = !loading, onClick = {
                loading = true
                scope.launch {
                    try {
                        val old = withContext(Dispatchers.IO) { host.store.restore(script, current) }
                        check(old.steps.any { it.enabled } || host.flows.none { it.uses(script.id) }) {
                            "流程中的脚本至少启用一个步骤"
                        }
                        host.saveEdit(old)
                        dismiss()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { issue = e.message ?: "版本恢复失败" }
                    finally { loading = false }
                }
            }) { Text(if (undo) "撤销修改" else "恢复") }
        },
        dismissButton = { TextButton(enabled = !loading, onClick = {
            if (selected != null) { selected = null; issue = "" } else dismiss()
        }) { Text(if (selected != null) "返回" else "取消") } })
}
