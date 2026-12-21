package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TodayBoardTest {
    @get:Rule val temp = TemporaryFolder()
    private var now = Instant.parse("2026-12-13T20:00:00Z")
    private val east = Game("example.east","East")
    private val west = Game("example.west","West")
    private val launch = Script(east,"Launch",listOf(Step("Open")))
    private val collect = Script(east,"Inbox",listOf(Step("Collect")))
    private val second = Script(west,"Start",listOf(Step("Go")))
    private val scripts = listOf(launch,collect,second)
    private val first = FlowPlan(east,"Morning",launchId=launch.id,parts=listOf(
        FlowPart(collect.id,repeatCount=2),FlowPart(collect.id),FlowPart(collect.id,enabled=false)))
    private val other = FlowPlan(west,"Evening",parts=listOf(FlowPart(second.id,days=setOf(7))))
    private val last = FlowPlan(east,"Night",parts=listOf(FlowPart(collect.id)))
    private val plans = listOf(first,other,last)
    private val ledger by lazy {
        DailyLedger(temp.root) { now }.apply {
            setDay(east,GameDay("Asia/Tokyo",5))
            setDay(west,GameDay("Asia/Taipei",5))
            configure(plans.map { it.id },plans.map { it.id }.toSet())
        }
    }
    private fun board() = todayBoard(ledger.snapshot.value,plans,scripts,now)
    private fun pending() = ledger.planBatch(plans,scripts,BatchMode.REMAINING)

    @Test fun cardsGroupSlotsButDoNotChangeQueueOrAutoSelectAFlow() {
        val page = board()
        assertEquals(4,page.total)
        assertEquals(listOf(east,west),page.games.map { it.game })
        assertEquals(3,page.games.first().total)
        assertEquals(listOf(first,other,last),pending().map { it.plan })
        assertTrue(page.matches(pending()))
        assertFalse(page.matches(pending().reversed()))
        assertFalse(page.matches(ledger.planBatch(plans,scripts,BatchMode.ALL)))
        ledger.configure(plans.map { it.id },emptySet())
        assertTrue(board().rows.isEmpty())
        assertTrue(ledger.snapshot.value.selected.isEmpty())
    }

    @Test fun startupIssuesAndManualChecksBlockReplayUntilReviewed() {
        val run = pending().first()
        ledger.mark(run,0,TaskState.FAILED)
        assertEquals(1,board().failures)
        assertTrue(board().games.first().issue!!.part == null)
        ledger.finish(run,0,true)
        ledger.finish(run,1,true)
        ledger.finish(run,2,false,"核验超时")
        val blocked = board()
        assertEquals(1,blocked.verified)
        assertEquals("核验超时",blocked.checks.single().reason)
        assertFalse(blocked.matches(listOf(run)))
        assertNull(blocked.remainingMs)
        assertEquals(1,blocked.latest?.interrupted)
        ledger.resolve(blocked.checks.single(),true)
        assertEquals(2,board().remaining)
        assertTrue(board().matches(pending()))
        assertEquals(listOf(other,last),pending().map { it.plan })
    }

    @Test fun resetAndChangedRoundCountInvalidateOldStartButton() {
        val page = board()
        now = now.plusSeconds(3600)
        assertEquals(3,board().total)
        assertFalse(page.matches(pending()))
        val run = pending().first()
        ledger.finish(run,1,true)
        val changed = first.copy(parts=listOf(first.parts.first().copy(repeatCount=3)))
        val revised = todayBoard(ledger.snapshot.value,listOf(changed),scripts,now)
        assertEquals(0,revised.verified)
        assertEquals(3,revised.checks.single().rounds)
        assertFalse(revised.matches(listOf(run)))
    }

    @Test fun forecastUsesSuccessfulRecentMediansWithMatchingRoundsIncludingLaunch() {
        ledger.configure(plans.map { it.id },setOf(first.id))
        assertNull(board().remainingMs)
        val durations = listOf(11L,15L,16L,12L,300L)
        for (seconds in durations) {
            val sample = pending().single()
            for (i in sample.items.indices) {
                ledger.mark(sample,i,TaskState.RUNNING)
                now = now.plusSeconds(seconds + i)
                ledger.finish(sample,i,true)
            }
            now = now.plusSeconds(86400)
        }
        assertEquals(48_000L,board().remainingMs)
        val today = pending().single()
        ledger.mark(today,0,TaskState.RUNNING)
        now = now.plusSeconds(3)
        assertEquals(45_000L,board().remainingMs)
        ledger.finish(today,0,true)
        ledger.mark(today,1,TaskState.RUNNING)
        assertEquals(33_000L,board().remainingMs)
        ledger.finish(today,1,true)
        ledger.finish(today,2,true)
        assertEquals(0L,board().remainingMs)
        assertTrue(pending().isEmpty())
    }
}
