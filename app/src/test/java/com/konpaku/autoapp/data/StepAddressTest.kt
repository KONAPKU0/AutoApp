package com.konpaku.autoapp.data

import org.junit.Assert.*
import org.junit.Test

class StepAddressTest {
    private val tap = Step("按钮", Kind.TAP_TEXT, text = "Go", reviewHint = ReviewHint("核对目标"))
    private val nested = Step("循环", Kind.LOOP, yes = listOf(tap, tap))
    private val owner = Step("分支", Kind.IF, yes = listOf(tap), no = listOf(nested))
    private val source = Script(Game("demo.local", "Demo"), "Test", listOf(owner, tap))
    private val address = StepAddress(1, StepAddress(0, StepAddress(0), false))

    @Test fun editIdenticalSiblingInSecondBranchOnly() {
        val updated = tap.copy(text = "Next", manual = true, reviewHint = null)
        val result = address.replace(source, updated)
        assertEquals(listOf(tap, updated), address.block(result).steps)
        assertEquals(listOf(tap), result.steps[0].yes)
        assertEquals(tap, result.steps[1])
        assertEquals(tap, address.step(source))
        assertEquals("第 1 步 › 否则 · 第 1 步 › 循环 · 第 2 步", address.label(result))
    }

    @Test fun deletionCannotEscapeItsParentOrRemoveTheLastChild() {
        val result = address.removeChild(source)
        assertEquals(listOf(tap), result.steps[0].no.single().yes)
        assertEquals(tap, result.steps[1])
        assertThrows(IllegalArgumentException::class.java) { address.copy(index = 0).removeChild(result) }
        assertThrows(IllegalArgumentException::class.java) { StepAddress(0).removeChild(source) }
    }

    @Test fun continueAcrossBranchesAndWrapOnlyUnresolvedItems() {
        val queue = source.deferredReviews()
        assertEquals(4, queue.size)
        assertEquals(address, queue.nextAfter(address.copy(index = 0)))
        assertEquals(StepAddress(1), queue.nextAfter(address))
        assertEquals(queue.first().address, queue.nextAfter(StepAddress(1)))
        assertNull(queue.takeLast(1).nextAfter(StepAddress(1)))
        assertNull(queue.nextAfter(StepAddress(0)))
        val saved = address.replace(source, tap.copy(reviewHint = null))
        assertEquals(StepAddress(1), saved.deferredReviews().nextAfter(address.copy(index = 0)))
        assertNull(saved.deferredReviews().nextAfter(address))
    }
}
