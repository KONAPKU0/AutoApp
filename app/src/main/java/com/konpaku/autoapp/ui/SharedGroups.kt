package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SharedGroupsDialog(host: AutoApp, script: Script, dismiss: () -> Unit) {
    FullEditorDialog(dismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (script.shared) "批量更新引用" else "引用公共步骤", Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = dismiss) { Text("关闭") }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!script.shared) InsertGroup(host, script, dismiss)
            else {
                var plan by remember(script) { mutableStateOf<Publication?>(null) }
                var failure by remember(script) { mutableStateOf("") }
                LaunchedEffect(script) {
                    try { plan = withContext(Dispatchers.IO) { host.store.publication(script) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { failure = e.message ?: "无法读取引用" }
                }
                val loaded = plan
                when {
                    loaded != null -> PublishGroup(host, loaded, dismiss)
                    failure.isNotBlank() -> Text(failure, color = MaterialTheme.colorScheme.error)
                    else -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.InsertGroup(host: AutoApp, script: Script, dismiss: () -> Unit) {
    val choices = host.scripts.filter { it.shared && it.game.compatibleWith(script.game) && it.steps.any { step -> step.enabled } }
    var picked by remember { mutableStateOf<Script?>(null) }
    var at by remember { mutableIntStateOf(script.steps.size) }
    val source = picked
    if (source == null) {
        Text("同一游戏、同一画面规格的步骤组可插入此脚本。运行时使用已发布的版本，后续在来源脚本中批量更新。",
            style = MaterialTheme.typography.bodyMedium)
        if (choices.isEmpty()) Text("还没有可引用的组。先在「多选与粘贴」中另存为公共步骤组，或在脚本工具中设为公共步骤组。")
        LazyColumn(Modifier.weight(1f)) {
            items(choices, key = { it.id }) { group ->
                ListItem(headlineContent = { Text(group.name) }, supportingContent = { Text("${group.steps.size} 步") },
                    trailingContent = { TextButton({ picked = group }) { Text("选择") } })
            }
        }
    } else {
        Text("把「${source.name}」的 ${source.steps.size} 步作为一组执行一次。请选择插入位置。")
        LazyColumn(Modifier.weight(1f)) {
            items(script.steps.size + 1) { index ->
                Row(Modifier.fillMaxWidth().selectable(at == index, role = Role.RadioButton, onClick = { at = index })
                    .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(at == index, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(if (index == script.steps.size) "末尾" else "第 ${index+1} 步之前 · ${script.steps[index].name}")
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { picked = null }) { Text("重新选择") }
            Button(onClick = { dismiss(); host.insertPublicSteps(script, source, at) }) { Text("插入引用") }
        }
    }
}

@Composable
private fun ColumnScope.PublishGroup(host: AutoApp, plan: Publication, dismiss: () -> Unit) {
    val updates = remember(plan) { plan.uses.indices.filter { plan.uses[it].suggested }.toSet() }
    var detach by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(updates) }
    var confirm by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf(false) }
    val all = if (detach) plan.uses.indices.toSet() else updates
    val captions = MaterialTheme.typography.bodySmall
    Text("「${plan.source.name}」 · ${plan.uses.size} 处脚本内引用", style = MaterialTheme.typography.titleMedium)
    if (plan.revision.isBlank()) Text("来源缺少素材，修复后才能发布更新。", color = MaterialTheme.colorScheme.error)
    if (plan.uses.isEmpty()) Text("在普通脚本中打开「重新分析、历史与更多 → 引用公共步骤」。流程直接引用的脚本会随保存更新，无需发布。")
    else {
        Text(if (detach) "解除后保留当前内容，转为独立步骤组。"
            else "默认选中有更新的引用。单独改过子步骤的引用会保留原样，可先撤销本地修改或解除引用。",
            style = captions)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!detach, onClick = { detach = false; selected = updates }, label = { Text("更新") })
            Spacer(Modifier.width(8.dp))
            FilterChip(detach, onClick = { detach = true; selected = emptySet() }, label = { Text("解除引用") })
            Spacer(Modifier.weight(1f))
            TextButton({ selected = if (selected == all) emptySet() else all }, enabled = all.isNotEmpty()) {
                Text(if (selected == all) "取消全选" else "全选")
            }
        }
    }
    LazyColumn(Modifier.weight(1f)) {
        itemsIndexed(plan.uses) { index, row ->
            val enabled = index in all
            val checked = index in selected
            val type = when {
                row.localEdits -> "本地已修改或缺少素材"
                row.changed -> "有更新"
                else -> "已是最新"
            }
            Row(Modifier.fillMaxWidth().toggleable(checked, enabled, role = Role.Checkbox) {
                selected = if (it) selected + index else selected - index
            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked, enabled = enabled, onCheckedChange = null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(row.script.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${row.address.label(row.script)} · $type", style = captions,
                        color = if (row.localEdits) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        if (plan.undo.isNotEmpty()) TextButton({ undo = true; confirm = true }) { Text("撤销上次批量操作") }
        if (plan.uses.isNotEmpty()) Button(enabled = selected.isNotEmpty(), onClick = { undo = false; confirm = true }) {
            Text((if (detach) "解除" else "更新") + " ${selected.size} 处")
        }
    }
    if (confirm) {
        val title = when { undo -> "撤销上次批量操作"; detach -> "解除选定引用"; else -> "发布选定更新" }
        val names = if (undo) plan.undo else selected.map { plan.uses[it].script }.distinctBy { it.id }.map { it.name }
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (undo) "恢复以下 ${names.size} 份脚本。任何一份已修改都会取消整批撤销。"
                        else "将修改以下 ${names.size} 份脚本。保留各自的历史版本，不会立即执行。")
                    names.forEach { Text("· $it") }
                }
            },
            confirmButton = { TextButton({ dismiss(); host.updatePublicSteps(plan, selected, detach, undo) }) { Text(title) } },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
}
