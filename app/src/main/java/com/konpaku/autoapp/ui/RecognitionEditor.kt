package com.konpaku.autoapp.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.navigationTarget
import com.konpaku.autoapp.engine.modeChange
import kotlinx.coroutines.*

@Composable
internal fun RecognitionEditor(
    host: AutoApp, script: Script, index: Int, marker: Outcome?, dismiss: () -> Unit,
    onDelete: (() -> Unit)?, onSave: (Step) -> Unit, repair: (suspend (Step) -> Unit)? = null,
    position: String = "第 ${index + 1} 步", reidentify: Boolean = false,
    process: ((Step) -> Unit)? = null, hasNext: Boolean = false,
    keepRepair: Boolean = true, onKeepRepair: ((Boolean) -> Unit)? = null
) {
    val step = script.steps[index]
    val tap = step.kind.isTap()
    val originalTarget = remember(step) { RecognitionRule.target(step) }
    var target by remember(step) { mutableStateOf(originalTarget) }
    var newAfter by remember(step) { mutableStateOf<SampleSource?>(null) }
    val initial = remember(marker) { RecognitionRule.result(marker) }
    var result by remember(initial) { mutableStateOf(initial) }
    var sense by remember(marker) { mutableStateOf(marker?.sense ?: ResultSense.APPEARS) }
    var all by remember(marker) { mutableStateOf(marker?.all == true) }
    val secondary = remember(marker) { marker?.more.orEmpty().map { ResultDraft(it) }.toMutableStateList() }
    val primary = ResultDraft(marker,result,sense)
    val combined = primary.build()?.copy(all = all, more = secondary.mapNotNull { it.build() })
    val changed = combined != marker
    var name by remember { mutableStateOf(step.name) }
    var delay by remember { mutableStateOf(step.delayMs.toString()) }
    var timeout by remember(step) { mutableStateOf(TimeoutDraft(step)) }
    var verify by remember { mutableStateOf(step.verifyResult) }
    var clicks by remember { mutableStateOf(step.clicks) }
    var retry by remember { mutableStateOf(step.allowRetry) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val valid = name.isNotBlank() && (delay.toLongOrNull() ?: -1) in 0L..3_600_000L
    var search by remember(step) { mutableStateOf(step.listSearch) }
    val targetStep = target.applyTarget(step).copy(listSearch=search)
    val expected = if (!tap) null else combined
    val mode = targetStep.copy(verifyResult=verify,outcome=expected).modeChange()
    val canRetry = tap && verify && (targetStep.navigationTarget() || mode) && expected != null
    val validRules = target.error(false) == null && (repair == null || target.mode != MatchMode.ORIGINAL) && (repair != null || !verify || !tap || (primary.valid && secondary.all { it.valid && it.build() != null } && (secondary.isEmpty() || combined != null)))
    val capture = newAfter
    val reviewed = target != originalTarget ||
        (step.reviewHint?.choices?.isEmpty() == true && (capture != null || (verify && result != initial)))
    val draft = targetStep.copy(verifyResult = verify, outcome = expected,
        after = capture?.path ?: step.after,
        frames = if (capture == null) step.frames else (step.frames + step.after)
            .filter(String::isNotBlank).distinct().takeLast(4))
    val clickValid = clicks?.let { runCatching { it.checkInput(verify && expected != null) }.isSuccess } ?: true
    val canSave = !saving && valid && validRules && timeout.valid && clickValid && search?.error(script.game,draft) == null
    fun save(advance: Boolean = false) {
        val modified = timeout.applyTo(draft).copy(name = name.trim(), delayMs = delay.toLong(),
            reviewHint = step.reviewHint.takeUnless { reviewed },
            outcome = if (verify && changed) expected else step.outcome,
            clicks = clicks, allowRetry = if (tap) clicks == null && canRetry && retry else step.allowRetry, manual = true)
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    capture?.bytes?.let { host.store.snapshot(script, capture.path, it) }
                    for (extra in target.extras) if (extra.name in modified.imageGroup?.assets.orEmpty())
                        host.store.snapshot(script, extra.name, extra.bytes)
                    val refs = listOfNotNull(modified.outcome) + modified.outcome?.more.orEmpty()
                    for (rule in listOf(target, result) + secondary.map { it.rule })
                        for ((file,bytes) in rule.draftImages) if (file == modified.image ||
                            refs.any { file == it.image || file in it.imageGroup?.assets.orEmpty() })
                            host.store.snapshot(script,file,bytes)
                }
                when {
                    repair != null -> repair(modified)
                    advance && process != null -> process(modified)
                    else -> onSave(modified)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.message ?: "无法保存本步素材" }
            finally { saving = false }
        }
    }
    FullEditorDialog(close = { if (!saving) dismiss() }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !saving, onClick = dismiss) { Text("取消") }
            Text("编辑$position", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Button(enabled = canSave, onClick = { save() }) { Text(if (saving) "处理中" else if (repair == null) "保存"
                else if (!keepRepair) "本次使用并继续" else "保存并继续") }
        }
        if (process != null) FilledTonalButton(onClick = { save(true) }, enabled = canSave,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
            Text(if (hasNext) "保存并处理下一项" else "保存并完成此项")
        }
        if (problem.isNotEmpty()) Text(problem, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (onKeepRepair != null) {
                ToggleLine("同时保存到原脚本",keepRepair,onKeepRepair)
                Text("仅修改未点击的目标。连续两帧试识别通过后，从本步继续本次任务。")
            } else if (repair != null) Text("仅替换当前识别目标。保存后将重新识别并继续执行。")
            else OutlinedTextField(name, { name = it.take(80) }, singleLine = true,
                label = { Text("步骤名称") }, modifier = Modifier.fillMaxWidth())
            if (step.reviewHint != null) Text(
                if (reviewed) "保存识别修改后，将移除此步的待办提示。"
                else "${step.reviewHint.source.label} · ${step.reviewHint.detail}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            if (repair == null) {
                val advice = remember(step) { host.assistant.adviceFor(step) }
                CorrectionHints(host,script,step,
                    editable=target==originalTarget && delay==step.delayMs.toString() && timeout==TimeoutDraft(step) && !saving) { proposed ->
                    target=RecognitionRule.target(proposed)
                    delay=proposed.delayMs.toString()
                    timeout=TimeoutDraft(proposed)
                    if (target!=originalTarget) retry=false
                }
                if (advice.isNotBlank()) Text("AI 提示 · $advice", style = MaterialTheme.typography.bodySmall)
                ReidentifyButton(host, script, index, target, initiallyOpen = reidentify) {
                    target = it
                    retry = false
                }
            }
            RulePanel(host, script, index, draft, target, result = false, enabled = true, capture = capture,
                title = if (tap) "点击目标" else "等待目标", onChange = { target = it; retry = false })
            if (repair != null) return@Column
            if (tap) {
                RulePanel(host, script, index, draft.copy(outcome = primary.build()), result, result = true, enabled = verify, title = "完成条件",
                    onEnable = { verify = it }, onChange = { result = it },
                    capture = capture, onCapture = { newAfter = it }) {
                    SenseChips(sense) { sense = it }
                    val next = script.steps.getOrNull(index+1)
                    if (next != null && next.enabled && next.kind in setOf(Kind.TAP_TEXT, Kind.TAP_IMAGE, Kind.WAIT_TEXT, Kind.WAIT_IMAGE)) {
                        TextButton(onClick = {
                            result = RecognitionRule.result(next.asMarker())
                            sense = ResultSense.APPEARS
                        }) { Text("用下一步目标 · " + next.name.take(18)) }
                    }
                    if (target.mode != MatchMode.ORIGINAL && target.error(false) == null)
                        TextButton(onClick = { result = target.copy(region = search?.area ?: target.region); sense = ResultSense.DISAPPEARS }) { Text("用本步目标消失") }
                    if (capture != null) Text("已选新完成画面，保存步骤后生效。", style = MaterialTheme.typography.bodySmall)
                    if (verify && step.outcome == null && marker != null && result == initial)
                        Text("沿用下一步的等待目标。关闭验证不会删除等待步骤。", style = MaterialTheme.typography.bodySmall)
                }
                if (verify) {
                    if (secondary.isNotEmpty()) ToggleLine("需要全部满足 · 关闭时任一满足即可",all) { all=it }
                    secondary.forEachIndexed { n, item ->
                        key(n, item.original) {
                            RulePanel(host,script,index,draft.copy(outcome=item.build()),item.rule,true,true,
                                "条件 ${n+2}", { secondary[n]=item.copy(rule=it) }, capture=capture) {
                                SenseChips(item.sense) { secondary[n] = item.copy(sense=it) }
                                TextButton(onClick={ secondary.removeAt(n) }) { Text("移除此条件") }
                            }
                        }
                    }
                    if (secondary.size < 3 && primary.build()!=null)
                        TextButton(onClick={ secondary.add(ResultDraft(null)) }) { Text("＋ 添加完成条件") }
                    if (!primary.valid || secondary.any { !it.valid }) Text("区域变化需要从操作前画面框选图片。")
                }
            }
            if (tap && (target.mode != MatchMode.ORIGINAL || search != null)) {
                ListSearchPanel(host,script,index,draft,target) { search = it }
            }
            Text("执行设置", style = MaterialTheme.typography.titleMedium)
            NumberField("执行前延时 (ms)", delay) { delay = it }
            if (!valid) Text("名称不能为空，延时不得超过一小时。", color = MaterialTheme.colorScheme.error)
            TimeoutControls(timeout, script.recovery.mode, script.steps, index) { timeout = it }
            if (mode) Text("连续两帧确认战斗模式。已是自动会跳过切换。")
            if (tap) ClickOptions(clicks ?: ClickPlan(),verify && expected != null) { clicks=it; retry=false }
            if (canRetry && clicks == null) ToggleLine("原页面无响应时最多重试 2 次", retry) { retry = it }
            if (onDelete != null) TextButton(onClick = onDelete, enabled = !saving) { Text("删除步骤", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
internal fun FullEditorDialog(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), content = content)
        }
    }
}

