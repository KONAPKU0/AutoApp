package com.konpaku.autoapp.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision

internal class Inspection(
    val diagnosis: Diagnosis,
    val recorded: Bitmap? = null,
    val failure: Bitmap? = null,
    val stale: Boolean = false,
    val templateOnly: Boolean = false,
    val repair: Repair? = null,
)

/** Device-local comparison. Bitmaps and arbitrary OCR lines are never passed to the network. */
internal class FailureInspector(private val store: Store, private val vision: Vision) {
    private fun read(script: Script, name: String): Bitmap? {
        if (name.isBlank()) return null
        val file = store.file(script, name)
        if (!file.isFile) return null
        return BitmapFactory.decodeFile(file.path)
    }

    private fun evidence(
        model: Script, frame: Bitmap, labels: List<Label>, text: String, image: String,
        region: Region?, threshold: Float, enhance: Enhancement,
    ): Finding {
        if (frame.width != model.game.width || frame.height != model.game.height) return Finding.SIZE
        val area = region?.let { Rect(it.left, it.top, it.right, it.bottom) }
        val hit = labels.filter { it.score >= .70f && matchesText(it.text, text) }
        val inside = hit.count { area == null || area.contains(it.box.centerX(), it.box.centerY()) }
        if (inside > 1) return Finding.MULTIPLE
        if (inside == 1) return Finding.PRESENT
        val template = read(model, image)
        if (template != null) {
            try {
                fun score(roi: Rect?) = if (enhance.imageActive)
                    vision.matchEnhanced(frame, template, roi, enhance)?.score ?: 0f
                    else vision.match(frame, template, roi)?.score ?: 0f
                if (score(area) >= threshold) return Finding.PRESENT
                if (area != null && score(null) >= threshold) return Finding.MOVED
            } finally { template.recycle() }
        }
        if (hit.isNotEmpty()) return Finding.MOVED
        return if (text.isBlank() && template == null) Finding.UNKNOWN else Finding.MISSING
    }

    fun inspect(script: Script, record: TaskRecord): Inspection {
        require(script.id == record.scriptId && script.game.pkg == record.pkg)
        val stale = store.file(script, "script.json").lastModified() > record.startedAt
        val index = record.step - 1
        val step = script.steps.getOrNull(index)?.takeUnless { stale }
        val reason = record.reason
        val blocked = Regex("登录|登入|维护|付费|受限|支付|验证页面|敏感").containsMatchIn(reason)
        val base = Diagnosis(
            step = step, timeout = "超时" in reason,
            pending = record.state == TaskState.REVIEW || "等待点击结果" in reason || "已发送" in reason,
            sensitive = blocked,
            disconnected = "Shizuku" in reason || "断开" in reason || "虚拟屏" in reason,
            popup = "弹窗" in reason || "确认框" in reason,
        )
        if (blocked) return Inspection(base, stale = stale)
        val frame = read(script, Reports.image(store, script, record))
        val source = step?.let { read(script, it.before) }
        val templateOnly = source == null
        val reference = source ?: step?.let { read(script, it.image) }
        if (frame == null) return Inspection(base, reference, stale = stale, templateOnly = templateOnly)
        val found = vision.read(frame)
        val old = source?.let(vision::read).orEmpty()
        val observed = found.map { it.text }
        val before = old.map { it.text }
        val dialog = DialogReview.detect(observed,base.popup || "网络异常" in reason)
        if (dialog == DialogReview.PROTECTED || Suggestions.privateScreen(before)) {
            frame.recycle()
            reference?.recycle()
            return Inspection(base.copy(sensitive = true), stale = stale)
        }
        val target = if (step != null) evidence(
            script, frame, found,
            if (step.kind == Kind.TAP_IMAGE || step.kind == Kind.WAIT_IMAGE) "" else step.text,
            step.image, step.region, step.threshold, step.enhance
        ) else Finding.UNKNOWN
        val next = script.steps.getOrNull(index + 1)?.takeIf { it.enabled }
        val marker = step?.takeIf { it.verifyResult }?.resultMarker(next)
        val result = if (marker == null) Finding.UNKNOWN else
            evidence(script, frame, found, marker.text, marker.image, marker.region, marker.threshold, marker.enhance)
        val diagnosis = base.copy(
            loading = observed.any(::isLoadingLabel),
            popup = dialog != null, dialog = dialog,
            target = target, result = result, hasFrame = true,
            before = before.map(Suggestions::label).filter(String::isNotEmpty),
            observed = observed.map(Suggestions::label).filter(String::isNotEmpty)
        )
        val repair = if (stale) null else findRepair(script,record,store,vision,diagnosis,frame,found)
        return Inspection(diagnosis.copy(uniqueCandidate=repair!=null), reference, frame, stale, templateOnly,repair)
    }
}
