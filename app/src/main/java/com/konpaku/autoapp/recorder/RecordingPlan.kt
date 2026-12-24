package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import kotlin.math.abs

/** Index-based transformations are only valid for the exact revision the user reviewed. */
internal enum class RecordingChange { BRANCH, WAIT, FINISH, LOOP, MASK }
internal data class RecordingProposal(
    val index: Int, val kind: RecordingChange, val title: String, val detail: String,
    val replacement: List<Step>, val length: Int = 1
)

internal class RecordingPlan(
    private val source: Script, val proposals: List<RecordingProposal>,
    val findings: List<String>, val finish: String, val series: List<RecordedSeries> = emptyList()
) {
    fun applyTo(current: Script, selection: Set<Int>): Script {
        require(source == current) { "脚本已修改，请重新查看建议" }
        require(selection.isNotEmpty() && selection.all { it in proposals.indices })
        val result = mutableListOf<Step>()
        val origins = mutableListOf<Int?>()
        var cursor = 0
        for ((i, change) in proposals.withIndex()) {
            if (i !in selection) continue
            require(cursor <= change.index)
            result += current.steps.subList(cursor,change.index)
            origins.addAll(cursor until change.index)
            result += change.replacement
            val originalPosition = when (change.kind) {
                RecordingChange.WAIT -> change.replacement.lastIndex
                RecordingChange.FINISH, RecordingChange.MASK -> 0
                RecordingChange.BRANCH, RecordingChange.LOOP -> -1
            }
            change.replacement.indices.forEach { pos -> origins.add(if (pos == originalPosition) change.index else null) }
            cursor = change.index + change.length
        }
        result += current.steps.drop(cursor)
        origins.addAll(cursor until current.steps.size)
        return current.copy(steps = current.steps.protectTimeoutTargets(result, origins))
            .also { checkScript(it,1,null) }
    }
}

private fun words(text:String) = text.split(' ').map(::normalized).toSet()
private val statusPairs = listOf(
    words("领取 一键领取 领取全部 全部领取 领取奖励") to words("已领取 已全部领取 已领完"),
    words("領取 一鍵領取 領取全部 全部領取 領取獎勵") to words("已領取 已全部領取 已領完"),
    words("受取 受け取る 一括受取 一括受け取り") to words("受取済 受取済み 受け取り済み 受取完了 すべて受取済み 全て受取済み"),
    words("claim claimall claimrewards collect collectall") to words("claimed collected allclaimed alreadyclaimed"),
    words("签到 立即签到") to words("已签到 今日已签到"),
    words("簽到 立即簽到") to words("已簽到 今日已簽到")
)
internal fun recordedStatus(button:String, result:String) =
    statusCompatible(button,result) && statusPairs.any { normalized(button) in it.first && normalized(result) in it.second }

private fun isClaim(label:String) = statusPairs.any { normalized(label) in it.first }
private fun safeWord(label:String) = label.isNotBlank() && '|' !in label &&
    !Safety.blocked(label) && !Safety.approval(label) && !isLoadingLabel(label) &&
    !Safety.screenWarning(listOf(label))

private fun Step.canChange() = enabled && !manual && reviewHint == null &&
    onTimeout == TimeoutAction.INHERIT && kind in setOf(Kind.TAP_TEXT,Kind.TAP_IMAGE) &&
    before.isNotBlank() && !breakAfter && verifyResult && otherwiseImage.isBlank() && otherwiseText.isBlank() &&
    !Safety.blocked(name) && !Safety.approval(name) && (text.isBlank() || safeWord(text))

private fun Step.destination(): Outcome? = outcome?.takeIf {
    it.image.isNotBlank() && it.threshold >= .9f && it.region != null &&
        it.alternate == null && it.variants.isEmpty() && (it.text.isBlank() || safeWord(it.text))
}

/** Both states must be recorded, localized and mutually exclusive at playback. Never infer a
 * completed state from the disappearance of a button, a loading frame or a generic success popup. */
