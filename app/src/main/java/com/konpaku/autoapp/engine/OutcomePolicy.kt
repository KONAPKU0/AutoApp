package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction

// Strong standalone hints only. Not seeing a hint is never evidence that an action worked.
private val loading = Regex(
    "(?:now)?(?:loading|loding|connecting|通信中|接続中|読み込み中|読込中|ロード中|ローディング中|加载中|加載中|載入中|连接中|連接中|連線中)" +
        "(?:[.。・…]*)(?:[0-9]{1,3}%)?[.。・…]*"
)
internal fun isLoadingLabel(value: String) = loading.matches(normalized(value))

internal fun Kind.isTap() = this == Kind.TAP || this == Kind.TAP_IMAGE || this == Kind.TAP_TEXT

/** A wait with its own timeout action is an independent check. Requiring it during the
 * preceding tap would turn a target miss into a pending result and bypass its policy. */
internal fun Step.resultMarker(next: Step?): Outcome? {
    if (!kind.isTap()) return null
    outcome?.let { return it }
    if (breakAfter || next == null || !next.enabled || next.onTimeout != TimeoutAction.INHERIT ||
        next.kind !in setOf(Kind.WAIT_TEXT, Kind.WAIT_IMAGE)) return null
    val label = if (next.kind == Kind.WAIT_TEXT) next.text else ""
    if (label.split('|').any(::isLoadingLabel)) return null
    return Outcome(label, next.image, next.region, next.threshold, next.alternate, next.variants, next.enhance, next.imageGroup)
}

// Exact, idempotent destinations only. A free-form step name, image or AI suggestion cannot
// grant permission. Back/close, login, approvals, rewards and generic icons are single-shot.
private val navigation = """
    任务 任務 每日任务 每日任務 日常任务 日常任務 活动任务 活動任務 邮件 郵件 信箱
    活动 活動 主页 主頁 首页 首頁
    ミッション デイリー デイリーミッション イベント イベントミッション ホーム メール
    tasks missions dailytasks dailymissions inbox mail home events event eventmissions
""".trim().split(Regex("\\s+")).toSet()

internal fun Step.navigationTarget(): Boolean =
    (kind == Kind.TAP_TEXT || kind == Kind.TAP_IMAGE) && normalized(text) in navigation

// A one-way mode change needs an explicit, local, textual witness at the same control.
// This is deliberately separate from navigation, which also grants repair privileges.
/** One policy drives both the editor and playback. An explicit plan always wins. */
internal fun Step.navigationRetryEnabled() =
    clicks == null && allowRetry && verifyResult && (navigationTarget() || modeChange())

internal fun Step.clickSummary(hasResult: Boolean): String {
    val p = clicks
    if (p == null) return if (hasResult && navigationRetryEnabled())
        "导航无响应时重试 · 最多点 ${1+OutcomeWatch.MAX_RETRIES} 次 · 间隔 ${OutcomeWatch.RETRY_MS} ms"
    else "只点一次"
    return p.mode.title + when (p.mode) {
        com.konpaku.autoapp.data.ClickMode.ONCE -> ""
        com.konpaku.autoapp.data.ClickMode.COUNT -> " · ${p.count} 次"
        else -> " · 最多 ${p.count} 次"
    } + if (p.mode != com.konpaku.autoapp.data.ClickMode.ONCE) " · 间隔 ${p.intervalMs} ms" else ""
}

private val combatModes = mapOf("手动" to "自动", "手動" to "自動", "manual" to "auto", "手動操作" to "自動操作")
internal fun Step.modeChange(marker: Outcome? = outcome): Boolean {
    if (listSearch != null) return false
    val scope = region ?: return false
    return kind == Kind.TAP_TEXT && verifyResult && marker != null && marker.more.isEmpty() &&
        marker.sense == com.konpaku.autoapp.data.ResultSense.APPEARS && region == marker.region &&
        scope.right - scope.left in 12..320 && scope.bottom - scope.top in 8..150 &&
        image.isEmpty() && marker.image.isEmpty() && marker.alternate == null && marker.variants.isEmpty() &&
        otherwiseText.isEmpty() && otherwiseImage.isEmpty() && !enhance.filtersActive && !marker.enhance.filtersActive &&
        combatModes[normalized(text)] == normalized(marker.text)
}

/** Monotonic time and frame evidence, independent of the device or inference latency. */
internal class OutcomeWatch(start: Long, mayRetry: Boolean) {
    enum class Decision { WAIT, VERIFIED, RETRY }
    private var eligible = mayRetry
    private var earliest = start + RETRY_MS
    private var originalFrames = 0
    private var matches = 0
    var retries = 0
        private set

    fun suspendRetries() {
        eligible = false
        matches = 0
        originalFrames = 0
    }

    fun defer(now: Long) {
        earliest = now + RETRY_MS
        matches = 0
        originalFrames = 0
    }

    fun inspect(now: Long, destination: Boolean, original: Boolean): Decision {
        if (destination) {
            eligible = false
            return if (++matches >= 2) Decision.VERIFIED else Decision.WAIT
        }
        matches = 0
        if (!original) eligible = false
        if (!eligible || retries >= MAX_RETRIES) return Decision.WAIT
        originalFrames++
        return if (now >= earliest && originalFrames >= 2) Decision.RETRY else Decision.WAIT
    }

    fun retried(now: Long) {
        retries++
        earliest = now + RETRY_MS
        originalFrames = 0
    }

    companion object {
        const val RETRY_MS = 3_000L
        const val MAX_RETRIES = 2
    }
}
