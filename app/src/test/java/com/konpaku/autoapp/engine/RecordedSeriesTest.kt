package com.konpaku.autoapp.engine

import com.konpaku.autoapp.ai.AssistOptions
import com.konpaku.autoapp.ai.loopPayload
import com.konpaku.autoapp.ai.parseLoopIntent
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.recorder.recordingPlan
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RecordedSeriesTest {
    private fun tap(text: String, marker: String, y: Int) =
        Step("localTitle", Kind.TAP_TEXT, 160, y, text = text, image = "private-$y.png",
            delayMs = y.toLong(), before = "start-$y.jpg", after = "end-$y.jpg",
            region = Region(90,y-40,320,y+40), templateBox = Region(120,y-10,190,y+10),
            outcome = Outcome(marker))
    private val back = tap("閉じる", "Mission", 550)
    private val a = tap("受け取る","Gift",120)
    private val b = tap("受取","Gift",230)
    private val c = tap("受取","Gift",340)
    private fun script(vararg steps: Step) = Script(Game("test.private", "private"),"private",steps.toList())
    private val source = script(a,back,b,back,c,back)

    @Test fun preservesEachPositionAndResultOnceAndChecksTheRevision() {
        val series = source.recordingPlan(null).series.single()
        assertEquals(LoopIntent.CLAIM, series.goal)
        assertEquals(3,series.rounds)
        val revised = series.applyTo(source, 3, ALL_CLAIMED)
        assertEquals(revised,Json.decodeFromString<Script>(Json.encodeToString(revised)))
        val loop = revised.steps.single()
        assertEquals(2,loop.demonstratedWidth)
        assertEquals(1,loop.count)
        assertEquals(source.steps.map { it.y to it.delayMs },loop.yes.map { it.y to it.delayMs })
        assertEquals(source.steps.map { it.outcome },loop.yes.map { it.outcome })
        assertTrue(loop.yes.all { !it.fuzzy && !it.allowRetry && it.image.isBlank() &&
            it.templateBox == null && it.onTimeout == TimeoutAction.PAUSE })
        assertEquals(4,series.applyTo(source,2,"").steps.single().yes.size)
        for (bad in listOf(1,4)) assertThrows(IllegalArgumentException::class.java) { series.applyTo(source,bad,"") }
        assertThrows(IllegalArgumentException::class.java) { series.applyTo(source.copy(name="changed"),3,"") }
        assertTrue(source.recordingPlan(null) { !it.startsWith("start") }.series.isEmpty())
    }

    @Test fun keepsSurroundingStepsAndForbidsClaimExitsForNavigation() {
        val start = Step("等待", Kind.WAIT_TEXT, text = "Start")
        val end = Step("结束", Kind.STOP)
        val nav = script(start,tap("任务","Mission",220),back,tap("任务","Mission",320),back,end)
        val series = nav.recordingPlan(null).series.single()
        assertEquals(LoopIntent.NAVIGATE,series.goal)
        val revised = series.applyTo(nav,2,"").steps
        assertEquals(listOf(start,end),listOf(revised.first(),revised.last()))
        assertNull(revised[1].exitGuard(revised[1].yes.first()))
        assertThrows(IllegalArgumentException::class.java) { series.applyTo(nav,2,ALL_CLAIMED) }
    }

    @Test fun requiresOneDistinctPositiveGlobalMarkerAndStableFrames() {
        val series = source.recordedSeries().single()
        for (exit in listOf(ALL_CLAIMED, NONE_AVAILABLE)) {
            val loop = series.applyTo(source,3,exit).steps.single()
            val gate = requireNotNull(loop.exitGuard(loop.yes[2]))
            assertEquals(Kind.IF,gate.kind)
            assertTrue(gate.stableObservation)
            assertTrue(matchesText(b.text,gate.text))
            assertTrue(matchesText("Claim all",gate.text))
            assertEquals(TimeoutAction.PAUSE,gate.onTimeout)
            assertFalse(matchesText("已领取", gate.otherwiseText))
            assertFalse(matchesText("Loading", gate.otherwiseText))
        }
        assertTrue(matchesText("All claimed",ALL_CLAIMED))
        assertTrue(matchesText("已全部領取",ALL_CLAIMED))
        assertTrue(matchesText("すべて受取済み",ALL_CLAIMED))
        assertTrue(matchesText("暂无可领取奖励",NONE_AVAILABLE))
        assertThrows(IllegalArgumentException::class.java) { series.applyTo(source,3,"已领取") }
    }

    @Test fun rejectsConsumablesUnconfirmedRepeatedTapsAndAlteredScripts() {
        for (bad in listOf(a.copy(text = "Buy"), a.copy(name = "消耗体力"), a.copy(text = "确认"),
            a.copy(name = "掃蕩"), a.copy(name = "充值"), a.copy(outcome = null), a.copy(region = null),
            a.copy(enabled = false), a.copy(verifyResult = false), a.copy(onTimeout = TimeoutAction.SKIP_STEP),
            a.copy(breakAfter = true), a.copy(outcome = Outcome("Loading")))) {
            assertTrue(script(bad,back,bad,back).recordedSeries().isEmpty())
        }
        assertTrue(script(a,a,a,a).recordedSeries().isEmpty())
        assertTrue(script(a,back,b,back.copy(outcome = Outcome("Wrong"))).recordedSeries().isEmpty())
        val loop = source.recordedSeries().single().applyTo(source,2,"").steps.single()
        for (bad in listOf(loop.copy(count=2),loop.copy(demonstratedWidth=0x7fffffff),
            loop.copy(yes=loop.yes.dropLast(1)), loop.copy(yes=loop.yes + listOf(a,back)))) {
            assertThrows(IllegalArgumentException::class.java) { checkScript(script(bad),1,null) }
        }
    }

    @Test fun aiCannotSetStepsCommandsOrLimitsAndDoesNotReceiveRawLabels() {
        val series = source.recordedSeries().single()
        val config = AssistOptions(cloud=true)
        val payload = loopPayload(series,config).toString()
        for (secret in listOf("private","localTitle","Gift","Mission","受け取る","550","end-"))
            assertFalse(payload.contains(secret))
        assertThrows(IllegalArgumentException::class.java) { loopPayload(series, config.copy(words=false)) }
        assertThrows(IllegalArgumentException::class.java) { loopPayload(series, config.copy(cloud=false)) }
        assertEquals(LoopIntent.CLAIM,parseLoopIntent("""{"intent":"CLAIM"}"""))
        for (invalid in listOf("""{"intent":"CLAIM","count":99}""","""{"intent":"RUN"}""",
            """{"intent":"CLAIM","command":"execute"}""","{}","bad")) {
            assertTrue(runCatching { parseLoopIntent(invalid) }.isFailure)
        }
    }
}
