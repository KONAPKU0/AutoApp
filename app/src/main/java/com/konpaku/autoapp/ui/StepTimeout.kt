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

internal val Kind.canTimeOut: Boolean get() = this != Kind.LOOP && this != Kind.STOP

internal fun Step.timeoutSummary(): String {
    val duration = if (timeoutMs % 1_000L == 0L) "${timeoutMs / 1_000} 秒" else "$timeoutMs ms"
    return when (onTimeout) {
        TimeoutAction.SKIP_STEP -> "可选 · 等待 $duration"
        TimeoutAction.SKIP_NEXT -> "$duration 超时 · 跳过本步及后 $skipCount 步"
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
    private val restoreAction: TimeoutAction = TimeoutAction.INHERIT,
    private val restoreWait: String? = null,
) {
    constructor(step: Step) : this(step.timeoutMs.toString(), step.onTimeout, step.skipCount.toString(),
        !step.manual && step.timeoutMs == 15_000L && step.onTimeout == TimeoutAction.INHERIT)

    val optional get() = action == TimeoutAction.SKIP_STEP
    val validTime get() = (milliseconds.toLongOrNull() ?: 0L) in 1L..3_600_000L
    val validCount get() = action != TimeoutAction.SKIP_NEXT || (count.toIntOrNull() ?: 0) in 1..999
    val valid get() = validTime && validCount

    fun editTime(value: String) = copy(milliseconds = value, suggestShortWait = false, restoreWait = null)

    fun select(next: TimeoutAction): TimeoutDraft = when {
        next == action -> this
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
            skipCount = if (action == TimeoutAction.SKIP_NEXT) count.toInt() else step.skipCount)
        return if (changed == step) step else changed.copy(manual = true)
    }
}

@Composable
internal fun TimeoutControls(
    value: TimeoutDraft, inherited: FailureMode, following: Int, change: (TimeoutDraft) -> Unit,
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
        }
        val hint = when (value.action) {
            TimeoutAction.INHERIT -> "当前脚本设置为「${inherited.title}」。"
            TimeoutAction.PAUSE -> "暂停并保留现场，等待手动处理。"
            TimeoutAction.SKIP_STEP -> "接着执行下一步。可单独调整等待时间。"
            TimeoutAction.SKIP_NEXT -> "本步之后同层还有 $following 步。按列表位置计数，含停用步骤，最多跳到本层末尾。"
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
    step: Step, position: String, inherited: FailureMode, following: Int, close: () -> Unit, save: (Step) -> Unit
) {
    var draft by remember(step) { mutableStateOf(TimeoutDraft(step)) }
    var edited by remember(step) { mutableStateOf(step) }
    AlertDialog(onDismissRequest = close, title = { Text("$position · 超时处理") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(step.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                if (step.kind.canTimeOut) TimeoutControls(draft, inherited, following) { draft = it }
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
                    Text(if (child.kind.canTimeOut) child.timeoutSummary() else "子步骤超时处理",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (open) TimeoutDialog(child, number, inherited, children.size - i - 1, { open = false }) { item ->
                if (child != item) {
                    val updated = children.toMutableList().apply { set(i, item) }
                    change(if (positive) step.copy(yes = updated, manual = true) else step.copy(no = updated, manual = true))
                }
            }
        }
    }
}
