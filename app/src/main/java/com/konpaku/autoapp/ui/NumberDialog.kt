package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.engine.quantity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
private fun <T> NumberChoice(label: String, selected: T, choices: List<T>, title: (T) -> String, change: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label · ${title(selected)} ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { option ->
                DropdownMenuItem(text = { Text(title(option)) }, onClick = { change(option); open = false })
            }
        }
    }
}

@Composable
internal fun NumberDialog(
    host: AutoApp, script: Script, index: Int, close: () -> Unit, edit: ((Step) -> Unit)? = null,
) {
    val step = script.steps.getOrNull(index) ?: return
    val old = step.numberRule.takeIf { edit != null }
    val available = script.steps.take(index).mapNotNull { it.numberRule?.name }.distinct()
    val seed = generateSequence(1) { it + 1 }.map { "数值$it" }.first { it !in available }
    var rule by remember { mutableStateOf(old ?: NumberRule(seed)) }
    var positiveExit by remember { mutableStateOf(if (old == null) BranchExit() else step.yesExit) }
    var negativeExit by remember { mutableStateOf(if (old == null) BranchExit() else step.noExit) }
    var area by remember { mutableStateOf(step.region.takeIf { old != null }) }
    var operand by remember { mutableStateOf(rule.operand.toString()) }
    var threshold by remember { mutableStateOf(rule.threshold.toString()) }
    var limit by remember { mutableStateOf(rule.limit.toString()) }
    var count by remember { mutableIntStateOf(1) }
    var alternate by remember { mutableIntStateOf(0) }
    var timeout by remember { mutableStateOf(TimeoutDraft(step)) }
    var message by remember { mutableStateOf("") }
    var example by remember { mutableStateOf("") }
    val current = rule.copy(
        operand = if (rule.op == NumberMath.NONE) 1 else operand.toIntOrNull() ?: -1,
        threshold = if (rule.use == NumberUse.BRANCH) threshold.toIntOrNull() ?: -1 else 0,
        limit = if (rule.use == NumberUse.REPEAT) limit.toIntOrNull() ?: -1 else 10,
    )
    val capture = rule.source.isEmpty()
    val storeOnly = rule.use == NumberUse.SAVE
    val framePath = step.before.ifBlank { step.yes.firstOrNull()?.before.orEmpty() }
    var source by remember { mutableStateOf(SampleSource("操作前", framePath)) }
    var serial by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
        if (it != null) source = SampleSource("本机截图", uri = it)
    }
    var frame by remember(source, serial, capture) { mutableStateOf<Bitmap?>(null) }
    var issue by remember(source, serial, capture) { mutableStateOf("") }
    LaunchedEffect(source, serial, capture) {
        if (!capture) return@LaunchedEffect
        try { frame = source.load(host, script) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message ?: "未取得截图" }
    }
    val photo = frame
    val region = area
    var reading by remember(photo, region, rule.part) { mutableStateOf<Int?>(null) }
    var status by remember(photo, region, rule.part) { mutableStateOf("") }
    LaunchedEffect(photo, region, rule.part) {
        if (photo == null || region == null) return@LaunchedEffect
        delay(280)
        status = "局部试识别中…"
        try {
            reading = withContext(Dispatchers.Default) { host.vision.quantity(photo, region, rule.part) }
            status = if (reading == null) "未读到唯一数值，请框紧数字，留出少许边缘。" else ""
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = e.message ?: "局部识别失败" }
    }
    val raw = if (capture) reading else example.toIntOrNull()
    val preview = raw?.let(current::evaluate)
    AlertDialog(onDismissRequest = close, title = { Text("数值与变量") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (old?.use == NumberUse.SAVE) Text("记录变量") else
                NumberChoice("用途", rule.use, NumberUse.entries.filter { old == null || it != NumberUse.SAVE },
                    { it.title }) { rule = rule.copy(use = it) }
            NumberChoice("读取", rule.source, (listOf("") + available + rule.source).distinct(),
                { it.ifEmpty { "框选画面" } }) { rule = rule.copy(source = it) }
            if (capture) {
                Row {
                    if (framePath.isNotEmpty()) TextButton(onClick = {
                        source = SampleSource("操作前",framePath); serial++
                    }) { Text("录制图") }
                    TextButton(onClick = { source = SampleSource("当前画面"); serial++ }) { Text("当前画面") }
                    TextButton(onClick = { picker.launch("image/*") }) { Text("本机截图") }
                }
                if (issue.isNotBlank()) Text(issue, color = MaterialTheme.colorScheme.error)
                if (photo != null) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 135.dp, max = 280.dp)
                        .aspectRatio(photo.width.toFloat() / photo.height)) {
                        FrameSurface(photo, FrameTool.AREA, emptyList(), area, null, null,
                            onWord = {}, onBox = { area = it }, onPoint = { _, _ -> })
                    }
                    Text("双指放大，单指框选 187/240 这样的数值。松手自动试识别。", style = MaterialTheme.typography.bodySmall)
                }
                NumberChoice("取值",rule.part,NumberPart.entries,{ it.title }) { rule = rule.copy(part = it) }
                if (status.isNotEmpty()) Text(status)
            } else {
                Text("读取本轮前面步骤保存的值。缺少变量时按查找超时设置处理。")
                NumberField("预览用示例值（不保存）",example) { example = it }
            }
            NumberChoice("计算",rule.op,NumberMath.entries,{ it.title }) { rule = rule.copy(op = it) }
            if (rule.op != NumberMath.NONE) NumberField("运算值", operand) { operand = it }
            OutlinedTextField(value = rule.name, onValueChange = { rule = rule.copy(name = it.trim().take(24)) },
                label = { Text("计算结果保存为") }, singleLine = true)
            Text("每轮脚本开始时清空变量。同名值会被覆盖。",style = MaterialTheme.typography.bodySmall)
            when (rule.use) {
                NumberUse.BRANCH -> {
                    NumberChoice("比较",rule.test,NumberTest.entries,{ it.symbol }) { rule = rule.copy(test = it) }
                    NumberField("比较值",threshold) { threshold = it }
                }
                NumberUse.REPEAT -> NumberField("循环上限（1 至 99）",limit) { limit = it }
                NumberUse.SAVE -> Text("在这一步之前插入。只记录数值，不点击。")
            }
            if (preview != null) {
                val verdict = when {
                    storeOnly -> "保存变量"
                    !preview.yes -> "走否则分支"
                    rule.use == NumberUse.REPEAT -> "循环 ${preview.rounds} 次"
                    else -> "条件成立"
                }
                Text("试算 · $raw → ${preview.value} · $verdict",color = MaterialTheme.colorScheme.primary)
            } else if (raw != null) Text("参数有误或结果超出整数范围")
            if (!storeOnly) {
                BranchExitControls("成立执行后",positiveExit) { positiveExit = it }
                BranchExitControls("否则执行后",negativeExit) { negativeExit = it }
                if (edit == null) {
                    val remaining = script.steps.size - index
                    RangeCount("从第 ${index+1} 步起", count, 1, remaining) {
                        count = it; alternate = minOf(alternate, remaining - it)
                    }
                    Text(script.steps.drop(index).take(count).joinToString(" → ") { it.name })
                    RangeCount(if (rule.use == NumberUse.REPEAT) "次数 ≤ 0 时改用" else "否则取后续",alternate,0,remaining-count) { alternate = it }
                    Text(script.steps.drop(index + count).take(alternate).joinToString(" → ") { it.name }.ifBlank { "跳过" })
                } else {
                    Text("执行 · " + step.yes.joinToString(" → ") { it.name })
                    Text("否则 · " + step.no.joinToString(" → ") { it.name }.ifBlank { "跳过" })
                }
            }
            Text("连续两帧数值相同才采用。读不清时不会按 0 处理。",style = MaterialTheme.typography.bodySmall)
            if (edit != null) TimeoutControls(timeout, script.recovery.mode, script.steps, index) { timeout = it }
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(onClick = {
            try {
                val box = area.takeIf { capture }
                fun Step.applyExits() = if (storeOnly) copy(yesExit=BranchExit(),noExit=BranchExit())
                    else copy(yesExit=positiveExit,noExit=negativeExit)
                if (edit == null) {
                    val inserted = script.addNumberRule(index, if (storeOnly) 0 else count,
                        if (storeOnly) 0 else alternate, current, box)
                    val changed = inserted.copy(steps = inserted.steps.mapIndexed { i,s ->
                        if (i==index) s.applyExits() else s
                    })
                    checkScript(changed,1,null)
                    host.saveEdit(changed)
                    close()
                } else {
                    val updated = timeout.applyTo(step).copy(name = current.description(), numberRule = current,
                        region = box, manual = true).applyExits()
                    updated.checkNumberRule()
                    edit(updated)
                }
            } catch (e: IllegalArgumentException) { message = e.message ?: "请核对参数" }
        }, enabled = edit == null || timeout.valid) { Text("保存") }
    }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
