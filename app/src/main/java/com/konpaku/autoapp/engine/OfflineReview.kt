package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.*
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.LineCache
import com.konpaku.autoapp.vision.Vision
import java.security.MessageDigest
import kotlinx.coroutines.*

/** A local, read-only test of recorded evidence, independent of the player and device. */
internal class OfflineReview(
    private val script: Script,
    private val store: Store,
    private val vision: Vision,
    private val cache: Cache? = null,
    private val masks: Boolean = true,
) {
    private val matcher = FrameMatcher(script, store, vision, LineCache(), scripted = true)
    private val extractor = OutcomeExtractor(script, store, vision)

    /** Owned by one review screen. Keep raw inspection results only, never bitmaps or an applicable plan. */
    class Cache {
        private data class Inputs(
            val id: String, val game: Game, val previous: Step?, val step: Step, val next: Step?,
            val proposal: RecordingProposal?, val suggest: Boolean, val assets: Map<String, List<Byte>>,
        )
        private val rows = mutableMapOf<Int, Pair<Inputs, ReviewItem>>()
        private var generation = 0L

        internal inner class Pass(private val script: Script, private val store: Store) {
            private val token = synchronized(this@Cache) { ++generation }
            private val hashes = mutableMapOf<String, List<Byte>>()
            private val buffer = ByteArray(32 * 1024)

            // A saved edit can replace a template under exactly the same filename. Hash once per pass.
            private fun fingerprint(name: String) = hashes.getOrPut(name) {
                runCatching {
                    val digest = MessageDigest.getInstance("SHA-256")
                    store.file(script, name).inputStream().use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                        }
                    }
                    digest.digest().toList()
                }.getOrDefault(emptyList())
            }

            suspend fun check(
                index: Int, proposal: RecordingProposal?, suggest: Boolean, inspect: suspend () -> ReviewItem,
            ): ReviewItem {
                // A wait can borrow the previous result. A tap can borrow the next frame or wait marker.
                val previous = script.steps.getOrNull(index - 1)
                val step = script.steps[index]
                val next = script.steps.getOrNull(index + 1)
                val assets = mutableMapOf<String, List<Byte>>()
                fun collect(item: Step) {
                    val result = item.outcome
                    val names = listOfNotNull(item.before, item.after, item.image, item.otherwiseImage,
                        item.alternate?.image, result?.image, result?.alternate?.image) + item.frames +
                        (item.variants + result?.variants.orEmpty()).map { it.image } +
                        item.imageGroup?.assets.orEmpty() + result?.imageGroup?.assets.orEmpty() +
                        item.reviewHint?.choices.orEmpty().map { it.image }
                    for (name in names) if (name.isNotBlank()) assets[name] = fingerprint(name)
                    item.yes.forEach(::collect)
                    item.no.forEach(::collect)
                }
                listOfNotNull(previous, step, next).forEach(::collect)
                if (assets.values.any { it.isEmpty() }) return inspect()
                val inputs = Inputs(script.id, script.game, previous, step, next, proposal, suggest, assets)
                synchronized(this@Cache) { rows[index] }?.let { if (it.first == inputs) return it.second }
                val row = inspect()
                currentCoroutineContext().ensureActive()
                synchronized(this@Cache) {
                    if (token == generation) rows[index] = inputs to row
                }
                return row
            }
        }
    }

    suspend fun run(report: suspend (ReviewItem) -> Unit): RecordingPlan = withContext(Dispatchers.Default) {
        fun exists(name: String) = runCatching { store.file(script, name).length() > 0L }.getOrDefault(false)
        val pass = cache?.Pass(script, store)
        val audit = script.audit(::exists)
        val original = script.recordingPlan(store.raw(script), ::exists)
        val proposals = original.proposals.associateBy { it.index }
        val rows = mutableListOf<ReviewItem>()
        val blocked = audit.issues.any { it.blocking }
        for ((index, step) in script.steps.withIndex()) {
            ensureActive()
            val issues = audit.issues.filter { it.index == index }
            val suggest = !blocked && step.enabled && !step.manual && step.reviewHint == null
            val proposal = proposals[index]?.takeIf { suggest }
            suspend fun scan() = inspect(script, index, proposal, suggest)
            val row = pass?.check(index, proposal, suggest, ::scan) ?: scan()
            val checked = if (issues.isEmpty() || !step.enabled) row else row.copy(
                configuration = issues,
                detail = (listOf(row.detail) + issues.map { it.reason }).distinct().joinToString("\n"),
                status = if (issues.any { it.blocking }) ReviewStatus.PROBLEM else maxOf(ReviewStatus.INCOMPLETE, row.status),
                proposal = row.proposal.takeUnless { blocked || row.status == ReviewStatus.MATCHED }
            )
            ensureActive()
            rows += checked
            report(checked)
        }
        ensureActive()
        script.reviewPlan(rows, original)
    }

    /** Test only the selected positions, preserving their real siblings and recorded evidence.
     * Never infer or apply a new rule during an explicit test of the current rules. */
    suspend fun testSelection(indices: Set<Int>, report: suspend (ReviewItem) -> Unit) = withContext(Dispatchers.Default) {
        require(indices.isNotEmpty() && indices.all { it in script.steps.indices }) { "请重新选择要试识别的步骤" }
        for (i in indices.sorted()) {
            ensureActive()
            val row = inspect(script, i)
            ensureActive()
            report(row)
        }
    }

    private suspend fun inspect(
        group: Script, i: Int, proposal: RecordingProposal? = null, suggest: Boolean = false,
    ): ReviewItem {
        currentCoroutineContext().ensureActive()
        val step = group.steps[i]
        if (!step.enabled) return ReviewItem(i, ReviewStatus.SKIPPED, "已停用")
        if (step.kind == Kind.STOP) return ReviewItem(i, ReviewStatus.SKIPPED, "停止指令，无需识别")
        if (step.pageRoutes.isNotEmpty()) {
            // Different pages are mutually exclusive. Never borrow an adjacent action’s frame.
            val children = step.no.mapIndexed { slot, action ->
                val item = inspect(group.copy(steps = listOf(action)), 0)
                ChildReview(false, item.copy(index = slot))
            }
            return ReviewItem(i, children.maxOfOrNull { it.item.status } ?: ReviewStatus.SKIPPED,
                "仅复核各页已绑定的操作，页面分流须在运行时确认", children = children,
                observed = ReviewStatus.SKIPPED)
        }
        val waiting = step.kind == Kind.WAIT_TEXT || step.kind == Kind.WAIT_IMAGE
        val previous = group.steps.getOrNull(i - 1)
        val before = step.before.ifBlank {
            previous?.takeIf { waiting && it.enabled && !it.breakAfter && it.kind.isTap() }?.after.orEmpty()
        }
        val after = resultFrames(group, i).firstOrNull()?.first.orEmpty()
        val own = try {
            when {
                step.kind == Kind.LOOP -> ReviewItem(i, ReviewStatus.SKIPPED, "按一轮检查")
                before.isEmpty() -> ReviewItem(i, ReviewStatus.INCOMPLETE, "缺少用于核对目标的画面")
                else -> {
                    val row = validate(group, i, before, after, proposal, suggest)
                    if (row.status == ReviewStatus.MATCHED && step.kind in setOf(Kind.TAP_IMAGE, Kind.TAP_TEXT,
                            Kind.WAIT_IMAGE, Kind.WAIT_TEXT))
                        repeatCheck(group, i, before, row, suggest && masks)
                    else row
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReviewItem(i, ReviewStatus.PROBLEM, e.message ?: "图片检查失败")
        }.copy(before = before, after = after)
        if (step.kind != Kind.LOOP && step.kind != Kind.IF) return own
        val children = mutableListOf<ChildReview>()
        for (positive in listOf(true, false)) {
            val items = if (positive) step.yes else step.no
            val nested = group.copy(steps = items)
            for (j in items.indices) children += ChildReview(positive, inspect(nested, j))
        }
        val flagged = children.filter { it.item.needsReview }
        val summary = if (flagged.isEmpty()) "子步骤检查完毕" else
            "${flagged.size} 个子步骤待核对，展开可逐项编辑"
        return own.copy(detail = own.detail + "\n" + summary, children = children, status = maxOf(own.status,
            children.maxOfOrNull { it.item.status } ?: ReviewStatus.SKIPPED))
    }

    private suspend fun validate(
        group: Script, i: Int, before: String, after: String, proposal: RecordingProposal?, suggest: Boolean,
    ): ReviewItem {
        val step = group.steps[i]
        val marker = step.resultMarker(group.steps.getOrNull(i + 1))
        val canSuggest = suggest && step.kind.isTap() && step.verifyResult && !step.breakAfter &&
            step.kind != Kind.TAP && step.otherwiseText.isEmpty() && step.otherwiseImage.isEmpty() &&
            !Safety.approval(step.name) && !Safety.approval(step.text)
        var addition: RecordingProposal? = null
        var recommendation = proposal?.takeIf { canSuggest && it.kind in setOf(RecordingChange.WAIT, RecordingChange.FINISH) }
        var notice: NoticeSample? = null
        val target = frame(before) { image, labels ->
            val hit = matcher.find(step, image, labels)
                ?: return ReviewItem(i, ReviewStatus.PROBLEM, "录制画面未命中目标，请核对文字或模板")
            val evidence = matcher.evidence
            val title = when {
                step.kind == Kind.IF -> if (hit.positive) "命中条件一" else "命中条件二"
                !hit.positive -> return ReviewItem(i, ReviewStatus.INCOMPLETE, "仅命中跳过条件，原点击未验证")
                evidence == null -> "录制位置一致"
                evidence.text.isBlank() -> "图片命中 · ${(evidence.score * 100).toInt()}%"
                else -> "文字命中「${evidence.text}」"
            }
            if (!step.kind.isTap()) return ReviewItem(i, ReviewStatus.MATCHED, title)
            if (!step.verifyResult) return ReviewItem(i, ReviewStatus.INCOMPLETE, "$title · 已关闭完成检查")
            if (after.isBlank()) return ReviewItem(i, ReviewStatus.INCOMPLETE, "$title · 缺少结果截图，请补拍")
            if (marker == null && canSuggest && !hit.approval) addition = missingResult(i, after)
            val result = marker ?: addition?.replacement?.single()?.outcome
                ?: return ReviewItem(i, ReviewStatus.INCOMPLETE, "$title · 请选择完成条件")
            if (matcher.arrived(result, image, labels, beforeTap = true))
                return ReviewItem(i, ReviewStatus.PROBLEM, "$title · 操作前已出现结果，请换一个完成标志")
            if (recommendation?.kind == RecordingChange.WAIT &&
                !verifies(recommendation?.replacement?.first(), image, labels)) recommendation = null
            if (group === script && canSuggest && marker != null && !hit.approval && i > 0 &&
                !step.manual && noticeHeading(labels,script.game) != null)
                notice = NoticeLearning(script,store,vision).suggest(i,image,labels)
            title
        }
        return frame(after) { image, labels ->
            val result = marker ?: requireNotNull(addition?.replacement?.single()?.outcome)
            if (!matcher.arrived(result, image, labels)) {
                return@frame if (marker == null) ReviewItem(i, ReviewStatus.INCOMPLETE, "$target · 请选择完成条件")
                else ReviewItem(i, ReviewStatus.PROBLEM, "$target · 完成检查未命中，请换帧或调整规则")
            }
            if (marker == null) return@frame ReviewItem(i, ReviewStatus.INCOMPLETE,
                "$target · 发现操作后新增的文字「${result.text}」", proposal = addition)
            if (recommendation?.kind == RecordingChange.FINISH &&
                !verifies(recommendation?.replacement?.last(), image, labels)) recommendation = null
            ReviewItem(i, ReviewStatus.MATCHED, "$target · 完成标志已匹配",
                proposal = recommendation.takeIf { notice == null }, notice = notice)
        }
    }

    private suspend fun repeatCheck(
        group: Script, index: Int, before: String, row: ReviewItem, suggest: Boolean,
    ): ReviewItem {
        val step = group.steps[index]
        val previous = group.steps.getOrNull(index - 1)
        val linked = previous != null && previous.enabled && previous.kind.isTap() && !previous.breakAfter &&
            (OutcomeExtractor.follows(previous, step) || (!step.kind.isTap() && step.before.isEmpty()))
        val samples = sequence {
            yieldAll(store.reviewSamples.forStep(group, step))
            val files = store.iconSamples(group, step).toMutableList()
            if (linked) resultFrames(group, index - 1).map { it.first }.filter { it != before }
                .forEach { files += store.file(group, it) }
            for (file in files.distinct().take(5)) if (file.length() in 1..8_388_608)
                yield(runCatching { file.readBytes() }.getOrNull() ?: continue)
        }
        val box = step.templateBox ?: Region(step.x - 32,step.y - 32,step.x + 32,step.y + 32)
        val calibration = if (suggest && step.canCalibrateIcon()) IconCalibration(group,step,store,vision) else null
        var tested = 0
        var passed = 0
        var shifted = false
        var improvement: Step? = null
        val seen = mutableSetOf<Int>()
        val source = BitmapFactory.decodeFile(store.file(group, before).path) ?: return row
        try {
            for (bytes in samples) {
                currentCoroutineContext().ensureActive()
                if (!seen.add(bytes.contentHashCode())) continue
                val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                try {
                    if (image.sameAs(source) || !sameIconPage(source, image, box)) continue
                    val labels = matcher.read(image)
                    if (labels.any { isLoadingLabel(it.text) || Safety.approval(it.text) }) continue
                    val match = matcher.find(step, image, labels)
                    tested++
                    if (match?.positive == true) {
                        if (step.kind.isTap() && (kotlin.math.abs(match.x - step.x) > 24 ||
                                kotlin.math.abs(match.y - step.y) > 24)) shifted = true
                        else passed++
                    }
                    if (calibration != null && tested <= 2) {
                        val proposed = calibration.propose(image, bytes, labels)
                        if (proposed != null && matcher.find(proposed, image, labels)?.positive == true)
                            improvement = step.copy(enhance = proposed.enhance)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: ManualScreen) { continue }
                finally { image.recycle() }
                if (tested == 2) break
            }
        } finally { source.recycle() }
        val evidence = RepeatEvidence(tested, passed, shifted)
        val change = improvement?.takeIf { !shifted && passed < tested && it.enhance != step.enhance }?.let {
            RecordingProposal(index, RecordingChange.MASK, "优化动态背景蒙版",
                "原规则通过 $passed/$tested，蒙版通过 $tested/$tested。保留原触点、阈值与完成条件。", listOf(it))
        }
        return row.copy(repeat = evidence, proposal = change ?: row.proposal.takeUnless { shifted || passed < tested })
    }

    private fun missingResult(index: Int, after: String): RecordingProposal? {
        // review() is read-only. Only propose a localized text marker, never create assets on a scan.
        val review = extractor.review(index)
        if (review.file != after) return null
        val candidate = review.candidates.firstOrNull { it.automatic && it.text.isNotBlank() } ?: return null
        val marker = Outcome(text = candidate.text, region = candidate.box.padded(script.game))
        return RecordingProposal(index, RecordingChange.FINISH, "补充完成条件「${candidate.text}」",
            candidate.reason, listOf(script.steps[index].copy(outcome = marker)))
    }

    private fun verifies(wait: Step?, bitmap: Bitmap, lines: List<Label>): Boolean {
        if (wait == null || wait.kind !in setOf(Kind.WAIT_IMAGE, Kind.WAIT_TEXT)) return false
        return try {
            matcher.find(wait, bitmap, lines)?.positive == true
        } catch (e: IllegalStateException) {
            false
        }
    }

    private suspend inline fun <T> frame(file: String, inspect: (Bitmap, List<Label>) -> T): T {
        currentCoroutineContext().ensureActive()
        val image = BitmapFactory.decodeFile(store.file(script, file).path) ?: error("缺少可用截图，请补拍")
        try {
            val lines = matcher.read(image)
            currentCoroutineContext().ensureActive()
            check(lines.none { isLoadingLabel(it.text) }) { "这帧仍在加载，请换帧或补拍" }
            return inspect(image, lines)
        } finally {
            image.recycle()
        }
    }
}
