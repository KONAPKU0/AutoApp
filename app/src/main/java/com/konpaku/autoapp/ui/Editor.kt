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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.konpaku.autoapp.data.move
import com.konpaku.autoapp.data.validPair
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.navigationTarget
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
    val hasRaw by produceState(false, script.id) {
        value = withContext(Dispatchers.IO) { host.store.file(script, "recording.json").isFile }
    }
    var dialog by rememberSaveable(script.id) { mutableStateOf("") }
    var index by rememberSaveable(script.id) { mutableIntStateOf(-1) }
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
        else host.saveEdit(script.copy(steps = modified))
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
            if (host.recentRecordingId == script.id && ready) item {
                RecordingSaved(script.steps.size) { host.recentRecordingId = null }
            }
            item {
                Surface(shape = RoundedCornerShape(20.dp), color = colors.primaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Text(script.game.name + "  ·  " + script.game.width + " × " + script.game.height,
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
                            TextButton(onClick = { host.recordEdit(script, script.steps.size, 0) }, enabled = ready) {
                                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                                Text("追加录制")
                            }
                        }
                        TextButton(modifier = Modifier.fillMaxWidth(), onClick = { tools = !tools }) {
                            Text(if (tools) "收起工具" else if (hasRaw) "历史、分析与删除" else "历史与删除")
                            Icon(if (tools) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
                        }
                        if (tools) {
                            HorizontalDivider()
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { dialog = "undo" }, enabled = ready) { Text("撤销") }
                                TextButton(onClick = { dialog = "history" }, enabled = ready) { Text("历史版本") }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                if (hasRaw) TextButton(enabled = ready, onClick = { dialog = "analyze" }) {
                                    Text("重新分析")
                                }
                                TextButton(onClick = {
                                    if (usedBy.isEmpty()) dialog = "delete"
                                    else host.notice = "请先从流程「${usedBy.first().name}」移除此脚本"
                                }, enabled = ready) { Text("删除脚本", color = colors.error) }
                            }
                        }
                    }
                }
            }
            item { RecordingAdvice(host, script, ready) }
            item { ScriptHealth(host, script, ready) { index = it; dialog = "step" } }
            item { ScriptRecovery(host, script) }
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
                            Spacer(Modifier.height(5.dp))
                            Text("${step.kind.caption()}  ·  延时 ${step.delayMs} ms" +
                                if (step.stableObservation) "  ·  连续核对" else "",
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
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
                                "toggle" -> update(i, step.copy(enabled = !step.enabled))
                                "copy" -> host.saveEdit(script.copy(steps = script.steps.toMutableList().apply {
                                    add(i + 1, step.copy(name = step.name + " 副本", enabled = false))
                                }))
                                "insert" -> host.recordEdit(script, i, 0)
                                "up" -> host.saveEdit(script.move(i, i - 1))
                                "down" -> host.saveEdit(script.move(i, i + 1))
                                else -> dialog = command
                            }
                        }
                    }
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
    if (!ready) return
    val dismiss = { dialog = "" }
    when (dialog) {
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
        "step" -> script.steps.getOrNull(index)?.let { step ->
            EditAction(host, script, markers[index], index, dismiss, onDelete = { dialog = "drop" }) { updated ->
                update(index, updated)
                dismiss()
            }
        }
        "history", "undo" -> Versions(host, script, dialog == "undo", dismiss)
        "replace", "condition" -> EditRange(host, script, index, dialog == "condition", dismiss)
        "from" -> AlertDialog(onDismissRequest = dismiss, title = { Text("从第 ${index + 1} 步开始") },
            text = { Text("请先将游戏切到该步骤的起始页面。将实际执行从此处到结尾的已启用步骤。") },
            confirmButton = { TextButton(onClick = { dismiss(); host.playFrom(script, index) }) { Text("开始执行") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
        "analyze", "delete", "drop" -> {
            val (label, message) = when (dialog) {
                "analyze" -> "重新分析" to "将使用原始录制重新生成步骤，覆盖手动编辑。"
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
                        } else host.saveEdit(script.copy(steps = script.steps.filterIndexed { i, _ -> i != index }))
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

private fun Kind.caption() = when (this) {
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
private fun EditAction(host: AutoApp, script: Script, originalMarker: Outcome?, index: Int, dismiss: () -> Unit,
                       onDelete: () -> Unit, onSave: (Step) -> Unit) {
    val step = script.steps[index]
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var targetCrop by remember { mutableStateOf<Replacement?>(null) }
    var outcomeCrop by remember { mutableStateOf<Replacement?>(null) }
    var threshold by remember { mutableFloatStateOf(step.threshold) }
    var resultThreshold by remember { mutableFloatStateOf(originalMarker?.threshold ?: .90f) }
    val marker = outcomeCrop?.let { Outcome(image = it.name, region = it.region, threshold = resultThreshold) } ?: originalMarker
    var name by remember { mutableStateOf(step.name) }
    var delay by remember { mutableStateOf(step.delayMs.toString()) }
    var timeout by remember { mutableStateOf(step.timeoutMs.toString()) }
    var count by remember { mutableStateOf(step.count.toString()) }
    var verify by remember { mutableStateOf(step.verifyResult) }
    var retry by remember { mutableStateOf(step.allowRetry) }
    var advanced by remember(step) { mutableStateOf(false) }
    var expected by remember { mutableStateOf(marker?.text.orEmpty()) }
    var first by remember { mutableStateOf(step.text) }
    var second by remember { mutableStateOf(step.otherwiseText) }
    val conditionChanged = step.kind == Kind.IF && (first.trim() != step.text || second.trim() != step.otherwiseText)
    val branchError = conditionChanged && !validPair(first, second)
    val changed = expected.trim() != marker?.text.orEmpty()
    val textError = verify && changed && expected.isNotBlank() && expected.split('|').any {
        it.isBlank() || isLoadingLabel(it) || Safety.approval(it) || Safety.blocked(it)
    }
    val validNumbers = name.isNotBlank() && (delay.toLongOrNull() ?: -1L) in 0..3_600_000L &&
        (timeout.toLongOrNull() ?: 0L) in 1..3_600_000L && (count.toIntOrNull() ?: 0) in 1..999
    AlertDialog(onDismissRequest = { if (!saving) dismiss() },
        title = { Text("第 ${index + 1} 步 · ${step.kind.caption()}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StepImages(host, script, index, originalMarker) { result, crop ->
                    if (result) {
                        expected = ""
                        verify = true
                        outcomeCrop = crop
                    } else {
                        retry = false
                        targetCrop = crop
                    }
                }
                if (targetCrop != null) Text("新目标图片已选定。保存后按图片匹配，保留原触点。", style = MaterialTheme.typography.bodySmall)
                if (outcomeCrop != null && !changed) Text("新结果图片已选定", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it.take(80) }, singleLine = true, label = { Text("步骤名称") })
                NumberField("执行前延时 (ms)", delay) { delay = it }
                if (step.kind == Kind.LOOP) {
                    NumberField("重复次数", count) { count = it }
                } else if (step.kind != Kind.STOP) {
                    NumberField("识别超时 (ms)", timeout) { timeout = it }
                }
                if (!validNumbers) Text("名称不能为空。延时可为 0，超时须大于 0，均不超过一小时。循环最多 999 次。", color = MaterialTheme.colorScheme.error)
                if (step.text.isNotBlank() && step.kind != Kind.IF && targetCrop == null) Text("目标文字  ${step.text}")
                if (step.kind.isTap()) {
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("验证点击结果", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Switch(checked = verify, onCheckedChange = { verify = it })
                    }
                    if (verify) {
                        if (marker != null && !changed && marker.image.isNotBlank() && outcomeCrop == null) {
                            val preview by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, marker.image) {
                                value = withContext(Dispatchers.IO) {
                                    runCatching { BitmapFactory.decodeFile(host.store.file(script, marker.image).path)
                                        ?.asImageBitmap() }.getOrNull()
                                }
                            }
                            preview?.let { Image(it, "结果标志", Modifier.fillMaxWidth().height(54.dp),
                                contentScale = ContentScale.Fit) }
                        }
                        OutlinedTextField(expected, { expected = it.take(80) }, singleLine = true,
                            isError = textError, label = { Text("结果文字（可选）") })
                        Text(when {
                            textError -> "请填写明确的页面标题或状态，排除加载、确认和付费提示"
                            changed && expected.isNotBlank() -> "保存后仅匹配全屏文字，替代原有图片或区域"
                            marker == null || changed -> "未设置标志时只点击一次。可以填写进入目标页后才出现的文字"
                            step.outcome == null && outcomeCrop == null -> "沿用下一步等待的目标。关闭本项不会移除下一步"
                            else -> "连续两次识别到结果后继续。超时后只复查结果"
                        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (step.kind == Kind.IF || step.kind == Kind.LOOP) {
                    if (step.kind == Kind.IF) {
                        OutlinedTextField(first, { first = it.take(80) }, singleLine = true,
                            label = { Text(if (step.image.isBlank()) "条件一" else "条件一 · 已有图片") })
                    }
                    Text("匹配后  " + step.yes.joinToString(" → ") { it.name }.ifBlank { "跳过" })
                    if (step.kind == Kind.IF) {
                        OutlinedTextField(second, { second = it.take(80) }, singleLine = true,
                            label = { Text(if (step.otherwiseImage.isBlank()) "条件二" else "条件二 · 已有图片") })
                        Text("匹配后  " + step.no.joinToString(" → ") { it.name }.ifBlank { "跳过" })
                        if (conditionChanged) Text(if (branchError) "请填写两组互不重叠的有效页面文字"
                            else "保存后将改用全屏文字识别，替代原有条件图片和区域",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                val imageTarget = targetCrop != null || step.image.isNotBlank() ||
                    step.kind == Kind.IF && step.otherwiseImage.isNotBlank()
                val imageResult = step.kind.isTap() && verify && !changed &&
                    (outcomeCrop != null || step.outcome?.image?.isNotBlank() == true)
                val canRetry = step.kind.isTap() && verify && targetCrop == null &&
                    step.navigationTarget() && (expected.isNotBlank() || (!changed && marker != null))
                if (imageTarget || imageResult || canRetry) {
                    HorizontalDivider()
                    TextButton(onClick = { advanced = !advanced }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (!advanced && canRetry && retry) "进阶设置 · 重试已开启" else "进阶识别设置",
                            Modifier.weight(1f))
                        Icon(if (advanced) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
                    }
                    if (advanced) {
                        if (imageTarget) Threshold("目标图片相似度", threshold) { threshold = it }
                        if (imageResult) Threshold("结果图片相似度", resultThreshold) { resultThreshold = it }
                        if (canRetry) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("原页面无响应时最多重试 2 次", Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall)
                            Switch(checked = retry, onCheckedChange = { retry = it })
                        }
                    }
                }
                if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onDelete, enabled = !saving) {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(6.dp))
                    Text("删除步骤", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(enabled = validNumbers && !textError && !branchError && !saving, onClick = {
            val result = when {
                !verify -> step.outcome
                changed -> expected.trim().takeIf { it.isNotEmpty() }?.let { Outcome(text = it) }
                outcomeCrop != null -> marker
                else -> step.outcome?.copy(threshold = resultThreshold)
            }
            val target = targetCrop
            val image = outcomeCrop?.takeIf { it.name == result?.image }
            val base = when {
                conditionChanged -> step.copy(text = first.trim(), otherwiseText = second.trim(), stableObservation=false,
                    image = "", otherwiseImage = "", region = null, alternate = null, variants = emptyList())
                target != null -> step.copy(kind = Kind.TAP_IMAGE, image = target.name, text = "", region = target.region, alternate = null)
                else -> step
            }
            val modified = base.copy(name = name.trim(), delayMs = delay.toLong(), timeoutMs = timeout.toLong(),
                count = count.toInt(), outcome = result, verifyResult = verify, allowRetry = retry, threshold = threshold)
            if (image == null && target == null) onSave(modified) else {
                saving = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            listOfNotNull(target, image).forEach { host.store.snapshot(script, it.name, it.bytes) }
                        }
                        onSave(modified)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { problem = e.message ?: "无法保存图片" }
                    finally { saving = false }
                }
            }
        }) { Text("保存") } },
        dismissButton = { TextButton(enabled = !saving, onClick = dismiss) { Text("取消") } })
}

@Composable
private fun Threshold(title: String, value: Float, change: (Float) -> Unit) {
    Column {
        Text(title + "  " + (value * 100).roundToInt() + "%", style = MaterialTheme.typography.labelLarge)
        Slider(value, onValueChange = change, valueRange = .5f..1f, steps = 49)
    }
}

@Composable
private fun NumberField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, { change(it.filter { c -> c in '0'..'9' }.take(7)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), label = { Text(label) })
}
