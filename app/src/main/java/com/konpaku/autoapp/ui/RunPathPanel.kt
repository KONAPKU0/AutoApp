package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun RunPathPanel(host:AutoApp, script:Script, record:TaskRecord?=null) {
    var show by remember(script,record) { mutableStateOf(false) }
    if (record==null) {
        OutlinedButton({ show=true },modifier=Modifier.fillMaxWidth()) { Text("查看上次执行路径") }
        if (!show) return
    }
    val loaded by produceState<Pair<RunPath,String>?>(null,script,record,show) {
        value=null
        value=withContext(Dispatchers.IO) {
            val path=host.store.runPath(script,record)
            val incident=path.entries.lastOrNull { it.type=="ISSUE" }
            val stamp=record?.startedAt ?: incident?.time ?: 0L
            val unchanged=host.store.file(script,"script.json").lastModified() in 1L..stamp
            val number=(record?.step ?: incident?.step)?.takeIf { unchanged }
            val diagnosis=number?.let { script.steps.getOrNull(it-1) }?.let {
                path.diagnosis(Stability(host.store,script,0).track(it))
            }.orEmpty()
            path to diagnosis
        }
    }
    val (path,summary)=loaded ?: run {
        if (show) Text("正在读取执行路径…")
        return
    }
    if (record!=null) {
        if (summary.isNotEmpty()) Text("当前规则 · "+summary,style=MaterialTheme.typography.bodyMedium)
        if (path.entries.isEmpty()) return
        TextButton({show=true}) { Text("查看本次执行路径") }
    }
    if (!show) return
    Dialog({ show=false },properties=DialogProperties(usePlatformDefaultWidth=false,securePolicy=SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxWidth(.94f).widthIn(max=600.dp).fillMaxHeight(.88f),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("实际执行路径",style=MaterialTheme.typography.titleLarge)
                Text("按执行顺序显示最近 160 条事件。子步骤沿用外层编号。记录开始执行不代表已点击或成功。",style=MaterialTheme.typography.bodySmall)
                val entries=path.entries
                if (entries.isEmpty()) Text("还没有本机执行记录。")
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if (summary.isNotBlank()) item { Text(summary) }
                    path.divergence?.let { item { Text(it,color=MaterialTheme.colorScheme.primary) } }
                    itemsIndexed(entries) { i,e ->
                        val style=MaterialTheme.typography
                        val category=when(e.type) {
                            "ISSUE" -> "异常"
                            "RESUME" -> "续跑"
                            "BRANCH" -> "分支"
                            "ITERATION" -> "循环"
                            "POPUP" -> "弹窗"
                            "ROUTE" -> "页面找回"
                            "SHIFT" -> "偏移修复"
                            "SKIP" -> "跳过"
                            "RESULT" -> "观察"
                            else -> e.action?.caption().orEmpty()
                        }
                        val elapsed=(e.time-entries.first().time).coerceAtLeast(0)
                        Text("${i+1}  ·  第 ${e.round} 轮 / 第 ${e.step} 步  ·  +${elapsed/1000}.${elapsed/100%10}s",style=style.labelMedium)
                        Text("$category   ${e.text}",color=if (e.type=="ISSUE") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        HorizontalDivider(Modifier.padding(top=8.dp))
                    }
                }
                TextButton({show=false}) { Text("关闭") }
            }
        }
    }
}