private fun Step.claimGuard(index: Int): RecordingProposal? {
    val marker = destination() ?: return null
    // IF has a single preprocessing profile. Its negative OCR branch reads the original frame.
    if (marker.enhance.filtersActive) return null
    val roi = marker.region ?: return null
    val area = region ?: return null
    if (!recordedStatus(text,marker.text) || after.isBlank() || after==before ||
        !validPair(text,marker.text) || !canChange()) return null
    // The recorded source touch and the new status must belong to the same local button area.
    if (x !in roi.left until roi.right || y !in roi.top until roi.bottom ||
        x !in area.left until area.right || y !in area.top until area.bottom) return null
    val wait = Step("复核「${marker.text}」",Kind.WAIT_TEXT, text=marker.text, region=roi,
        delayMs=350, timeoutMs=timeoutMs, stableObservation=true, enhance=marker.enhance)
    val gate = Step("判断「$text」或「${marker.text}」",Kind.IF,text=text,otherwiseText=marker.text,
        region=roi, delayMs=delayMs, timeoutMs=timeoutMs, before=before, after=after,
        yes=listOf(copy(delayMs=0,allowRetry=false)), no=listOf(wait),stableObservation=true,enhance=enhance)
    return RecordingProposal(index,RecordingChange.BRANCH,"已完成时跳过",
        "连续两次看到「$text」才执行原操作。看到「${marker.text}」只复核，不点击。两个状态都不匹配时等待，同时出现时暂停。",
        listOf(gate))
}

private fun Step.navigationKey(): Pair<String,String>? {
    if (!canChange() || kind!=Kind.TAP_TEXT || !navigationTarget()) return null
    val marker = destination() ?: return null
    if (!safeWord(marker.text) || normalized(marker.text)==normalized(text)) return null
    return normalized(text) to normalized(marker.text)
}

/** Approximate matches may suggest a reusable section but never authorize merging different
 * gestures, assets, timers, or outcomes. An executable loop is a lossless compression only. */
private fun repeats(steps:List<Step>, notes:MutableList<String>):List<RecordingProposal> {
    val keys = steps.map { it.navigationKey() }
    val changes = mutableListOf<RecordingProposal>()
    var i=0
    while (i<steps.size) {
        if (keys[i]==null) { i++; continue }
        val width = (2..minOf(6,(steps.size-i)/2)).firstOrNull { n ->
            (0 until n).all { keys[i+it]!=null && keys[i+it]==keys[i+n+it] }
        }
        if (width==null) { i++; continue }
        var count=2
        while (count<99 && i+(count+1)*width<=steps.size &&
            (0 until width).all { keys[i+it]==keys[i+count*width+it] }) count++
        val start = steps.subList(i,i+width)
        val size = count*width
        if ((width until size).all { steps[i+it]==start[it%width] }) {
            changes += RecordingProposal(i,RecordingChange.LOOP,"将相同导航整理为 $count 轮",
                "原样保留第 ${i+1} 至 ${i+size} 步的操作与次数。每轮为 " + start.joinToString(" → ") { it.text },
                listOf(Step("重复导航 $count 轮",Kind.LOOP,yes=start.toList(),count=count)),size)
        } else {
            notes += "第 ${i+1} 至 ${i+size} 步有 $count 组相似导航。素材或参数不同，请保留每轮各自的识别条件。"
        }
        i+=size
    }
    return changes
}

private fun Step.finishLabel() = when {
    kind == Kind.WAIT_TEXT -> "等待「$text」"
    kind == Kind.WAIT_IMAGE -> "等待结果图片"
    kind == Kind.IF -> "分别核对条件分支中的结束画面"
    kind == Kind.LOOP -> "请核对最后一轮的结束画面"
    verifyResult && outcome!=null -> outcome.text.takeIf { it.isNotBlank() }?.let { "验证「$it」" } ?: "验证结果图片"
    else -> "没有明确的完成标志，请先核对最后一步"
}

