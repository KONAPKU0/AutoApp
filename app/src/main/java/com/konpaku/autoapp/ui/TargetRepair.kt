package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.ai.*
import com.konpaku.autoapp.data.*

@Composable
internal fun TargetRepair(host: AutoApp, script: Script, record: TaskRecord, inspection: Inspection,
                          ready: Boolean, close: () -> Unit) {
    val fix = inspection.fix ?: return
    var confirm by remember(fix) { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("本地核验通过 · ${fix.title}",style=MaterialTheme.typography.titleMedium)
            if (fix.retarget) inspection.repair?.let { repair ->
                val image = remember(repair) {
                    BitmapFactory.decodeByteArray(repair.bytes,0,repair.bytes.size)?.asImageBitmap()
                }
                if (image != null) Image(image,"新目标",Modifier.fillMaxWidth().height(68.dp))
            }
            Text(fix.diff,style=MaterialTheme.typography.bodyMedium)
            Text(fix.checks,style=MaterialTheme.typography.bodySmall)
            if (host.active) Text("结束执行后，可在执行报告里保存此建议。",style=MaterialTheme.typography.bodySmall)
            Button(enabled=ready,onClick={confirm=true}) { Text("预览第 ${record.step} 步修改") }
        }
    }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={ Text(fix.title) },
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(fix.diff)
            Text("保存前将再次核验脚本和现场。仅在下次运行生效，不会操作游戏或更改任务结果。可从历史版本撤销。")
        }},
        confirmButton={ TextButton(enabled=ready,onClick={
            confirm=false
            close()
            host.saveDiagnosticFix(script,record,fix)
        }) {Text("复核并保存")} },
        dismissButton={ TextButton(onClick={confirm=false}) {Text("取消")} })
}
