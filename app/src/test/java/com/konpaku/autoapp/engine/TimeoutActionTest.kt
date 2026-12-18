package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TimeoutActionTest {
    private val tap = Step("Menu",Kind.TAP_TEXT,text="Menu")
    private val wait = Step("Inbox",Kind.WAIT_TEXT,text="Inbox")

    @Test fun oldScriptKeepsItsTimeoutAndImplicitMarker() {
        val legacy = Json.decodeFromString<Step>("""{"name":"Inbox","kind":"WAIT_TEXT","text":"Inbox","timeoutMs":9200}""")
        assertEquals(9200L,legacy.timeoutMs)
        assertEquals(TimeoutAction.INHERIT,legacy.onTimeout)
        assertEquals("Inbox",tap.resultMarker(legacy)?.text)
        assertFalse(Json.encodeToString(legacy).contains("onTimeout"))
    }

    @Test fun explicitWaitPolicyCannotBeConsumedByPrecedingTap() {
        val marker = Outcome(text="Shown")
        for (action in TimeoutAction.entries.drop(1)) {
            val independent = wait.copy(onTimeout=action)
            assertNull(tap.resultMarker(independent))
            assertEquals(marker,tap.copy(outcome=marker).resultMarker(independent))
        }
    }

    @Test fun invalidSkipCountsFailBeforePlaybackEvenInNestedSteps() {
        for (n in listOf(-1,0,1000,Int.MAX_VALUE)) {
            val invalid = wait.copy(onTimeout=TimeoutAction.SKIP_NEXT,skipCount=n)
            val script = Script(Game("demo.app","Demo"),"Loop",listOf(Step("Loop",Kind.LOOP,yes=listOf(invalid))))
            assertThrows(IllegalArgumentException::class.java) { checkScript(script,1,null) }
        }
    }
}
