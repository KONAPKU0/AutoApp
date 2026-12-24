package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CorrectionHints(
    host: AutoApp, script: Script, step: Step, editable: Boolean = false, applyDraft: ((Step) -> Unit)? = null,
) {
    if (!host.displayPrefs.getBoolean(REMEMBER_EDITS,true)) return
    val rows by key(script.game,script.id,step) {
        produceState<List<Correction>>(emptyList()) {
            value = withContext(Dispatchers.IO) { runCatching { host.store.editsFor(script,step) }.getOrDefault(emptyList()) }
        }
    }
    if (rows.isEmpty()) return
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("相似目标的修改记录", style = MaterialTheme.typography.titleSmall)
            Text("仅供参考。采纳只会填入下方列出的内容，请试识别后再保存。", style = MaterialTheme.typography.bodySmall)
            rows.forEach { row ->
                Text(row.summary,style = MaterialTheme.typography.bodyMedium)
                val proposal = row.propose(step)
                if (proposal != step && applyDraft != null) {
                    val fields = buildList {
                        if (proposal.text!=step.text) add("模糊匹配「"+proposal.text+"」")
                        if (proposal.enhance!=step.enhance) add("模板蒙版")
                        if (proposal.delayMs!=step.delayMs) add("延时 "+proposal.delayMs+" ms")
                        if (proposal.timeoutMs!=step.timeoutMs) add("等待 "+proposal.timeoutMs+" ms")
                    }
                    TextButton(onClick = { applyDraft(proposal) },enabled = editable) {
                        Text("采纳 "+fields.joinToString("、"))
                    }
                }
            }
        }
    }
}

@Composable
internal fun CorrectionSettings(host: AutoApp) {
    val prefs = host.displayPrefs
    var enabled by remember { mutableStateOf(prefs.getBoolean(REMEMBER_EDITS,true)) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("记住步骤修改",Modifier.weight(1f))
        Switch(enabled,{ enabled=it; prefs.edit().putBoolean(REMEMBER_EDITS,it).apply() })
    }
    Text("仅在本机保留最近 96 条修改，在同游戏、同分辨率的相似目标编辑时提示。关闭会停用记录与提示。",style=MaterialTheme.typography.bodySmall)
    TextButton({ confirm=true }) { Text("清空修改记录") }
    if (confirm) AlertDialog(
        onDismissRequest={ confirm=false },
        title={ Text("清空修改记录？") },
        text={ Text("将移除所有游戏的修改提示，不影响已保存的脚本。") },
        dismissButton={ TextButton({ confirm=false }) { Text("取消") } },
        confirmButton={ TextButton({
            confirm=false
            scope.launch {
                val ok=withContext(Dispatchers.IO) { runCatching { host.store.forgetEdits() }.isSuccess }
                host.notice=if (ok) "已清空修改记录" else "清空失败，请重试"
            }
        }) { Text("清空") } },
    )
}
