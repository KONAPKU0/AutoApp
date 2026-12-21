package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*

internal const val WAIT_SECONDS = "adaptiveWaitSeconds"
internal const val DEFAULT_WAIT_SECONDS = 10
internal val waitLimits = listOf(0,5,10,20)

/** Only read-only phases qualify. Never extend a tap lookup, optional step or decision. */
internal fun Step.extraWaitLimit(seconds: Int, mode: FailureMode, verifying: Boolean): Long {
    if (seconds !in waitLimits || seconds == 0 || lostJump ||
        onTimeout !in setOf(TimeoutAction.INHERIT, TimeoutAction.PAUSE) ||
        (onTimeout == TimeoutAction.INHERIT && mode in setOf(FailureMode.HOME_SKIP,FailureMode.STOP)) ||
        otherwiseText.isNotEmpty() || otherwiseImage.isNotEmpty() || modeChange() ||
        text.split('|').any(::isLoadingLabel)) return 0L
    val eligible = if (verifying) kind.isTap() && verifyResult
        else kind == Kind.WAIT_IMAGE || kind == Kind.WAIT_TEXT
    return if (eligible) seconds * 1000L else 0L
}

/** A single monotonic window. Both signals draw from the same cap, never a sliding deadline. */
internal class AdaptiveWait(
    start: Long, private val timeout: Long, limit: Long, val typical: Long,
) {
    val original = start + timeout
    private val cap = if (timeout < 3000L) 0L else limit.coerceIn(0L,minOf(timeout,20_000L))
    private val history = if (typical in 1L..3_600_000L && typical * 10 >= timeout * 7)
        (typical + typical / 2 - timeout).coerceIn(0L,cap) else 0L
    var deadline = original + history
        private set
    private var since = -1L
    private var last = -1L
    private var frames = 0
    private var reported = false

    /** Use the original polling schedule until the configured timeout. */
    fun pollUntil(now: Long) = if (now < original) original else deadline
    fun dispatchAllowed(now: Long) = now < original
    fun extraPhase(now: Long) = deadline > original && now >= original
    fun extraUsed(now: Long) = (now - original).coerceIn(0,deadline - original)

    /** Called with the already safety-checked OCR sample. No inference or device IO here. */
    fun observe(now: Long, loading: Boolean): String? {
        if (cap == 0L || now >= deadline) return null
        if (now < original) {
            if (!loading || last < 0 || now - last !in 0L..5_000L) {
                frames = 0
                since = now
            }
            if (loading) {
                last = now
                if (frames++ == 0) since = now
                if (frames >= 3 && now - since >= 1500L && original - now <= timeout / 3)
                    deadline = original + cap
            }
        }
        if (reported || now < original) return null
        reported = true
        val reason = if (deadline > original + history) "持续加载" else "近期验证用时较长"
        return "$reason · 只观察，最多追加 ${deadline-original} ms"
    }
}
