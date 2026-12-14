package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val jp = Game("com.example.jp", "シナリオ Ａ")
    private val tw = Game("com.example.tw", "範例遊戲")
    private val launch = Script(jp, "进入主页", listOf(Step("登录")))
    private val jpJob = Script(jp, "活动奖励", listOf(Step("演示", text = "仅出现在画面里")))
    private val twJob = Script(tw, "邮件奖励", listOf(Step("收信")))
    private val scripts = listOf(launch, jpJob, twJob)
    private val now = Instant.parse("2026-12-13T20:00:00Z") // Mon 05:00 in Tokyo, Mon 04:00 in Taipei
    private val japan = FlowPlan(jp, "示例甲", launchId = launch.id, parts = listOf(
        FlowPart(jpJob.id, days = setOf(1), repeatCount = 2),
        FlowPart(jpJob.id, days = setOf(1)),
        FlowPart(jpJob.id, enabled = false),
    ))
    private val taiwan = FlowPlan(tw, "示例乙", parts = listOf(FlowPart(twJob.id, days = setOf(7))))
    private val plans = listOf(japan, taiwan)

    private fun ledger() = DailyLedger(temporary.root) { now }.apply {
        setDay(jp, GameDay("Asia/Tokyo", 5))
        setDay(tw, GameDay("Asia/Taipei", 5))
        configure(listOf(taiwan.id, japan.id), setOf(taiwan.id, japan.id))
    }

    @Test fun gameSearchNormalizesKanaWidthCaseAndSpacing() {
        val games = listOf(jp, tw)
        assertEquals(listOf(jp), gamesForQuery(games, " ｼﾅﾘｵ a "))
        assertEquals(listOf(tw), gamesForQuery(games, "Ｅxample.TW"))
        assertEquals(listOf(tw), gamesForQuery(games, " 範 例 "))
        assertSame(games, gamesForQuery(games, "　"))
    }

    @Test fun scriptSearchCombinesMetadataWithoutInspectingStepContents() {
        assertEquals(listOf(jpJob, twJob), scriptsForQuery(scripts, "奖励"))
        assertEquals(listOf(jpJob), scriptsForQuery(scripts, "example.JP　奖励"))
        assertEquals(listOf(twJob), scriptsForQuery(scripts, "邮件 範例"))
        assertTrue(scriptsForQuery(scripts, "画面里").isEmpty())
        assertSame(scripts, scriptsForQuery(scripts, "   "))
    }

    @Test fun summaryUsesQueueOrderAndPerGameResetHours() {
        val state = ledger().snapshot.value
        val summary = todaySummary(state, plans, scripts, now)
        assertEquals(TodaySummary(2, 3, 0, 0, 0, "範例遊戲 · 邮件奖励"), summary)
        assertEquals(1, todaySummary(state, plans, scripts, now.minusSeconds(1)).total)
        assertEquals(2, todaySummary(state, plans, scripts, now.plusSeconds(3600)).total)
    }

    @Test fun summaryCountsSlotsButExcludesDisabledUnselectedAndStartupSteps() {
        val ledger = ledger()
        ledger.configure(plans.map { it.id }, setOf(japan.id))
        val run = ledger.forPlan(japan, scripts)
        ledger.finish(run, 0, true)
        ledger.finish(run, 1, true)
        ledger.finish(run, 2, false)
        assertEquals(TodaySummary(1, 2, 1, 0, 1, "シナリオ Ａ · 活动奖励"),
            todaySummary(ledger.snapshot.value, plans, scripts, now))
        ledger.configure(emptyList(), emptySet())
        assertEquals(TodaySummary(0, 0, 0, 0, 0, ""), todaySummary(ledger.snapshot.value, plans, scripts, now))
    }

    @Test fun failedStartupIsVisibleAndVerifiedSlotsAreExcludedFromNext() {
        val ledger = ledger()
        ledger.finish(ledger.forPlan(taiwan, scripts), 0, true)
        ledger.mark(ledger.forPlan(japan, scripts), 0, TaskState.FAILED)
        assertEquals(TodaySummary(2, 3, 1, 1, 0, "シナリオ Ａ · 活动奖励"),
            todaySummary(ledger.snapshot.value, plans, scripts, now))
        val nextWeek = now.plusSeconds(7 * 86_400L)
        assertEquals(TodaySummary(2, 3, 0, 0, 0, "範例遊戲 · 邮件奖励"),
            todaySummary(ledger.snapshot.value, plans, scripts, nextWeek))
    }
}
