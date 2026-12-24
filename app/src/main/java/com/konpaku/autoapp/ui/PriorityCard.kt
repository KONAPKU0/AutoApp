package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.StepAddress
import com.konpaku.autoapp.engine.RepairReason
import com.konpaku.autoapp.engine.ReviewPriority
import com.konpaku.autoapp.recorder.RecordingChange
import com.konpaku.autoapp.recorder.RecordingPlan

@Composable
internal fun PriorityCard(host: AutoApp, script: Script, item: ReviewPriority, plan: RecordingPlan,
                          ready: Boolean, inspect: (StepAddress, Boolean) -> Unit) {
    val address = item.at
    val step = address.step(script)
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(item.reason.title, style = type.labelLarge,
                color = if (item.reason <= RepairReason.MISSED) colors.error else colors.tertiary)
            Text(address.label(script) + " · " + step.name, style = type.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.details.forEach { Text(it, style = type.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(enabled = ready, onClick = { inspect(address, false) }) {
                    Text(if (item.reason == RepairReason.INTERRUPTED) "定位中断步骤" else "核对这一步")
                }
                if (step.kind.canReidentify) TextButton(enabled = ready, onClick = { inspect(address, true) }) {
                    Text("看图试识别")
                }
            }
            // Only an already validated, one-for-one fix for this exact step can be applied here.
            // Other proposals and the user's multi-selection belong to the full review.
            val index = plan.proposals.indexOfFirst {
                address.parent == null && it.index == address.index && it.length == 1 && it.replacement.size == 1 &&
                    it.kind in setOf(RecordingChange.MASK, RecordingChange.FINISH)
            }
            val revised = remember(script, plan, index) {
                if (index < 0) null else runCatching { plan.applyTo(script, setOf(index)) }.getOrNull()
            }
            if (revised != null) {
                val suggestion = plan.proposals[index]
                HorizontalDivider()
                Text(suggestion.title, style = type.titleSmall, color = colors.primary)
                Text(suggestion.detail, style = type.bodySmall)
                OutlinedButton(enabled = ready, onClick = { host.applyRecordingAdvice(script, revised) }) {
                    Text("仅应用这项建议")
                }
                Text("可从脚本历史撤销", style = type.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
