package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.GameAssist
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.data.PopupKind
import com.konpaku.autoapp.data.PopupRule
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// Resolving an editor reminder alone does not change what runs.
private fun Step.actionOnly(): Step = if (reviewHint == null && aiNote == null && yes.isEmpty() && no.isEmpty()) this
    else copy(reviewHint = null, aiNote = null, yes = yes.map { it.actionOnly() }, no = no.map { it.actionOnly() })

// Reconfirm changes to the actions (including targets and regions) even when the ID stayed the same.
internal fun Script.popupDigest(): String = MessageDigest.getInstance("SHA-256")
    .digest(Json.encodeToString(steps.map { it.actionOnly() }).toByteArray()).joinToString("") { "%02x".format(it) }

private const val retryButtons = "重试|重試|重连|重連|重新连接|重新連接|重新連線|再試行|再接続|リトライ|Retry|Reconnect|Try again"
private val networkIssue = Regex(
    "(?:[网網][络絡路]|[连連][接線]|通信|[连連][线線]).{0,6}(?:[异異]常|[错錯][误誤]|失[败敗]|超[时時]|逾[时時]|中[断斷]|[断斷][开開]|不[稳穩]定)|" +
        "(?:[无無]法[连連][接線]|[连連][线線]已[断斷]|与服务器断开)|" +
        "(?:通信|接続|ネットワーク)(?:エラー|に失敗|が切断)|" +
        "(?:network|connection|server)(?:is)?(?:error|failed|lost|timeout|disconnected)|lostconnection|disconnectedfromserver"
)

internal fun Script.supportsPopup(kind: PopupKind): Boolean {
    if (kind == PopupKind.MANUAL || !canAssist()) return false
    val tap = steps.singleOrNull { it.enabled && it.kind.isTap() } ?: return false
    if ('|' in tap.text || Safety.approval(tap.name) || Safety.screenWarning(listOf(tap.text, tap.name))) return false
    if (kind == PopupKind.NETWORK)
        return tap.kind == Kind.TAP_TEXT && matchesText(tap.text, retryButtons)
    return !matchesText(tap.text, retryButtons)
}

/** The recorded route handles its own demonstration. Never dispatch a second close tap there. */
internal fun GameAssist.forRoute(id: String) = copy(popups = popups.filterNot {
    it.learnedFrom.isNotEmpty() && (it.learnedFrom == id || it.scriptId == id)
})

internal fun PopupRule.requireHelper(helper: Script?) {
    check(helper != null && helper.id == scriptId && helper.canAssist()) { "弹窗脚本不可用，请在「主页与弹窗」重新选择" }
    if (learnedFrom.isNotEmpty()) {
        val tap = helper.steps.singleOrNull()
        check(kind == PopupKind.NOTICE && stepsDigest.isNotEmpty() && tap != null && tap.kind == Kind.TAP_IMAGE &&
            tap.verifyResult && tap.outcome != null && !tap.allowRetry && tap.imageGroup?.anchor?.text == title &&
            tap.templateBox != null && tap.threshold >= .94f) { "公告响应缺少标题、关闭图案或返回标志，请重新记录" }
    }
    // Legacy rules without a fingerprint retain the original short-helper policy.
    if (stepsDigest.isNotEmpty() || kind != PopupKind.NOTICE) {
        check(helper.supportsPopup(kind) && helper.popupDigest() == stepsDigest) {
            "响应脚本已改变，请在「主页与弹窗」核对后重新保存规则"
        }
    }
}

/** OCR sometimes separates a network title at the space. Join only adjacent fragments on
 * the same line spelling a complete known network error. Never fabricate a retry button. */
internal fun popupWords(labels: List<Label>): List<Pair<String,Float>> {
    val words = labels.mapTo(mutableListOf()) { it.text to it.score }
    if (labels.size !in 2..256) return words
    val ordered = labels.sortedBy { it.box.left }
    for ((index, first) in ordered.withIndex()) {
        val left = first.box
        val h = left.height()
        if (h <= 0 || networkIssue.containsMatchIn(normalized(first.text))) continue
        for (j in index+1 until ordered.size) {
            val second = ordered[j]
            val right = second.box
            val gap = right.left - left.right
            if (gap > h * 3 / 4) break
            if (gap < -h / 4 || kotlin.math.abs(left.centerY() - right.centerY()) > h / 4 ||
                right.height() !in h*2/3..h*3/2) continue
            val joined = first.text + " " + second.text
            if (networkIssue.matches(normalized(joined)))
                words += joined to minOf(first.score,second.score)
            break
        }
    }
    return words
}

private val decisionPrompt = Regex(
    "选择|選擇|選択|是否|取消|同意|拒绝|拒絕|不同意|确认|確認|确定|確定|退出|更换|切换|切換|承認|はい|いいえ|キャンセル|" +
        "choose|select|accept|agree|decline|cancel|confirm|^yes$|^no$|^ok$|^retry$|重试|重試|再試行"
)

internal fun passiveNotice(words: List<String>): Boolean {
    fun risky(value: String) = consequential.containsMatchIn(value) || decisionPrompt.containsMatchIn(value) ||
        networkIssue.containsMatchIn(value)
    val lines = words.map(::normalized)
    return lines.none(::risky) && !risky(lines.joinToString(""))
}

/** The selector only identifies a registered prompt. It never manufactures an action. */
internal fun selectPopup(rules: List<PopupRule>, words: List<Pair<String,Float>>, scripted: Boolean = false): PopupRule? {
    val text = words.map { it.first }
    val network = text.any { networkIssue.containsMatchIn(normalized(it)) }
    val candidates = rules.filter { r -> r.enabled && text.any { matchesText(it,r.title) } }
    if (candidates.isEmpty()) {
        check(scripted || !network) { "未登记的网络异常，请手动检查连接" }
        return null
    }
    val rule = candidates.singleOrNull() ?: error("同时识别到多个弹窗，请手动处理")
    check(rule.kind != PopupKind.MANUAL) { "已按规则暂停 · ${rule.title}" }
    val title = words.singleOrNull { matchesText(it.first,rule.title) }
    check(title != null && title.second >= .86f) { "弹窗标题重复或识别不清，请手动处理" }
    if (rule.learnedFrom.isNotEmpty()) check(passiveNotice(text)) {
        "公告可能包含选择或奖励操作，请手动核对"
    }
    check(!network || rule.kind == PopupKind.NETWORK) { "网络错误只允许使用单独登记的重试规则" }
    if (!scripted) check(!Safety.screenWarning(text) && text.none { Safety.approval(it) || Safety.blocked(it) }) {
        "弹窗可能涉及敏感操作，请手动处理"
    }
    return rule
}

/** The attempt is spent before dispatch. Pausing, resuming or relaunching never refills it. */
internal class PopupBudget {
    private val used = mutableMapOf<String,Int>()
    fun reset() = used.clear()

    fun take(rule: PopupRule, uncertain: Boolean): Int {
        check(rule.kind != PopupKind.MANUAL) { "请手动处理该弹窗" }
        if (rule.kind == PopupKind.NETWORK) {
            check(!uncertain) { "上一步结果未确认，暂停网络重试以避免重复提交" }
        }
        val max = if (rule.kind == PopupKind.NETWORK) rule.limit.coerceIn(1,3) else 1
        val count = used.getOrDefault(rule.key,0) + 1
        check(count <= max) { "「${rule.title}」已处理 $max 次，仍然出现，请手动处理" }
        used[rule.key] = count
        return count
    }
}
