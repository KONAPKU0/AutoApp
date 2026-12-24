// PIN-only adaptation of MAA-Meow WakeUnlockController (AGPL-3.0).
package com.konpaku.autoapp.device.wake

internal enum class WakeResult {
    READY, BUSY, CANCELLED, UNSUPPORTED, SCREEN_OFF, REJECTED, NOT_CONFIGURED, WINDOW_UNVERIFIED
}

internal interface LockPanel {
    fun displayOn(): Boolean
    fun wakeDisplay()
    fun locked(): Boolean
    fun needsPin(): Boolean
    fun dismiss(): Boolean
    fun failedDismiss(): DismissEvent?
    fun available(): Boolean
    fun recipientReady(): Boolean = true
    fun pressDigit(value: Int): Boolean
    fun enter(): Boolean
}

internal class WakeSequence(
    private val panel: LockPanel, private val active: () -> Boolean,
    private val clock: () -> Long, private val sleep: (Long) -> Unit,
) {
    private fun until(timeout: Long, condition: () -> Boolean): Boolean {
        val deadline = clock() + timeout
        while (active()) {
            if (condition()) return true
            if (clock() >= deadline) break
            sleep(50L)
        }
        return false
    }

    private fun unlocked() = panel.displayOn() && !panel.locked() && !panel.needsPin()

    fun run(claim: () -> CharArray?): WakeResult {
        if (!active()) return WakeResult.CANCELLED
        if (!panel.available()) return WakeResult.BUSY
        val start = clock()
        val cold = !panel.displayOn()
        if (cold) {
            panel.wakeDisplay()
            if (!until(5000,panel::displayOn)) return WakeResult.SCREEN_OFF
            sleep(300)
        }
        if (!active()) return WakeResult.CANCELLED
        if (unlocked()) return WakeResult.READY
        if (!panel.locked() || !panel.dismiss()) return WakeResult.UNSUPPORTED
        if (!panel.needsPin()) {
            return if (until(5000,::unlocked)) WakeResult.READY else WakeResult.UNSUPPORTED
        }
        // Only the system prompt may be requested again, never the credential.
        val base = if (cold) 2000L else 1200L
        val settle = (base + (clock()-start)*2).coerceAtMost(5000L)
        var failed = false
        val result = awaitBouncerReady(settle,5000L,clockMs=clock,sleep=sleep,
            isKeyguardLocked={ if (active() && panel.displayOn()) panel.locked() else null },
            consumeRetryableDismiss={ panel.failedDismiss()?.also { failed = true } },
            retryDismiss={ panel.dismiss().also { failed = !it } },
            onRetry={ _,_ -> })
        if (!active()) return WakeResult.CANCELLED
        if (unlocked()) return WakeResult.READY
        if (failed || result != SettleOutcome.READY_TO_INJECT || !panel.available())
            return WakeResult.UNSUPPORTED
        fun ready() = active() && panel.displayOn() && panel.locked() && panel.needsPin() &&
            panel.failedDismiss() == null
        if (!ready()) return WakeResult.UNSUPPORTED
        if (!panel.recipientReady()) return WakeResult.WINDOW_UNVERIFIED
        if (!ready()) return WakeResult.UNSUPPORTED
        val digits = claim() ?: return WakeResult.NOT_CONFIGURED
        try {
            if (digits.size !in 4..16 || digits.any { it !in '0'..'9' }) return WakeResult.NOT_CONFIGURED
            for (digit in digits) {
                if (!ready() || !panel.pressDigit(digit-'0')) return WakeResult.REJECTED
                sleep(50)
            }
            // Some lock screens accept the final digit automatically.
            if (until(350,::unlocked)) return WakeResult.READY
            if (!ready() || !panel.enter()) return WakeResult.REJECTED
            return if (until(5000,::unlocked)) WakeResult.READY else WakeResult.REJECTED
        } finally { digits.fill('\u0000') }
    }
}
