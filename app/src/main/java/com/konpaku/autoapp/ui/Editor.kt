package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction
import com.konpaku.autoapp.data.move
import com.konpaku.autoapp.data.changeSelected
import com.konpaku.autoapp.data.deferredReviews
import com.konpaku.autoapp.data.StepAddress
import com.konpaku.autoapp.data.StepFilter
import com.konpaku.autoapp.data.stepIndex
import com.konpaku.autoapp.data.duplicateStep
import com.konpaku.autoapp.data.nextAfter
import com.konpaku.autoapp.data.replaceSibling
import com.konpaku.autoapp.data.validPair
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.TrialSection
import com.konpaku.autoapp.engine.resultMarker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun Editor(host: AutoApp, script: Script) {
    val ready = host.busy.isBlank() && !host.active
    val usedBy = host.flows.filter { it.uses(script.id) }
    var parameters by remember(script) { mutableStateOf(false) }
    if (parameters) ParameterEditor(script,{ parameters=false }) {
        host.saveEdit(it,onSaved={ parameters=false })
    }
    var dialog by rememberSaveable(script.id) { mutableStateOf("") }
    var reviewing by rememberSaveable(script.id) { mutableStateOf(false) }
    var simulating by rememberSaveable(script.id) { mutableStateOf(false) }
    var finding by rememberSaveable(script.id) { mutableStateOf<StepFilter?>(null) }
    val simple = host.simpleHome
    val reviewState = rememberSaveableStateHolder()
    val incomplete = remember(script) { script.stepIndex().count { it.missing && !it.disabled } }
    var batch by rememberSaveable(script.id) { mutableStateOf<IntArray?>(null) }
    var bulkSelection by rememberSaveable(script.id) { mutableStateOf<IntArray?>(null) }
    var location by rememberSaveable(script.id) { mutableStateOf<StepAddress?>(null) }
    var reidentify by rememberSaveable(script.id) { mutableStateOf(false) }
    var compareImages by rememberSaveable(script.id) { mutableStateOf(false) }
    fun openAt(address: StepAddress, compare: Boolean) {
        location = address
        reidentify = compare
        compareImages = false
        dialog = "detail"
    }
    LaunchedEffect(ready,script,host.updateInspection) {
        if (ready) host.updateInspection?.let { (expected,address) ->
            host.updateInspection = null
            if (expected == script) {
                if (address == null) simulating = true else openAt(address,false)
            }
        }
    }
    val pending = remember(script) { script.deferredReviews() }
    LaunchedEffect(ready,script.id,host.incidentEdit) {
        val request = host.incidentEdit ?: return@LaunchedEffect
        if (ready) {
            host.incidentEdit=null
            if (request.first == script && request.second in script.steps.indices)
                openAt(StepAddress(request.second),false)
        }
    }
    val selected = remember(batch) { batch?.toSet() }
    val queue = remember(pending, selected) { pending.filter { selected == null || it.index in selected } }
    val pendingIndices = remember(pending) { pending.mapTo(mutableSetOf()) { it.index } }
    var index by rememberSaveable(script.id) { mutableIntStateOf(-1) }
    var sectionEnd by rememberSaveable(script.id) { mutableIntStateOf(-1) }
    LaunchedEffect(ready,script.id,host.reviewAfterRecording) {
        if (ready && host.reviewAfterRecording == script.id) {
            host.reviewAfterRecording = null
            reviewing = true
        }
    }
    var rounds by rememberSaveable(script.id) { mutableIntStateOf(1) }
    var tools by rememberSaveable(script.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val markers = remember(script) {
        script.steps.mapIndexed { i, step -> step.resultMarker(script.steps.getOrNull(i + 1)?.takeIf { it.enabled }) }
    }
    val missing = script.steps.indices.count { i ->
        val step = script.steps[i]
        step.enabled && step.kind.isTap() && step.verifyResult && step.before.isNotBlank() && markers[i] == null
    }
    val list = rememberLazyListState()
    var source by remember(script, ready) { mutableIntStateOf(-1) }
    var pointer by remember { mutableFloatStateOf(0f) }
    fun nearest(): Int {
        val layout = list.layoutInfo
        val y = pointer + layout.viewportStartOffset
        val key = layout.visibleItemsInfo.filter { it.key is String }
            .minByOrNull { abs(it.offset + it.size / 2f - y) }?.key as? String
        return key?.removePrefix("step-")?.toIntOrNull() ?: -1
    }
    val target = if (source >= 0) nearest() else -1
    LaunchedEffect(source) {
        while (source >= 0) {
            val height = list.layoutInfo.viewportSize.height
            val delta = when {
                pointer < height * .10f -> -height * .012f
                pointer > height * .90f -> height * .012f
                else -> 0f
            }
            if (delta != 0f) list.scrollBy(delta)
            delay(25)
        }
    }
    fun update(i: Int, step: Step) {
        val modified = script.steps.toMutableList().apply { this[i] = step }
        if (usedBy.isNotEmpty() && modified.none { it.enabled }) host.notice = "流程中的脚本至少启用一个步骤"
        else host.saveEdit(script.replaceSibling(i, step), correction=script.steps[i] to step)
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().pointerInput(script, ready) {
                if (!ready) return@pointerInput
                detectDragGesturesAfterLongPress(
                    onDragStart = { start ->
                        val view = list.layoutInfo
                        val y = start.y.toInt() + view.viewportStartOffset
                        val key = view.visibleItemsInfo.firstOrNull { y in it.offset until it.offset + it.size }?.key
                        pointer = start.y
                        source = (key as? String)?.removePrefix("step-")?.toIntOrNull() ?: -1
                    },
                    onDrag = { change, _ -> if (source >= 0) { change.consume(); pointer = change.position.y } },
                    onDragCancel = { source = -1 },
                    onDragEnd = {
                        val end = nearest()
                        if (source >= 0 && end >= 0 && source != end) host.saveEdit(script.move(source, end))
                        source = -1
                    }
                )
            },
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (ready) item { ProgressPanel(host,script) }
            if (host.recentRecordingId == script.id && ready) item {
                RecordingSaved(script.steps.size) { host.recentRecordingId = null }
            }
            item {
                Surface(shape = RoundedCornerShape(20.dp), color = colors.primaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Text((if (script.shared) "公共步骤组 · " else "") + script.game.name + "  ·  " + script.game.width + " × " + script.game.height,
                            style = MaterialTheme.typography.labelMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(script.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold)
                            IconButton(onClick = { dialog = "name" }, enabled = ready) {
                                Icon(Icons.Default.Edit, "修改脚本名称")
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${script.steps.count { it.enabled }}/${script.steps.size} 步启用",
                                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(enabled = ready && script.steps.any { it.enabled }, onClick = {
                                index = script.steps.indexOfFirst { it.enabled }
                                sectionEnd = script.steps.indexOfLast { it.enabled }
                                dialog = "section"
                            }) { Text("区间试跑") }
                            TextButton(onClick = { host.recordEdit(script, script.steps.size, 0) }, enabled = ready) {
                                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                                Text("追加录制")
                            }
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { reviewing = true }, enabled = ready, modifier = Modifier.weight(1.4f),
                                contentPadding = PaddingValues(horizontal = 8.dp,vertical = 8.dp)) {
                                Text(if (pending.isEmpty()) "集中检查" else "集中检查 · 待办 ${pending.size}")
                            }
                            OutlinedButton(enabled=ready,onClick={simulating=true},modifier=Modifier.weight(1f)) {
                                Text("离线试跑")
                            }
                        }
                        if (incomplete > 0) TextButton(enabled = ready,
                            onClick = { finding = StepFilter.INCOMPLETE }, modifier = Modifier.fillMaxWidth()) {
                            Text("缺完成检查 · $incomplete 项")
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled=ready,onClick={finding=StepFilter.ALL}) { Text("找步骤") }
                            TextButton({ index = -1; bulkSelection = null; dialog = "bulk" }, enabled = ready) { Text("多选与粘贴") }
                            TextButton(onClick = { dialog = "debug" }, enabled = ready) { Text("断点调试") }
                        }
                        if (!simple || tools) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                            val undo = host.edits.undo(script)
                            val redo = host.edits.redo(script)
                            TextButton({ if (undo != null) host.saveEdit(undo,-1) else dialog = "undo" },
                                enabled = ready) { Text("撤销") }
                            TextButton({ redo?.let { host.saveEdit(it,1) } }, enabled = ready && redo != null) { Text("重做") }
                        }
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            if (simple && !tools && !script.shared)
                                TextButton(enabled=ready,onClick={dialog="targetLibrary"}) { Text("统一目标库") }
                            TextButton(modifier = Modifier.weight(1f), onClick = { tools = !tools }) {
                                Text(if (tools) "收起工具" else "重新分析、历史与更多")
                                Icon(if (tools) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
                            }
                        }
                        if (script.shared) FilledTonalButton(onClick = { dialog = "groups" },
                            modifier = Modifier.fillMaxWidth(), enabled = ready) { Text("批量更新引用") }
                        if (tools) {
                            HorizontalDivider()
                            if (!script.shared) OutlinedButton(enabled=ready,onClick={dialog="targetLibrary"},
                                modifier=Modifier.fillMaxWidth()) { Text("统一目标库") }
                            TextButton(enabled = ready, onClick = { dialog = "pages" }, modifier = Modifier.fillMaxWidth()) {
                                Text("页面库")
                            }
                            OutlinedButton(enabled = ready, onClick = { dialog = "pageRoutes" }, modifier = Modifier.fillMaxWidth()) {
                                Text("按页面执行")
                            }
                            if (!script.shared) OutlinedButton(enabled=ready,onClick={dialog="navigation"},modifier=Modifier.fillMaxWidth()) {
                                Text("按已录路径找回页面")
                            }
                            OutlinedButton(enabled = ready, onClick = { dialog = "stability" }, modifier = Modifier.fillMaxWidth()) {
                                Text("运行稳定性与更新检查")
                            }
                            OutlinedButton(enabled = ready, onClick = { simulating = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("模拟运行与历史回测")
                            }
                            OutlinedButton(enabled=ready,onClick={ parameters=true },
                                modifier=Modifier.fillMaxWidth()) { Text("脚本参数") }
                            RunPathPanel(host,script)
                            if (!script.shared) TextButton(onClick = { dialog = "groups" },
                                modifier = Modifier.fillMaxWidth(), enabled = ready) { Text("引用公共步骤") }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { dialog = "analyze" }, enabled = ready) { Text("重新分析") }
                                TextButton(onClick = { dialog = "history" }, enabled = ready) { Text("历史版本") }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(enabled = ready, onClick = { host.saveEdit(script.copy(shared = !script.shared)) }) { Text(if (script.shared) "取消公共标记" else "设为公共步骤组") }
                                TextButton(onClick = {
                                    if (usedBy.isEmpty()) dialog = "delete"
                                    else host.notice = "请先从流程「${usedBy.first().name}」移除此脚本"
                                }, enabled = ready) { Text("删除脚本", color = colors.error) }
                            }
                        }
                    }
                }
            }
            if (script.hasSequenceNotes()) item {
                SequenceNotes(script, ready) { index = it; dialog = "step" }
            }
            if (!simple || tools) {
                item { RecordingAdvice(host, script, ready) }
                item { ScriptHealth(host, script, ready) { index = it; dialog = "step" } }
                item { ScriptRecovery(host, script) }
            }
            if (missing > 0) item {
                Surface(color = colors.surfaceVariant, shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("$missing 个点击缺少结果标志", style = MaterialTheme.typography.labelLarge)
                            Text("仅在本地分析，保留已有编辑", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(enabled = ready, onClick = { host.completeOutcomes(script) }) { Text("补全验证") }
                    }
                }
            }
            item {
                Text(if (source < 0) "操作步骤  ·  长按拖动排序" else "移动第 ${source + 1} 步到第 ${target + 1} 步",
                    Modifier.padding(top = 12.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall)
            }
            itemsIndexed(script.steps, key = { i, _ -> "step-$i" }) { i, step ->
                Surface(
                    enabled = ready, onClick = { index = i; dialog = "step" },
                    shape = RoundedCornerShape(18.dp),
                    color = when (i) {
                        target -> colors.primaryContainer
                        source -> colors.surfaceVariant
                        else -> colors.surface
                    }
                ) {
                    Row(Modifier.fillMaxWidth().padding(start = 10.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        StepImage(host, script, step, i)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f).alpha(if (step.enabled) 1f else .6f)) {
                            Text((if (step.enabled) "" else "已停用 · ") + step.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            if (i in pendingIndices) Text("稍后处理 · 见集中检查",
                                style = MaterialTheme.typography.labelMedium, color = colors.tertiary)
                            Spacer(Modifier.height(5.dp))
                            val type = if (step.sharedGroup == null) step.kind.caption() else "公共引用 · ${step.yes.size} 步"
                            Text("$type  ·  延时 ${step.delayMs} ms" +
                                if (step.stableObservation) "  ·  连续核对" else "",
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            if (step.kind.canTimeOut && step.onTimeout != TimeoutAction.INHERIT) {
                                Text(step.timeoutSummary(script.steps, i), style = MaterialTheme.typography.labelMedium,
                                    color = if (step.lostJump) colors.error else colors.primary)
                            }
                            if (step.kind.isTap()) {
                                val marker = markers[i]
                                val result = when {
                                    !step.verifyResult -> "结果验证已关闭"
                                    marker == null -> "无结果标志 · 只点一次"
                                    step.outcome == null -> "验证下一步的等待目标"
                                    marker.text.isBlank() -> "验证结果图片"
                                    else -> "验证「${marker.text}」"
                                }
                                Text(result, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (step.verifyResult && marker != null) colors.primary else colors.onSurfaceVariant)
                            }
                        }
                        IconButton(enabled = ready && step.enabled, onClick = { host.play(script, trial = i) }) {
                            Icon(Icons.Default.PlayArrow, "试跑第 ${i + 1} 步", tint = colors.primary)
                        }
                        StepMenu(step, i, script.steps.size, ready) { command ->
                            index = i
                            when (command) {
                                "section" -> { sectionEnd = i; dialog = command }
                                "toggle" -> update(i, step.copy(enabled = !step.enabled))
                                "copy" -> host.saveEdit(script.duplicateStep(i))
                                "bulk" -> { bulkSelection = null; dialog = command }
                                "insert" -> host.recordEdit(script, i, 0)
                                "up" -> host.saveEdit(script.move(i, i - 1))
                                "down" -> host.saveEdit(script.move(i, i + 1))
                                else -> dialog = command
                            }
                        }
                    }
                }
                if (step.kind == Kind.IF || step.kind == Kind.LOOP) {
                    ChildSteps(host, script, StepAddress(i), ready, edit = ::openAt)
                }
            }
        }
        Surface(color = colors.surface) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { dialog = "rounds" }, enabled = ready,
                    modifier = Modifier.height(50.dp)) { Text("运行 $rounds 次") }
                Button(onClick = { host.play(script, rounds) }, enabled = ready && script.steps.any { it.enabled },
                    modifier = Modifier.weight(1f).height(50.dp)) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text("运行脚本")
                }
            }
        }
    }
    // Keep the review underneath the step dialog, including while the edit is being saved.
    if (simulating) SimulationDialog(host,script,{ simulating = false },::openAt) { at ->
        openAt(at,false)
        compareImages=true
    }
    // Suspend the review's OCR work during simulation, retaining the active tab and scroll position.
    if (reviewing && !simulating) reviewState.SaveableStateProvider(script.id) {
        RecordingReview(host, script, queue, selected, close = {
            reviewState.removeState(script.id)
            reviewing = false
            if (batch != null) {
                bulkSelection = batch
                batch = null
                dialog = "bulk"
            } else if (host.draftFlow?.uses(script.id) == true) {
                host.editing = null
                host.screen = "编排流程"
            }
        }, edit = ::openAt, update = ::update, opened = location.takeIf { dialog == "detail" },
            simulate = { simulating = true }, append = {
            reviewState.removeState(script.id)
            reviewing = false
            host.recordEdit(script,script.steps.size,0)
        })
    }
    finding?.let { initial ->
        StepFinder(script,ready,initial,{ finding=null }) { openAt(it,false) }
    }
    if (!ready) return
    val dismiss = { dialog = "" }
    when (dialog) {
        "groups" -> SharedGroupsDialog(host, script, dismiss)
        "targetLibrary" -> TargetLibrary(host,script,dismiss)
        "pages" -> PageLibrary(host,script.game,script,dismiss)
        "pageRoutes" -> PageBranches(host,script,dismiss)
        "navigation" -> NavigationEditor(host,script,dismiss)
        "debug" -> DebugSetup(script,dismiss) { stops,start ->
            dismiss()
            host.debug(script,stops,start)
        }
        "section" -> TrialSectionDialog(host,script,TrialSection(index,sectionEnd),dismiss)
        "bulk" -> BulkEdit(host, script, index, bulkSelection, dismiss, runSection = {
            index = it.first
            sectionEnd = it.last
            dialog = "section"
        }) { indices ->
            batch = indices.sorted().toIntArray()
            dialog = ""
            reviewing = true
        }
        "until", "extend" -> {
            val extend = dialog == "extend"
            AlertDialog(onDismissRequest = dismiss, title = { Text(if (extend) "运行到这里并续录" else "运行到这里") },
                text = { Text("将从头实际执行到第 ${index+1} 步。" + if (extend)
                    "确认到达后自动开始录制，新步骤会插入在此步之后。无法核验时请先确认画面。" else "") },
                confirmButton = { TextButton({ dismiss(); host.runUntil(script,index,extend) }) { Text("运行") } },
                dismissButton = { TextButton(dismiss) { Text("取消") } })
        }
        "name", "rounds" -> {
            val isName = dialog == "name"
            var value by remember(dialog) { mutableStateOf(if (isName) script.name else rounds.toString()) }
            val valid = if (isName) value.isNotBlank() else (value.toIntOrNull() ?: 0) in 1..99
            AlertDialog(onDismissRequest = dismiss,
                title = { Text(if (isName) "修改脚本名称" else "运行次数") },
                text = {
                    OutlinedTextField(value, { value = it.take(if (isName) 60 else 2) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = if (isName) KeyboardType.Text else KeyboardType.Number),
                        label = { Text(if (isName) "脚本名称" else "1 到 99 次") })
                },
                confirmButton = { TextButton(enabled = valid, onClick = {
                    if (isName) host.saveEdit(script.copy(name = value.trim())) else rounds = value.toInt()
                    dismiss()
                }) { Text("确定") } },
                dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
        }
        "timeout" -> script.steps.getOrNull(index)?.let { step ->
            TimeoutDialog(step, "第 ${index + 1} 步", script.recovery.mode, script.steps, index, dismiss) {
                if (it != step) update(index, it)
            }
        }
        "step", "detail" -> {
            val address = if (dialog == "step") StepAddress(index) else location ?: return
            val block = address.block(script)
            val row = address.index
            val current = block.steps.getOrNull(row) ?: return
            val bound = address.parent?.step(script)?.pageRoutes?.isNotEmpty() == true
            val siblings = if (bound) block.copy(steps = listOf(current)) else block
            val slot = if (bound) 0 else row
            val marker = current.resultMarker(siblings.steps.getOrNull(slot + 1)?.takeIf { it.enabled })
            val follow = queue.nextAfter(address)
            val process: ((Step) -> Unit)? = if (!reviewing || simulating || current.reviewHint == null) null else { edited ->
                val saved = address.replace(script, edited.copy(reviewHint = null))
                dismiss()
                host.saveEdit(saved,correction=current to edited) {
                    if (follow != null && reviewing) openAt(follow, false)
                }
            }
            val remove: (() -> Unit)? = when {
                bound -> null
                address.parent != null -> if (block.steps.size > 1) ({ dialog = "removeChild" }) else null
                batch != null -> null
                else -> ({ index = row; dialog = "drop" })
            }
            key(address) {
                EditAction(host, script, address, siblings, marker, slot, dismiss, remove, address.label(script),
                    dialog == "detail" && reidentify, dialog=="detail" && compareImages, process, follow != null) { updated ->
                    if (address.parent == null) update(row, updated)
                    else host.saveEdit(address.replace(script, updated), correction=current to updated)
                    dismiss()
                }
            }
        }
        "removeChild" -> location?.let { address ->
            AlertDialog(onDismissRequest = dismiss,
                title = { Text("删除子步骤") },
                text = { Text("${address.label(script)} · ${address.step(script).name}") },
                dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
                confirmButton = { TextButton(onClick = {
                    host.saveEdit(address.removeChild(script))
                    dismiss()
                }) { Text("删除") } })
        }
        "history", "undo" -> Versions(host, script, dialog == "undo", dismiss)
        "stability" -> StabilityDialog(host, script, dismiss, edit = { openAt(it,false) },
            inspect = { batch = it.toIntArray(); dialog = ""; reviewing = true })
        "replace", "condition" -> EditRange(host, script, index, dialog == "condition", dismiss)
        "number" -> NumberDialog(host,script,index,dismiss)
        "doneGuard" -> CompletionDialog(host,script,index,dismiss)
        "from" -> AlertDialog(onDismissRequest = dismiss, title = { Text("从第 ${index + 1} 步开始") },
            text = { Text("请先将游戏切到该步骤的起始页面。将实际执行从此处到结尾的已启用步骤。") },
            confirmButton = { TextButton(onClick = { dismiss(); host.playFrom(script, index) }) { Text("开始执行") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
        "analyze", "delete", "drop" -> {
            val (label, message) = when (dialog) {
                "analyze" -> "重新分析" to "将按当前顺序重新识别，保留手动选定的目标和已有完成条件。"
                "delete" -> "删除脚本" to "将永久删除「${script.name}」及其录制、截图和运行记录。"
                else -> "删除步骤" to "将从脚本中移除「${script.steps.getOrNull(index)?.name}」。"
            }
            AlertDialog(onDismissRequest = dismiss,
                title = { Text(label) }, text = { Text(message) },
                confirmButton = { TextButton(onClick = {
                    when (dialog) {
                        "analyze" -> host.reanalyze(script)
                        "delete" -> {
                            runCatching { host.store.delete(script) }.onFailure {
                                host.notice = it.message ?: "无法删除脚本"
                            }
                            host.refresh()
                            host.editing = null
                            host.screen = "脚本"
                        }
                        "drop" -> if (usedBy.isNotEmpty() && script.steps.filterIndexed { i, _ -> i != index }.none { it.enabled }) {
                            host.notice = "此脚本用于「${usedBy.first().name}」，请至少保留一步"
                        } else if (script.steps.size == 1) host.notice = "请至少保留一步"
                        else host.saveEdit(script.changeSelected(setOf(index)) { null })
                    }
                    dismiss()
                }) { Text(label, color = if (dialog == "analyze") colors.primary else colors.error) } },
                dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
        }
    }
}

@Composable
private fun StepImage(host: AutoApp, script: Script, step: Step, index: Int) {
    val path = step.before.ifBlank { step.image }
    val thumbnail by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, script.id, path) {
        value = null
        if (path.isNotBlank()) value = withContext(Dispatchers.IO) {
            runCatching {
                val opts = BitmapFactory.Options().apply { inSampleSize = if (step.before.isBlank()) 1 else 4 }
                BitmapFactory.decodeFile(host.store.file(script, path).path, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(width = 74.dp, height = 50.dp).clip(RoundedCornerShape(10.dp))
        .background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
        thumbnail?.let { Image(it, "操作前画面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Text((index + 1).toString().padStart(2, '0'),
            Modifier.align(if (thumbnail == null) Alignment.Center else Alignment.BottomStart)
                .background(colors.primary, RoundedCornerShape(topEnd = 8.dp, bottomStart = 8.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            color = colors.onPrimary, style = MaterialTheme.typography.labelSmall)
    }
}

internal fun Kind.caption() = when (this) {
    Kind.TAP -> "点击"
    Kind.LONG_PRESS -> "长按"
    Kind.SWIPE -> "滑动"
    Kind.TRACE -> "手势"
    Kind.WAIT_IMAGE -> "等待图片"
    Kind.TAP_IMAGE -> "点击图片"
    Kind.WAIT_TEXT -> "等待文字"
    Kind.TAP_TEXT -> "点击文字"
    Kind.IF -> "条件分支"
    Kind.LOOP -> "循环"
    Kind.STOP -> "停止"
}

@Composable
private fun EditAction(host: AutoApp, full: Script, address: StepAddress, script: Script, originalMarker: Outcome?, index: Int, dismiss: () -> Unit,
                       onDelete: (() -> Unit)?, position: String, reidentify: Boolean, compareImages:Boolean, process: ((Step) -> Unit)?,
                       hasNext: Boolean, onSave: (Step) -> Unit) {
    val step = script.steps[index]
    if (step.numberRule != null) {
        NumberDialog(host, script, index, dismiss, onSave)
        return
    }
    if (step.kind.isTap() || step.kind == Kind.WAIT_IMAGE || step.kind == Kind.WAIT_TEXT) {
        RecognitionEditor(host, script, index, originalMarker, dismiss, onDelete, onSave,
            position = position, reidentify = reidentify, process = process, hasNext = hasNext,
            evidenceScript = full, evidenceAt = address, compareImages = compareImages)
        return
    }
    if (step.kind == Kind.IF && step.completionGuard == null && step.pageRoutes.isEmpty()) {
        BranchEditor(host, script, index, step, dismiss, onDelete, onSave)
        return
    }
    var threshold by remember { mutableFloatStateOf(step.threshold) }
    var name by remember { mutableStateOf(step.name) }
    var delay by remember { mutableStateOf(step.delayMs.toString()) }
    var timeout by remember(step) { mutableStateOf(TimeoutDraft(step)) }
    var edited by remember(step) { mutableStateOf(step) }
    var count by remember { mutableStateOf(step.count.toString()) }
    var advanced by remember(step) { mutableStateOf(false) }
    val validNumbers = name.isNotBlank() && (delay.toLongOrNull() ?: -1L) in 0..3_600_000L &&
        (count.toIntOrNull() ?: 0) in 1..999
    AlertDialog(onDismissRequest = dismiss,
        title = { Text("$position · ${step.kind.caption()}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StepImages(host, script, index, originalMarker) { _, _ -> }
                if (step.kind == Kind.IF) CorrectionHints(host,script,step)
                OutlinedTextField(name, { name = it.take(80) }, singleLine = true, label = { Text("步骤名称") })
                NumberField("执行前延时 (ms)", delay) { delay = it }
                if (step.kind == Kind.LOOP) {
                    if (step.demonstratedWidth > 0) {
                        Text("按录制顺序执行 ${step.yes.size/step.demonstratedWidth} 轮，每轮独立核对，不能增加轮次。")
                        if (step.otherwiseText.isNotBlank()) Text("提前结束 · ${step.otherwiseText.replace("|"," / ")}")
                    } else NumberField("重复次数", count) { count = it }
                } else if (step.kind.canTimeOut && step.pageRoutes.isEmpty() && step.completionGuard==null) {
                    TimeoutControls(timeout, script.recovery.mode, script.steps, index) { timeout = it }
                }
                if (!validNumbers) Text("名称不能为空。延时可为 0，不超过一小时。循环最多 999 次。", color = MaterialTheme.colorScheme.error)

                if (step.completionGuard!=null) Text("已完成判断 · 连续两帧确认「${step.otherwiseText}」和页面标志才跳过。请在更多菜单查看或移除判断。")
                else if (step.pageRoutes.isNotEmpty()) PageRouteSummary(step)
                else if (step.kind == Kind.LOOP) Text("循环内容  " + step.yes.joinToString(" → ") { it.name })
                if (step.pageRoutes.isEmpty()) ChildTimeouts(edited, script.recovery.mode) { edited = it }
                if (step.image.isNotBlank() || step.kind == Kind.IF && step.otherwiseImage.isNotBlank()) {
                    HorizontalDivider()
                    TextButton(onClick = { advanced = !advanced }) { Text("进阶识别设置") }
                    if (advanced) Threshold("目标图片相似度", threshold) { threshold = it }
                }
                if (onDelete != null) TextButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(6.dp))
                    Text("删除步骤", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(enabled = validNumbers && timeout.valid, onClick = {
            onSave(timeout.applyTo(edited).copy(name = name.trim(), delayMs = delay.toLong(),
                count = count.toInt(), threshold = threshold, manual = true))
        }) { Text("保存") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable
internal fun Threshold(title: String, value: Float, change: (Float) -> Unit) {
    Column {
        Text(title + "  " + (value * 100).roundToInt() + "%", style = MaterialTheme.typography.labelLarge)
        Slider(value, onValueChange = change, valueRange = .5f..1f, steps = 49)
    }
}

@Composable
internal fun NumberField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, { change(it.filter { c -> c in '0'..'9' }.take(7)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), label = { Text(label) },
        modifier = Modifier.fillMaxWidth())
}
