package com.konpaku.autoapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.data.FailureMode
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction
import com.konpaku.autoapp.data.afterSkip

internal val Kind.canTimeOut: Boolean get() = this != Kind.LOOP && this != Kind.STOP

private fun List<Step>.destination(index: Int) =
    getOrNull(index)?.let { "第 ${index + 1} 步「${it.name}」" } ?: "本层末尾"

internal fun Step.timeoutSummary(siblings: List<Step> = emptyList(), index: Int = 0): String {
    val duration = if (timeoutMs % 1_000L == 0L) "${timeoutMs / 1_000} 秒" else "$timeoutMs ms"
    if (lostJump) return "跳转目标失效 · 超时已改为暂停，请重新设置"
    return when (onTimeout) {
        TimeoutAction.SKIP_STEP -> "可选 · 等待 $duration"
        TimeoutAction.SKIP_NEXT -> "$duration 超时 · 跳过本步及后 $skipCount 步" +
            if (siblings.isEmpty()) "" else " → " + siblings.destination(siblings.afterSkip(index, skipCount))
        TimeoutAction.JUMP -> "$duration 超时 · 跳转至" +
            if (siblings.isEmpty()) "后第 $jumpBy 步" else siblings.destination(index + jumpBy)
        else -> "$duration 超时 · ${onTimeout.title}"
    }
}

/** Both the inline editor and the quick menu commit exactly the same timeout fields.
 * Only the shortcut can suggest a shorter wait. Remember what to restore until the
 * user changes the time explicitly. */
internal data class TimeoutDraft(
    val milliseconds: String,
    val action: TimeoutAction,
    val count: String,
    private val suggestShortWait: Boolean,
    val jumpBy: Int = 0,
    val lostJump: Boolean = false,
    private val restoreAction: TimeoutAction = TimeoutAction.INHERIT,
    private val restoreWait: String? = null,
) {
    constructor(step: Step) : this(step.timeoutMs.toString(), step.onTimeout, step.skipCount.toString(),
        !step.manual && step.timeoutMs == 15_000L && step.onTimeout == TimeoutAction.INHERIT,
        step.jumpBy, step.lostJump)

    val optional get() = action == TimeoutAction.SKIP_STEP
    val validTime get() = (milliseconds.toLongOrNull() ?: 0L) in 1L..3_600_000L
    val validCount get() = action != TimeoutAction.SKIP_NEXT || (count.toIntOrNull() ?: 0) in 1..999
    val valid get() = validTime && validCount && (action != TimeoutAction.JUMP || jumpBy > 0)

    fun editTime(value: String) = copy(milliseconds = value, suggestShortWait = false, restoreWait = null)

    fun select(next: TimeoutAction): TimeoutDraft = when {
        next == action -> copy(lostJump = false)
        next == TimeoutAction.SKIP_STEP -> copy(action = next, restoreAction = action)
        else -> copy(action = next, milliseconds = restoreWait ?: milliseconds, restoreWait = null)
    }

    fun optional(enable: Boolean): TimeoutDraft {
        if (optional == enable) return this
        if (!enable) return select(restoreAction)
        val next = select(TimeoutAction.SKIP_STEP)
        return if (suggestShortWait) next.copy(milliseconds = "3000", restoreWait = milliseconds) else next
    }

    fun applyTo(step: Step): Step {
        require(valid)
        val changed = step.copy(timeoutMs = milliseconds.toLong(), onTimeout = action,
            jumpBy = if (action == TimeoutAction.JUMP) jumpBy else 0,
            lostJump = lostJump && action == TimeoutAction.PAUSE,
            skipCount = if (action == TimeoutAction.SKIP_NEXT) count.toInt() else step.skipCount)
        return if (changed == step) step else changed.copy(manual = true)
    }
}

