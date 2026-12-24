package com.konpaku.autoapp.engine

/** Report actual completed observations, never a timer claiming new frames arrived. */
internal class ObservationProgress(start: Long) {
    private var next = start + 5_000L
    private var count = 0

    fun observed(now: Long, loading: Boolean, sawTarget: Boolean, verifying: Boolean): String? {
        count++
        if (now < next) return null
        next = now + 5_000L
        val phase = when {
            loading -> "等待加载结束"
            verifying -> "核对点击结果"
            sawTarget -> "曾发现目标，等待稳定"
            else -> "查找目标"
        }
        return "$phase · 已检查 $count 次"
    }
}
