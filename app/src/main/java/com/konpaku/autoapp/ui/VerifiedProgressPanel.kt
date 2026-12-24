package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.engine.VerifiedProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ProgressPanel(host: AutoApp, script: Script) {
    val pending by produceState<VerifiedProgress?>(null,script) {
        value = withContext(Dispatchers.IO) { host.journal().read(script) }
    }
    val point = pending?.takeIf { it.id == script.id && it.marker(script) != null } ?: return
    val attached = host.game == script.game && host.displayId > 0
    var confirm by remember(point) { mutableStateOf(false) }
    val destination = "第 ${point.round}/${point.rounds} 轮 · 第 ${point.next+1} 步 ${script.steps[point.next].name}"
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("上次中断 · $destination", style = MaterialTheme.typography.titleMedium)
            Text(if (point.next==0) "请回到上一轮结束画面，核对首步与上一轮的完成标志。"
                else "请先回到第 ${point.next} 步完成后的画面，再核对断点。新任务开始或跨游戏日后失效。")
            if (point.fromQueue) Text("只恢复当前脚本及剩余轮次，其余流程请另行检查。")
            TextButton(onClick = {
                if (attached) confirm = true else host.open(script.game)
            }) { Text(if (attached) "核对并从断点恢复" else "打开游戏定位现场") }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("已确认下一步还没执行？") },
        text = { Text("将同时核对上一步的完成标志和下一步目标。通过后执行 $destination，并继续本脚本。") },
        confirmButton = {
            Button(onClick = { confirm = false; host.resumeProgress(script,point) }) { Text("核对并执行") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
    )
}
