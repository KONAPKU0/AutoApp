package com.konpaku.autoapp.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import com.konpaku.autoapp.recorder.OutcomeExtractor
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt

/** A preview has no executable commands. Rebuild it from the same incident at confirmation. */
internal data class CheckedFix(
    val title: String, val diff: String, val checks: String, val proposed: Step,
    val frameDigest: List<Byte>, val retarget: Boolean = false,
)

internal class DiagnosticReplay(
    private val script: Script, private val record: TaskRecord, private val store: Store,
    private val vision: Vision, private val frame: Bitmap, private val labels: List<Label>,
    private val source: Bitmap?, private val prior: List<Label>,
) {
    private val index = record.step - 1
    private val step = script.steps[index]
    private val marker = step.takeIf { it.verifyResult }?.resultMarker(script.steps.getOrNull(index+1))
    private val matcher = FrameMatcher(script,store,vision)

    private fun Bitmap.valid() = width == script.game.width && height == script.game.height

    private fun resolve(image: Bitmap, words: List<Label>, result: Outcome? = null, before: Boolean = false): MatchProof {
        if (!image.valid()) return MatchProof(error = true)
        val hit = try {
            if (result == null) matcher.find(step,image,words)?.positive == true
            else matcher.arrived(result,image,words,beforeTap = before)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return MatchProof(count = matcher.matchCount, error = true) }
        val key = result?.text ?: step.text.takeIf { step.kind == Kind.WAIT_TEXT || step.kind == Kind.TAP_TEXT }.orEmpty()
        val region = if (result == null) step.region else result.region
        val filtered = if (result == null) step.enhance.filtersActive else result.enhance.filtersActive
        // A weak OCR reading is evidence only. It does not grant a tap or confirm success.
        val item = matcher.evidence ?: matcher.testedImage ?: if (key.isBlank() || filtered) null else
            words.filter { word ->
                matchesButton(word.text,key,result == null && step.kind == Kind.TAP_TEXT && step.fuzzy) &&
                    (region == null || (word.box.centerX() in region.left until region.right &&
                        word.box.centerY() in region.top until region.bottom))
            }.maxByOrNull { it.score }
        val visual = item != null && item.text.isBlank()
        val min = when {
            !visual -> if (result != null) .76f else .70f
            result != null && (result.alternate != null || result.variants.isNotEmpty()) -> null
            result == null && (step.alternate != null || step.variants.isNotEmpty()) -> null
            else -> result?.threshold ?: step.threshold
        }
        return MatchProof(item?.score?.takeIf { it.isFinite() },min,visual,matcher.matchCount,
            matcher.vetoed,item?.secondScore?.takeIf { it in 0f..1f },hit)
    }

    fun analyze(report: Diagnosis): LocalDiagnosis {
        val history = Stability(store,script,0L).track(step).samples
        val target = if (step.kind in setOf(Kind.TAP_IMAGE,Kind.TAP_TEXT,Kind.WAIT_IMAGE,Kind.WAIT_TEXT))
            resolve(frame,labels) else MatchProof()
        val result = marker?.let { resolve(frame,labels,it,!report.pending) } ?: MatchProof()
        val original = if (marker != null && source != null) resolve(source,prior,marker,true) else null
        return LocalDiagnosis(report,target,result,original,history,
            record.reason.startsWith(step.name + " · 点击前已存在结果标志"))
    }

    private fun validSource(before: Bitmap): Boolean {
        if (!before.valid() || prior.any { Safety.approval(it.text) || isLoadingLabel(it.text) }) return false
        val proof = resolve(before,prior)
        return proof.matched && !proof.contested && !proof.error
    }

    fun preview(local: LocalDiagnosis, repair: Repair?, digest: List<Byte>): CheckedFix? {
        val before = source ?: return null
        if (!local.permitsEdit(record) || digest.size != 32 || !frame.valid() || !validSource(before) ||
            step.otherwiseText.isNotBlank() || step.otherwiseImage.isNotBlank() ||
            step.variants.isNotEmpty() || step.alternate != null) return null
        val checked = when (local.pattern) {
            FailurePattern.COLLISION -> checkpoint(before,digest)
            FailurePattern.LOADING, FailurePattern.SLOW -> {
                val new = local.report.applyConfirmedTimeout(script,index).steps[index]
                CheckedFix("延长等待", "等待上限 ${step.timeoutMs} ms → ${new.timeoutMs} ms",
                    "原目标在录制图中唯一命中。只调整等待上限，不增加重试次数。实际加载时长仍需运行验证。",
                    new,digest)
            }
            FailurePattern.MOVED, FailurePattern.MISSING, FailurePattern.NEAR, FailurePattern.REPEATED ->
                if (local.target.matched || local.report.loading || local.report.changedPage) null
                else historyMask(digest) ?: repair?.let { retarget(it,digest) }
            else -> null
        } ?: return null
        checkScript(script.replacing(index,checked.proposed),1,null)
        return checked
    }

    private fun checkpoint(before: Bitmap,digest: List<Byte>): CheckedFix? {
        val current = step.outcome ?: return null
        if (!step.navigationTarget() || current.imageGroup != null || current.alternate != null ||
            current.variants.isNotEmpty() || current.enhance.imageActive || current.enhance.filtersActive) return null
        val review = OutcomeExtractor(script,store,vision,autoMask=false).review(index)
        val candidate = review.candidates.firstOrNull { it.automatic && (it.corroborated || it.textOnly) &&
            it.text.isNotBlank() && !Safety.approval(it.text) && !Safety.blocked(it.text) &&
            !Suggestions.privateScreen(listOf(it.text)) && !isLoadingLabel(it.text) &&
            it.text.none(Char::isDigit) && '|' !in it.text } ?: return null
        val next = Outcome(text=candidate.text, region=candidate.box.padded(script.game))
        if (matcher.arrived(next,before,prior,true) || matcher.arrived(next,frame,labels,true)) return null
        val after = BitmapFactory.decodeFile(store.file(script,review.file).path) ?: return null
        try {
            if (!after.valid()) return null
            val found = matcher.read(after)
            if (found.any { isLoadingLabel(it.text) || Safety.approval(it.text) } ||
                Suggestions.privateScreen(found.map { it.text }) || !matcher.arrived(next,after,found) ||
                matcher.matchCount != 1 || (matcher.evidence?.score ?: 0f) < .86f) return null
        } finally { after.recycle() }
        val old = listOfNotNull(current.text.takeIf { it.isNotBlank() },
            "图片".takeIf { current.image.isNotBlank() }).joinToString(" 或 ")
        return CheckedFix("更换完成检查","结果「$old」→ 文字「${candidate.text}」\n" +
            "范围 ${current.region.summary()} → ${next.region.summary()}\n本步自动重试关闭",
            "目标页多帧文字位置一致，录制前画面和异常现场均未命中新标志。请确认它确实代表完成。",
            step.copy(outcome=next,allowRetry=false),digest)
    }

    private fun historyMask(digest: List<Byte>): CheckedFix? {
        if (!step.canCollectIcon() || !safeIconPage(labels,step.x,step.y)) return null
        val settings = checkIconHistory(script,step,store,vision)?.suggestion ?: return null
        val next = step.copy(enhance=settings, allowRetry=false)
        val hit = matcher.find(next,frame,labels) ?: return null
        val score = matcher.evidence ?: return null
        if (!hit.positive || hit.approval || matcher.vetoed || !score.score.isFinite() ||
            score.score < maxOf(.92f,step.threshold) || score.secondScore >= score.score - .055f ||
            abs(hit.x-step.x)>6 || abs(hit.y-step.y)>6 ||
            !IconCalibration(script,step,store,vision).confirms(frame,hit,settings)) return null
        return CheckedFix("套用历史蒙版","蒙版遮挡 ${MaskGrid.decode(step.enhance.mask).percent}% → " +
            "${MaskGrid.decode(settings.mask).percent}% · 阈值和触点不变\n本步自动重试关闭",
            "录制图和两次成功记录通过，现场分数 ${(score.score*100).roundToInt()}%，已核对图标主体和页面。",next,digest)
    }

    private fun retarget(repair: Repair, digest: List<Byte>): CheckedFix? {
        if (step.imageGroup != null || step.enhance.mask.isNotEmpty() || step.enhance.autoMaskDisabled ||
            step.enhance.filtersActive || step.enhance.imageActive || repair.fingerprint.toList() != digest) return null
        val proposed = step.retargeted(script.game,repair,"repair-preview")
        val draft = FrameMatcher(script,store,vision,drafts=mapOf(proposed.image to repair.bytes))
        val hit = draft.find(proposed,frame,labels) ?: return null
        val match = draft.evidence ?: return null
        val b = repair.anchor.box
        if (draft.vetoed || !hit.positive || hit.approval || !match.score.isFinite() ||
            draft.matchCount > 1 || match.secondScore >= match.score - .055f ||
            !match.box.contains(hit.x,hit.y) || abs(match.box.left-b.left)>2 || abs(match.box.top-b.top)>2 ||
            (proposed.kind.isTap() && (hit.x != proposed.x || hit.y != proposed.y))) return null
        val oldType = when {
            step.kind == Kind.TAP_IMAGE || step.kind == Kind.WAIT_IMAGE -> "原图标"
            step.image.isNotBlank() -> "文字「${step.text}」和备用图片"
            else -> "文字「${step.text}」"
        }
        val type = if (proposed.image.isBlank()) "文字「${proposed.text}」" else "现场图标"
        val move = if (step.kind.isTap()) "\n触点 (${step.x},${step.y}) → (${hit.x},${hit.y})，自动重试关闭" else ""
        val threshold = if (proposed.image.isBlank()) "" else "\n图片阈值 ${step.threshold} → ${proposed.threshold}"
        return CheckedFix("更新目标位置","$oldType → $type\n范围 ${step.region.summary()} → ${proposed.region.summary()}$move$threshold",
            "旧规则通过录制图核验，新规则在现场唯一命中。将用现场替换操作前画面，请确认入口身份。",proposed,digest,true)
    }
}

