package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.*
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.LineCache
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.*

/** A local, read-only test of recorded evidence, independent of the player and device. */
internal class OfflineReview(
    private val script: Script,
    private val store: Store,
    vision: Vision,
) {
    private val matcher = FrameMatcher(script, store, vision, LineCache())
    private val extractor = OutcomeExtractor(script, store, vision)

    suspend fun run(report: suspend (ReviewItem) -> Unit): RecordingPlan = withContext(Dispatchers.Default) {
        fun exists(name: String) = runCatching { store.file(script, name).length() > 0L }.getOrDefault(false)
        val audit = script.audit(::exists)
        val original = script.recordingPlan(store.raw(script), ::exists)
        val proposals = original.proposals.associateBy { it.index }
        val rows = mutableListOf<ReviewItem>()
        val blocked = audit.issues.any { it.blocking }
        for ((index, step) in script.steps.withIndex()) {
            ensureActive()
            val issues = audit.issues.filter { it.index == index }
            val row = inspect(script, index, proposals[index], !blocked && step.enabled && !step.manual)
            val checked = if (issues.isEmpty() || !step.enabled) row else row.copy(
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

    private suspend fun inspect(
        group: Script, i: Int, proposal: RecordingProposal? = null, suggest: Boolean = false,
    ): ReviewItem {
        currentCoroutineContext().ensureActive()
        val step = group.steps[i]
        if (!step.enabled) return ReviewItem(i, ReviewStatus.SKIPPED, "已停用")
        if (step.kind == Kind.STOP) return ReviewItem(i, ReviewStatus.SKIPPED, "停止指令，无需识别")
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
                else -> validate(group, i, before, after, proposal, suggest)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReviewItem(i, ReviewStatus.PROBLEM, e.message ?: "图片检查失败")
        }.copy(before = before, after = after)
        if (step.kind != Kind.LOOP && step.kind != Kind.IF) return own
        val children = mutableListOf<ReviewItem>()
        for (items in listOf(step.yes, step.no)) {
            val nested = group.copy(steps = items)
            for (j in items.indices) children += inspect(nested, j)
        }
        val flagged = children.filter { it.status >= ReviewStatus.INCOMPLETE }
        val summary = if (flagged.isEmpty()) "子步骤检查完毕" else
            "${flagged.size} 个子步骤待核对 · ${flagged.first().detail}"
        return own.copy(detail = own.detail + "\n" + summary, status = maxOf(own.status,
            children.maxOfOrNull { it.status } ?: ReviewStatus.SKIPPED))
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
            ReviewItem(i, ReviewStatus.MATCHED, "$target · 完成标志已匹配", proposal = recommendation)
        }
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
