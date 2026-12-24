package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.ai.DialogReview
import com.konpaku.autoapp.ai.fingerprint
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.vision.optimizeIcon
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Created only from a target timeout in the owning playback coroutine, never from a log. */
internal class TemplateIncident private constructor(
    val script: Script, val index: Int, val image: String, val reason: String,
) {
    val step get() = script.steps[index]

    companion object {
        fun at(script: Script, index: Int, step: Step, dispatched: Boolean, image: String, reason: String): TemplateIncident? {
            if (dispatched || script.steps.getOrNull(index) !== step || !step.enabled ||
                !step.canCalibrateIcon() || Safety.approval(step.name) || step.lostJump ||
                !image.matches(Regex("failure-[0-9]+[.]jpg")) ||
                !reason.startsWith(step.name + " · 等待目标超时")) return null
            return TemplateIncident(script, index, image, reason)
        }
    }

    fun matches(current: Script, record: TaskRecord) = script === current && index == record.step - 1 &&
        record.state == TaskState.FAILED && record.scriptId == script.id && record.pkg == script.game.pkg &&
        record.reason == reason && record.failureImage == image
}

internal data class TemplateReport(
    val source: Bitmap, val failure: Bitmap, val previous: Float?, val message: String,
    val correction: TemplateCorrection? = null,
)

