package com.konpaku.autoapp.device

import android.hardware.display.DisplayManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class DisplayAllocationDeviceTest {
    private val displays = requireNotNull(InstrumentationRegistry.getInstrumentation()
        .targetContext.getSystemService(DisplayManager::class.java))
    private val name = "test-" + UUID.randomUUID()
    private val first = DisplayAllocation(displays, name)
    private val second = DisplayAllocation(displays, name)

    @Test fun creationExcludesOtherClientsEvenBeforeRegistrationAndUnlocksOnError() {
        val result = runCatching {
            first.allocate<Unit> {
                assertNull(second.allocate<Unit> { fail("overlapping allocation") })
                error("simulated failure")
            }
        }
        assertEquals("simulated failure", result.exceptionOrNull()?.message)
        assertEquals(42, second.allocate { 42 })
    }

    @Test fun virtualDisplayMustDisappearBeforeANewOwnerCanAllocate() {
        // Private, empty screens with no game, capture surface or mirrored content.
        repeat(5) { index ->
            val owner = if (index % 2 == 0) first else second
            val next = if (index % 2 == 0) second else first
            val current = requireNotNull(owner.allocate {
                requireNotNull(displays.createVirtualDisplay(name,160,90,160,null,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY))
            })
            val handoff = DisplayHandoff()
            try {
                assertTrue(current.display.isValid)
                assertNull(next.allocate<Unit> { fail("existing display ignored") })
                handoff.releasing(current.display.displayId)
            } finally {
                current.release()
            }
            assertTrue(handoff.awaitRelease({ displays.getDisplay(it)?.isValid == true },SystemClock::sleep))
            assertEquals(42,next.allocate { 42 })
        }
    }
}