private fun Region?.summary() = if (this == null) "全屏" else "($left,$top)–($right,$bottom)"
private fun Script.replacing(index: Int, step: Step) = copy(steps=steps.toMutableList().apply { this[index]=step })

/** No device calls. Only the rebuilt local proposal may be saved, never the supplied draft. */
internal fun Store.confirmDiagnosticFix(script: Script, record: TaskRecord, vision: Vision, expected: CheckedFix): Script {
    val check = FailureInspector(this,vision).inspect(script,record)
    try {
        val fresh = check.fix
        require(fresh != null && fresh == expected) { "现场或核验结果已变，请重新诊断" }
        return synchronized(this) {
            val filename = Reports.image(this,script,record)
            require(filename.isNotBlank() && file(script,filename).readBytes().fingerprint().toList() == fresh.frameDigest &&
                scripts().singleOrNull { it.id == script.id } == script &&
                file(script,"script.json").lastModified() <= record.startedAt) { "脚本或现场已更改，请重新诊断" }
            if (fresh.retarget) confirmRepair(script,record,check.diagnosis,requireNotNull(check.repair))
            else script.replacing(record.step-1,fresh.proposed).also { checkScript(it,1,null); save(it) }
        }
    } finally {
        check.recorded?.recycle()
        check.failure?.recycle()
    }
}
