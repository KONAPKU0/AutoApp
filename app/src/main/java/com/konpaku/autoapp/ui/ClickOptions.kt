package com.konpaku.autoapp.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.*

@Composable
internal fun ClickOptions(plan: ClickPlan, result: Boolean, change: (ClickPlan)->Unit) {
    var open by remember { mutableStateOf(plan.mode != ClickMode.ONCE || plan.timeout != ReceiptTimeout.PAUSE) }
    TextButton(onClick={ open = !open }) { Text("点击策略 · " + plan.mode.title) }
    if (!open) return
    @Composable fun <T> choices(options: List<T>, selected: T, title:(T)->String, select:(T)->Unit) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            options.forEach { item -> FilterChip(item==selected, {select(item)}, {Text(title(item))}) }
        }
    }
    choices(ClickMode.entries,plan.mode,{it.title}) { change(plan.copy(mode=it)) }
    if (plan.mode != ClickMode.ONCE) {
        var count by remember { mutableStateOf(plan.count.toString()) }
        var delay by remember { mutableStateOf(plan.intervalMs.toString()) }
        NumberField(if (plan.mode == ClickMode.COUNT) "总点击次数" else "最多点击次数（含首次）",count) {
            count = it; change(plan.copy(count=it.toIntOrNull() ?: 0))
        }
        NumberField("最小间隔 (ms)",delay) {
            delay = it; change(plan.copy(intervalMs=it.toLongOrNull() ?: 0))
        }
        Text(when(plan.mode) {
            ClickMode.RETRY -> "仅原页面未变化且目标仍在时重试。"
            ClickMode.UNTIL -> "每次重新查找目标。看到完成条件立即停止点击。"
            else -> "在首次命中位置连续点击，到达次数后再检查结果。"
        }, style=MaterialTheme.typography.bodySmall)
    }
    if (result) {
        Text("点击后等待结果超时")
        choices(ReceiptTimeout.entries,plan.timeout,{it.title}) { change(plan.copy(timeout=it)) }
    }
    runCatching { plan.checkInput(result) }.exceptionOrNull()?.message?.let {
        Text(it,color=MaterialTheme.colorScheme.error)
    }
}
