package com.konpaku.autoapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import com.konpaku.autoapp.vision.Label
import kotlinx.coroutines.*
import android.os.SystemClock

internal data class FrameInspection(
    val success: Boolean,
    val summary: String,
    val box: Region? = null,
    val x: Int? = null,
    val y: Int? = null,
    val labels: List<Label> = emptyList(),
    val suggestedArea: Region? = null,
    val matchedBranch: Boolean? = null,
)

/** This path has no player, touch dispatcher or cloud access. */
internal suspend fun inspectFrame(
    host: AutoApp, script: Script, step: Step, frame: Bitmap,
    result: Boolean, drafts: Map<String,ByteArray> = emptyMap(),
    // For side-by-side tests on the very same bitmap, reuse only FrameMatcher.read's checked labels.
    checkedLabels: List<Label>? = null,
): FrameInspection = withContext(Dispatchers.Default) {
    val start = SystemClock.elapsedRealtime()
    val matcher = FrameMatcher(script, host.store, host.vision, drafts = drafts, inspectModel = true, scripted = true)
    var words = emptyList<Label>()
    try {
        words = checkedLabels ?: matcher.read(frame)
        if (words.any { isLoadingLabel(it.text) }) return@withContext FrameInspection(false, "画面仍在加载", labels=words)
        val hit = if (result) null else matcher.find(step,frame,words)
        val ok = if (result) {
            val marker = step.outcome ?: return@withContext FrameInspection(false,"请先选择完成条件",labels=words)
            matcher.arrived(marker,frame,words)
        } else hit?.positive == true
        if (!ok && hit == null && !result && step.listSearch == null && step.kind in setOf(Kind.TAP_IMAGE,Kind.WAIT_IMAGE) &&
            step.image.isNotBlank() && step.region != null && step.before.isNotBlank() && step.templateBox != null &&
            safeIconPage(words,step.x,step.y)) {
            val ref = BitmapFactory.decodeFile(host.store.file(script,step.before).path)
            val same = ref != null && try { sameIconPage(ref,frame,step.templateBox) } finally { ref.recycle() }
            if (same) for (area in widerAreas(step.region,frame.width,frame.height)) {
                ensureActive()
                val check = FrameMatcher(script, host.store, host.vision, drafts = drafts, scripted = true)
                val found = check.find(step.copy(region = area),frame,words)
                val match = check.evidence
                if (found?.positive != true || found.approval || match == null || match.score < maxOf(.94f,step.threshold)) continue
                val b = match.box
                if (step.imageGroup == null) {
                    val bytes = drafts[step.image]
                    val template = if (bytes == null) BitmapFactory.decodeFile(host.store.file(script,step.image).path)
                        else BitmapFactory.decodeByteArray(bytes,0,bytes.size)
                    if (template == null) continue
                    val unique = try { host.vision.matchEnhanced(frame,template,
                        android.graphics.Rect(area.left,area.top,area.right,area.bottom),step.enhance,step.threshold) }
                        finally { template.recycle() }
                    if (unique == null || unique.box != b || unique.score < .94f) continue
                }
                return@withContext FrameInspection(false,"原范围未命中，扩大后发现候选。请核对位置后再保存。",
                    Region(b.left,b.top,b.right,b.bottom),found.x,found.y,words,area)
            }
        }
        val evidence = matcher.evidence ?: matcher.testedImage
        val details = buildString {
            append(when {
                hit?.positive == false -> if (step.kind == Kind.IF) "符合条件二" else "已到达，跳过点击"
                !ok && !result && step.listSearch != null && evidence != null && matcher.vetoed ->
                    "找到列表项，未定位到同一行按钮或相对触点超出列表"
                !ok && matcher.matchCount > 1 -> "文字重复，请缩小范围"
                !ok -> "未命中"
                evidence == null -> "录制位置一致"
                evidence.text.isNotBlank() -> "文字命中"
                (if(result) step.outcome?.text.orEmpty() else step.text).isNotBlank() -> "文字未命中，备用图片命中"
                else -> "图片命中"
            })
            if(evidence != null) {
                if(evidence.text.isNotBlank()) append("「${evidence.text}」 · ${matcher.matchCount} 处")
                append(" · ${(evidence.score * 100).toInt()}%")
            }
            append(" · ${SystemClock.elapsedRealtime()-start} ms")
            matcher.similarity?.let { model ->
                append("\n视觉相似度  正样本 ${(100 * model.positive).toInt()}%")
                model.negative?.let { append("  反例 ${(100 * it).toInt()}%") }
                if (matcher.vetoed) append("  已排除")
                else if (model.ambiguous) append("  请核对外观")
            }
        }
        val tap = hit?.takeIf { it.positive && step.kind.isTap() }
        FrameInspection(ok,details,evidence?.box?.let { Region(it.left,it.top,it.right,it.bottom) },tap?.x,tap?.y,words,
            matchedBranch = hit?.positive.takeIf { step.kind == Kind.IF })
    } catch (e:CancellationException) { throw e }
    catch(e:Exception) { FrameInspection(false,e.message ?: "识别失败",labels=words) }
}

internal suspend fun captureForEditor(host: AutoApp, game:Game): Bitmap {
    val display = host.displayId
    val debugPoint = host.player?.debugPoint
    val receipt = host.canReviseReceipt
    val insertion = host.canInsert
    fun permitted() = when {
        debugPoint != null -> host.paused && !debugPoint.restricted && debugPoint.script.game == game &&
            host.player?.debugPoint === debugPoint
        receipt != null -> receipt.script.game == game && host.canReviseReceipt === receipt
        insertion != null -> insertion.script.game == game && host.canInsert === insertion
        else -> !host.active
    }
    check(permitted() && host.game == game && display > 0) { "请先启动对应游戏并保留虚拟屏" }
    val device = requireNotNull(host.link.device) { "设备未连接" }
    return withContext(Dispatchers.IO) {
        check(device.valid(game.pkg)) { "目标游戏不在虚拟屏" }
        val bytes = device.frame()
        check(bytes != null && bytes.isNotEmpty() && device.valid(game.pkg) && display == host.displayId && host.game == game && permitted()) {
            "无法读取此画面，请检查游戏状态"
        }
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)) { "截图无法解码" }
        if(bitmap.width != game.width || bitmap.height != game.height) {
            bitmap.recycle()
            error("画面分辨率与脚本不同")
        }
        bitmap
    }
}
