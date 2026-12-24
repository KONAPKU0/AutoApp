package com.konpaku.autoapp.engine

import com.konpaku.autoapp.ai.DialogReview
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import kotlin.math.abs

internal data class StatusWord(val text: String, val x: Int, val y: Int, val confidence: Float = 1f) {
    fun anchor() = StatusAnchor(text.trim(), x, y)
}

internal fun List<Label>.statusWords() = map { StatusWord(it.text, it.box.centerX(), it.box.centerY(), it.score) }

private class TaskWords(val single:String, val group:String, val itemDone:String, val allDone:String) {
    fun action(s:String) = matchesText(s,single) || matchesText(s,group)
    fun state(s:String) = matchesText(s,itemDone) || matchesText(s,allDone)
    // A badge or a quantity joined by OCR is a veto, never proof of a usable button.
    fun uncertain(s:String):Boolean {
        if (action(s) || state(s)) return false
        val letters=normalized(s).filter(Char::isLetter)
        return action(letters) || state(letters) ||
            (s.any(Char::isDigit) && action(letters.removeSuffix("x")))
    }
}
private val tasks = listOf(
    TaskWords("领取|領取|领取奖励|領取獎勵|受取|受け取る|受け取り|Claim|Collect|Claim rewards",
        "一键领取|一鍵領取|领取全部|領取全部|全部领取|全部領取|一括受取|一括受け取り|Claim all|Collect all",
        "已领取|已領取|受取済|受取済み|受け取り済み|受取完了|Claimed|Collected|Already claimed",
        "$ALL_CLAIMED|$NONE_AVAILABLE|暂无可领奖励|暫無可領獎勵|已领完|已領完"),
    TaskWords("派遣|开始派遣|開始派遣|Dispatch","一键派遣|一鍵派遣|一括派遣|Dispatch all",
        "已派遣|已经派遣|已經派遣|派遣中|派遣済み|Dispatched",
        "已全部派遣|全部已派遣|全員派遣中|All dispatched"),
    TaskWords("签到|簽到|立即签到|立即簽到|Check in","","已签到|已簽到|今日已签到|今日已簽到|Checked in","")
)

internal fun Step.supportsCompletion() = enabled && kind == Kind.TAP_TEXT && before.isNotBlank() &&
    tasks.any { it.action(text) }

internal fun statusCompatible(action:String, done:String):Boolean {
    val family = tasks.firstOrNull { it.action(action) } ?: return false
    return matchesText(done, family.allDone) ||
        (matchesText(action,family.single) && matchesText(done,family.itemDone))
}
internal fun CompletionGuard.wholeTask() = tasks.any { it.action(action.text) && matchesText(done.text,it.allDone) }

private fun String.pageWord() = length in 2..40 && all { it.isLetter() || it.isWhitespace() } &&
    normalized(this).length >= 2 && !matchesText(this, "返回|关闭|關閉|戻る|閉じる|Back|Close|Home|主页|主頁|取消|Cancel") &&
    tasks.none { it.action(this) || it.state(this) } && !isLoadingLabel(this) &&
    !Safety.blocked(this) && !Safety.approval(this) && !Safety.screenWarning(listOf(this))

private fun List<StatusWord>.usable():Boolean {
    val words = map { it.text }
    return DialogReview.detect(words,false)==null && !Safety.screenWarning(words) &&
        words.none { isLoadingLabel(it) || Safety.approval(it) || Safety.blocked(it) }
}
private fun StatusAnchor.near(word:StatusWord) = abs(word.x-x)<=24 && abs(word.y-y)<=16
private fun StatusAnchor.row(other:StatusAnchor) = abs(other.y-y)<=24
private fun StatusAnchor.apart(other:StatusAnchor) = abs(x-other.x)>=80 || abs(y-other.y)>=64
private fun StatusAnchor.visible(words:List<StatusWord>):Boolean {
    val hit = words.singleOrNull { matchesText(it.text,text) } ?: return false
    return hit.confidence>=.88f && near(hit)
}

internal fun Step.checkCompletionGuard(game:Game) {
    val guard = requireNotNull(completionGuard)
    val first = yes.firstOrNull()
    val (action,done,anchors) = guard
    require(yes.drop(1).none { child -> child.enabled &&
        (child.kind in setOf(Kind.IF,Kind.LOOP,Kind.STOP) ||
            (child.kind.isTap() && child.text.split('|').any { s -> tasks.any { it.action(s) || it.uncertain(s) } }))
    }) { "请把其他任务、流程控制和停止操作留在跳过范围外" }
    require(kind==Kind.IF && stableObservation && !fuzzy && onTimeout==TimeoutAction.PAUSE &&
        pageRoutes.isEmpty() && alternate==null && variants.isEmpty() && image.isEmpty() && otherwiseImage.isEmpty() &&
        no.isEmpty() && yes.size in 1..32 && first!=null && first.supportsCompletion() &&
        first.x in 0 until game.width && first.y in 0 until game.height &&
        first.before==before && matchesText(first.text,text) && text==action.text && otherwiseText==done.text &&
        statusCompatible(text,otherwiseText) && abs(action.x-first.x)<=100 && abs(action.y-first.y)<=32 &&
        anchors.size==2 && anchors.all { it.text.pageWord() } &&
        !matchesText(anchors[0].text,anchors[1].text) && anchors[0].apart(anchors[1]) &&
        (anchors+action+done).all { it.x in 0 until game.width && it.y in 0 until game.height } &&
        (guard.wholeTask() || (yes.size==1 && action.row(done) && abs(action.x-done.x)<=80 &&
            anchors.any { action.row(it) && it.apart(action) && it.apart(done) }))) { "完成判断已变化，请重新采集两种状态" }
}

