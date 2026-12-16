package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.MaskGrid
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.recorder.resultFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A full frame is retained only long enough to cut out a local reference. */
private data class EnhancementInput(
    val source: Bitmap, val box: Region?, val samples: List<Bitmap>
)

private fun Bitmap.part(box: Region?): Bitmap {
    if (box == null) return this
    require(box.left >= 0 && box.top >= 0 && box.right <= width && box.bottom <= height &&
        box.left < box.right && box.top < box.bottom) { "增强范围超出画面" }
    return Bitmap.createBitmap(this,box.left,box.top,box.right-box.left,box.bottom-box.top)
}

@Composable
internal fun EnhanceRuleButton(
    host: AutoApp, script: Script, index: Int, rule: RecognitionRule, result: Boolean,
    previous: SampleSource?, onChange: (RecognitionRule) -> Unit
) {
    if (rule.mode == MatchMode.ORIGINAL) return
    var opened by remember(rule,previous) { mutableStateOf(false) }
    var data by remember(rule,previous) { mutableStateOf<EnhancementInput?>(null) }
    var message by remember(rule,previous) { mutableStateOf("") }
    val template = rule.mode.pixels && rule.image.isNotEmpty()
    val settings = rule.enhance
    OutlinedButton(onClick = { message = ""; opened = true }, enabled = !opened,
        modifier = Modifier.fillMaxWidth()) {
        Text(buildString {
            append(if (opened && data == null) "读取素材中…" else if (template) "图片增强与遮罩" else "图片增强")
            if (settings.filtersActive) append(" · 已增强")
            if (template && settings.mask.isNotEmpty()) append(" · 已遮罩")
        })
    }
    if (message.isNotEmpty()) Text(message,color = MaterialTheme.colorScheme.error)
    if (!opened) return
    LaunchedEffect(script,index,result,rule) {
        try {
            val step = script.steps[index]
            val after = resultFrames(script,index).map { it.first }
            val before = listOf(step.before).filter { it.isNotBlank() }
            val paths = if (result) after else before
            val rawSource = previous ?: paths.firstOrNull()?.let { SampleSource("录制图片",it) }
            data = withContext(Dispatchers.Default) {
                if (!template) {
                    requireNotNull(rawSource) { "先从「选择画面」选取或捕获一张截图" }
                    val image = rawSource.load(host,script)
                    val box = rule.region
                    val local = image.part(box)
                    if (local !== image) image.recycle()
                    EnhancementInput(local,box,emptyList())
                } else {
                    val reference = requireNotNull(rule.crop?.bytes?.let {
                        BitmapFactory.decodeByteArray(it,0,it.size)
                    } ?: BitmapFactory.decodeFile(host.store.file(script,rule.image).path)) { "模板无法读取" }
                    var anchor = rule.imageBox
                    val candidates = (listOfNotNull(previous?.path).filter { it.isNotBlank() } +
                        paths + (if (result) emptyList() else resultFrames(script,index-1).map { it.first }))
                        .distinct().take(6)
                    val samples = mutableListOf<Bitmap>()
                    for (file in candidates) {
                        val frame = BitmapFactory.decodeFile(host.store.file(script,file).path) ?: continue
                        try {
                            if (frame.width != script.game.width || frame.height != script.game.height) continue
                            if (anchor == null) {
                                val roi = rule.region?.let { Rect(it.left,it.top,it.right,it.bottom) }
                                val found = host.vision.match(frame,reference,roi) ?: continue
                                if (found.score < .93f) continue
                                anchor = with(found.box) { Region(left,top,right,bottom) }
                            }
                            val box = anchor ?: continue
                            if (box.right-box.left != reference.width || box.bottom-box.top != reference.height) continue
                            val part = frame.part(box)
                            val scaled = Bitmap.createScaledBitmap(part,MaskGrid.WIDTH,MaskGrid.HEIGHT,true)
                            if (part !== scaled && part !== frame) part.recycle()
                            if (scaled !== frame) samples.add(scaled)
                        } finally { frame.recycle() }
                    }
                    EnhancementInput(reference,anchor,samples)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            message = e.message ?: "无法读取素材"
            opened = false
        }
    }
    val loaded = data ?: return
    fun close() { opened = false; data = null }
    EnhancementEditor(host.vision,loaded.source,settings,template,loaded.samples,
        expected = rule.activeText,
        capture = if (!template || loaded.box == null) null else suspend {
            val frame = captureForEditor(host,script.game)
            try {
                val part = frame.part(loaded.box)
                check(part.width == loaded.source.width && part.height == loaded.source.height) { "模板位置已变，请重新框选" }
                if (part === frame) part.copy(Bitmap.Config.ARGB_8888,false) else part
            } finally { frame.recycle() }
        },
        onDismiss = ::close,
        onSave = { next -> close(); onChange(rule.copy(enhance = next)) }
    )
}
