package com.konpaku.autoapp.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.engine.TrialSection
import com.konpaku.autoapp.data.*

@Composable
internal fun BulkEdit(host:AutoApp,script:Script,initial:Int, previous: IntArray?, close:()->Unit,
                      runSection: (TrialSection) -> Unit, test: (Set<Int>) -> Unit) {
    var selected by remember { mutableStateOf(previous?.toSet() ?:
        if(initial in script.steps.indices) setOf(initial) else emptySet()) }
    var at by remember { mutableIntStateOf(if(initial in script.steps.indices) initial else script.steps.size) }
    var action by remember { mutableStateOf("") }
    var percent by remember { mutableStateOf("") }
    var match by remember { mutableStateOf<Boolean?>(null) }
    var delay by remember { mutableStateOf("") }
    var timeout by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(script.name.take(48)+" · 副本") }
    val clipboard=host.clipboard
    val usable=clipboard.accepts(script)
    val has=selected.isNotEmpty()
    val remains=selected.size<script.steps.size
    val section = TrialSection.selection(selected)
    fun submit(command:String) {
        close()
        host.bulk(script,selected,command,at,name.trim(),delay.toLongOrNull(),timeout.toLongOrNull(),percent.toIntOrNull(),match)
    }
    FullEditorDialog(close) {
        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("选中 ${selected.size} / ${script.steps.size}",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton({ test(selected) }, enabled = has) { Text("批量试识别") }
            TextButton({selected=if(selected.size==script.steps.size) emptySet() else script.steps.indices.toSet()}) {
                Text(if(remains)"全选" else "清空")
            }
            TextButton(close){Text("关闭")}
        }
        Text("勾选两端后点「连选」即可区间试跑。行末箭头设置粘贴位置。",Modifier.padding(horizontal=14.dp),style=MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f),state=rememberLazyListState(initial.coerceIn(0,script.steps.lastIndex.coerceAtLeast(0)))) {
            itemsIndexed(script.steps) { i,s ->
                if(at==i) PasteLine()
                Row(Modifier.fillMaxWidth().clickable { selected=if(i in selected) selected-i else selected+i },
                    verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(i in selected,{ selected=if(it) selected+i else selected-i })
                    Text("${i+1}  ${s.name}",Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,
                        color=if(s.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                    TextButton({at=i}) {Text("↳ 此前")}
                }
            }
            item {
                if(at==script.steps.size) PasteLine()
                TextButton({at=script.steps.size},Modifier.fillMaxWidth()){Text("选择末尾")}
            }
        }
        HorizontalDivider()
        if(clipboard.size>0) Text(if(usable)"剪贴板有 ${clipboard.size} 步" else "剪贴板需要相同游戏与画面规格",
            Modifier.padding(horizontal=14.dp),style=MaterialTheme.typography.bodySmall)
        Column(Modifier.heightIn(max=184.dp).verticalScroll(rememberScrollState()).padding(horizontal=10.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({selected=(selected.min()..selected.max()).toSet()},enabled=selected.size>1){Text("连选")}
                TextButton({section?.let(runSection)},enabled=section!=null){Text("区间试跑")}
                TextButton({submit("copy")},enabled=has){Text("复制")}
                TextButton({submit("cut")},enabled=has&&remains){Text("剪切")}
                TextButton({submit("paste")},enabled=usable){Text("粘贴")}
                TextButton({action="删除"},enabled=has&&remains){Text("删除",color=MaterialTheme.colorScheme.error)}
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({submit("enable")},enabled=has){Text("启用")}
                TextButton({submit("disable")},enabled=has){Text("停用")}
                TextButton({action="批量设置"},enabled=has){Text("批量设置")}
                TextButton({action="另存脚本"},enabled=has){Text("另存脚本")}
                TextButton({action="另存为公共步骤组"},enabled=has){Text("另存为公共步骤组")}
                TextButton({action="另存并续录"},enabled=has){Text("另存并续录")}
            }
        }
    }
    if(action.isNotEmpty()){
        val timing=action=="批量设置"
        val naming=action.startsWith("另存")
        val valid=if(naming) name.isNotBlank()&&name.length<=60
            else !timing || ((delay.isNotBlank()||timeout.isNotBlank()||percent.isNotBlank()||match!=null) &&
                (percent.isBlank() || (percent.toIntOrNull()?:0) in 50..100) &&
                (delay.isBlank()||(delay.toLongOrNull()?:-1L) in 0L..3600000L) &&
                (timeout.isBlank()||(timeout.toLongOrNull()?:0L) in 1L..3600000L))
        AlertDialog(onDismissRequest={action=""},title={Text(action)},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("按原顺序处理 ${selected.size} 个步骤")
                if(timing) {
                    Text("只改选中的顶层步骤，留空不修改。图片和文字选项只影响对应的查找或点击目标。")
                    NumberField("图片匹配度 (50–100%)",percent){percent=it}
                    Text("文字匹配")
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf(null to "不改",true to "模糊",false to "精确").forEach { (value,title) ->
                            FilterChip(match==value,{match=value},{Text(title)})
                        }
                    }
                    NumberField("延时 (ms)",delay){delay=it}
                    NumberField("超时 (ms)",timeout){timeout=it}
                }
                if(naming) OutlinedTextField(name,{name=it.take(60)},label={Text("新脚本名称")},singleLine=true)
                if(action=="另存为公共步骤组") Text("可在多个流程中引用并统一编辑。原脚本保留当前内容。")
                if(action=="另存并续录") Text("将实际运行选中步骤。请确认前置操作完整，核验终点后进入待录状态。")
            }
        },confirmButton={TextButton({submit(when(action){
            "批量设置"->"time";"另存脚本"->"new";"另存为公共步骤组"->"group";"另存并续录"->"extend";else->"delete"
        })},enabled=valid){Text("确认")}},dismissButton={TextButton({action=""}){Text("返回")}})
    }
}

@Composable private fun PasteLine() {
    Text("  ↓ 粘贴到此处",Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(5.dp),
        color=MaterialTheme.colorScheme.onPrimaryContainer,style=MaterialTheme.typography.labelSmall)
}
