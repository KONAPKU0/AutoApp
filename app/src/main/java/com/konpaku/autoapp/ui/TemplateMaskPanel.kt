package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.IconHistory
import com.konpaku.autoapp.engine.checkIconHistory
import kotlin.math.roundToInt
import kotlinx.coroutines.*

private fun Bitmap.withOverlay(mask: MaskGrid): Bitmap {
    if (mask.covered == 0) return this
    val preview = copy(Bitmap.Config.ARGB_8888, true)
    val overlay = mask.overlay()
    try { Canvas(preview).drawBitmap(overlay, null, Rect(0, 0, width, height), null) }
    finally { overlay.recycle() }
    return preview
}

@Composable
internal fun MaskThumbnail(image: Bitmap, rule: RecognitionRule) {
    val mask = remember(rule.enhance.mask) { MaskGrid.decode(rule.enhance.mask) }
    val preview = remember(image, mask) { image.withOverlay(mask) }
    var expanded by remember(image) { mutableStateOf(false) }
    Image(preview.asImageBitmap(), "查看大图和蒙版", Modifier.fillMaxSize().clickable { expanded = true })
    if (!expanded) return
    var overlay by remember { mutableStateOf(true) }
    FullEditorDialog({ expanded = false }) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("模板预览", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (mask.covered > 0) FilterChip(overlay, { overlay = !overlay }, { Text("显示蒙版") })
            TextButton({ expanded = false }) { Text("返回") }
        }
        Text("红色区域不参与匹配，可双指缩放查看。", Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodySmall)
        val anchor = rule.imageBox
        FrameSurface(if (overlay) preview else image, FrameTool.TEST, emptyList(), null,
            anchor?.let { rule.x - it.left }, anchor?.let { rule.y - it.top }, {}, {}, { _, _ -> })
    }
}

