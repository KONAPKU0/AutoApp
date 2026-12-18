package com.konpaku.autoapp.data

import com.konpaku.autoapp.ai.LiveChoice
import com.konpaku.autoapp.ai.LiveHint
import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.engine.popupDigest
import com.konpaku.autoapp.recorder.persist
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewHintTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { Store(temp.newFolder()) }
    private val area = Region(10, 20, 160, 120)
    private val box = Region(20, 30, 130, 94)
    private val mask = MaskGrid.empty.rectangle(.1f, .1f, .35f, .45f).encode()
    private val text = ReviewChoice("包含「代行」", area, Enhancement(gray = true), text = "代行", fuzzy = true)
    private val png = ReviewChoice("用遮罩图片", area, Enhancement(mask = mask), box = box, image = "hint.png")
    private val hint = ReviewHint("识别到「代行40」", listOf(text, png))
    private val original = Step(
        "日常", x = 64, y = 72, delayMs = 2200, timeoutMs = 9000, onTimeout = TimeoutAction.SKIP_NEXT,
        skipCount = 2, outcome = Outcome("完成"), reviewHint = hint,
    )
    private val script = Script(Game("demo.sample", "演示"), "测试", listOf(original))

    @Test fun reorderingOrWrappingIdenticalTapsKeepsEachReminderIndependent() {
        val group = Step("条件", Kind.IF, yes = listOf(original), no = listOf(
            Step("重复", Kind.LOOP, yes = listOf(original, original))))
        val edited = script.copy(steps = listOf(group, Step("其他"))).move(0, 1)
        val items = edited.deferredReviews()
        assertEquals(3, items.size)
        assertEquals("第 2 步 › 否则 · 第 1 步 › 循环 · 第 2 步", items.last().path)
        val resolved = items.last().resolve(text)
        assertEquals(group.yes, resolved.yes)
        assertEquals(listOf(original, text.applyTo(original)), resolved.no.single().yes)
        assertEquals(2, edited.copy(steps = listOf(resolved)).deferredReviews().size)
    }

    @Test fun confirmingAnExistingTargetOnlyChangesTheReviewMetadata() {
        val task = script.deferredReviews().single()
        val kept = task.resolve(null)
        assertEquals(original.copy(reviewHint = null), kept)
        assertEquals(script.popupDigest(), script.copy(steps = listOf(kept)).popupDigest())
        assertNotEquals(script.popupDigest(), script.copy(steps = listOf(task.resolve(text))).popupDigest())
    }

    @Test fun savesOriginalOptionsAndBytesOnWorkingCopyOnly() {
        val raw = script.copy(steps = listOf(original.copy(reviewHint = null)))
        store.saveRaw(raw)
        val bytes = byteArrayOf(11, 22, 33)
        val live = LiveHint(0, hint.detail, listOf(
            LiveChoice(text.caption, area, text.enhance, text.text, fuzzy = true),
            LiveChoice(png.caption, area, png.enhance, box = box, template = bytes),
        ))
        val saved = live.persist(raw, store)
        store.save(raw.copy(steps = listOf(original.copy(reviewHint = saved))))
        val reloaded = Store(store.root).scripts().single()
        val note = requireNotNull(reloaded.steps.single().reviewHint)
        val asset = note.choices.last().image
        assertEquals(hint.copy(choices = listOf(text, png.copy(image = asset))), note)
        assertArrayEquals(bytes, store.file(reloaded, asset).readBytes())
        assertEquals(raw, store.raw(reloaded))
        checkScript(reloaded, 1, null)
    }

    @Test fun oldStepsAndInformationalPromptsNeedNoCandidates() {
        assertNull(Json.decodeFromString<Step>("""{"name":"点击"}""").reviewHint)
        val note = LiveHint(0, "仍在加载").persist(script, store)
        val pending = script.copy(steps = listOf(original.copy(reviewHint = note)))
        checkScript(pending, 1, null)
        store.save(pending)
        assertEquals(ReviewHint("仍在加载"), Store(store.root).scripts().single().steps.single().reviewHint)
    }

    @Test fun choosingOnlyReplacesTheTargetAndNeverReusesStaleFallbacks() {
        val fromImage = original.copy(kind = Kind.TAP_IMAGE, image = "old.png", templateBox = box, enhance = png.enhance)
        val selected = text.applyTo(fromImage)
        assertEquals(original.copy(kind = Kind.TAP_TEXT, text = "代行", region = area, enhance = text.enhance,
            manual = true, allowRetry = false, reviewHint = null), selected)
        val fromText = original.copy(kind = Kind.TAP_TEXT, text = "代行40")
        assertEquals(original.copy(kind = Kind.TAP_IMAGE, image = "hint.png", region = area, templateBox = box,
            fuzzy = false, enhance = png.enhance, manual = true, allowRetry = false, reviewHint = null), png.applyTo(fromText))
        assertThrows(IllegalArgumentException::class.java) { png.applyTo(selected) }
        assertThrows(IllegalArgumentException::class.java) { text.copy(text = "邮箱").applyTo(original) }
    }

    @Test fun malformedOrUnsafeSuggestionsAreRejectedBeforeUseOrImport() {
        for (bad in listOf(png.copy(image = "../hint.png"), png.copy(box = Region(15, 25, 28, 40)),
            png.copy(box = null), text.copy(text = "确认"), text.copy(text = "充值"), text.copy(text = "通信中"),
            text.copy(text = "代行|退出"), text.copy(area = Region(0, 0, 20, 30)))) {
            val step = original.copy(reviewHint = hint.copy(choices = listOf(bad)))
            assertThrows(IllegalArgumentException::class.java) { bad.applyTo(step) }
            assertThrows(IllegalArgumentException::class.java) { checkScript(script.copy(steps = listOf(step)), 1, null) }
        }
        val outside = text.copy(area = area.copy(right = script.game.width + 1))
        val step = original.copy(reviewHint = hint.copy(choices = listOf(outside)))
        assertThrows(IllegalArgumentException::class.java) { checkScript(script.copy(steps = listOf(step)), 1, null) }
    }

    @Test fun pasteSpliceAndHistoryKeepIndependentCopiesOfDeferredImages() {
        val bytes = byteArrayOf(1, 2, 3)
        store.snapshot(script, png.image, bytes)
        store.save(script)
        val clipboard = StepClipboard(temp.newFolder())
        clipboard.copy(store, script, setOf(0))
        val target = Script(script.game, "目标", emptyList())
        val inserted = store.splice(target, 0, 0, script)
        store.snapshot(script, png.image, byteArrayOf(4))
        val restored = store.restore(script, store.revisions(script).single())
        val pasted = clipboard.paste(store, target, 0)
        for (item in listOf(inserted, pasted, restored)) {
            val step = item.steps.single()
            val choice = step.reviewHint!!.choices.last()
            assertNotEquals(png.image, choice.image)
            assertEquals(png.copy(image = choice.image), choice)
            assertArrayEquals(bytes, store.file(item, choice.applyTo(step).image).readBytes())
        }
    }

    @Test fun archiveRoundTripIncludesOnlyReferencedSuggestionsEvenInNestedSteps() {
        val nested = script.copy(steps = listOf(Step("循环", Kind.LOOP, yes = listOf(original))))
        store.saveGames(listOf(script.game))
        store.save(nested)
        store.snapshot(nested, png.image, byteArrayOf(17))
        store.snapshot(nested, "unused.png", byteArrayOf(18))
        fun archive(db: Store) = LibraryArchive(db, DailyLedger(File(db.root, "ledger")))
        val bytes = ByteArrayOutputStream()
        archive(store).export(bytes)
        val dst = Store(temp.newFolder())
        val reader = archive(dst)
        reader.inspect(bytes.toByteArray().inputStream()) { assertArrayEquals(byteArrayOf(17), it.readBytes()) }
            .use { reader.install(it) }
        assertEquals(nested, dst.scripts().single())
        assertArrayEquals(byteArrayOf(17), dst.file(nested, png.image).readBytes())
        assertFalse(dst.file(nested, "unused.png").exists())
    }
}
