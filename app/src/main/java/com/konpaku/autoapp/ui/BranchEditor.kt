package com.konpaku.autoapp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.checkScript
import kotlinx.coroutines.*

internal fun branchProblem(a: RecognitionRule, b: RecognitionRule): String? {
    a.error(false)?.let { return "条件一 · $it" }
    b.error(false)?.let { return "条件二 · $it" }
    if (a.region == b.region && a.activeText.isNotBlank() && b.activeText.isNotBlank() &&
        !validPair(a.activeText, b.activeText)) return "两个条件包含相同的文字，请分别框选范围或修改文字"
    if (a.region == b.region && a.activeImage.isNotBlank() && a.activeImage == b.activeImage &&
        a.enhance == b.enhance) return "两个条件使用相同图片，请分别框选范围或更换模板"
    return null
}

private fun Step.probeSources(first: Step?, other: Step?): Step {
    val files = (listOf(before, first?.before, other?.before, after, first?.after, other?.after)
        .filterNotNull() + frames + first?.frames.orEmpty()).filter { it.isNotBlank() }.distinct()
    return copy(before = files.firstOrNull().orEmpty(), after = files.getOrNull(1).orEmpty(),
        frames = files.drop(2).take(4))
}

/** A null original wraps two adjacent ranges. Both rules share one unsaved working copy. */
@Composable
internal fun BranchEditor(
    host: AutoApp, script: Script, index: Int, original: Step?, dismiss: () -> Unit,
    onDelete: (() -> Unit)?, onSave: ((Step) -> Unit)?,
) {
    val seed = script.steps[index]
    val base = remember(seed) {
        original ?: Step("判断 · " + seed.name.take(70), Kind.IF, text = seed.text,
            otherwiseText = alreadyClaimed(seed.text), timeoutMs = seed.timeoutMs,
            before = seed.before, after = seed.after, frames = seed.frames)
    }
    var edited by remember { mutableStateOf(base) }
    var name by remember { mutableStateOf(base.name) }
    var delay by remember { mutableStateOf(base.delayMs.toString()) }
    var timeout by remember { mutableStateOf(TimeoutDraft(base)) }
    var count by remember { mutableIntStateOf(1) }
    var alternate by remember { mutableIntStateOf(0) }
    val max = script.steps.size - index
    val primary = if (original == null) script.steps.subList(index, index + count) else edited.yes
    val secondary = if (original == null) script.steps.subList(index + count, index + count + alternate) else edited.no
    val first = base.branchSide(false)
    val second = base.branchSide(true)
    val initialA = remember { RecognitionRule.target(first) }
    val initialB = remember { RecognitionRule.target(second) }
    var a by remember { mutableStateOf(initialA) }
    var b by remember { mutableStateOf(initialB) }
    val left = if (a == initialA) first else a.applyTarget(first)
    val right = if (b == initialB) second else b.applyTarget(second)
    val gate = if (original != null && a == initialA && b == initialB) edited else edited.withConditions(left, right)
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val issue = when {
        name.isBlank() || (delay.toLongOrNull() ?: -1L) !in 0L..3_600_000L -> "请检查名称和延时"
        original == null && primary.none { it.enabled } -> "条件一至少要有一个启用的步骤"
        else -> branchProblem(a,b)
    }
    val example = gate.probeSources(primary.firstOrNull(), secondary.firstOrNull())
    val samples = listOf(example.before,example.after) + example.frames
    val assets = (a.draftImages + b.draftImages).filterKeys { it == gate.image || it == gate.otherwiseImage }
    fun save() {
        if (saving || issue != null) return
        saving = true
        scope.launch {
            try {
                val updated = timeout.applyTo(gate).copy(name = name.trim(), delayMs = delay.toLong(), manual = true)
                val next = if (original == null) script.guardRange(index, count, updated, alternate)
                    else script.copy(steps = script.steps.toMutableList().apply { set(index, updated) })
                checkScript(next.copy(steps = next.steps.mapIndexed { i, s -> if (i == index) s.copy(enabled = true) else s }),1,null)
                withContext(Dispatchers.IO) {
                    assets.forEach { (file, bytes) -> host.store.snapshot(script, file, bytes) }
                }
                if (onSave != null) onSave(updated)
                else { host.saveEdit(next); dismiss() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "保存分支失败" }
            finally { saving = false }
        }
    }

    FullEditorDialog(close = { if (!saving) dismiss() }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = dismiss, enabled = !saving) { Text("取消") }
            Text("条件分支", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Button(enabled = !saving && issue == null && timeout.valid, onClick = { save() }) { Text("保存分支") }
        }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it.take(80) }, singleLine = true, label = { Text("步骤名称") })
            Text("只执行唯一命中的分支。都没命中时等待，超时按设置处理。两边都命中时暂停。")
            Text("可看图选字、框选模板或补拍虚拟屏。在图像增强里可取色、调容差和编辑遮罩。", style = MaterialTheme.typography.bodySmall)
            for (isSecond in listOf(false, true)) key(isSecond) {
                val wait = if (isSecond) right else left
                val group = if (isSecond) secondary else primary
                val sample = wait.copy(before = example.before, after = example.after, frames = example.frames)
                val preview = script.copy(steps = listOf(sample))
                RulePanel(host, preview, 0, sample, if (isSecond) b else a,
                    result = false, enabled = true, branch = true,
                    title = if (isSecond) "条件二" else "条件一",
                    onChange = { if (isSecond) b = it else a = it })
                if (original == null) {
                    if (!isSecond) RangeCount("从第 ${index+1} 步起", count, 1, max) {
                        count = it
                        alternate = minOf(alternate, max - count)
                    } else RangeCount("取紧接的步骤", alternate, 0, max - count) { alternate = it }
                }
                BranchExitControls(if (isSecond) "条件二执行后" else "条件一执行后",
                    if (isSecond) edited.noExit else edited.yesExit) {
                    edited = if (isSecond) edited.copy(noExit=it) else edited.copy(yesExit=it)
                }
                Text("命中后 · " + group.joinToString(" → ") { it.name }.ifBlank { "跳过本段" },
                    color = MaterialTheme.colorScheme.primary)
            }
            if (b != initialB && (base.alternate != null || base.variants.isNotEmpty()))
                Text("条件二已更换，保存后移除其旧的备用状态。")
            if (issue != null) Text(issue, color = MaterialTheme.colorScheme.error)
            else key(gate, samples) { BranchTrial(host,script,gate,samples,assets) }
            NumberField("执行前延时 (ms)", delay) { delay = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("连续两帧确认同一分支", Modifier.weight(1f))
                Switch(checked = edited.stableObservation, onCheckedChange = { edited = edited.copy(stableObservation = it) })
            }
            val siblings = if (original == null) script.steps.take(index) + gate + script.steps.drop(index + count + alternate)
                else script.steps
            TimeoutControls(timeout, script.recovery.mode, siblings, index) { timeout = it }
            if (original != null) ChildTimeouts(edited, script.recovery.mode) { edited = it }
            if (onDelete != null) TextButton(onClick = onDelete) { Text("删除步骤", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun BranchTrial(host: AutoApp, script: Script, gate: Step, samples: List<String>, assets: Map<String,ByteArray>) {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun trial(source: SampleSource) {
        busy = true
        scope.launch {
            try {
                val frame = source.load(host, script)
                val result = try { inspectFrame(host, script, gate, frame, false, assets) }
                    finally { frame.recycle() }
                message = source.title + " · " + when (result.matchedBranch) {
                    true -> "符合条件一"
                    false -> "符合条件二"
                    null -> result.summary
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "无法读取画面" }
            finally { busy = false }
        }
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) trial(SampleSource("本机截图", uri = uri))
    }
    Text("同屏试识别 · 不点击",style = MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilledTonalButton(enabled = !busy,onClick = { trial(SampleSource("虚拟屏")) }) { Text("当前虚拟屏") }
        TextButton(enabled = !busy,onClick = { choose.launch("image/*") }) { Text("本机截图") }
        samples.filter(String::isNotBlank).forEachIndexed { i, file ->
            val title = "录制帧 ${i+1}"
            OutlinedButton(enabled = !busy,onClick = { trial(SampleSource(title,file)) }) { Text(title) }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
}