@Composable
internal fun TimeoutControls(
    value: TimeoutDraft, inherited: FailureMode, siblings: List<Step>, index: Int, change: (TimeoutDraft) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().toggleable(value.optional, role = Role.Switch) { change(value.optional(it)) },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("可选步骤", style = MaterialTheme.typography.titleSmall)
                Text("找到目标就执行，超时后跳过本步", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            Switch(value.optional, onCheckedChange = null)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                NumberField("识别超时 (ms)", value.milliseconds) { change(value.editTime(it)) }
            }
            TextButton(onClick = { change(value.editTime("3000")) }) { Text("3 秒") }
        }
        if (!value.validTime) Text("请输入 1 到 3600000 毫秒", color = colors.error)
        Text("超时处理", style = MaterialTheme.typography.labelLarge)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(value.action.title, Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, "选择超时处理")
            }
            DropdownMenu(expanded, { expanded = false }) {
                TimeoutAction.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(option.title) }, onClick = {
                        expanded = false
                        change(value.select(option))
                    })
                }
            }
        }
        if (value.action == TimeoutAction.SKIP_NEXT) {
            NumberField("额外跳过的步数", value.count) { change(value.copy(count = it)) }
            if (!value.validCount) Text("请输入 1 到 999 步", color = colors.error)
            else Text("超时后 → " + siblings.destination(siblings.afterSkip(index, value.count.toInt())),
                style = MaterialTheme.typography.bodyMedium, color = colors.primary)
        }
        if (value.action == TimeoutAction.JUMP) {
            var choose by remember { mutableStateOf(false) }
            val targets = (index + 1..siblings.lastIndex).filter { siblings[it].enabled }
            if (targets.isEmpty()) {
                Text("没有同层后续已启用步骤，请更换超时处理。", color = colors.error)
            } else {
                OutlinedButton({ choose = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (value.jumpBy > 0) siblings.destination(index + value.jumpBy)
                        else "选择跳转目标", Modifier.weight(1f))
                    Icon(Icons.Default.ArrowDropDown, "选择跳转目标")
                }
                if (choose) AlertDialog(onDismissRequest = { choose = false },
                    title = { Text("选择跳转目标") },
                    text = {
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
                            items(targets.size) { n ->
                                val target = targets[n]
                                TextButton({
                                    change(value.copy(jumpBy = target - index))
                                    choose = false
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Text(siblings.destination(target), Modifier.weight(1f))
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton({ choose = false }) { Text("取消") } })
            }
        }
        if (value.lostJump && value.action == TimeoutAction.PAUSE) {
            Text("跳转目标失效，超时已改为暂停。可重新选择目标。", color = colors.error)
            TextButton({ change(value.copy(lostJump = false)) }) { Text("确认保留暂停") }
        }
        val hint = when (value.action) {
            TimeoutAction.INHERIT -> "当前脚本设置为「${inherited.title}」。"
            TimeoutAction.PAUSE -> "暂停并保留现场，等待手动处理。"
            TimeoutAction.SKIP_STEP -> "接着执行下一步。可单独调整等待时间。"
            TimeoutAction.SKIP_NEXT -> "本层后面还有 ${siblings.lastIndex - index} 步，含停用步骤。插入或删除时会调整步数以保留落点。"
            TimeoutAction.JUMP -> "只可跳至同层后续已启用步骤。目标删除、停用或移到前面后，超时将暂停。"
            TimeoutAction.SKIP_SCRIPT -> "结束当前脚本的剩余轮次。请确认下个脚本能从当前页面开始。"
            TimeoutAction.HOME_SKIP -> "先在预览中设为主页。无法确认已返回主页时会暂停。"
            TimeoutAction.STOP -> "结束本次执行，后续脚本也不再运行。"
        }
        Text(hint + "仅在查找目标超时时生效，点击后结果不明仍会暂停。",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun TimeoutDialog(
    step: Step, position: String, inherited: FailureMode, siblings: List<Step>, index: Int,
    close: () -> Unit, save: (Step) -> Unit
) {
    var draft by remember(step) { mutableStateOf(TimeoutDraft(step)) }
    var edited by remember(step) { mutableStateOf(step) }
    AlertDialog(onDismissRequest = close, title = { Text("$position · 超时处理") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(step.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                if (step.kind.canTimeOut) TimeoutControls(draft, inherited, siblings, index) { draft = it }
                ChildTimeouts(edited, inherited) { edited = it }
            }
        },
        confirmButton = {
            TextButton(enabled = draft.valid, onClick = {
                save(if (step.kind.canTimeOut) draft.applyTo(edited) else edited)
                close()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

/** Nested edits stay in the parent's working copy until its own save is confirmed. */
@Composable
internal fun ChildTimeouts(step: Step, inherited: FailureMode, change: (Step) -> Unit) {
    if (step.kind !in setOf(Kind.IF, Kind.LOOP)) return
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "收起子步骤超时处理" else "子步骤超时处理")
    }
    if (!expanded) return
    for (positive in listOf(true, false)) {
        val children = if (positive) step.yes else step.no
        val title = if (step.kind == Kind.LOOP) "循环" else if (positive) "条件一" else "条件二"
        children.forEachIndexed { i, child ->
            if (child.kind == Kind.STOP) return@forEachIndexed
            val number = "$title · 第 ${i + 1} 步"
            var open by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Text("$number · ${child.name}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(if (child.kind.canTimeOut) child.timeoutSummary(children, i) else "子步骤超时处理",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (open) TimeoutDialog(child, number, inherited, children, i, { open = false }) { item ->
                if (child != item) {
                    val updated = children.toMutableList().apply { set(i, item) }
                    change(if (positive) step.copy(yes = updated, manual = true) else step.copy(no = updated, manual = true))
                }
            }
        }
    }
}
