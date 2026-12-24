package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.engine.TapDecision
import com.konpaku.autoapp.engine.TapPrompt

@Composable
internal fun PendingTapDialog(host:AutoApp, point:TapPrompt, close:()->Unit) {
    val display = remember(point) { host.displayId }
    var selected by remember(point) { mutableStateOf<TapDecision?>(null) }
    val choice = selected
    AlertDialog(onDismissRequest = close,
        title = { Text(choice?.label ?: "点击已发出，结果待核实") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("「${point.step.name}」")
                if (choice == null) {
                    Text("普通继续只会核实结果。手动处理将记为人工协助。")
                    TapDecision.entries.filter(point::allows).forEach { action ->
                        OutlinedButton({ selected = action },Modifier.fillMaxWidth()) { Text(action.label) }
                    }
                } else Text(choice.detail)
            }
        },
        confirmButton = {
            if (choice != null) TextButton({
                close()
                host.decidePendingTap(point,choice,display)
            }) { Text("确认执行") }
        },
        dismissButton = {
            TextButton({ if (choice == null) close() else selected = null }) {
                Text(if (choice == null) "保持暂停" else "返回")
            }
        })
}
