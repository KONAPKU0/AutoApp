package com.konpaku.autoapp.device.wake

import org.junit.Assert.*
import org.junit.Test

class WakeSequenceTest {
    private class Clock {
        var now = 0L
        fun sleep(ms: Long) {
            check(ms > 0 && now + ms <= 30_000L) { "Polling did not terminate" }
            now += ms
        }
    }

    // Retain only counts. No credential strings or digit traces in assertion messages.
    private class Panel : LockPanel {
        val clock = Clock()
        var active = true
        var on = true
        var wakes = 0
        var canWake = true
        var showing = true
        var requiresInput = true
        var free = true
        var dismissals = 0
        var claims = 0
        var presses = 0
        var submissions = 0
        var pending: DismissEvent? = null
        var dismissAction: Panel.() -> Boolean = { true }
        var digitAction: Panel.() -> Boolean = { true }
        var accept = true

        override fun displayOn() = on
        override fun wakeDisplay() { wakes++; on = canWake }
        override fun locked() = showing
        override fun needsPin() = requiresInput
        override fun available() = free
        override fun dismiss(): Boolean { dismissals++; return dismissAction() }
        override fun failedDismiss() = pending.also { pending = null }
        override fun pressDigit(value: Int): Boolean {
            check(value in 0..9 && showing && requiresInput && active && on)
            presses++
            return digitAction()
        }
        override fun enter(): Boolean {
            check(showing && requiresInput && active && on)
            submissions++
            if (accept) unlock()
            return true
        }
        fun unlock() { showing=false; requiresInput=false }
        fun run(input: CharArray? = null, keepGoing: () -> Boolean = { active }): WakeResult {
            val sequence = WakeSequence(this,keepGoing,{ clock.now },clock::sleep)
            return sequence.run {
                check(++claims == 1) { "Credential was requested twice" }
                input
            }
        }
        fun assertUntouched() {
            assertEquals(0,claims)
            assertEquals(0,presses)
            assertEquals(0,submissions)
        }
    }

    private fun synthetic(size: Int = 6) = CharArray(size) { '0' + (it * 7 % 10) }
    private fun assertWiped(input: CharArray) {
        assertTrue("Claimed buffer must be cleared",input.all { it == '\u0000' })
    }

    @Test fun alreadyOpenSkipsDismissAndNeverClaims() {
        for (cold in listOf(false,true)) {
            val p = Panel().apply { unlock(); on = !cold }
            assertEquals(WakeResult.READY,p.run())
            assertEquals(if (cold) 1 else 0,p.wakes)
            assertEquals(0,p.dismissals)
            p.assertUntouched()
        }
    }

    @Test fun screenOffEventuallyTimesOutWithoutClaiming() {
        val p = Panel().apply { on=false; canWake=false }
        assertEquals(WakeResult.SCREEN_OFF,p.run())
        assertEquals(5_000L,p.clock.now)
        assertEquals(1,p.wakes)
        assertEquals(0,p.dismissals)
        p.assertUntouched()
    }

    @Test fun busyAndCancelledNeverWakeTheScreen() {
        val busy = Panel().apply { on=false; free=false }
        val cancelled = Panel().apply { on=false; active=false }
        assertEquals(WakeResult.BUSY,busy.run())
        assertEquals(WakeResult.CANCELLED,cancelled.run())
        for (p in listOf(busy,cancelled)) {
            assertEquals(0,p.wakes)
            p.assertUntouched()
        }
    }

    @Test fun cancellationOrPanelLossDuringSettlePreventsClaim() {
        val cancelled = Panel()
        assertEquals(WakeResult.CANCELLED,cancelled.run { cancelled.clock.now < 200L })
        cancelled.assertUntouched()
        val busy = Panel().apply { dismissAction = { free=false; true } }
        assertNotEquals(WakeResult.READY,busy.run())
        busy.assertUntouched()
    }

    @Test fun onlyThePromptCanBeRetriedAndARejectedSubmissionEndsTheRun() {
        for (event in listOf(DismissEvent.CANCELLED,DismissEvent.ERROR)) {
            val p = Panel().apply {
                accept=false
                dismissAction = { if (dismissals == 1) pending=event; true }
            }
            val input = synthetic()
            assertEquals(WakeResult.REJECTED,p.run(input))
            assertEquals(2,p.dismissals)
            assertEquals(1,p.claims)
            assertEquals(input.size,p.presses)
            assertEquals(1,p.submissions)
            assertWiped(input)
        }
    }

