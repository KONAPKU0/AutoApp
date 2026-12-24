package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.isTap
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Replacement(
    val name: String, val region: Region, val bytes: ByteArray,
    val learnedSource: List<ByteArray> = emptyList()
)

@Composable
internal fun StepImages(
    host: AutoApp, script: Script, index: Int, marker: Outcome?, onCrop: (Boolean, Replacement) -> Unit
) {
    val step = script.steps[index]
    val before = step.before.ifBlank { step.image }
    val after = step.after.ifBlank { marker?.image.orEmpty().ifBlank { step.otherwiseImage } }
    if (before.isBlank() && after.isBlank()) return
    var opened by remember { mutableStateOf<Boolean?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (result in listOf(false, true)) {
            val path = if (result) after else before
            if (path.isBlank()) continue
            val frame = if (result) step.after.isNotBlank() else step.before.isNotBlank()
            val title = when {
                result && frame -> "操作后"
                result && step.kind == Kind.IF -> "条件二"
                result -> "结果标志"
                frame -> "操作前"
                else -> "目标图片"
            }
            val image by produceState<Bitmap?>(null, script, path) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        BitmapFactory.decodeFile(host.store.file(script, path).path, BitmapFactory.Options().apply {
                            inSampleSize = if (frame) 4 else 1
                        })
                    }.getOrNull()
                }
            }
            Column(Modifier.weight(1f).clickable(enabled = image != null) { opened = result }) {
                Box(Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(10.dp))
                    .background(Color(0xff162028)), contentAlignment = Alignment.Center) {
                    image?.let { bitmap ->
                        val ratio = bitmap.width.toFloat() / bitmap.height
                        Box(Modifier.aspectRatio(ratio)) {
                            Image(bitmap.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            if (!result && frame && step.kind.isTap()) TapOverlay(script, step)
                        }
                    } ?: Text("无画面", color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
                Text("$title · 查看", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    opened?.let { result ->
        val path = if (result) after else before
        val frame = if (result) step.after.isNotBlank() else step.before.isNotBlank()
        ImageDetail(host, script, step, path, result, frame, close = { opened = null }) { crop ->
            opened = null
            onCrop(result, crop)
        }
    }
}

@Composable
private fun TapOverlay(script: Script, step: Step) {
    Canvas(Modifier.fillMaxSize()) {
        val pos = Offset(step.x * size.width / script.game.width, step.y * size.height / script.game.height)
        drawCircle(Color.Black, 6.dp.toPx(), pos, style = Stroke(3.dp.toPx()))
        drawCircle(Color(0xffffd444), 6.dp.toPx(), pos, style = Stroke(2.dp.toPx()))
        drawCircle(Color.White, 2.dp.toPx(), pos)
    }
}

@Composable
internal fun ImageDetail(
    host: AutoApp, script: Script, step: Step, path: String, result: Boolean, frame: Boolean,
    close: () -> Unit, learning: Boolean = false, select: (Replacement) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val game = script.game
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Region?>(null) }
    val image by produceState<Bitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(host.store.file(script, path).path) }.getOrNull()
        }
        if (value == null) issue = "无法读取素材"
    }
    val bitmap = image
    val canCrop = frame && (learning || step.kind.isTap()) && bitmap != null &&
        bitmap.width == game.width && bitmap.height == game.height
    val bounds = if (result) selected else selected?.aroundTap(step, game)
    Dialog(onDismissRequest = { if (!busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
        Surface(modifier = Modifier.fillMaxWidth().padding(10.dp), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when {
                    !canCrop -> "查看素材"
                    learning -> "框选能证明已完成的独特标志，避开背景和常驻图标"
                    result -> "拖动框选点击后才出现的结果标志"
                    else -> "拖动框选目标，选框须包含黄色触点"
                }, style = MaterialTheme.typography.titleSmall)
                if (bitmap != null) {
                    Box(Modifier.fillMaxWidth().weight(1f, fill = false).background(Color(0xff14202a)),
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
                            Image(bitmap.asImageBitmap(), "操作画面", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                            if (!result && frame && step.kind.isTap()) TapOverlay(script, step)
                            if (canCrop) Canvas(Modifier.fillMaxSize().pointerInput(path, busy) {
                                if (busy) return@pointerInput
                                var start = Offset.Zero
                                fun x(v: Float) = (v * game.width / size.width).roundToInt().coerceIn(0, game.width)
                                fun y(v: Float) = (v * game.height / size.height).roundToInt().coerceIn(0, game.height)
                                detectDragGestures(
                                    onDragStart = { start = it; selected = null; issue = "" },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val point = change.position
                                        selected = Region(
                                            x(minOf(start.x, point.x)), y(minOf(start.y, point.y)),
                                            x(maxOf(start.x, point.x)), y(maxOf(start.y, point.y))
                                        )
                                    }
                                )
                            }) {
                                (bounds ?: selected)?.let { box ->
                                    val sx = size.width / game.width
                                    val sy = size.height / game.height
                                    val pos = Offset(box.left * sx, box.top * sy)
                                    val area = Size((box.right - box.left) * sx, (box.bottom - box.top) * sy)
                                    val color = if (bounds == null) Color.Red else Color(0xff79ffbf)
                                    drawRect(color.copy(alpha = 0.15f), pos, area)
                                    drawRect(color, pos, area, style = Stroke(2.dp.toPx()))
                                }
                            }
                        }
                    }
                }
                if (issue.isNotBlank()) Text(issue, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !busy, onClick = close) { Text("关闭") }
                    if (canCrop) Button(enabled = !busy && bounds != null, onClick = {
                        val box = bounds ?: return@Button
                        busy = true
                        scope.launch {
                            try {
                                val replacement = withContext(Dispatchers.IO) {
                                    validateCrop(host, script, step, bitmap, box, result)
                                }
                                select(replacement)
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { issue = e.message ?: "无法使用该选区" }
                            finally { busy = false }
                        }
                    }) { Text(if (busy) "核对中" else "使用选区") }
                }
            }
        }
    }
}

internal fun validateCrop(
    host: AutoApp, script: Script, step: Step, source: Bitmap, box: Region, result: Boolean,
): Replacement {
    val w = box.right - box.left
    val h = box.bottom - box.top
    require(w >= 16 && h >= 10 && w <= source.width / 2 && h <= source.height / 2) {
        "请框选局部文字或图标，宽高不超过画面的一半"
    }
    val crop = Bitmap.createBitmap(source, box.left, box.top, w, h)
    val roi = box.padded(script.game)
    val bounds = Rect(roi.left, roi.top, roi.right, roi.bottom)
    try {
        val detected = host.vision.match(source, crop, bounds)
        require(detected != null && detected.score > .95f &&
            abs(detected.box.left - box.left) <= 3 && abs(detected.box.top - box.top) <= 3) {
            "无法可靠定位，请选择轮廓清楚的特征"
        }
        if (result && step.before.isNotBlank()) {
            val original = BitmapFactory.decodeFile(host.store.file(script, step.before).path)
                ?: error("缺少原始点击画面")
            try {
                require((host.vision.match(original, crop, bounds)?.score ?: 0f) < .65f) {
                    "点击前已有相同标志，请重新框选"
                }
            } finally { original.recycle() }
        }
        val bytes = ByteArrayOutputStream()
        check(crop.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        return Replacement("edit-${UUID.randomUUID()}.png", roi, bytes.toByteArray())
    } finally { crop.recycle() }
}
