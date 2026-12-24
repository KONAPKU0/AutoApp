package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*

internal data class ArgumentRun(val script: Script, val rounds: Int, val trial: Int?)

@Composable internal fun ParameterEditor(script: Script, close: () -> Unit, save: (Script) -> Unit) {
    var draft by remember(script) { mutableStateOf(script) }
    val addresses = remember(script) { script.parameterSteps() }
    val error = remember(draft) { runCatching { draft.parameters() }.exceptionOrNull()?.message }
    FullEditorDialog(close=close) {
        Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(close) { Text("取消") }
            Text("脚本参数",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            Button(enabled=draft!=script && error==null,onClick={save(draft)}) { Text("保存") }
        }
        if (error != null) Text(error,Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(14.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item {
                Text("为文字目标或普通循环起一个参数名。运行时和流程内都能填值，留空名称则解除绑定。")
                Text("同名参数共用值。公共组的参数会随引用一起复制。改动已有的名称后，请检查使用它的流程。",
                    style=MaterialTheme.typography.bodySmall)
                if (addresses.isEmpty()) Text("暂无可设置的文字或普通循环步骤。")
            }
            items(addresses) { address ->
                val current = address.step(draft)
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text(address.label(draft)+" · "+current.name)
                        Text(if (current.kind==Kind.LOOP) "默认循环 ${current.count} 次"
                            else "默认文字 · ${current.text}", style=MaterialTheme.typography.bodySmall)
                        OutlinedTextField(current.parameter,{ value ->
                            val key = value.trim().take(24)
                            draft = address.replace(draft,current.copy(parameter=key,
                                parameterRequired=key.isNotEmpty() && current.parameterRequired))
                        },Modifier.fillMaxWidth(),singleLine=true,label={ Text("参数名") })
                        if (current.parameter.isNotEmpty()) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("必须填值",Modifier.weight(1f))
                                Switch(current.parameterRequired,{
                                    draft = address.replace(draft,current.copy(parameterRequired=it))
                                })
                            }
                            TextButton(onClick={
                                draft = address.replace(draft,current.copy(parameter="",parameterRequired=false))
                            }) { Text("解除绑定") }
                        }
                    }
                }
            }
        }
    }
}

internal fun Script.argumentSummary(values: Map<String,String>): String =
    runCatching { parameters().joinToString(" · ") { item ->
        "${item.name} = " + item.effective(values).ifBlank { "待填写" }
    } }.getOrElse { it.message ?: "请检查参数" }

@Composable internal fun ArgumentFields(
    script: Script, values: Map<String,String>, update: (Map<String,String>) -> Unit
) {
    val params = remember(script) { runCatching { script.parameters() }.getOrDefault(emptyList()) }
    if (params.isEmpty() && values.isEmpty()) return
    HorizontalDivider()
    Text("脚本参数",style=MaterialTheme.typography.titleSmall)
    Text("设置只对本次运行或当前流程位置生效。更换目标文字会禁用原图兜底，搜索区域和完成条件不变。",
        style=MaterialTheme.typography.bodySmall)
    params.forEach { item ->
        OutlinedTextField(value=item.effective(values),onValueChange={ text ->
            update(values + (item.name to text.take(128)))
        },modifier=Modifier.fillMaxWidth(),singleLine=true,label={
            Text(item.name+" · "+item.label+if (item.required) "（必填）" else "")
        })
        if (item.name in values && !item.required) TextButton({update(values-item.name)}) {
            Text("恢复默认值 · ${item.default}")
        }
    }
    Text("实际执行 · "+script.argumentSummary(values),style=MaterialTheme.typography.bodyMedium)
    if (values.isNotEmpty()) TextButton({update(emptyMap())}) { Text("重置全部参数") }
}