/** Only an explicitly seen status returns false. Missing anchors or contradictory states must wait. */
internal fun Step.observeCompletion(words:List<StatusWord>):Boolean? {
    val guard = completionGuard ?: return null
    val family = tasks.firstOrNull { it.action(text) } ?: return null
    if (!words.usable() || !guard.anchors.all { it.visible(words) }) return null
    val all = guard.wholeTask()
    // A conflicting page-wide result vetoes an active row even when the banner is elsewhere.
    if (!all && words.any { matchesText(it.text,family.allDone) }) return null
    val relevant = words.filter { all || guard.action.row(it.anchor()) }
    if (relevant.any { family.uncertain(it.text) }) return null
    val actions = relevant.filter { family.action(it.text) }
    val states = relevant.filter { if (all) matchesText(it.text,family.allDone) else family.state(it.text) }
    if (actions.isEmpty() && states.size==1) return false.takeIf { guard.done.visible(states) }
    if (states.isNotEmpty() || (!all && actions.size != 1)) return null
    val targets = actions.filter { matchesText(it.text,text) }
    return true.takeIf { guard.action.visible(targets) }
}

/** The IF authorizes a branch only. Its original row and actual hit must still agree on
 * the lookup frame and the final capture after the child step's delay or manual pause. */
internal fun Step.confirmsTaskTap(child:Step, hit:Hit?, evidence:Label?, lines:List<Label>):Boolean {
    val guard=completionGuard ?: return false
    if (hit==null || !hit.positive || hit.approval || evidence==null ||
        !child.supportsCompletion() || child.before!=before || !matchesText(child.text,guard.action.text) ||
        evidence.score<.88f || !matchesText(evidence.text,guard.action.text) ||
        !evidence.box.contains(hit.x,hit.y) || observeCompletion(lines.statusWords())!=true) return false
    val actual=lines.singleOrNull { it.box.contains(hit.x,hit.y) } ?: return false
    return actual.score>=.88f && matchesText(actual.text,guard.action.text) &&
        guard.action.near(StatusWord(actual.text,actual.box.centerX(),actual.box.centerY()))
}

internal fun Step.suggestCompletion(beforeWords:List<StatusWord>, afterWords:List<StatusWord>):CompletionGuard {
    require(supportsCompletion() && beforeWords.usable() && afterWords.usable()) {
        "请使用同一任务页的稳定画面，避开加载与确认弹窗"
    }
    val action = requireNotNull(beforeWords.singleOrNull { matchesText(it.text,text) && it.confidence>=.88f &&
        abs(it.x-x)<=100 && abs(it.y-y)<=32 }) { "操作前未能定位唯一的「$text」按钮" }.anchor()
    val possible = afterWords.filter { it.confidence>=.88f && statusCompatible(text,it.text) }
    val group = possible.filter { w -> tasks.any { matchesText(w.text,it.allDone) } }
    val done = requireNotNull(if (group.isNotEmpty()) group.singleOrNull() else possible.singleOrNull {
        action.row(it.anchor()) && abs(it.x-action.x)<=80
    }) { "缺少唯一完成状态。一键操作须有全页完成提示，单条已领取不能代表整页。" }.anchor()
    val common = beforeWords.map { it.anchor() }.filter {
        it.text.pageWord() && it.visible(beforeWords) && it.visible(afterWords)
    }
    val first = requireNotNull(common.firstOrNull { a ->
        (group.isNotEmpty() || action.row(a) && a.apart(action) && a.apart(done)) &&
        common.any { a.apart(it) } }) { "需要两个位置不同的固定页面标志。单项还需同一行的任务名。" }
    val second = common.first { first.apart(it) }
    val guard = CompletionGuard(action, done, listOf(first,second))
    val probe = copy(completionGuard=guard)
    require(probe.observeCompletion(beforeWords)==true && probe.observeCompletion(afterWords)==false) {
        "按钮与完成提示冲突，或页面标志不稳定。请换一张完成页。"
    }
    return guard
}

internal fun Script.withCompletion(index:Int, count:Int, guard:CompletionGuard):Script {
    val wrapped = guardRange(index,count,guard.action.text,guard.done.text)
    // Preserve the last tap's implicit result when its following WAIT stays outside this branch.
    val children = wrapped.steps[index].yes.toMutableList()
    val last = children.last()
    if (last.verifyResult && last.outcome==null) last.resultMarker(steps.getOrNull(index+count))?.let {
        children[children.lastIndex] = last.copy(outcome=it)
    }
    val gate = wrapped.steps[index].copy(name="已完成时跳过 · ${guard.done.text}", completionGuard=guard,yes=children,
        stableObservation=true, fuzzy=false, onTimeout=TimeoutAction.PAUSE, before=steps[index].before)
    return wrapped.copy(steps=wrapped.steps.toMutableList().apply { set(index,gate) }).also { checkScript(it,1,null) }
}
