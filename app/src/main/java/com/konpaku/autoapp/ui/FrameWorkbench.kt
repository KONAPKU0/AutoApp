package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.vision.Label
import kotlin.math.roundToInt
import kotlinx.coroutines.*

internal enum class FrameTool(val caption: String) {
    WORDS("选字"), TEMPLATE("框模板"), AREA("搜索范围"), POINT("设触点"), TEST("试识别")
}

internal data class SampleSource(val title: String, val path: String = "", val uri: Uri? = null) {
    suspend fun load(host: AutoApp, script: Script): Bitmap {
        if (path.isEmpty() && uri == null) return captureForEditor(host, script.game)
        return withContext(Dispatchers.IO) {
            fun decode(options: BitmapFactory.Options): Bitmap? =
                if (uri != null) host.contentResolver.openInputStream(uri)?.use {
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
    val after = listOf(SampleSource("操作后", step.after),
        SampleSource("下一步前", script.steps.getOrNull(index + 1)?.before.orEmpty()))
    return (if (result) after + before else listOf(before) + after)
        .filter { it.path.isNotBlank() }.distinctBy { it.path } + SampleSource("当前虚拟屏")
}

@Composable
internal fun FrameWorkbench(
    host: AutoApp, script: Script, index: Int, draft: Step, rule: RecognitionRule, result: Boolean,
    initial: FrameTool, previous: SampleSource?, onSource: (SampleSource) -> Unit,
    close: () -> Unit, apply: (RecognitionRule) -> Unit
) {
    val scope = rememberCoroutineScope()
    val game = script.game
    val sources = remember { sampleSources(script, index, result) }
    var source by remember { mutableStateOf(previous ?: sources.first()) }
    var tool by remember { mutableStateOf(initial) }
    var refresh by remember { mutableIntStateOf(0) }
    var bitmap by remember(source, refresh) { mutableStateOf<Bitmap?>(null) }
    var issue by remember(source, refresh, tool) { mutableStateOf("") }
    var cropBusy by remember { mutableStateOf(false) }
    var analyzing by remember(source, refresh, tool) { mutableStateOf(false) }
    var inspection by remember(source, refresh, tool) { mutableStateOf<FrameInspection?>(null) }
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
        if (frame == null || tool !in listOf(FrameTool.WORDS, FrameTool.TEST)) return@LaunchedEffect
        analyzing = true
        try {
            if (tool == FrameTool.TEST) {
                val drafts = rule.crop?.let { mapOf(it.name to it.bytes) }.orEmpty()
                inspection = inspectFrame(host, script, draft, frame, result, drafts)
            } else words = withContext(Dispatchers.Default) { host.vision.read(frame) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message ?: "识别失败" }
        finally { analyzing = false }
    }
    fun useWord(label: Label) {
        val area = with(label.box) { Region(left, top, right, bottom) }
        apply(rule.withText(label.text, area, game))
    }
    fun accept() {
        val box = selected ?: return
        if (tool == FrameTool.AREA) return apply(rule.copy(region = box))
        if (frame == null) return
        cropBusy = true
        scope.launch {
            try {
                val replacement = withContext(Dispatchers.Default) {
                    validateCrop(host, script, draft, frame, box, result)
                }
                apply(rule.withImage(replacement, box))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { issue = e.message ?: "无法使用选区" }
            finally { cropBusy = false }
        }
    }
    FullEditorDialog(close = { if (!cropBusy) close() }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !cropBusy, onClick = close) { Text("返回") }
            Text(if (result) "完成条件" else "识别目标", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (tool == FrameTool.TEMPLATE || tool == FrameTool.AREA) {
                Button(enabled = !cropBusy && selected != null, onClick = ::accept) {
                    Text(if (cropBusy) "核对中" else "使用选区")
                }
            } else Text("不触发点击", style = MaterialTheme.typography.labelMedium)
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
                    FrameTool.TEST -> hit?.box
                    FrameTool.WORDS -> null
                    FrameTool.TEMPLATE -> selected ?: rule.imageBox
                    FrameTool.AREA -> selected ?: rule.region
                    FrameTool.POINT -> rule.imageBox ?: rule.textBox
                }
                val x = if (tool == FrameTool.TEST) hit?.x else rule.x.takeIf { tap }
                val y = if (tool == FrameTool.TEST) hit?.y else rule.y.takeIf { tap }
                FrameSurface(frame, tool, words, overlay, x, y, onWord = ::useWord,
                    onBox = { if (!cropBusy) { selected = it; issue = "" } },
                    onPoint = { px, py -> apply(rule.copy(x = px, y = py)) })
            } else if (issue.isEmpty()) CircularProgressIndicator()
            else Text(issue, Modifier.padding(12.dp), color = Color.White)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FrameTool.entries.filter { it != FrameTool.POINT || tap }.forEach { option ->
                    FilterChip(tool == option, { tool = option }, label = { Text(option.caption) },
                        enabled = frame != null && !cropBusy && (option != FrameTool.TEST || enabledTest))
                }
            }
            if (issue.isNotEmpty() && frame != null) Text(issue, color = MaterialTheme.colorScheme.error)
            if (analyzing) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(when (tool) {
                FrameTool.WORDS -> "点选图中文字或下方识别结果，返回后可逐字取消。"
                FrameTool.AREA -> "拖动框选要搜索的区域，范围必须能容纳整个目标。"
                FrameTool.TEMPLATE -> if (result) "框选仅在完成后出现的图标或标题。"
                    else "框选不会随时间变化的部分。黄点是触点，允许在模板外。"
                FrameTool.POINT -> "点图设置实际触点，识别时会随模板移动。"
                FrameTool.TEST -> inspection?.summary ?: "使用当前参数识别，不操作游戏。"
            }, style = MaterialTheme.typography.bodyMedium,
                color = if (inspection?.success == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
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
                Row(Modifier.fillMaxWidth().clickable(enabled = tool == FrameTool.WORDS) { useWord(line) }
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

@Composable
private fun FrameSurface(
    bitmap: Bitmap, tool: FrameTool, labels: List<Label>, box: Region?, x: Int?, y: Int?,
    onWord: (Label) -> Unit, onBox: (Region?) -> Unit, onPoint: (Int, Int) -> Unit
) {
    val width = bitmap.width
    val height = bitmap.height
    val tap by rememberUpdatedState(onWord)
    val select by rememberUpdatedState(onBox)
    val point by rememberUpdatedState(onPoint)
    Box(Modifier.aspectRatio(width.toFloat() / height)) {
        Image(bitmap.asImageBitmap(), "测试画面", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize().pointerInput(bitmap, tool, labels) {
            fun px(v: Float) = (v * width / size.width).roundToInt().coerceIn(0, width)
            fun py(v: Float) = (v * height / size.height).roundToInt().coerceIn(0, height)
            if (tool == FrameTool.AREA || tool == FrameTool.TEMPLATE) {
                var start = Offset.Zero
                detectDragGestures(onDragStart = { start = it; select(null) }) { event, _ ->
                    event.consume()
                    val end = event.position
                    val rect = Region(px(minOf(start.x,end.x)), py(minOf(start.y,end.y)),
                        px(maxOf(start.x,end.x)), py(maxOf(start.y,end.y)))
                    select(rect.takeIf { it.left < it.right && it.top < it.bottom })
                }
            } else detectTapGestures { pos ->
                val tx = px(pos.x).coerceAtMost(width - 1)
                val ty = py(pos.y).coerceAtMost(height - 1)
                if (tool == FrameTool.POINT) point(tx, ty)
                else if (tool == FrameTool.WORDS) labels.filter { it.box.contains(tx, ty) }
                    .minByOrNull { it.box.width() * it.box.height() }?.let(tap)
            }
        }) {
            val sx = size.width / width
            val sy = size.height / height
            fun outline(area: Region, color: Color) {
                val offset = Offset(area.left * sx, area.top * sy)
                val extent = Size((area.right - area.left) * sx, (area.bottom - area.top) * sy)
                drawRect(color.copy(alpha = .16f), offset, extent)
                drawRect(color, offset, extent, style = Stroke(1.8.dp.toPx()))
            }
            labels.forEach { line -> with(line.box) { outline(Region(left, top, right, bottom), Color.Cyan) } }
            box?.let { outline(it, Color(0xff7bffc6)) }
            if (x != null && y != null) {
                val center = Offset(x * sx, y * sy)
                drawCircle(Color.Black, 7.dp.toPx(), center, style = Stroke(3.dp.toPx()))
                drawCircle(Color.Yellow, 7.dp.toPx(), center, style = Stroke(1.8.dp.toPx()))
                drawCircle(Color.White, 2.dp.toPx(), center)
            }
        }
    }
}
