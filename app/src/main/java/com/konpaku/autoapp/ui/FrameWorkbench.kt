package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.recorder.OutcomeExtractor
import com.konpaku.autoapp.recorder.OutcomeReview
import com.konpaku.autoapp.recorder.resultFrames
import com.konpaku.autoapp.vision.Label
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.*

internal enum class FrameTool(val caption: String) {
    SUGGEST("推荐"), WORDS("选字"), TEMPLATE("框模板"), AREA("搜索范围"), POINT("设触点"), TEST("试识别"),
    EXTRA("添加同位置模板"), REJECT("记为错误目标"), ANCHOR("选择定位文字")
}

internal data class SampleSource(
    val title: String, val path: String = "", val uri: Uri? = null, val bytes: ByteArray? = null
) {
    suspend fun load(host: AutoApp, script: Script): Bitmap {
        if (path.isEmpty() && uri == null && bytes == null) return captureForEditor(host, script.game)
        return withContext(Dispatchers.IO) {
            fun decode(options: BitmapFactory.Options): Bitmap? =
                if (bytes != null) BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                else if (uri != null) host.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                } else BitmapFactory.decodeFile(host.store.file(script, path).path, options)
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            decode(opts)
            check(opts.outWidth > 0) { "无法读取图片" }
            check(opts.outWidth == script.game.width && opts.outHeight == script.game.height) {
                "请选择 ${script.game.width} × ${script.game.height} 的完整游戏截图"
            }
            opts.inJustDecodeBounds = false
            checkNotNull(decode(opts)) { "截图读取失败" }
        }
    }
}

private fun sampleSources(script: Script, index: Int, result: Boolean): List<SampleSource> {
    val step = script.steps[index]
    val before = SampleSource("操作前", step.before)
    val after = resultFrames(script, index).map { (file, title) -> SampleSource(title, file) }
    return (if (result) after + before else listOf(before) + after)
        .filter { it.path.isNotBlank() }.distinctBy { it.path } + SampleSource("补拍虚拟屏")
}

