package com.konpaku.autoapp.data

import kotlinx.serialization.Serializable

@Serializable
enum class ClickMode(val title: String) {
    ONCE("只点一次"), RETRY("未生效时重试"), UNTIL("点击直到满足条件"), COUNT("固定次数")
}

@Serializable
enum class ReceiptTimeout(val title: String) {
    PAUSE("暂停核对"), NEXT("继续下一步"), SCRIPT("跳过本脚本"), STOP("停止流程")
}

@Serializable
data class ClickPlan(
    val mode: ClickMode = ClickMode.ONCE,
    val count: Int = 3,
    val intervalMs: Long = 800,
    val timeout: ReceiptTimeout = ReceiptTimeout.PAUSE
) {
    fun checkInput(hasResult: Boolean) {
        require(count in 1..99 && intervalMs in 100L..60_000L) { "次数 1–99，间隔 100–60000 毫秒" }
        require(hasResult || !needsResult) { "请先设置完成条件" }
    }
    val needsResult get() = mode == ClickMode.UNTIL || mode == ClickMode.RETRY
    fun canRepeat(sent: Int, elapsed: Long, same: Boolean, present: Boolean): Boolean =
        sent in 1 until count && elapsed >= intervalMs && present &&
            (mode == ClickMode.UNTIL || mode == ClickMode.RETRY && same)
}