@Composable
internal fun MaskScores(report: MaskReport) {
    fun percent(score: Float) = if (score <= 0f) "未命中" else "${(score * 100).roundToInt()}%"
    val pairs = report.original.zip(report.scores)
    Text("${report.method} · 原图 → 处理后", style = MaterialTheme.typography.labelMedium)
    pairs.forEachIndexed { i, (raw, score) ->
        val label = if (i == 0) "模板来源" else "同页样本 $i"
        Text("$label   ${percent(raw)} → ${percent(score)}", style = MaterialTheme.typography.bodySmall,
            color = if (score < report.threshold) MaterialTheme.colorScheme.error else LocalContentColor.current)
    }
    if (pairs.size <= 1) Text("仅核对了来源图。建议用另一张同页截图或虚拟屏试识别。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
}

/** Work only on the local rule draft. Disable or dismiss without altering the script or learned history. */
@Composable
internal fun TemplateMaskPanel(
    host: AutoApp, script: Script, index: Int, rule: RecognitionRule, result: Boolean,
    captured: SampleSource?, generate: Boolean, request: (Boolean) -> Unit,
    onChange: (RecognitionRule) -> Unit,
) {
    val step = script.steps[index]
    val current = rule.enhance
    val percent = remember(current.mask) { MaskGrid.decode(current.mask).percent }
    val allowed = rule.allowsMask(host.assistant.options.mask)
    var backup by remember(rule.image) { mutableStateOf<Enhancement?>(null) }
    var notice by remember(rule.image) { mutableStateOf("") }
    var comparing by remember(rule.image) { mutableStateOf(false) }
    var comparison by remember(rule) { mutableStateOf(rule.maskReport?.takeIf { it.describes(rule) }) }
    var learned by remember(script, index, rule.image) { mutableStateOf<Enhancement?>(null) }
    var confirm by remember(rule) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    if (!result && rule.mode == MatchMode.IMAGE) {
        Text("首选 ${current.method.title}" + (current.fallback?.let { "，备用 ${it.title}" } ?: ""),
            style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ comparing = true }) { Text("对比识别算法") }
            for (algorithm in PictureMethod.entries) FilterChip(current.method == algorithm,
                { onChange(rule.copy(enhance = current.copy(method = algorithm, fallback = null), maskReport = null)) },
                { Text(algorithm.title) })
        }
    }
    if (comparing) {
        AlertDialog({ comparing = false },title = { Text("核对同页样本与耗时") },
            text = { LinearProgressIndicator() },confirmButton = {
                TextButton({ comparing = false }) { Text("取消") }
            })
        LaunchedEffect(rule) {
            try {
                val checked = rule.analyzeTemplate(host,script,index,false,false,compare = true)
                backup = current
                notice = ""
                comparison = checked.maskReport
                onChange(checked)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "未更改识别算法" }
            finally { comparing = false }
        }
    }
    fun replace(next: Enhancement) {
        backup = current
        notice = ""
        onChange(rule.copy(enhance = next, maskReport = null))
    }
    fun enable() {
        if (current.manualMask) confirm = true else request(true)
    }
    LaunchedEffect(step, rule.image) {
        if (!result && step.kind.isTap() && step.image == rule.image) {
            learned = withContext(Dispatchers.IO) { host.store.recalledIcon(script, step) }
        }
    }
    LaunchedEffect(rule, generate, captured) {
        if (!generate && (comparison != null || !current.imageActive)) return@LaunchedEffect
        try {
            val checked = rule.analyzeTemplate(host, script, index, result, generate, captured = captured)
            comparison = checked.maskReport
            if (generate) {
                notice = ""
                backup = current
                onChange(checked)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = e.message ?: "无法生成可靠蒙版，已保留原规则" }
        finally { if (generate) request(false) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (allowed && !current.weighted) "允许自动蒙版 · 尚未应用" else "允许自动蒙版",
                style = MaterialTheme.typography.titleSmall)
            Text("遮挡 $percent% · 保留 ${100 - percent}%" + if (current.manualMask) " · 手动" else "",
                style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = allowed, onCheckedChange = { enabled ->
            if (enabled) {
                if (!current.manualMask && current.autoMaskDisabled && host.assistant.options.mask)
                    replace(current.copy(autoMaskDisabled = false))
                enable()
            } else replace(current.withoutAutoMask().copy(autoMaskDisabled = true))
        })
    }
    if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodySmall, color = colors.tertiary)
    else comparison?.let { MaskScores(it) }
    if (allowed && !current.weighted && rule.crop != null && notice.isBlank()) {
        Text("未找到可靠的自动蒙版，保留原图。可换帧或手动涂抹。",
            style = MaterialTheme.typography.bodySmall, color = colors.tertiary)
    }
    if (allowed && !result && !generate && !comparing && rule.mode == MatchMode.IMAGE &&
        rule.crop == null && rule.extras.isEmpty() && rule.applyTarget(step) == step) {
        var history by remember(script,index,step) { mutableStateOf<IconHistory?>(null) }
        LaunchedEffect(script,index,step) {
            history = try { withContext(Dispatchers.Default) { checkIconHistory(script,step,host.store,host.vision) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { IconHistory("无法完成历史回测，已保留原规则") }
        }
        history?.let { report ->
            Text(report.message,style = MaterialTheme.typography.bodySmall)
            if (report.comparison.isNotEmpty()) {
                var details by remember(report) { mutableStateOf(false) }
                TextButton({ details = !details }) { Text(if (details) "收起对比" else "查看识别方案对比") }
                if (details) {
                    Text("最新样本仅验证入选方案。正例分越高越好，反例分越低越好。", style = MaterialTheme.typography.bodySmall)
                    report.comparison.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            report.suggestion?.let { next ->
                TextButton({ replace(next) }) { Text("试用历史蒙版") }
            }
        }
    }
    val validated = learned?.takeIf {
        rule.region == step.region && rule.threshold == step.threshold && rule.x == step.x && rule.y == step.y &&
            current == step.enhance && current != it && !current.manualMask && !current.autoMaskDisabled
    }
    if (validated != null) {
        Text("有经过实机结果验证的蒙版，可套用到此步。", style = MaterialTheme.typography.bodySmall)
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ enable() }) { Text(if (current.mask.isEmpty()) "生成蒙版" else "重新生成蒙版") }
        if (validated != null) TextButton({ replace(validated) }) { Text("套用实机蒙版") }
        if (validated != null && !allowed)
            TextButton({ replace(current.copy(autoMaskDisabled = true)) }) { Text("禁用实机蒙版") }
        val old = backup
        if (old != null && old != current) TextButton({ replace(old) }) { Text("恢复上次设置") }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("重新生成蒙版？") },
        text = { Text("成功生成后会替换草稿中的手动遮罩。仍可恢复上次设置，保存步骤后才生效。") },
        confirmButton = { TextButton({ confirm = false; request(true) }) { Text("重新生成") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    if (generate) AlertDialog(
        onDismissRequest = { request(false) }, title = { Text("正在核对图标和同页样本") },
        text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        confirmButton = { TextButton({ request(false) }) { Text("取消") } })
}
