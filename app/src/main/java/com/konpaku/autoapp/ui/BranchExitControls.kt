package com.konpaku.autoapp.ui

import androidx.compose.ui.Modifier

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*

@Composable
internal fun BranchExitControls(label: String, value: BranchExit, update: (BranchExit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }) {
            val tail = if (value.action == BranchAction.DELAY) " · ${value.minutes} 分钟" else ""
            Text("$label → ${value.action.title}$tail")
        }
        DropdownMenu(open,{ open=false }) {
            for (action in BranchAction.entries) DropdownMenuItem({ Text(action.title) },{
                update(value.copy(action=action))
                open=false
            })
        }
    }
    if (value.action == BranchAction.DELAY) {
        var text by remember { mutableStateOf(value.minutes.toString()) }
        NumberField("几分钟后重查（1 至 1440）", text) { input ->
            if (input.isEmpty()) text = input
            else input.toIntOrNull()?.takeIf { it in 1..1440 }?.let {
                text = input
                update(value.copy(minutes=it))
            }
        }
        if (text.toIntOrNull() != value.minutes) Text("将沿用 ${value.minutes} 分钟",color=MaterialTheme.colorScheme.error)
    }
    val hint = when (value.action) {
        BranchAction.CONTINUE -> return
        BranchAction.DONE -> "托管记作本周期已完成。"
        BranchAction.TODAY -> "本游戏日的剩余任务不再包含此项。"
        BranchAction.LATER -> "下一次执行剩余日常时重查。"
        BranchAction.DELAY -> "到时可重查。只有定时自动运行触发的日常才会另设闹钟，跨游戏刷新时间不补跑。"
    }
    Text("执行此分支后结束本脚本和剩余轮次。$hint",style=MaterialTheme.typography.bodySmall)
    if (value.action == BranchAction.DELAY || value.action == BranchAction.LATER)
        Text("重查从脚本开头执行。请把判断放在要避免重复的操作之前。",style=MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(2.dp))
}
