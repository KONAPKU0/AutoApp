package com.konpaku.autoapp.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*

@Composable
private fun ListNumber(
    label: String, value: Int, signed: Boolean = false, update: (Int) -> Unit,
) {
    var raw by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if (value != Int.MIN_VALUE && value != raw.toIntOrNull()) raw = value.toString()
    }
    OutlinedTextField(raw, { entered ->
        if (entered.length <= 6 && (if (signed) entered.removePrefix("-") else entered).all { it.isDigit() }) {
            raw = entered
            update(entered.toIntOrNull() ?: Int.MIN_VALUE)
        }
    }, singleLine = true, label = { Text(label) }, modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun ListSearchPanel(
    host: AutoApp, script: Script, index: Int, step: Step, target: RecognitionRule, update: (ListSearch?) -> Unit,
) {
    val config = step.listSearch
    var tool by remember { mutableStateOf<FrameTool?>(null) }
    var source by remember { mutableStateOf<SampleSource?>(null) }
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        Text("滚动查找",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        TextButton({ tool = FrameTool.AREA }) { Text(if (config == null) "框选列表并启用" else "重选列表") }
        if (config != null) TextButton({ update(null) }) { Text("关闭") }
    }
    if (config != null) {
        val area = config.area
        Text("仅在列表内查找和滑动 · (${area.left}, ${area.top}) 至 (${area.right}, ${area.bottom})。请覆盖目标和按钮两列。",style=MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            ListDirection.entries.forEach { direction ->
                FilterChip(config.direction == direction, { update(config.copy(direction=direction)) }, { Text(direction.label) })
            }
        }
        ListNumber("最多滑动次数（0 到 30）",config.limit) { update(config.copy(limit=it)) }
        Text("列表稳定后才滑动，到底或达到上限后只等待。查找与滑动共用本步超时，0 次可只做同一行定位。",style=MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            ListAction.entries.forEach { action ->
                FilterChip(config.action == action, {
                    update(config.copy(action=action, dx=0, dy=0, tolerance=28))
                }, { Text(action.label) })
            }
        }
        when (config.action) {
            ListAction.ROW -> {
                OutlinedTextField(config.button, { update(config.copy(button=it.take(80))) },
                    singleLine=true, label={ Text("同一行的按钮文字，可用 | 分隔") }, modifier=Modifier.fillMaxWidth())
                TextButton({ tool = FrameTool.WORDS }) { Text("从画面点选按钮文字") }
                ListNumber("上下容差（像素）",config.tolerance) { update(config.copy(tolerance=it)) }
            }
            ListAction.OFFSET -> {
                ListNumber("水平偏移（向右为正）",config.dx,true) { update(config.copy(dx=it)) }
                ListNumber("垂直偏移（向下为正）",config.dy,true) { update(config.copy(dy=it)) }
                if (target.textBox != null || target.imageBox != null) {
                    TextButton({ tool = FrameTool.POINT }) { Text("从目标原图点选相对触点") }
                }
            }
            ListAction.TARGET -> Text("点击找到的目标中心。",style=MaterialTheme.typography.bodySmall)
        }
        config.error(script.game,step)?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        OutlinedButton({ tool = FrameTool.TEST },enabled=config.error(script.game,step)==null && target.error(false)==null) {
            Text("试识别列表和触点（不滑动）")
        }
    }
    tool?.let { current ->
        FrameWorkbench(host,script,index,step,target.copy(region=config?.area),false,current,source,
            onSource={ source=it },capture=null,onCapture=null,close={ tool=null },fixedTool=true,
            apply={ picked ->
                when (current) {
                    FrameTool.AREA -> picked.region?.let { update(config?.copy(area=it) ?: ListSearch(it)) }
                    FrameTool.WORDS -> update(config?.copy(button=picked.text.take(80)))
                    FrameTool.POINT -> (target.textBox ?: target.imageBox)?.let { anchor ->
                        update(config?.copy(dx=picked.x-(anchor.left+anchor.right)/2, dy=picked.y-(anchor.top+anchor.bottom)/2))
                    }
                    else -> Unit
                }
                tool=null
            })
    }
}
