package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.installedVersion
import kotlinx.coroutines.*

@Composable
internal fun ReportInsights(host:AutoApp,reports:List<RunReport>,scripts:List<Script>,inspect:(TaskRecord)->Unit) {
    var open by remember { mutableStateOf(false) }
    val groups=remember(reports){reports.flatMap { it.items }.incidentGroups()}
    var count by remember(reports) { mutableIntStateOf(5) }
    OutlinedCard(modifier=Modifier.fillMaxWidth()) {
        TextButton({open=!open},Modifier.fillMaxWidth()) {
            Text((if(open) "收起" else "展开")+"异常与等待排行 · ${groups.size} 处中断")
        }
        if(!open) return@OutlinedCard
        Column(Modifier.padding(horizontal=14.dp,vertical=6.dp)) {
            Text("同一任务和步号合并展示，点选查看最近一次现场。仅统计筛选结果。",style=MaterialTheme.typography.bodySmall)
            groups.take(count).forEach { group ->
                val row=group.latest
                TextButton({inspect(row)}) {
                    Text("${row.gameName} · ${row.scriptName}"+(if(row.step>0) " · 第 ${row.step} 步" else "")+
                        "\n${group.days} 天发生 ${group.count} 次"+if(group.resolved) " · 此后有完成记录" else " · 查看现场")
                }
            }
            if(groups.size>count) TextButton({count+=10}) {Text("更多中断")}
            HorizontalDivider()
            Text("最耗时的步骤",style=MaterialTheme.typography.titleMedium)
            Text("所选脚本在当前游戏版本下最近连续成功 3–7 次的中位数，不限报告日期。",style=MaterialTheme.typography.bodySmall)
            val slow by produceState<List<SlowRule>?>(null,reports,scripts) {
                value=withContext(Dispatchers.IO) {
                    val keys=reports.flatMap { it.items }.map { it.pkg to it.scriptId }.toSet()
                    val include=scripts.filter { (it.game.pkg to it.id) in keys }
                    val versions=include.map { it.game.pkg }.distinct().associateWith { host.installedVersion(it) }
                    runCatching { rankedWaits(include,host.store,versions) }.getOrDefault(emptyList())
                }
            }
            val list=slow
            if(list==null) LinearProgressIndicator() else if(list.isEmpty()) Text("成功样本不足")
            else list.forEach { item ->
                TextButton({host.openEditor(item.script)},enabled=!host.active && host.busy.isBlank()) {
                    Text("${item.script.name} · ${item.label}\n${item.phase} · ${item.ms} 毫秒 · 打开脚本")
                }
            }
        }
    }
}
