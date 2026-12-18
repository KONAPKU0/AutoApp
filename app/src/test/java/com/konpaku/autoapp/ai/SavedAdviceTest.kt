package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.popupDigest
import com.konpaku.autoapp.recorder.persist
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SavedAdviceTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { Store(temp.newFolder()) }
    private val step = Step("示例", Kind.TAP_TEXT, x = 60, y = 48, text = "デイリー",
        image = "target.png", outcome = Outcome(text = "報酬"))
    private val source = Script(Game("example.demo", "示例"), "演示", listOf(step))
    private val detail = "按钮含义 · 每日任务"
    private val annotated = source.withAdvice(mapOf(0 to detail))

    @Test fun onlyLocalLabelsAndValidatedTranslationsSurviveReopening() {
        val notes = mutableMapOf<Int, String>()
        val reply = """{"suggestions":[{"id":0,"name":"打开任务","mode":"image",
            "translation":"每日任务","resultIndex":1,"resultTranslation":"任务奖励"}]}"""
        val optimized = Suggestions.apply(source, setOf(0), reply,
            choices = mapOf(0 to listOf("報酬"))) { i, text -> notes[i] = text }
        store.save(optimized.withAdvice(notes))
        val loaded = Store(store.root).scripts().single().steps.single()
        assertEquals(Kind.TAP_IMAGE, loaded.kind)
        assertEquals("$detail  ·  建议核对「報酬」（任务奖励）", loaded.storedAdvice())
        assertEquals(optimized.steps.single(), loaded.copy(aiNote = null))
        assertFalse("resultIndex" in store.file(source,"script.json").readText())
        assertEquals("", Json.decodeFromString<Step>("""{"name":"原有步骤"}""").storedAdvice())
    }

    @Test fun reminderFollowsStepThroughEditsAndDoesNotChangePopupConfirmation() {
        val first = annotated.steps.single().copy(name = "改名", delayMs = 300, manual = true,
            timeoutMs = 20_000, onTimeout = TimeoutAction.SKIP_STEP)
        val shifted = annotated.copy(name = "新脚本名", steps = listOf(first, Step("下一步"))).move(0, 1)
        assertEquals("", shifted.steps.first().storedAdvice())
        assertEquals(detail, shifted.steps.last().storedAdvice())
        assertEquals(source.popupDigest(), annotated.popupDigest())
        val nested = source.copy(steps = listOf(Step("循环", Kind.LOOP, yes = listOf(step))))
        assertEquals(nested.popupDigest(), nested.copy(steps = listOf(
            nested.steps.single().copy(yes = annotated.steps))).popupDigest())
    }

    @Test fun anyChangedRecognitionEvidenceMarksOldNotesAsStale() {
        val first = annotated.steps.single()
        for (changed in listOf(first.copy(text = "菜单"), first.copy(image = "new.png"),
                first.copy(x = 61), first.copy(outcome = null), first.copy(verifyResult = false),
                first.copy(enhance = Enhancement(gray = true)), first.copy(after = "different.jpg"))) {
            assertTrue(changed.storedAdvice().startsWith("已过期"))
        }
        assertEquals(detail, first.copy(x = 61).copy(x = 60).storedAdvice())
    }

    @Test fun copiedTemplatesKeepCurrentNotesButNeverReviveStaleOnes() {
        val item = annotated.steps.single()
        val wrapped = source.copy(steps = listOf(Step("循环", Kind.LOOP,
            yes = listOf(item, item.copy(text = "修改过的目标")))))
        store.snapshot(wrapped, step.image, byteArrayOf(1, 2, 3))
        val clipboard = StepClipboard(temp.newFolder())
        clipboard.copy(store, wrapped, setOf(0))
        val dest = Script(source.game, "新脚本", emptyList())
        val pasted = clipboard.paste(store, dest, 0).steps.single().yes
        assertNotEquals(step.image, pasted.first().image)
        assertEquals(detail, pasted.first().storedAdvice())
        assertTrue(pasted.last().storedAdvice().startsWith("已过期"))
    }

    @Test fun autoCollectionIsOptInAndAllowsInformationalLoadingPrompts() {
        assertFalse(AssistOptions().collectMissed)
        assertFalse(Json.decodeFromString<AssistOptions>("""{"eachTap":true}""").collectMissed)
        val prompt = LiveHint(0, "仍在加载", needsReview = true)
        val reminder = prompt.persist(source, store, ReviewSource.TIMEOUT)
        assertTrue(reminder.choices.isEmpty())
        assertEquals(ReviewSource.TIMEOUT, reminder.source)
        assertEquals(ReviewSource.MANUAL, Json.decodeFromString<ReviewHint>("""{"detail":"保留"}""").source)
        store.save(source.copy(steps = listOf(step.copy(reviewHint = reminder))))
        assertEquals(reminder, Store(store.root).scripts().single().steps.single().reviewHint)
    }
}
