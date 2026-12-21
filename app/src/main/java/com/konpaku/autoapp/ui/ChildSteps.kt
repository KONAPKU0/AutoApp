package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.ReviewItem
import com.konpaku.autoapp.engine.ReviewStatus
import com.konpaku.autoapp.engine.isTap

internal val Kind.canReidentify get() = isTap() || this == Kind.WAIT_TEXT || this == Kind.WAIT_IMAGE

/** Nested rows always edit the original block. A branch never borrows the other branch's next frame. */
@Composable
internal fun ChildSteps(
    host: AutoApp, script: Script, parent: StepAddress, ready: Boolean, report: ReviewItem? = null,
    edit: (StepAddress, Boolean) -> Unit,
) {
    val owner = parent.step(script)
    val count = owner.yes.size + owner.no.size
    if (count == 0) return
    val flagged = report?.children?.any { it.item.status >= ReviewStatus.INCOMPLETE } == true
    var expanded by rememberSaveable(parent) { mutableStateOf(flagged) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "收起子步骤" else "展开子步骤 · $count")
    }
    if (!expanded) return
    Column(Modifier.fillMaxWidth().padding(start = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (owner.pageRoutes.isNotEmpty()) PageRouteSummary(owner)
        for (positive in listOf(true, false)) {
            if (owner.pageRoutes.isNotEmpty() && positive) continue
            val siblings = if (positive) owner.yes else owner.no
            if (siblings.isEmpty()) continue
            val title = if (owner.pageRoutes.isNotEmpty()) "已绑定的操作" else if (owner.kind == Kind.LOOP) "循环体" else if (positive) "条件一" else "条件二"
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            val results = report?.children?.filter { it.positive == positive }
            siblings.forEachIndexed { i, child ->
                if (owner.demonstratedWidth > 0 && i % owner.demonstratedWidth == 0)
                    Text("第 ${i / owner.demonstratedWidth + 1} 轮", style = MaterialTheme.typography.labelLarge)
                val address = StepAddress(i, parent, positive)
                val row = results?.getOrNull(i)?.item
                val colors = MaterialTheme.colorScheme
                Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1} · ${child.name}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = { edit(address, false) }, enabled = ready) { Text("编辑子步骤") }
                        }
                        Text((if (child.enabled) "" else "已停用 · ") + child.kind.caption() + " · 延时 ${child.delayMs} ms",
                            style = MaterialTheme.typography.bodySmall)
                        if (child.kind.canTimeOut && child.onTimeout != TimeoutAction.INHERIT)
                            Text(child.timeoutSummary(siblings, i), style = MaterialTheme.typography.bodySmall,
                                color = if (child.lostJump) colors.error else colors.primary)
                        child.reviewHint?.let { Text("${it.source.label} · ${it.detail}",
                            style = MaterialTheme.typography.bodySmall, color = colors.tertiary) }
                        val advice = remember(child) { host.assistant.adviceFor(child) }
                        if (advice.isNotBlank()) Text("AI 提示 · $advice", style = MaterialTheme.typography.bodySmall)
                        if (row != null) Text("${row.status.label} · ${row.detail}", style = MaterialTheme.typography.bodySmall,
                            color = if (row.status == ReviewStatus.PROBLEM) colors.error else colors.onSurfaceVariant)
                        if (child.kind.canReidentify)
                            TextButton(onClick = { edit(address, true) }, enabled = ready) { Text("重新识别此步") }
                        else if (child.kind == Kind.IF || child.kind == Kind.LOOP)
                            ChildSteps(host, script, address, ready, row, edit)
                    }
                }
            }
        }
    }
}
