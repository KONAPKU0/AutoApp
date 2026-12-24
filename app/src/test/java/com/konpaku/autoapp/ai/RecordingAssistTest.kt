package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import java.io.File
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingAssistTest {
    @get:Rule val folder = TemporaryFolder()
    private val file get() = File(folder.root, "usage.json")
    private val game = Game("test.local", "仅在本地")
    private val config = AssistOptions(cloud = true, crops = false)
    private val one = PostButton(0, "ミッション", 15000, true, true)
    private val step = Step("原名", Kind.TAP_TEXT, text = one.label, image = "secret.png")
    private val script = Script(game, "本地流程", listOf(step, step))
    private val reply = """{"suggestions":[{"id":0,"name":"前往任务"}]}"""

    @Test fun capSurvivesRestartCachePurgeFailureAndConcurrentCalls() {
        var day = 2L
        val book = RecordingLedger(file) { day }
        assertThrows(RequestLimit::class.java) { book.reserve(0) }
        val pool = Executors.newFixedThreadPool(6)
        try {
            val calls = List(16) { pool.submit<Boolean> { runCatching { book.reserve(3) }.isSuccess } }
            assertEquals(3, calls.count { it.get() })
        } finally { pool.shutdownNow() }
        book.account(2, """{"usage":{"total_tokens":304}}""")
        book.clear()
        val restarted = RecordingLedger(file) { day }
        assertEquals(304L, restarted.usage.value.tokens)
        assertThrows(RequestLimit::class.java) { restarted.reserve(3) }
        day--
        assertThrows(RequestLimit::class.java) { restarted.reserve(3) }
        day = 3
        restarted.reserve(3)
        restarted.account(2, """{"usage":{"total_tokens":12345}}""")
        assertEquals(1, restarted.usage.value.requests)
        assertEquals(0L, restarted.usage.value.tokens)
        file.writeText("broken")
        assertThrows(RequestLimit::class.java) { RecordingLedger(file).reserve(100) }
    }

    @Test fun duplicateRequestsAreReboundAndOnlyChangedButtonIsBilled() {
        val ledger = RecordingLedger(file)
        var calls = 0
        val pass = RecordingAssist(game, config, ledger) { calls++; reply }
        val both = listOf(one, one.copy(id = 1))
        val revised = pass.batch(script, both)
        assertEquals(listOf("前往任务", "前往任务"), revised.steps.map { it.name })
        assertEquals(1, calls)
        val next = RecordingAssist(game, config.copy(dailyRequests = 1), RecordingLedger(file)) {
            calls++
            """{"suggestions":[{"id":1,"name":"查看邮件"}]}"""
        }
        val changed = next.batch(script.copy(steps = listOf(step, step.copy(text = "メール"))),
            listOf(one, one.copy(id = 1, label = "メール")))
        assertEquals(listOf("前往任务", "查看邮件"), changed.steps.map { it.name })
        assertEquals(2, calls)
        val source = file.readText()
        assertFalse("ミッション" in source || game.pkg in source || step.image in source)
        val payload = postPayload(listOf(one), config)
        val key = cacheKey(game, config, payload)
        assertNotEquals(key, cacheKey(game.copy(pkg = "a.b"), config, payload))
        assertNotEquals(key, cacheKey(game, config.copy(translation = false), payload))
    }

    @Test fun capKeepsCachedSubsetAndCacheOffDoesNotReadOrWrite() {
        val book = RecordingLedger(file)
        RecordingAssist(game, config, book) { reply }.batch(script, listOf(one))
        val pass = RecordingAssist(game, config, book) { throw RequestLimit() }
        val result = pass.batch(script, listOf(one, one.copy(id = 1, timeoutMs = 35000)))
        assertTrue(pass.limited)
        assertEquals("前往任务", result.steps[0].name)
        assertEquals(step, result.steps[1])
        val disabled = RecordingAssist(game, config.copy(reuse = false), book) { throw RequestLimit() }
        assertEquals(script, disabled.batch(script, listOf(one)))
        assertTrue(disabled.limited)
        assertEquals(1, book.usage.value.hits)
        assertEquals(1, book.usage.value.entries)
        book.clear()
        assertEquals(0, RecordingLedger(file).usage.value.entries)
    }

    @Test fun malformedDecisionsCannotPopulateCache() {
        val book = RecordingLedger(file)
        for (invalid in listOf(reply.replace("0", "2"), """{"suggestions":[{"id":0,"name":"查看任务","command":"tap"}]}""")) {
            val pass = RecordingAssist(game, config, book) { invalid }
            assertTrue(runCatching { pass.batch(script, listOf(one)) }.isFailure)
        }
        assertEquals(0, book.usage.value.entries)
    }

    @Test fun textFallbackIsBoundToTheOriginalImageAndSwitches() {
        val options = config.copy(crops = true)
        val book = RecordingLedger(file)
        val button = one.copy(crop = "image-one")
        val first = RecordingAssist(game, options, book) {
            assertFalse("image-one" in it.toString())
            reply
        }
        first.batch(script, listOf(button), config)
        var calls = 0
        val second = RecordingAssist(game, options, book) { calls++; reply }
        second.batch(script, listOf(button))
        assertEquals(0, calls)
        second.batch(script, listOf(button.copy(crop = "image-two")))
        assertEquals(1, calls)
        assertFalse("image-one" in file.readText())
    }

    @Test fun routeRespectsSwitchesAndNeverGeneratesActions() {
        val ids = mapOf(0 to one.label, 1 to one.label)
        for (off in listOf(config.copy(words = false), config.copy(sequence = false),
            config.copy(cloud = false), config.copy(matching = false))) {
            assertNull(RecordingIntent.prepare(script, ids, off))
        }
        assertFalse(config.copy(diagnose = true).allowDiagnosis)
        val intent = requireNotNull(RecordingIntent.prepare(script, ids, config))
        assertFalse(game.name in intent.payload.toString() || step.image in intent.payload.toString())
        for (bad in listOf(
            """{"hints":[{"id":0,"intent":"REPEAT"}]}""",
            """{"hints":[{"id":-1,"intent":"VERIFY"}]}""",
            """{"hints":[{"id":0,"intent":"CLICK"}]}""",
            """{"hints":[{"id":0,"intent":"OPTIONAL","x":50}]}""",
            """{"hints":[{"id":0,"intent":"VERIFY"},{"id":0,"intent":"OPTIONAL"}]}""",
        )) assertTrue(runCatching { intent.parse(bad) }.isFailure)
        var calls = 0
        val pass = RecordingAssist(game, config, RecordingLedger(file)) {
            if (calls++ == 0) reply else """{"hints":[{"id":1,"intent":"OPTIONAL"}]}"""
        }
        val before = pass.batch(script, listOf(one, one.copy(id = 1)))
        val result = pass.finish(before)
        assertEquals(2, calls)
        assertTrue(result.steps[1].storedAdvice().startsWith(SEQUENCE_NOTE))
        assertEquals(before.steps, result.steps.map { it.copy(aiNote = null) })
    }

    @Test fun repeatedActionsRequireRecordedLocalEvidence() {
        fun button(name: String, destination: String) = step.copy(
            text = name, before = "a", after = "b", x = 10, y = 10,
            region = Region(0,0,20,20), outcome = Outcome(text = destination))
        val pair = listOf(button("领取", "获得道具"), button("关闭", "每日任务"))
        val sample = script.copy(steps = pair + pair)
        val intent = requireNotNull(RecordingIntent.prepare(sample, sample.steps.mapIndexed { i, s -> i to s.text }.toMap(), config))
        val notes = intent.parse("""{"hints":[{"id":0,"intent":"REPEAT"}]}""")
        assertTrue("重复" in notes.getValue(0))
        assertTrue(button("任务", "领取").simpleNavigation())
        assertFalse(button("领取", "已领取").simpleNavigation())
        assertFalse(button("任务", "任务").simpleNavigation())
    }
}
