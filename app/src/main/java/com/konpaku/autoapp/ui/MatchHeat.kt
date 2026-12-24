package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.vision.Heatmap
import kotlin.math.roundToInt
import kotlinx.coroutines.*

private data class HeatPreview(val bitmap: Bitmap, val summary: String, val warning: String,
                               val x: Int?, val y: Int?, val gap: Float?)

private fun heatPreview(frame: Bitmap, ref: Bitmap, bounds: Rect, heat: Heatmap): HeatPreview {
    val overlay = Bitmap.createBitmap(heat.argb,heat.width,heat.height,Bitmap.Config.ARGB_8888)
    val result = frame.copy(Bitmap.Config.ARGB_8888,true)
    val canvas = Canvas(result)
    val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (frame.width / 450f).coerceIn(2f,6f)
    }
    try {
        canvas.drawBitmap(overlay,(bounds.left + ref.width/2).toFloat(),(bounds.top + ref.height/2).toFloat(),null)
    } finally { overlay.recycle() }
    pen.color = 0xff8adfff.toInt()
    canvas.drawRect(bounds,pen)
    val labels = heat.peaks.mapIndexed { rank, peak ->
        val x = bounds.left + peak.x
        val y = bounds.top + peak.y
        pen.color = if (rank == 0) 0xff4eff9c.toInt() else 0xffff9540.toInt()
        canvas.drawRect(Rect(x,y,x+ref.width,y+ref.height),pen)
        val label = if (rank == 0) "主峰" else "候选 $rank"
        "$label ${(peak.score*100).roundToInt()}% · 中心 (${x+ref.width/2}, ${y+ref.height/2})"
    }
    val gap = heat.gap
    val warning = when {
        labels.isEmpty() -> "没有正相关位置"
        heat.peaks.first().score < .5f -> "整片区域都不太像模板，请核对画面和框选范围"
        gap != null && gap < .06f -> "峰值接近，建议缩小查找范围或保留能区分目标的细节"
        else -> ""
    }
    val peak = heat.peaks.firstOrNull()
    return HeatPreview(result,labels.joinToString("\n"),warning,peak?.x,peak?.y,gap)
}

private fun makePreviews(host: AutoApp, script: Script, frame: Bitmap, rule: RecognitionRule,
                         search: Region?): List<HeatPreview> {
    val bounds = Rect(0,0,frame.width,frame.height)
    val roi = search ?: rule.region
    if (roi != null) require(bounds.intersect(roi.left,roi.top,roi.right,roi.bottom)) { "搜索范围无效" }
    val ref = requireNotNull(rule.crop?.bytes?.let { BitmapFactory.decodeByteArray(it,0,it.size) }
        ?: BitmapFactory.decodeFile(host.store.file(script,rule.image).path)) { "找不到模板文件" }
    try {
        fun preview(p: Enhancement) = heatPreview(frame,ref,bounds,host.vision.templateHeatmap(frame,ref,bounds,p))
        val current = preview(rule.enhance)
        return if (!rule.enhance.imageActive) listOf(current)
        else listOf(current,preview(Enhancement()))
    } finally { ref.recycle() }
}

@Composable
internal fun MatchHeatButton(host: AutoApp, script: Script, frame: Bitmap, rule: RecognitionRule,
                             inspection: FrameInspection?, search: Region?) {
    var open by remember(frame,rule) { mutableStateOf(false) }
    OutlinedButton({ open = true }) { Text("匹配热力图 · 查看相似位置") }
    if (!open) return
    var views by remember(frame,rule) { mutableStateOf(emptyList<HeatPreview>()) }
    var selected by remember(frame,rule) { mutableIntStateOf(0) }
    var issue by remember(frame,rule) { mutableStateOf("") }
    LaunchedEffect(frame,rule) {
        try { views = withContext(Dispatchers.Default) { makePreviews(host,script,frame,rule,search) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { issue = e.message ?: "热力图生成失败" }
    }
    FullEditorDialog({ open = false }) {
        Row(Modifier.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("匹配热力图",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            TextButton({ open = false }) { Text("返回") }
        }
        if (issue.isNotBlank()) Text(issue,Modifier.padding(12.dp))
        else if (views.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            val current = views[selected]
            Box(Modifier.fillMaxWidth().weight(1.5f)) {
                val point = inspection?.takeIf { it.success && selected == 0 }
                FrameSurface(current.bitmap,FrameTool.TEST,emptyList(),null,point?.x,point?.y,{},{},{ _, _ -> })
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=16.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp)) {
                if (views.size == 2) Row(Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected==0,{selected=0},{Text("当前设置")})
                    FilterChip(selected==1,{selected=1},{Text("原始模板")})
                }
                if (views.size == 2) {
                    val (processed,original) = views
                    if (processed.x != null && original.x != null && processed.y != null && original.y != null) {
                        val dx = processed.x - original.x
                        val dy = processed.y - original.y
                        val displacement = if (dx==0 && dy==0) "主峰位置未变" else "主峰移动 ($dx, $dy) 像素，请核对"
                        val gap = if (processed.gap != null && original.gap != null)
                            " · 与次峰分差 ${(original.gap*100).roundToInt()} → ${(processed.gap*100).roundToInt()}" else ""
                        Text(displacement + gap,style=MaterialTheme.typography.bodySmall)
                    }
                }
                if (current.warning.isNotBlank()) Text(current.warning,color=MaterialTheme.colorScheme.error)
                Text(current.summary,style=MaterialTheme.typography.bodyMedium)
                if (selected == 0 && inspection?.success == true && inspection.x != null)
                    Text("试识别触点 (${inspection.x}, ${inspection.y}) · 黄圈")
                Text("蓝框标出搜索区，热度从蓝到红递增。绿框是主峰，橙框是其他相似位置。可双指放大。",
                    style=MaterialTheme.typography.bodySmall)
                Text("只显示主模板原尺寸的相关性，未计颜色扣分、备用算法、文字与模型复核。最终结果以试识别为准。",
                    style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