/** Read only the recorded timing and local recognition data. Suggestions are never auto-applied. */
internal fun Script.recordingPlan(raw:Script?, exists:(String)->Boolean = { true }): RecordingPlan {
    val notes=mutableListOf<String>()
    val changes=mutableListOf<RecordingProposal>()
    val last=steps.indexOfLast { it.enabled }
    val end = if (recovery.returnHome) "回到已记录的主页" else steps.getOrNull(last)?.finishLabel() ?: "没有启用的步骤"
    val audit = audit(exists)
    val blocked = audit.issues.any { it.blocking }
    notes += audit.issues.map { if (it.index<0) it.reason else "第 ${it.index+1} 步 · ${it.reason}" }
    val validRaw = raw?.takeIf { it.id==id && it.game.compatibleWith(game) }
    val timing = validRaw?.steps.orEmpty().filter { it.before.isNotBlank() }.associateBy { it.before }
    val loops = repeats(steps,notes).associateBy { it.index }
    var until=0
    for ((index,s) in steps.withIndex()) {
        if (!s.enabled || index<until) continue
        val explicitClaim = (isClaim(s.text) || s.supportsCompletion()) && s.kind.isTap()
        val guard = if(explicitClaim) s.claimGuard(index) else null
        if (explicitClaim && guard==null)
            notes += if (s.supportsCompletion())
                "第 ${index+1} 步「${s.text}」缺少可靠的完成标志。可在步骤菜单「已完成时跳过」补拍完成页并核对范围。"
            else "第 ${index+1} 步没有同位置的已完成文字。无法自动判断已领，请人工核对或录制另一种状态。"
        if (s.kind.isTap() && (Safety.approval(s.text) || Safety.approval(s.name)))
            notes += "第 ${index+1} 步涉及确认弹窗，请核对原始对话内容。"
        val prev = steps.getOrNull(index-1)
        if (prev!=null && prev.enabled && prev.kind.isTap() && !prev.breakAfter && s.kind.isTap() &&
            abs(prev.x-s.x)<16 && abs(prev.y-s.y)<16 && (explicitClaim || isClaim(prev.text)))
            notes += "第 $index、${index+1} 步在同一位置重复点击，可能是加载中补点，请核对。"
        if (blocked || !s.canChange()) continue
        val loop=loops[index]
        if (loop!=null) {
            changes+=loop
            until=index+loop.length
            continue
        }
        if (guard!=null) { changes+=guard; continue }
        val original = timing[s.before]
        val previous = prev?.let { timing[it.before] }
        val gap = if (original!=null && previous!=null && OutcomeExtractor.follows(previous,original)) original.delayMs else 0L
        val marker = s.destination()
        val priorIsVerified = prev!=null && prev.enabled && !prev.breakAfter && prev.kind.isTap() &&
            prev.verifyResult && prev.outcome!=null
        if (gap>=2_000 && priorIsVerified && s.kind==Kind.TAP_TEXT && safeWord(s.text) &&
            s.region!=null && s.navigationTarget() && marker!=null && s.delayMs<=300) {
            val wait=Step("等待「${s.text}」可见",Kind.WAIT_TEXT,text=s.text,region=s.region,
                timeoutMs=maxOf(s.timeoutMs,(gap.coerceAtMost(1_800_000)*2)),stableObservation=true,enhance=s.enhance)
            changes+=RecordingProposal(index,RecordingChange.WAIT,"先等目标出现",
                "演示时隔了 ${gap/1000} 秒。先在录制区域确认「${s.text}」，再按原步骤检查加载状态并操作。",listOf(wait,s))
        } else if (index==last && !recovery.returnHome && marker!=null && !explicitClaim && s.after.isNotBlank()) {
            val label=marker.text.ifBlank { "结果图片" }
            val wait=Step("结束前复核「$label」",if(marker.text.isEmpty()) Kind.WAIT_IMAGE else Kind.WAIT_TEXT,
                text=marker.text,image=marker.image,region=marker.region,threshold=marker.threshold,
                timeoutMs=s.timeoutMs,delayMs=500,stableObservation=true,enhance=marker.enhance)
            changes+=RecordingProposal(index,RecordingChange.FINISH,"复核最终画面",
                "原点击验证通过后，再等 500 毫秒复查「$label」。避免把短暂出现的过渡页面算作完成。",listOf(s,wait))
        }
    }
    return RecordingPlan(this,changes,notes.distinct(),end,
        if (blocked) emptyList() else recordedSeries().filterNot { it.start in loops })
}
