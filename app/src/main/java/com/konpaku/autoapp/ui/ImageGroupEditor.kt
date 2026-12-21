package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import com.konpaku.autoapp.engine.*
import com.konpaku.autoapp.vision.Label
import kotlinx.coroutines.*
import kotlin.math.abs

@Composable
internal fun GroupControls(
    host: AutoApp, script: Script, rule: RecognitionRule, change: (RecognitionRule) -> Unit,
    open: (FrameTool) -> Unit,
) {
    if (rule.imageBox == null) {
        Text("重新框选主模板后可添加其他外观和定位文字。",style = MaterialTheme.typography.bodySmall)
        return
    }
    val more = rule.group?.extra.orEmpty()
    val rejected = rule.group?.negative.orEmpty()
    val anchor = rule.group?.anchor
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ open(FrameTool.EXTRA) },enabled = more.size < 3) { Text("添加同位置模板 · ${more.size}/3") }
        TextButton({ open(FrameTool.REJECT) },enabled = rejected.size < 3) { Text("记为错误目标 · ${rejected.size}/3") }
        TextButton({ open(FrameTool.ANCHOR) }) { Text(if (anchor == null) "关联附近文字" else "更换定位文字") }
    }
    if (anchor != null) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("须同时匹配「${anchor.text}」和相对位置 · 容差 16 像素", Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall)
        TextButton({ change(rule.withGroup(more, null)) }) { Text("解除关联") }
    }
    if (more.isNotEmpty() || rejected.isNotEmpty()) {
        Text("任一外观可命中，共用蒙版、搜索范围和触点偏移。多个位置同时命中时暂停。",style = MaterialTheme.typography.bodySmall)
        (more + rejected).forEachIndexed { i, file ->
            key(file) {
                val preview by produceState<Bitmap?>(null) {
                    value = withContext(Dispatchers.IO) {
                        rule.draftImages[file]?.let { BitmapFactory.decodeByteArray(it,0,it.size) }
                            ?: runCatching { BitmapFactory.decodeFile(host.store.file(script,file).path) }.getOrNull()
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    preview?.let { Image(it.asImageBitmap(),"附加模板",Modifier.size(70.dp,44.dp)) }
                    Text(if (file in rejected) "排除样本 ${rejected.indexOf(file)+1}" else "可用外观 ${i+2}",
                        Modifier.weight(1f).padding(start = 8.dp))
                    TextButton({ change(rule.withGroup(more - file, anchor, rejected - file)) }) { Text("移除") }
                }
            }
        }
    }
}

/** Keep the primary crop geometry fixed. Run exactly the same matcher used during playback
 * with all pending images in memory. Reject cross-page frames, duplicate artwork and drift. */
internal suspend fun RecognitionRule.extendGroup(
    host: AutoApp, script: Script, index: Int, step: Step, frame: Bitmap, word: Label?,
    reject: Boolean = false,
): RecognitionRule = withContext(Dispatchers.Default) {
    val box = requireNotNull(imageBox)
    val more = group?.extra.orEmpty()
    val labels = FrameMatcher(script,host.store,host.vision).read(frame)
    require(labels.none { isLoadingLabel(it.text) || Safety.approval(it.text) }) { "请在页面就绪后重新选择" }
    val next = if (word != null) {
        require(word.score >= .8f && word.text.length in 1..80 && '|' !in word.text &&
            !Safety.blocked(word.text) && !Safety.approval(word.text)) { "请选择清晰稳定的文字" }
        val dx = word.box.centerX() - (box.left + box.right) / 2
        val dy = word.box.centerY() - (box.top + box.bottom) / 2
        require(dx in -400..400 && dy in -400..400) { "请选择距离图标更近的文字" }
        withGroup(more, WordAnchor(word.text,dx,dy))
    } else {
        val negative = group?.negative.orEmpty()
        require((if (reject) negative else more).size < 3) { "每类最多 3 个样本" }
        val references = script.templateFrames(index, false)
        require(references.any { file ->
            val source = BitmapFactory.decodeFile(host.store.file(script,file).path) ?: return@any false
            try { sameIconPage(source,frame,box) } finally { source.recycle() }
        }) { "无法确认是同一页面，请保留其他界面标志并换图" }
        val extra = validateCrop(host,script,step,frame,box,false)
        for (old in listOf(image) + more + negative) {
            val bytes = draftImages[old] ?: host.store.file(script,old).readBytes()
            require(!bytes.contentEquals(extra.bytes)) { "这张模板已存在，请切换到不同外观" }
        }
        val revised = if (reject) withGroup(more, group?.anchor, negative + extra.name)
            else withGroup(more + extra.name, group?.anchor)
        revised.copy(extras = extras + extra)
    }
    val match = FrameMatcher(script,host.store,host.vision,drafts = next.draftImages)
    val hit = match.find(next.applyTarget(step), frame, labels)
    if (reject) {
        require(hit?.positive != true) { "反例仍会命中，请缩小搜索范围或重新框选" }
        return@withContext next
    }
    val found = match.evidence?.box
    require(hit?.positive == true && found != null && abs(found.left-box.left) <= 3 &&
        abs(found.top-box.top) <= 3) { "同位置未命中，请检查目标、定位文字和搜索范围" }
    next
}