@Composable
private fun ToggleLine(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = change)
    }
}

@Composable
internal fun RulePanel(
    host: AutoApp, script: Script, index: Int, draft: Step, rule: RecognitionRule, result: Boolean,
    enabled: Boolean, title: String, onChange: (RecognitionRule) -> Unit, onEnable: ((Boolean) -> Unit)? = null,
    capture: SampleSource? = null, onCapture: ((SampleSource) -> Unit)? = null,
    branch: Boolean = false, note: @Composable () -> Unit = {},
) {
    val tap = script.steps[index].kind.isTap()
    var generateMask by remember(rule.image) { mutableStateOf(false) }
    var tool by remember { mutableStateOf<FrameTool?>(null) }
    var previous by remember(host.player?.debugging) {
        mutableStateOf<SampleSource?>(if (host.player?.debugging == true) SampleSource("补拍虚拟屏") else null)
    }
    val ruleError = rule.error(result)
    val empty = result && rule.activeText.isBlank() && rule.activeImage.isBlank()
    val modes = if (!result && host.player?.debugging != true && script.steps[index].kind == Kind.TAP) MatchMode.entries
        else MatchMode.entries.drop(1)
    OutlinedCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (onEnable != null) Switch(checked = enabled, onCheckedChange = onEnable)
            }
            if (!enabled) {
                Text("关闭后只点击一次，不核对点击结果。")
                return@Column
            }
            note()
            if (result) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { tool = FrameTool.SUGGEST }) { Text("智能推荐") }
                TextButton(onClick = {
                    previous = SampleSource("补拍虚拟屏")
                    tool = FrameTool.SUGGEST
                }) { Text("现场补拍") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (mode in modes) FilterChip(selected = mode == rule.mode, onClick = {
                    val next = rule.switchMode(mode)
                    generateMask = mode != rule.mode && next.shouldMask(host.assistant.options.mask) &&
                        !next.enhance.weighted
                    onChange(next)
                    if (mode.pixels && rule.image.isBlank()) tool = FrameTool.TEMPLATE
                }, label = { Text(mode.title) })
            }
            if (rule.mode == MatchMode.FALLBACK) Text("文字未命中时尝试图片模板。触点在文字框外时，文字命中会点文字中心。", style = MaterialTheme.typography.bodySmall)
            if (rule.group != null && rule.mode != MatchMode.IMAGE)
                Text("保存此模式将移除附加模板和定位文字。", color = MaterialTheme.colorScheme.tertiary)
            if (rule.mode.words) {
                OutlinedTextField(rule.text, { onChange(rule.copy(text = it.take(160))) },
                    label = { Text(if (result) "条件文字" else "匹配文字") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, trailingIcon = {
                        TextButton(onClick = { tool = FrameTool.WORDS }) { Text("看图选字") }
                    })
                WordChips(rule, onChange)
                if (tap && !result) ToggleLine("模糊匹配 · 包含所选文字", rule.fuzzy) { onChange(rule.copy(fuzzy = it)) }
                else Text("整行匹配，多个候选用 | 分隔。", style = MaterialTheme.typography.bodySmall)
            }
            if (rule.mode.pixels) {
                val thumbnail by produceState<android.graphics.Bitmap?>(null, rule.image) {
                    value = withContext(Dispatchers.IO) {
                        rule.crop?.bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                            ?: rule.image.takeIf { it.isNotBlank() }?.let {
                                runCatching { BitmapFactory.decodeFile(host.store.file(script, it).path) }.getOrNull()
                            }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(62.dp), contentAlignment = Alignment.Center) {
                        thumbnail?.let { MaskThumbnail(it, rule) }
                    }
                    TextButton(onClick = { tool = FrameTool.TEMPLATE }) { Text("框选模板") }
                }
                Threshold("图片相似度", rule.threshold) { onChange(rule.copy(threshold = it)) }
                if (rule.activeImage.isNotBlank()) TemplateMaskPanel(host, script, index, rule, result,
                    capture, generateMask, { generateMask = it }, onChange)
                if (!branch && !result && rule.mode == MatchMode.IMAGE && rule.activeImage.isNotBlank())
                    GroupControls(host,script,rule,onChange) { tool = it }
            }
            if (empty && ruleError == null) Text("尚无完成标志，只点击一次。可从操作后画面选字或框选图片。",
                style = MaterialTheme.typography.bodySmall)
            if (ruleError != null) Text(ruleError, color = MaterialTheme.colorScheme.error)
            EnhanceRuleButton(host, script, index, rule, result, previous, onChange)
            if (rule.mode != MatchMode.ORIGINAL) {
                val r = rule.region
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (r == null) "搜索全屏" else "局部搜索 · ${r.right-r.left} × ${r.bottom-r.top}",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (r != null) TextButton(onClick = { onChange(rule.copy(region = null)) }) { Text("全屏") }
                    TextButton(onClick = { tool = FrameTool.AREA }) { Text("框选范围") }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { tool = if (rule.mode.pixels && !rule.mode.words) FrameTool.TEMPLATE else FrameTool.WORDS },
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("切换画面") }
                Button(onClick = { tool = FrameTool.TEST }, enabled = ruleError == null && !empty,
                    modifier = Modifier.weight(1.3f), contentPadding = PaddingValues(horizontal = 6.dp)) { Text("只识别不点击") }
            }
        }
    }
    tool?.let { initial ->
        FrameWorkbench(host, script, index, draft, rule, result, initial, previous,
            capture = capture, onCapture = onCapture,
            onSource = { previous = it }, close = { tool = null },
            apply = { onChange(it); tool = null })
    }
}

@Composable
private fun WordChips(rule: RecognitionRule, change: (RecognitionRule) -> Unit) {
    val source = rule.originalText
    if (source.isBlank() || '|' in source || source.length > 80) return
    val glyphs = remember(source) { source.codePoints().toArray().map { String(Character.toChars(it)) } }
    var removed by remember(source) { mutableStateOf(emptySet<Int>()) }
    val value = glyphs.filterIndexed { i, _ -> i !in removed }.joinToString("")
    val manual = value != rule.text
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("点字移除", style = MaterialTheme.typography.labelSmall)
        glyphs.forEachIndexed { i, ch ->
            FilterChip(!manual && i !in removed, {
                removed = when {
                    manual -> setOf(i)
                    i in removed -> removed - i
                    else -> removed + i
                }
                change(rule.copy(text = glyphs.filterIndexed { j, _ -> j !in removed }.joinToString("")))
            }, label = { Text(if (ch.isBlank()) "空格" else ch) })
        }
        TextButton(onClick = { removed = emptySet(); change(rule.copy(text = source)) }) { Text("还原") }
    }
}