@Composable
internal fun FrameWorkbench(
    host: AutoApp, script: Script, index: Int, draft: Step, rule: RecognitionRule, result: Boolean,
    initial: FrameTool, previous: SampleSource?, onSource: (SampleSource) -> Unit,
    capture: SampleSource?, onCapture: ((SampleSource) -> Unit)?,
    close: () -> Unit, fixedTool: Boolean = false, apply: (RecognitionRule) -> Unit
) {
    val scope = rememberCoroutineScope()
    val game = script.game
    val sources = remember(capture) {
        val recorded = if (initial == FrameTool.REJECT || initial == FrameTool.EXTRA || initial == FrameTool.ANCHOR)
            script.templateFrames(index, false).mapIndexed { i, file -> SampleSource("参考画面 ${i+1}",file) } +
                SampleSource("补拍虚拟屏")
            else sampleSources(script, index, result)
        val choices = if (capture == null) recorded else if (result) listOf(capture) + recorded else recorded + capture
        if (previous != null && previous !in choices) listOf(previous) + choices else choices
    }
    var source by remember { mutableStateOf(previous ?: sources.first()) }
    var tool by remember { mutableStateOf(initial) }
    var refresh by remember { mutableIntStateOf(0) }
    var bitmap by remember(source, refresh) { mutableStateOf<Bitmap?>(null) }
    var issue by remember(source, refresh, tool) { mutableStateOf("") }
    var cropBusy by remember { mutableStateOf(false) }
    var analyzing by remember(source, refresh, tool) { mutableStateOf(false) }
    var inspection by remember(source, refresh, tool) { mutableStateOf<FrameInspection?>(null) }
    var review by remember(source, refresh, tool) { mutableStateOf<OutcomeReview?>(null) }
    var suggestion by remember(source, refresh, tool) { mutableIntStateOf(0) }
    var words by remember(source, refresh, tool) { mutableStateOf(emptyList<Label>()) }
    var selected by remember(source, refresh, tool) { mutableStateOf<Region?>(null) }
    val tap = !result && draft.kind.isTap()
    val enabledTest = rule.error(result) == null && (!result || draft.outcome != null)
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) source = SampleSource("本机截图", uri = uri)
    }
    LaunchedEffect(source, refresh) {
        onSource(source)
        try {
            bitmap = source.load(host, script)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message ?: "无法获取画面" }
    }
    val frame = bitmap
    LaunchedEffect(frame, tool) {
        if (frame == null || tool !in listOf(FrameTool.WORDS, FrameTool.TEST, FrameTool.SUGGEST,FrameTool.ANCHOR)) return@LaunchedEffect
        analyzing = true
        try {
            if (tool == FrameTool.TEST) {
                val drafts = rule.draftImages
                inspection = inspectFrame(host, script, draft, frame, result, drafts)
            } else if (tool == FrameTool.SUGGEST) {
                review = withContext(Dispatchers.Default) {
                    val analyzer = OutcomeExtractor(script, host.store, host.vision)
                    if (source.bytes != null || source.path.isBlank()) analyzer.reviewSample(index, frame)
                    else if (source.path == script.steps[index].before)
                        OutcomeReview(source.path, "操作前画面只能用作反例，请切换到操作后的画面。")
                    else analyzer.review(index, source.path)
                }
            } else words = withContext(Dispatchers.Default) {
                if (rule.enhance.filtersActive && tool != FrameTool.ANCHOR) host.vision.readEnhanced(frame,
                    rule.region?.let { android.graphics.Rect(it.left,it.top,it.right,it.bottom) },rule.enhance)
                else host.vision.read(frame)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message ?: "识别失败" }
        finally { analyzing = false }
    }
    fun addGroup(label: Label?) {
        if (frame == null || cropBusy) return
        cropBusy = true
        scope.launch {
            try {
                apply(rule.extendGroup(host,script,index,draft,frame,label,tool == FrameTool.REJECT))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { issue = e.message ?: "无法使用该模板" }
            finally { cropBusy = false }
        }
    }
    fun useWord(label: Label) {
        if (tool == FrameTool.ANCHOR) return addGroup(label)
        val area = with(label.box) { Region(left, top, right, bottom) }
        apply(rule.withText(label.text, area, game))
    }
    val candidate = review?.candidates?.getOrNull(suggestion)
    fun accept() {
        val box = candidate?.box ?: selected ?: return
        if (tool == FrameTool.AREA) return apply(rule.copy(region = box))
        if (candidate?.textOnly == true)
            return apply(rule.withText(candidate.text, box, game).copy(mode = MatchMode.TEXT))
        if (frame == null) return
        cropBusy = true
        scope.launch {
            try {
                val replacement = withContext(Dispatchers.Default) {
                    validateCrop(host, script, draft, frame, box, result)
                }
                val proposed = if (candidate != null && candidate.text.isNotBlank())
                    rule.withText(candidate.text, box, game).copy(mode = MatchMode.FALLBACK)
                    else if (candidate != null) rule.copy(mode = MatchMode.IMAGE) else rule
                val fresh = proposed.withImage(replacement, box)
                apply(fresh.withAutomaticMask(host, script, index, result, frame))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { issue = e.message ?: "无法使用选区" }
            finally { cropBusy = false }
        }
    }
    fun replaceAfter() {
        if (frame == null || onCapture == null) return
        cropBusy = true
        scope.launch {
            try {
                val data = withContext(Dispatchers.IO) {
                    val output = ByteArrayOutputStream()
                    check(frame.compress(Bitmap.CompressFormat.PNG, 100, output))
                    SampleSource("新完成画面", "frame-${UUID.randomUUID()}.png", bytes = output.toByteArray())
                }
                onCapture(data)
                source = data
                tool = FrameTool.SUGGEST
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { issue = e.message ?: "补拍失败" }
            finally { cropBusy = false }
        }
    }
    FullEditorDialog(close = { if (!cropBusy) close() }) {
        if (rule.group != null && tool == FrameTool.TEMPLATE)
            Text("重框主模板会清除正反样本和定位文字。",Modifier.padding(horizontal=12.dp))
        if (rule.enhance.manualMask && (tool == FrameTool.TEMPLATE || tool == FrameTool.SUGGEST) &&
            (candidate?.box ?: selected) != rule.imageBox)
            Text("更换选区会替换原模板和手绘蒙版。", Modifier.padding(horizontal = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !cropBusy, onClick = close) { Text("返回") }
            Text(if (result) "完成条件" else "识别目标", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (tool == FrameTool.TEMPLATE || tool == FrameTool.AREA || tool == FrameTool.SUGGEST) {
                Button(enabled = !cropBusy && (selected != null || candidate != null), onClick = ::accept) {
                    Text(if (cropBusy) "核对中" else if (tool == FrameTool.SUGGEST) "使用建议" else "使用选区")
                }
            } else if (tool == FrameTool.EXTRA || tool == FrameTool.REJECT) {
                Button(enabled = frame != null && !cropBusy, onClick = { addGroup(null) }) { Text(if (tool == FrameTool.REJECT) "排除此图" else "添加图中模板") }
            } else Text("只识别，不点击", style = MaterialTheme.typography.labelMedium)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            sources.forEach { item ->
                FilterChip(source == item, { if (source == item) refresh++ else source = item },
                    label = { Text(item.title) }, enabled = !cropBusy)
            }
            FilterChip(source.uri != null, { choose.launch("image/*") }, label = { Text("本机截图") }, enabled = !cropBusy)
        }
        Box(Modifier.fillMaxWidth().weight(1.2f).background(Color(0xff10191f)), contentAlignment = Alignment.Center) {
            if (frame != null) {
                val hit = inspection
                val overlay = when (tool) {
                    FrameTool.EXTRA, FrameTool.REJECT, FrameTool.ANCHOR -> rule.imageBox
                    FrameTool.SUGGEST -> candidate?.box
                    FrameTool.TEST -> hit?.box
                    FrameTool.WORDS -> null
                    FrameTool.TEMPLATE -> selected ?: rule.imageBox
                    FrameTool.AREA -> selected ?: rule.region
                    FrameTool.POINT -> rule.imageBox ?: rule.textBox
                }
                val x = if (tool == FrameTool.TEST) hit?.x else rule.x.takeIf { tap }
                val y = if (tool == FrameTool.TEST) hit?.y else rule.y.takeIf { tap }
                FrameSurface(frame, if (tool == FrameTool.ANCHOR) FrameTool.WORDS else tool, words, overlay, x, y, onWord = ::useWord,
                    onBox = { if (!cropBusy) { selected = it; issue = "" } },
                    onPoint = { px, py -> apply(rule.copy(x = px, y = py)) })
            } else if (issue.isEmpty()) CircularProgressIndicator()
            else Text(issue, Modifier.padding(12.dp), color = Color.White)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FrameTool.entries.filter {
                    if (fixedTool || initial == FrameTool.REJECT || initial == FrameTool.EXTRA || initial == FrameTool.ANCHOR) it == initial
                    else it != FrameTool.REJECT && it != FrameTool.EXTRA && it != FrameTool.ANCHOR &&
                        (it != FrameTool.POINT || tap) && (it != FrameTool.SUGGEST || result)
                }.forEach { option ->
                    FilterChip(tool == option, { tool = option }, label = { Text(option.caption) },
                        enabled = frame != null && !cropBusy && (option != FrameTool.TEST || enabledTest))
                }
            }
            if (issue.isNotEmpty() && frame != null) Text(issue, color = MaterialTheme.colorScheme.error)
            if (frame != null) Text("双指缩放和平移，点画面标签可刷新。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (tool == FrameTool.TEST && frame != null && rule.activeImage.isNotBlank() && !analyzing)
                MatchHeatButton(host,script,frame,rule,inspection,draft.listSearch?.area.takeUnless { result })
            if (analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
            inspection?.suggestedArea?.takeIf { tool == FrameTool.TEST && !fixedTool }?.let { area ->
                TextButton({ apply(rule.copy(region = area, maskReport = null)) }) { Text("采用扩大的搜索范围") }
            }
            if (result && frame != null && onCapture != null && source != capture &&
                (source.path.isBlank() || source.path != script.steps[index].before)) {
                TextButton(enabled = !cropBusy, onClick = ::replaceAfter) { Text("将此帧设为操作后画面") }
            }
            Text(when (tool) {
                FrameTool.REJECT -> "选取同一位置的错误外观，例如变灰或已领取的按钮。回放遇到这种外观会放弃匹配。"
                FrameTool.EXTRA -> "切换到同一页面的另一张截图。确认绿框内是同一个可操作目标，位置和尺寸应与主模板一致。"
                FrameTool.ANCHOR -> "点选图标附近稳定的文字。回放时必须同时匹配文字、图标和相对位置。"
                FrameTool.SUGGEST -> review?.reason ?: if (analyzing) "正在比较操作前后的画面…" else "选一帧查看推荐"
                FrameTool.WORDS -> "点选图中文字或下方识别结果，返回后可逐字取消。"
                FrameTool.AREA -> "拖动框选要搜索的区域，范围必须能容纳整个目标。"
                FrameTool.TEMPLATE -> if (result) "框选仅在完成后出现的图标或标题。"
                    else "框选不会随时间变化的部分。黄点是触点，允许在模板外。"
                FrameTool.POINT -> "点图设置实际触点，识别时会随模板移动。"
                FrameTool.TEST -> inspection?.let { hit ->
                    if (hit.x != null && hit.y != null) "${hit.summary}\n预计触点 (${hit.x}, ${hit.y})" else hit.summary
                } ?: "使用当前参数识别，不操作游戏。"
            }, style = MaterialTheme.typography.bodyMedium,
                color = if (inspection?.success == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            review?.candidates?.forEachIndexed { i, choice ->
                Row(Modifier.fillMaxWidth().clickable(enabled = !cropBusy) { suggestion = i }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(i == suggestion, null)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(choice.text.ifBlank { "图标" })
                        Text(choice.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(if (choice.automatic) "推荐" else "请核对", style = MaterialTheme.typography.labelMedium)
                }
                HorizontalDivider()
            }
            val labels = inspection?.labels ?: words
            if (labels.isEmpty() && !analyzing && frame != null && tool == FrameTool.WORDS && issue.isBlank())
                Text("未识别到文字。可切换图片或框选模板。")
            if (labels.isNotEmpty()) Text("OCR 原文 · ${labels.size} 处", style = MaterialTheme.typography.labelLarge)
            labels.sortedBy { label ->
                val area = rule.region
                val x = if (result) area?.let { (it.left + it.right) / 2 } ?: game.width / 2 else rule.x
                val y = if (result) area?.let { (it.top + it.bottom) / 2 } ?: 0 else rule.y
                kotlin.math.abs(label.box.centerX() - x) + kotlin.math.abs(label.box.centerY() - y)
            }.forEach { line ->
                Row(Modifier.fillMaxWidth().clickable(enabled = tool == FrameTool.WORDS || tool == FrameTool.ANCHOR) { useWord(line) }
                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(line.text, Modifier.weight(1f))
                    Text("${(line.score*100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                }
                HorizontalDivider()
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
