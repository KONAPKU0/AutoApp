package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.testTargets
import kotlinx.coroutines.*

@Composable
internal fun TargetLibrary(host:AutoApp,script:Script,close:()->Unit) {
    var focus by remember(script) { mutableStateOf<StepAddress?>(null) }
    var undo by remember(script) { mutableStateOf(emptyList<PublishedTarget>()) }
    var confirmUndo by remember { mutableStateOf(false) }
    var detach by remember { mutableStateOf<StepAddress?>(null) }
    val ready=!host.active && host.busy.isBlank() && host.editing==script
    LaunchedEffect(script) {
        undo=withContext(Dispatchers.IO) { runCatching { host.store.previousPublication(script,true) }.getOrDefault(emptyList()) }
    }
    FullEditorDialog(close) {
        Column(Modifier.fillMaxSize().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("统一目标库",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                if (focus!=null) TextButton({focus=null}) { Text("重新选择") }
                TextButton(close) { Text("关闭") }
            }
            val at=focus
            if (at==null) {
                val buttons=remember(script) { script.libraryButtons() }
                Text("选择修好并保存的普通按钮，查找同游戏、同画面规格的关联步骤及同图或同文的附近候选。只离线核对，不操作游戏。",
                    style=MaterialTheme.typography.bodyMedium)
                if (undo.isNotEmpty()) OutlinedButton({confirmUndo=true},enabled=ready) {
                    Text("撤销上次目标更新 · ${undo.size} 份脚本")
                }
                if (buttons.isEmpty()) Text("没有可分享的按钮。请使用有操作前画面的文字点击或图片点击。条件切换和公共步骤组请单独编辑。")
                LazyColumn(Modifier.weight(1f)) {
                    items(buttons) { row ->
                        val linked=row.at.step(script).targetLink!=null
                        ListItem(headlineContent={Text(row.name)},supportingContent={
                            Text(row.path+if(linked) " · 已关联" else "")
                        },trailingContent={
                            TextButton({ if (linked) detach=row.at else focus=row.at },enabled=ready) {
                                Text(if (linked) "解除关联" else "查找并回测")
                            }
                        })
                    }
                }
            } else key(at) { TargetResults(host,script,at,ready,close) }
        }
    }
    if (confirmUndo) AlertDialog(onDismissRequest={confirmUndo=false},title={Text("撤销上次目标更新？")},
        text={ Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("如有任何脚本或图片在此后改动，将取消整批撤销。")
            undo.forEach { Text("· "+it.name) }
        } },
        confirmButton={ TextButton({close();host.updateTargets(script,null,emptySet(),undo)},enabled=ready) { Text("撤销更新") } },
        dismissButton={ TextButton({confirmUndo=false}) { Text("取消") } })
    detach?.let { selected ->
        AlertDialog(onDismissRequest={detach=null},title={Text("解除关联？")},
            text={Text("保留「"+selected.step(script).name+"」的当前设置，仅移除来源关系。")},
            confirmButton={TextButton({
                close()
                host.saveEdit(selected.replace(script,selected.step(script).copy(targetLink=null)))
            },enabled=ready) { Text("解除关联") }},
            dismissButton={TextButton({detach=null}) { Text("取消") }})
    }
}

@Composable
private fun ColumnScope.TargetResults(host:AutoApp,script:Script,at:StepAddress,ready:Boolean,close:()->Unit) {
    var loaded by remember { mutableStateOf<TargetPlan?>(null) }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("正在检查来源与旧版本…") }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(script,at) {
        try {
            loaded=host.store.testTargets(script,at,host.vision) { done,total ->
                withContext(Dispatchers.Main.immediate) { status="已核对 $done / $total" }
            }
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { status="无法验证来源 · "+(e.message?.take(120) ?: "请检查录制素材"); error=true }
    }
    Text("来源 · "+at.label(script)+" · "+at.step(script).name,style=MaterialTheme.typography.titleMedium)
    val plan=loaded
    if (plan==null) {
        Text(status)
        if (!error) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val passed=plan.uses.indices.filter { plan.uses[it].passed }.toSet()
    val bulk=plan.bulkSelection()
    if (plan.uses.isEmpty()) {
        Text("没有找到同游戏其他普通脚本中的关联或候选。请核对模板、文字和点击位置。")
        return
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("找到 ${plan.uses.size} 处 · 可更新 ${passed.size}",Modifier.weight(1f))
        TextButton({selected=if(selected.isNotEmpty()) emptySet() else bulk},enabled=(selected.isNotEmpty() || bulk.isNotEmpty()) && ready) {
            Text(if(selected.isNotEmpty()) "取消全选" else "全选明确项")
        }
    }
    LazyColumn(Modifier.weight(1f)) {
        itemsIndexed(plan.uses) { index,row ->
            ListItem(headlineContent={Text(row.script.name+" · "+row.at.step(row.script).name)},
                supportingContent={Text(row.at.label(row.script)+" · "+row.reason+"\n"+row.note)},
                leadingContent={Checkbox(index in selected,enabled=ready && row.passed,onCheckedChange={
                    selected=if(it) selected+index else selected-index
                })})
        }
    }
    Button({confirm=true},enabled=ready && selected.isNotEmpty(),modifier=Modifier.fillMaxWidth().padding(bottom=12.dp)) {
        Text("关联并更新 ${selected.size} 处")
    }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("核对要更新的脚本")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("替换检测文字、模板、蒙版、阈值与查找范围。各自的录制画面、触点、超时和完成条件保留。每次更新都需确认。")
            selected.sorted().forEach { index ->
                val row=plan.uses[index]
                Text(row.script.name+" · "+row.at.label(row.script)+" · "+row.at.step(row.script).name +
                    if (row.manualOnly) "\n"+row.reason else "")
            }
        }},
        confirmButton={TextButton({close();host.updateTargets(script,plan,selected,emptyList())},enabled=ready) { Text("确认更新") }},
        dismissButton={TextButton({confirm=false}) { Text("取消") }})
}