    @Test fun repeatedDismissErrorOrRefusedPromptStopsBeforeClaim() {
        for (secondAccepted in listOf(false,true)) {
            val p = Panel().apply {
                dismissAction = {
                    pending=DismissEvent.ERROR
                    dismissals == 1 || secondAccepted
                }
            }
            assertEquals(WakeResult.UNSUPPORTED,p.run())
            assertEquals(2,p.dismissals)
            p.assertUntouched()
        }
    }

    @Test fun successfulManualOrAutomaticSubmissionClearsTheClaimedBuffer() {
        for (automatic in listOf(false,true)) {
            val input = synthetic()
            val p = Panel().apply {
                on=false
                digitAction = { if (automatic && presses==input.size) unlock(); true }
            }
            val result = p.run(input)
            assertEquals(WakeResult.READY,result)
            assertEquals(1,p.claims)
            assertEquals(input.size,p.presses)
            assertEquals(if (automatic) 0 else 1,p.submissions)
            assertWiped(input)
        }
    }

    @Test fun disappearingLockDuringEntryStopsImmediatelyWithoutEnter() {
        val p = Panel().apply { digitAction = { if (presses==2) unlock(); true } }
        val input = synthetic()
        assertEquals(WakeResult.REJECTED,p.run(input))
        assertEquals(2,p.presses)
        assertEquals(0,p.submissions)
        assertWiped(input)
    }

    @Test fun failedDigitOrCancellationCannotContinueOrResubmit() {
        for (cancel in listOf(false,true)) {
            val p = Panel().apply { digitAction = { if (cancel) active=false; cancel } }
            val input = synthetic()
            assertNotEquals(WakeResult.READY,p.run(input))
            assertEquals(1,p.presses)
            assertEquals(0,p.submissions)
            assertWiped(input)
        }
    }

    @Test fun invalidInputIsWipedWithoutTypingAndMissingConfigurationIsReported() {
        for (input in listOf(null,synthetic(3),synthetic(17),synthetic().apply { this[1]='X' })) {
            val p = Panel()
            assertEquals(WakeResult.NOT_CONFIGURED,p.run(input))
            assertEquals(0,p.presses)
            assertEquals(0,p.submissions)
            if (input != null) assertWiped(input)
        }
    }

    @Test fun transportFailureWipesInputAndDoesNotAttachItToDiagnostics() {
        val p = Panel().apply { digitAction = { error("synthetic transport error") } }
        val input = synthetic()
        val failure = runCatching { p.run(input) }.exceptionOrNull()
        assertWiped(input)
        assertEquals(1,p.presses)
        assertEquals(0,p.submissions)
        assertTrue(failure?.message=="synthetic transport error")
        assertTrue(WakeResult.values().all { it.toString().matches(Regex("[A-Z_]+")) })
    }

    @Test fun bouncerChecksStateAgainBeforeRetryingAfterTheDelay() {
        for (state in listOf(false,null)) {
            val clock=Clock()
            val result=awaitBouncerReady(1_200L,5_000L,clockMs={ clock.now },sleep=clock::sleep,
                isKeyguardLocked={ if (clock.now==0L) true else state },
                consumeRetryableDismiss={ DismissEvent.CANCELLED },
                retryDismiss={ error("Prompt no longer present") },
                onRetry={ _,_ -> error("Unexpected retry") })
            assertEquals(if (state==false) SettleOutcome.ALREADY_UNLOCKED else SettleOutcome.UNSUPPORTED,result)
            assertEquals(300L,clock.now)
        }
    }

    @Test fun bouncerRetryIsBoundedByOneRequestAndTheOriginalDeadline() {
        val clock=Clock()
        var retries=0
        var notifications=0
        val result=awaitBouncerReady(100L,450L,clockMs={ clock.now },sleep=clock::sleep,
            isKeyguardLocked={ true },consumeRetryableDismiss={ DismissEvent.ERROR },
            retryDismiss={ retries++; true },
            onRetry={ event,accepted ->
                assertEquals(DismissEvent.ERROR,event)
                assertTrue(accepted)
                notifications++
            })
        assertEquals(SettleOutcome.READY_TO_INJECT,result)
        assertEquals(1,retries)
        assertEquals(1,notifications)
        assertEquals(450L,clock.now)
    }
}
