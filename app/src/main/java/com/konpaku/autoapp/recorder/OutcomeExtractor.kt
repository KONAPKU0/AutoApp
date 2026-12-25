package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.Enhancement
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
import com.konpaku.autoapp.vision.optimizeIcon
import java.io.ByteArrayOutputStream

/** A marker is positive evidence of a destination. Never infer one from mere screen movement. */
internal class OutcomeExtractor(
    private val script: Script,
    private val store: Store,
    private val vision: Vision,
    private val autoMask: Boolean = true,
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

    /** Review never persists a template or injects a gesture. A selected older frame is advisory. */
    fun review(index: Int, file: String = ""): OutcomeReview {
        val step = script.steps.getOrNull(index) ?: return OutcomeReview("", "步骤已变更")
        val source = file.ifBlank { resultFrames(script, index).firstOrNull()?.first.orEmpty() }
        val before = load(step.before) ?: return OutcomeReview(source, "缺少操作前画面，请补拍后再核对")
        return try {
            inspect(index, before, labels(step.before, before), file)
        } finally {
            before.recycle()
        }
    }

    /** The editor owns the live, unsaved bitmap. Never cache, persist or recycle it. */
    fun reviewSample(index: Int, destination: Bitmap): OutcomeReview {
        val step = script.steps.getOrNull(index) ?: return OutcomeReview("", "步骤已变更")
        if (destination.width != script.game.width || destination.height != script.game.height)
            return OutcomeReview("", "画面尺寸与录制分辨率不符")
        val before = load(step.before) ?: return OutcomeReview("", "缺少操作前画面，无法核对")
        return try {
            inspect(index, before, labels(step.before, before), "", destination)
        } finally { before.recycle() }
    }

    /** Used by the editor on an IO dispatcher. All proposed crops stay in memory until saved. */
    fun changes(index: Int, live: Bitmap? = null, liveWitness: Bitmap? = null): OutcomeReview {
        val step = script.steps[index]
        val before = load(step.before) ?: return OutcomeReview("", "缺少操作前画面")
        return try {
            if (live != null && (live.width != before.width || live.height != before.height))
                return OutcomeReview("", "现场分辨率与录制不一致")
            inspect(index,before,labels(step.before,before),"",live,compareRegions=true,liveWitness=liveWitness)
        } finally { before.recycle() }
    }

    var suggestedRegions = 0
        private set

    fun find(index: Int, before: Bitmap, old: List<Label>): Outcome? {
        suggestedRegions = 0
        if (script.steps[index].reviewHint?.pendingResult == true) return null
        val review = inspect(index, before, old, "",hintRegions=true)
        suggestedRegions = review.changes.size
        val choice = review.candidates.firstOrNull { it.automatic } ?: return null
        val destination = load(review.file) ?: return null
        try {
            val box = choice.box
            if (choice.textOnly) {
                val area = padded(Rect(box.left,box.top,box.right,box.bottom),destination,24)
                return Outcome(text = choice.text,region = Region(area.left,area.top,area.right,area.bottom))
            }
            val crop = Bitmap.createBitmap(destination, box.left, box.top, box.right - box.left, box.bottom - box.top)
            val data = try {
                val bytes = ByteArrayOutputStream()
                check(crop.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                bytes.toByteArray()
            } finally {
                if (crop !== destination) crop.recycle()
            }
            // Reanalysis and copies must never replace a different step's saved marker.
            val id = java.util.UUID.nameUUIDFromBytes(data)
            val image = "outcome-$id.png"
            store.snapshot(script, image, data)
            val roi = padded(Rect(box.left, box.top, box.right, box.bottom), destination, 24)
            return Outcome(choice.text, image, Region(roi.left, roi.top, roi.right, roi.bottom), .90f,
                enhance = choice.enhancement)
        } finally {
            destination.recycle()
        }
    }

    private fun inspect(index: Int, before: Bitmap, old: List<Label>, requested: String,
        live: Bitmap? = null, compareRegions: Boolean = false, hintRegions: Boolean = false,
        liveWitness: Bitmap? = null): OutcomeReview {
        val step = script.steps[index]
        val options = resultFrames(script, index)
        val files = if (requested.isEmpty()) options else options.filter { it.first == requested }
        val (file, destination) = live?.let { "" to it }
            ?: files.firstNotNullOfOrNull { (name, _) -> load(name)?.let { name to it } }
            ?: return OutcomeReview(files.firstOrNull()?.first.orEmpty(), "缺少可用结果画面，请从游戏补拍")
        val next = script.steps.getOrNull(index + 1)?.takeIf { live == null && !manualResult(file) && follows(step, it) }
        val terminal = live != null || file == next?.before || file == step.after
        // The recorder observes the same final sample for both after and the next before.
        // Do not count that sample twice. Older untagged recordings used an earlier witness.
        val witnessName = when {
            !terminal -> ""
            live != null -> step.after
            step.frames.isNotEmpty() -> step.frames.last()
            file == next?.before && !timedAfter.matches(step.after) -> step.after
            else -> ""
        }
        // A persistent header seen before the landing is weaker evidence than a
        // marker first seen at the destination. Never let a known loader attest it.
        val early = mutableListOf<Pair<Bitmap,Lazy<Boolean>>>()
        var witness: Bitmap? = null
        return try {
            val found = if (live != null) vision.read(destination) else labels(file, destination)
            if (Safety.screenWarning(found.map { it.text }) || Safety.screenWarning(old.map { it.text }))
                return OutcomeReview(file, "画面需要手动处理，未自动推荐")
            if (found.any { isLoadingLabel(it.text) })
                return OutcomeReview(file, "这帧仍在加载，请选择已进入目标页面的画面或现场补拍")
            val tap = next?.takeIf { terminal && it.kind.isTap() }
            witness = liveWitness ?: if (witnessName != file) load(witnessName) else null
            val words = old.map { normalized(it.text) }
            // A title can already be visible while the game is loading. A matching crop from
            // that intermediate frame cannot independently confirm that the page is ready.
            val corroboration by lazy(LazyThreadSafetyMode.NONE) { witness?.let { vision.read(it) }.orEmpty() }
            val blockedWitness by lazy(LazyThreadSafetyMode.NONE) {
                Safety.screenWarning(corroboration.map { it.text }) || corroboration.any { isLoadingLabel(it.text) }
            }
            fun changes(previews: Boolean): List<DeltaEvidence> {
                val other = witness ?: return emptyList()
                if (!terminal || other === destination || blockedWitness || old.any { isLoadingLabel(it.text) })
                    return emptyList()
                return deltaEvidence(step,vision,before,destination,other,
                    store.reviewSamples.forStep(script,step).lastOrNull(),previews)
            }
            if (compareRegions) {
                val regions = changes(true)
                val message = when {
                    witness == null -> "缺少第二张操作后画面。可现场补拍，或录制时使用「等目标页再结束」。"
                    blockedWitness -> "另一帧仍处于过渡页，请等加载结束后补拍。"
                    regions.isEmpty() -> "没有稳定的局部变化。换页时可以用智能推荐选取新标题或图标。"
                    else -> "选择与操作相关的变化。多选可同时核对滑块和按钮状态。"
                }
                return OutcomeReview(file,message,changes=regions)
            }
            if (terminal && live == null && !manualResult(file)) {
                step.frames.filter { it != witnessName && it != file }.distinct().takeLast(2).forEach { key ->
                    load(key)?.let { sample ->
                        early += sample to lazy(LazyThreadSafetyMode.NONE) {
                            vision.read(sample).any { isLoadingLabel(it.text) }
                        }
                    }
                }
            }
            val results = mutableListOf<OutcomeCandidate>()
            var existed = false
            fun consider(text: String, box: Rect, basis: String, canAuto: Boolean) {
                if (box.width() !in 16..destination.width / 2 || box.height() !in 10..destination.height / 2) return
                val roi = padded(box, destination, 24)
                val crop = Bitmap.createBitmap(destination, box.left, box.top, box.width(), box.height())
                try {
                    val hit = vision.match(destination, crop, roi) ?: return
                    if (hit.score < .95f || kotlin.math.abs(hit.box.left - box.left) > 3 ||
                        kotlin.math.abs(hit.box.top - box.top) > 3) return
                    if ((vision.match(before, crop, roi)?.score ?: 0f) >= .65f) {
                        existed = true
                        return
                    }
                    val bounds = Region(box.left, box.top, box.right, box.bottom)
                    // Never exclude changed lettering or a claimed/disabled state. An icon must
                    // still be present in a second observation and absent before this action.
                    val masked = witness?.takeIf { autoMask && text.isEmpty() && terminal && canAuto }?.let { other ->
                        val search = Region(roi.left, roi.top, roi.right, roi.bottom)
                        vision.optimizeIcon(destination, bounds, listOf(other), search)?.takeIf { profile ->
                            // A null match can also mean ambiguous peaks or a disabled icon.
                            // Neither proves that the original page lacks this masked marker.
                            profile.unique && profile.scores.size == 2 && profile.scores.all { it >= .90f } &&
                                vision.matchEnhanced(before, crop, roi, profile.settings)?.let { it.score < .65f } == true
                        }?.settings
                    }
                    val repeated = masked != null || witness?.let { other ->
                        val prior = vision.match(other, crop, roi) ?: return@let false
                        prior.score >= .90f && kotlin.math.abs(prior.box.left - box.left) <= 6 &&
                            kotlin.math.abs(prior.box.top - box.top) <= 6
                    } == true
                    val nearby = if (text.isNotBlank()) corroboration.filter {
                        it.score >= .83f && roi.contains(it.box.centerX(), it.box.centerY())
                    } else emptyList()
                    val sameText = nearby.singleOrNull()?.let {
                        normalized(it.text) == normalized(text) &&
                            kotlin.math.abs(it.box.centerX() - box.centerX()) <= 10 &&
                            kotlin.math.abs(it.box.centerY() - box.centerY()) <= 10
                    } == true
                    val conflict = text.isNotBlank() && (nearby.isNotEmpty() && !sameText ||
                        found.count { normalized(it.text) == normalized(text) &&
                            roi.contains(it.box.centerX(),it.box.centerY()) } != 1)
                    val presentEarly = early.filter { (sample,_) ->
                        (vision.match(sample,crop,roi)?.score ?: 0f) >= .90f
                    }
                    val loadingMatch = presentEarly.any { it.second.value }
                    val automatic = terminal && canAuto && !blockedWitness && !conflict && !loadingMatch && (repeated || sameText)
                    val reason = when {
                        !terminal -> "历史画面，请核实是否已结束加载"
                        blockedWitness -> "佐证帧仍在加载或有警告，仅供手动核对"
                        conflict -> "多帧文字或位置不一致，请重新选择"
                        loadingMatch -> "加载时已存在，请核对其他标志"
                        presentEarly.isNotEmpty() -> "$basis · 较早画面也有此标志"
                        sameText && repeated -> "$basis · 文字和图片均已跨帧核对"
                        sameText -> "$basis · 多帧文字和位置一致"
                        repeated -> "$basis · 多帧出现"
                        else -> "$basis · 缺少另一帧佐证"
                    }
                    results += OutcomeCandidate(text, bounds, reason, automatic, masked ?: Enhancement(),
                        corroborated = sameText && repeated, textOnly = sameText && !repeated, seenEarly = presentEarly.isNotEmpty())
                } finally {
                    if (crop !== destination) crop.recycle()
                }
            }
            val candidates = found.filter { label ->
                val key = normalized(label.text)
                val good = usefulLabel(label.text) || (key.any { it.isDigit() } &&
                    usefulLabel(key.filter(Char::isLetter)) && key.length <= 28 && '|' !in key &&
                    !key.startsWith("uid") && !Safety.blocked(key) && !Safety.approval(key))
                val prior = words.any { key in it }
                if (good && prior) existed = true
                label.score >= .80f && good && !prior
            }.sortedWith(compareBy(
                { !localStatus(step, old, it, destination) },
                { !pageName.containsMatchIn(normalized(it.text)) }, { it.box.top }))
            for (label in candidates.take(8)) {
                val header = label.box.centerY() < destination.height / 4
                val touched = tap != null && padded(label.box, destination, 16).contains(tap.x, tap.y)
                val status = localStatus(step, old, label, destination)
                val known = pageName.containsMatchIn(normalized(label.text)) || status
                val basis = when {
                    status -> "按钮状态已改变"
                    known -> "目标页文字"
                    touched -> "下一步操作位置"
                    header -> "新出现的标题"
                    else -> "新出现的文字"
                }
                val canAuto = label.score >= .85f && usefulLabel(label.text) && (known || touched || (header && tap != null))
                consider(label.text, padded(label.box, destination, 3), basis, canAuto)
            }
            // An OCR miss on a confirmation must not turn that button into an automatic icon marker.
            if (tap != null && (tap.delayMs >= 600 || step.frames.isNotEmpty()) &&
                tap.text.split('|').none(Safety::approval) && !Safety.approval(tap.name) &&
                corroboration.none { Safety.approval(it.text) }) {
                val icon = padded(Rect(tap.x - 44, tap.y - 28, tap.x + 44, tap.y + 28), destination, 0)
                if (!icon.isEmpty && !icon.contains(step.x, step.y) && found.none { Rect.intersects(it.box, icon) })
                    consider("", icon, "下一步图标", canAuto = true)
            }
            val ranked = results.sortedWith(compareByDescending<OutcomeCandidate> { it.automatic }
                .thenBy { it.seenEarly }.thenByDescending { it.corroborated })
            val reason = when {
                ranked.any { it.automatic } -> "已排除操作前出现的标志，优先推荐页面标题和状态变化"
                ranked.isNotEmpty() -> "以下候选需要核实，请点选或换一帧"
                existed -> "操作前已有相同内容，请换一帧或框选新出现的图标"
                found.isEmpty() -> "未读到文字，可换一帧、框选图标或从游戏补拍"
                else -> "没有找到稳定的新标志，可换一帧、重新框选或补拍"
            }
            OutcomeReview(file, reason, ranked,
                if (hintRegions && ranked.none { it.automatic }) changes(false) else emptyList())
        } finally {
            early.forEach { it.first.recycle() }
            if (witness !== liveWitness) witness?.recycle()
            if (live == null) destination.recycle()
        }
    }

    private fun localStatus(step:Step, old:List<Label>, label:Label, destination:Bitmap):Boolean {
        if (label.score < .9f || !padded(label.box,destination,20).contains(step.x,step.y)) return false
        val button = old.singleOrNull { it.score >= .85f &&
            padded(it.box,destination,16).contains(step.x,step.y) } ?: return false
        return recordedStatus(button.text,label.text)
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
        private val timedAfter = Regex("""after-[0-9]+-[0-9]+\.jpg""")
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
