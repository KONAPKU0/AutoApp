package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
internal fun TargetRepair(host:AutoApp,script:Script,record:TaskRecord,info:Diagnosis,repair:Repair,
                          ready:Boolean,close:()->Unit) {
    val a=repair.anchor
    val b=a.box
    val image=remember(repair) { BitmapFactory.decodeByteArray(repair.bytes,0,repair.bytes.size).asImageBitmap() }
    var confirm by remember(repair) { mutableStateOf(false) }
    val reason = if(a.label.isEmpty()) "唯一相似图标" else "唯一同名文字「${a.label}」"
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("候选修复 · $reason", style=MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Image(image, "新的识别目标",Modifier.size(84.dp,52.dp))
                Text("匹配分数 ${(100*a.confidence).toInt()} / 100\n中心 (${(b.left+b.right)/2}, ${(b.top+b.bottom)/2})",
                    style=MaterialTheme.typography.bodyMedium)
            }
            Text(if(host.active)"停止本次执行后，在执行报告中确认修复。" else "请对照上方现场，确认候选仍是原来的目标。",style=MaterialTheme.typography.bodySmall)
            Button(enabled=ready,onClick={confirm=true}) { Text("修复第 ${record.step} 步") }
        }
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},title={ Text("更新识别目标？") },
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        text={Column {
            Image(image,"新目标",Modifier.fillMaxWidth().height(80.dp))
            Text("仅更新「${info.step?.name}」的目标和识别范围。下次运行生效，不会立即点击或更改任务结果。可从历史版本撤销。")
        }},
        confirmButton={ TextButton(enabled=ready,onClick={confirm=false;close();host.saveRepair(script,record,info,repair)}) {Text("确认保存")} },
        dismissButton={ TextButton(onClick={confirm=false}){Text("取消")} })
}
