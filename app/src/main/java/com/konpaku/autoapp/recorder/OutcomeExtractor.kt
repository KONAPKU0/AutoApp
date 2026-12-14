package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.normalized
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream

/** A marker is positive evidence of a destination. Never infer one from mere screen movement. */
internal class OutcomeExtractor(
    private val script: Script,
    private val store: Store,
    private val vision: Vision
) {
    // A destination is usually the next step's source. Reuse its OCR without retaining the bitmap.
    private var lastFile = ""
    private var lastLabels = emptyList<Label>()

    fun labels(file: String, bitmap: Bitmap): List<Label> {
        if (file != lastFile) {
            lastLabels = vision.read(bitmap)
            lastFile = file
        }
        return lastLabels
    }

    fun find(index: Int, before: Bitmap, old: List<Label>): Outcome? {
        val step = script.steps[index]
        if (Safety.screenWarning(old.map { it.text })) return null
        val next = script.steps.getOrNull(index + 1)?.takeIf { follows(step, it) }
        val later = next?.let { load(it.before) }
        val destination = later ?: load(step.after) ?: return null
        val witness = if (later != null) load(step.after) else null
        return try {
            val found = labels(if (later == null) step.after else requireNotNull(next).before, destination)
            if (Safety.screenWarning(found.map { it.text }) || found.any { isLoadingLabel(it.text) }) return null
            val tap = next?.takeIf { later != null && it.kind.isTap() }
            val image = "outcome-${frameNumber(step.before) ?: index}.png"
            val words = old.map { normalized(it.text) }
            // Prefer fixed headings over e.g. the next reward button, which can disappear.
            val candidates = found.filter { label ->
                val key = normalized(label.text)
                label.score >= .85f && usefulLabel(label.text) && words.none { key in it }
            }.sortedWith(compareBy(
                { !localStatus(step,old,it,destination) },
                { !pageName.containsMatchIn(normalized(it.text)) }, { it.box.top }))
            for (label in candidates.take(8)) {
                val header = label.box.centerY() < destination.height / 4
                val touched = tap != null && padded(label.box, destination, 16).contains(tap.x, tap.y)
                val known = pageName.containsMatchIn(normalized(label.text)) || localStatus(step,old,label,destination)
                if (!header && !touched && !known) continue
                val box = padded(label.box, destination, 3)
                marker(image, label.text, box, destination, before, witness, requireWitness = !touched && !known)
                    ?.let { return it }
            }
            // An icon must also match the earlier post-tap frame in the same area.
            // Never derive an icon from rejected text or a highlight on the current button.
            if (tap == null || witness == null || tap.delayMs < 600) return null
            val icon = padded(Rect(tap.x - 44, tap.y - 28, tap.x + 44, tap.y + 28), destination, 0)
            if (icon.isEmpty || icon.contains(step.x, step.y) ||
                found.any { Rect.intersects(it.box, icon) }) return null
            marker(image, "", icon, destination, before, witness, requireWitness = true)
        } finally {
            witness?.recycle()
            destination.recycle()
        }
    }

    private fun localStatus(step:Step, old:List<Label>, label:Label, destination:Bitmap):Boolean {
        if (label.score < .9f || !padded(label.box,destination,20).contains(step.x,step.y)) return false
        val button = old.singleOrNull { it.score >= .85f &&
            padded(it.box,destination,16).contains(step.x,step.y) } ?: return false
        return recordedStatus(button.text,label.text)
    }

    private fun marker(
        name: String, text: String, box: Rect, destination: Bitmap,
        before: Bitmap, witness: Bitmap?, requireWitness: Boolean
    ): Outcome? {
        if (box.width() < 16 || box.height() < 10 || (requireWitness && witness == null)) return null
        val roi = padded(box, destination, 24)
        val crop = Bitmap.createBitmap(destination, box.left, box.top, box.width(), box.height())
        try {
            // A visual absence check also covers OCR misses in the source frame.
            if ((vision.match(destination, crop, roi)?.score ?: 0f) < .95f) return null
            if ((vision.match(before, crop, roi)?.score ?: 0f) >= .65f) return null
            if (requireWitness && (vision.match(requireNotNull(witness), crop, roi)?.score ?: 0f) < .90f) return null
            val bytes = ByteArrayOutputStream()
            check(crop.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            store.snapshot(script, name, bytes.toByteArray())
            return Outcome(text, name, Region(roi.left, roi.top, roi.right, roi.bottom), .90f)
        } finally {
            if (crop !== destination) crop.recycle()
        }
    }

    private fun load(file: String): Bitmap? {
        if (file.isBlank()) return null
        val frame = BitmapFactory.decodeFile(store.file(script, file).path) ?: return null
        if (frame.width == script.game.width && frame.height == script.game.height) return frame
        frame.recycle()
        return null
    }

    private fun padded(box: Rect, frame: Bitmap, delta: Int) = Rect(
        maxOf(0, box.left - delta), maxOf(0, box.top - delta),
        minOf(frame.width, box.right + delta), minOf(frame.height, box.bottom + delta)
    )

    internal companion object {
        private val pageName = Regex(
            "任务|任務|奖励|獎勵|报酬|報酬|获得道具|獲得道具|已领取|已領取|活动|活動|成就|邮件|郵件|主页|主頁|" +
                "ミッション|デイリー|イベント|ホーム|メール|プレゼント|お知らせ|受取済|獲得|" +
                "missions?|tasks?|daily|rewards?|events?|achievements?|inbox|mail|home|claimed"
        )
        private val common = Regex(
            "返回|关闭|關閉|取消|下一步|继续|繼續|点击.*|點擊.*|提示|领取|領取|领取全部|一键领取|一鍵領取|" +
                "戻る|閉じる|キャンセル|次へ|タップ.*|受取|受け取る|一括受取|back|close|cancel|next|continue|tap.*|claim(all)?"
        )

        fun usefulLabel(text: String): Boolean {
            val key = normalized(text)
            return key.length in 2..20 && key.all { it.isLetter() } &&
                !isLoadingLabel(key) && !Safety.blocked(key) && !Safety.approval(key) && !common.matches(key)
        }

        private fun frameNumber(file: String) =
            Regex("""before-([0-9]+)\.jpg""").matchEntire(file)?.groupValues?.get(1)?.toIntOrNull()

        /** Raw filenames survive deletions and AI renaming. Legacy pauses reset the inter-tap gap. */
        fun follows(step: Step, next: Step): Boolean {
            val n = frameNumber(step.before) ?: return false
            return !step.breakAfter && next.delayMs > 0 && frameNumber(next.before) == n + 1
        }
    }
}