/** Only masked matching changes. The image, region, touch anchor and result all stay fixed. */
internal class TemplateCorrection private constructor(
    val incident: TemplateIncident, val revised: Step, val method: String, val score: Float,
    private val snapshot: ByteArray, private val popups: List<PopupRule>,
    private val automatic: Boolean,
) {
    private val script get() = incident.script
    private val original get() = incident.step

    companion object {
        private fun safe(labels: List<Label>, x: Int, y: Int, popups: List<PopupRule>) =
            safeIconPage(labels, x, y) && DialogReview.detect(labels.map { it.text }, false) == null &&
                selectPopup(popups, popupWords(labels)) == null

        /** No network or device I/O. Score the actual prior rule, not an unenhanced proxy. */
        fun inspect(incident: TemplateIncident, store: Store, vision: Vision,
                    automatic: Boolean = false, previousMask: Enhancement? = null): TemplateReport? {
            val script = incident.script
            val step = incident.step
            val box = requireNotNull(step.templateBox)
            val region = requireNotNull(step.region)
            val roi = Rect(region.left, region.top, region.right, region.bottom)
            val encoded = store.file(script, incident.image).readBytes()
            val frame = BitmapFactory.decodeByteArray(encoded, 0, encoded.size) ?: return null
            val matcher = FrameMatcher(script, store, vision)
            var before: Bitmap? = null
            try {
                val source = BitmapFactory.decodeFile(store.file(script, step.before).path) ?: return null
                before = source
                val popups = store.assist(script.game).popups
                val labels = matcher.read(frame)
                val oldLabels = matcher.read(source)
                if (!safe(labels, step.x, step.y, popups) || !safe(oldLabels, step.x, step.y, popups)) return null
                val icon = BitmapFactory.decodeFile(store.file(script, step.image).path) ?: return null
                if (icon.width != box.right - box.left || icon.height != box.bottom - box.top ||
                    box.left < 0 || box.top < 0 || box.right > frame.width || box.bottom > frame.height ||
                    icon.width.toLong() * icon.height > 600_000 ||
                    (icon.width == frame.width && icon.height == frame.height)) {
                    icon.recycle()
                    return null
                }
                val current = Bitmap.createBitmap(frame, box.left, box.top, icon.width, icon.height)
                val previous = if (step.enhance.imageActive) vision.matchEnhanced(frame, icon, roi, step.enhance)
                    else vision.match(frame, icon, roi)
                fun report(text: String, fix: TemplateCorrection? = null) =
                    TemplateReport(icon, current, previous?.score, text, fix)

                if (!sameIconPage(source, frame, box)) return report("无法确认同一页面，请先核对入口。")
                if (matcher.arrived(requireNotNull(step.outcome), frame, labels, beforeTap = true))
                    return report("现场已出现完成标志，请核实是否已完成。")
                if (previous != null && previous.score >= step.threshold)
                    return report("原规则已能匹配，请核对加载状态或图标是否仍在移动。")
                val baseline = vision.match(source, icon, roi)
                if (baseline == null || baseline.score < .96f || baseline.box.left != box.left || baseline.box.top != box.top)
                    return report("原模板位置不唯一或与录制图不符，请重新框选。")
                val minimum = maxOf(.92f, step.threshold)
                val profile = if (previousMask == null)
                    vision.optimizeIcon(source, box, listOf(frame), region, step.enhance, minimum)
                else vision.replayMask(previousMask,source,frame,icon,roi,minimum)
                if (profile == null || !profile.unique || profile.scores.size != 2 ||
                    profile.settings == step.enhance || profile.settings.mask.isEmpty())
                    return report("未找到能同时匹配录制图和现场的唯一蒙版，请手动核对。")
                val revised = step.copy(enhance = profile.settings, threshold = minimum, allowRetry = false)
                val candidate = TemplateCorrection(incident, revised, profile.method, profile.scores.last(),
                    encoded.fingerprint(), popups, automatic)
                if (candidate.find(matcher, source, oldLabels, store, vision) != Hit(step.x, step.y) ||
                    candidate.find(matcher, frame, labels, store, vision) == null)
                    return report("图标主体、落点或完成标志有变化，请手动处理。")
                return report("图标主体仍一致，遮住变化区域后两张图均能唯一匹配。", candidate)
            } finally {
                frame.recycle()
                before?.recycle()
            }
        }
    }

    /** The ordinary matcher still owns all gesture restrictions and the relative touch offset. */
    fun find(matcher: FrameMatcher, frame: Bitmap, labels: List<Label>, store: Store, vision: Vision): Hit? {
        if (automatic && !safeTrialLabels(labels,revised)) return null
        if (!safe(labels, revised.x, revised.y, popups) ||
            matcher.arrived(requireNotNull(revised.outcome), frame, labels, beforeTap = true)) return null
        val hit = matcher.find(revised, frame, labels) ?: return null
        if (automatic && hit != Hit(revised.x,revised.y)) return null
        val evidence = matcher.evidence ?: return null
        if (!hit.positive || hit.approval || evidence.text.isNotEmpty() || !evidence.score.isFinite() ||
            evidence.secondScore >= evidence.score - .055f || abs(hit.x - revised.x) > 6 ||
            abs(hit.y - revised.y) > 6 || !safeIconPage(labels, hit.x, hit.y)) return null
        return hit.takeIf { IconCalibration(script, original, store, vision).confirms(frame, hit, revised.enhance) }
    }

    /** Captures twice while paused. Neither a successful diagnosis nor a prior frame authorizes a touch. */
    suspend fun verify(remote: IGameDevice, store: Store, vision: Vision) {
        val matcher = FrameMatcher(script, store, vision)
        var first: Hit? = null
        repeat(2) { i ->
            if (i > 0) delay(300)
            check(remote.valid(script.game.pkg)) { "游戏窗口已变化" }
            val bytes = checkNotNull(remote.frame()) { "未获取到游戏画面" }
            val frame = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "无法读取实时画面" }
            try {
                val hit = checkNotNull(find(matcher, frame, matcher.read(frame), store, vision)) {
                    "当前页面或目标已变化，未应用修复"
                }
                check(first == null || first == hit) { "图标仍在移动，未应用修复" }
                first = hit
            } finally { frame.recycle() }
        }
        check(remote.valid(script.game.pkg)) { "游戏窗口已变化" }
    }

    /** Check again inside the save transaction. In particular never persist startingAt()'s disabled prefix. */
    fun save(store: Store, baseline: Script, record: TaskRecord): Script = synchronized(store) {
        check(incident.matches(script, record) && baseline.id == script.id && baseline.game == script.game &&
            baseline.steps.getOrNull(incident.index) == original && Reports.latest(store, script) == record &&
            store.scripts().singleOrNull { it.id == script.id } == baseline &&
            store.file(script, "script.json").lastModified() <= record.startedAt &&
            store.file(script, incident.image).readBytes().fingerprint().contentEquals(snapshot)) {
            "脚本或现场已变更，请重新检查"
        }
        val updated = baseline.copy(steps = baseline.steps.toMutableList().apply { this[incident.index] = revised })
        checkScript(updated, 1, null)
        store.save(updated)
        updated
    }
}
