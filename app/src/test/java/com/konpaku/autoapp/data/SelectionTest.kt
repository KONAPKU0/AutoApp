package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.engine.resultMarker
import com.konpaku.autoapp.recorder.manualResult
import com.konpaku.autoapp.recorder.resultFrames
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelectionTest {
    @get:Rule val dir = TemporaryFolder()
    private val game = Game("demo.selection", "Demo")
    private val tap = Step("打开", Kind.TAP_TEXT, 70, 72, text = "任务")
    private val ready = Step("完成", Kind.WAIT_TEXT, text = "每日任务", region = Region(40, 40, 220, 160))
    private val stop = Step("结束", Kind.STOP)
    private val source = Script(game, "示例", listOf(tap, ready, stop))

    @Test fun noncontiguousSelectionUsesSourceOrderAndKeepsTheOriginalProof() {
        val chosen = source.selection(linkedSetOf(2, 0))
        assertEquals(listOf(tap.name, stop.name), chosen.map { it.name })
        assertEquals(tap.resultMarker(ready), chosen.first().outcome)
        assertNull(source.steps.first().outcome)
        for (step in listOf(tap.copy(verifyResult = false), tap.copy(breakAfter = true))) {
            assertNull(source.copy(steps = listOf(step, ready)).selection(setOf(0)).first().outcome)
        }
        val explicit = tap.copy(outcome = Outcome(text = "其他"))
        assertEquals(explicit, source.copy(steps = listOf(explicit, ready)).selection(setOf(0)).first())
        assertTrue(runCatching { source.selection(setOf(3)) }.isFailure)
        assertTrue(runCatching { source.selection(emptySet()) }.isFailure)
    }

    @Test fun pasteCopiesNestedAssetsEvenIfTheSourceWasRemoved() {
        val store = Store(dir.newFolder("store"))
        val clipboard = StepClipboard(dir.newFolder("clipboard"))
        val region = Region(10, 20, 200, 100)
        val variant = ImageMarker("alternate.png", region)
        val picture = tap.copy(image = "target.png", before = "before.jpg", after = "frame-capture.png",
            frames = listOf("frame-1-300.jpg", "frame-1-900.jpg"),
            outcome = Outcome(image = "marker.png", variants = listOf(variant)), manual = true)
        val guard = Step("分支", Kind.IF, image = "target.png", otherwiseImage = "marker.png",
            yes = listOf(picture), no = listOf(ready.copy(variants = listOf(variant))))
        val from = source.copy(steps = listOf(guard, stop))
        val into = Script(game.copy(name = "改名"), "目标", listOf(ready, stop))
        val names = listOf("target.png", "before.jpg", "frame-capture.png", "frame-1-300.jpg",
            "frame-1-900.jpg", "marker.png", "alternate.png")
        names.forEach { store.snapshot(from, it, it.toByteArray()) }
        store.snapshot(into, "target.png", "existing".toByteArray())
        store.save(from)
        store.save(into)
        clipboard.copy(store, from, setOf(0))
        assertTrue(clipboard.accepts(into))
        assertEquals(1, clipboard.size)
        store.delete(from)
        val pasted = clipboard.paste(store, into, 1)
        checkScript(pasted, 1, null)
        assertEquals(listOf(ready.name, guard.name, stop.name), pasted.steps.map { it.name })
        val added = pasted.steps[1]
        val child = added.yes.single()
        assertTrue(child.manual)
        assertTrue(manualResult(child.after))
        assertFalse(child.frames.any(::manualResult))
        assertEquals(child.after, resultFrames(pasted.copy(steps = added.yes), 0).first().first)
        assertEquals(child.image, added.image)
        assertEquals(child.outcome!!.image, added.otherwiseImage)
        assertEquals(child.outcome.variants, added.no.single().variants)
        val paths = listOf(child.image, child.before, child.after) + child.frames +
            listOf(child.outcome.image, child.outcome.variants.single().image)
        assertEquals(names, paths.map { store.file(pasted, it).readText() })
        assertEquals("existing", store.file(into, "target.png").readText())
        store.save(pasted)
        assertEquals(into, store.restore(pasted, store.revisions(pasted).first()))
        val fork = clipboard.paste(store, into, 0, newName = "另存")
        assertNotEquals(into.id, fork.id)
        assertEquals("另存", fork.name)
        assertEquals(guard.name, fork.steps.single().name)
        assertEquals("target.png", store.file(fork, fork.steps.single().image).readText())
    }

    @Test fun pastingIntoAnExistingWaitPairDoesNotRedirectEitherTap() {
        val store = Store(dir.newFolder("store"))
        val clipboard = StepClipboard(dir.newFolder("clipboard"))
        val extra = tap.copy(name = "旁路", text = "活动")
        clipboard.copy(store, source.copy(steps = listOf(extra)), setOf(0))
        val revised = clipboard.paste(store, source, 1)
        assertEquals(tap.resultMarker(ready), revised.steps[0].outcome)
        assertTrue(revised.steps[1].breakAfter)
        assertNull(revised.steps[1].resultMarker(ready))
        assertEquals(listOf(ready, stop), revised.steps.drop(2))
        checkScript(revised, 1, null)
    }

    @Test fun movingOrDeletingAnIntermediateStepKeepsCompletionChecksLocal() {
        val other = ready.copy(text = "另一个主页")
        val original = source.copy(steps = listOf(tap, ready, other))
        val deleted = original.changeSelected(setOf(1)) { null }
        assertEquals(tap.resultMarker(ready), deleted.steps.first().resultMarker(other))
        val moved = original.move(1, 2)
        assertEquals(tap.resultMarker(ready), moved.steps.first().resultMarker(other))
        val noProof = original.copy(steps = listOf(tap, stop, other))
        assertNull(noProof.selection(setOf(0, 2)).first().resultMarker(other))
        assertNull(noProof.changeSelected(setOf(1)) { null }.steps.first().resultMarker(other))
    }

    @Test fun clipboardRejectsWrongGameOrResolutionAndFailedCopyKeepsTheLastFragment() {
        val store = Store(dir.newFolder("store"))
        val clipboard = StepClipboard(dir.newFolder("clipboard"))
        assertFalse(clipboard.accepts(source))
        assertTrue(runCatching { clipboard.paste(store, source, 0) }.isFailure)
        clipboard.copy(store, source, setOf(1))
        val missing = source.copy(steps = listOf(tap.copy(image = "missing.png")))
        assertTrue(runCatching { clipboard.copy(store, missing, setOf(0)) }.isFailure)
        for (g in listOf(game.copy(pkg = "demo.other"), game.copy(width = 720), game.copy(height = 1080),
            game.copy(dpi = 320))) {
            val other = source.copy(game = g)
            assertFalse(clipboard.accepts(other))
            assertTrue(runCatching { clipboard.paste(store, other, 0) }.isFailure)
        }
        assertTrue(runCatching { clipboard.paste(store, source, 4) }.isFailure)
        assertEquals(ready, clipboard.paste(store, source, 3).steps.last())
    }

    @Test fun bulkEditsOnlyTouchChosenRowsAndCannotDeleteEverything() {
        val indices = setOf(0, 2)
        val disabled = source.changeSelected(indices) { it.copy(enabled = false) }
        assertEquals(listOf(false, true, false), disabled.steps.map { it.enabled })
        assertEquals(listOf(true, false, true), disabled.steps.map { it.manual })
        val revised = disabled.changeSelected(indices) { it.copy(enabled = true, delayMs = 700, timeoutMs = 18000) }
        assertTrue(revised.steps.all { it.enabled })
        assertEquals(ready, revised.steps[1])
        assertEquals(700L, revised.steps.first().delayMs)
        assertEquals(18000L, revised.steps.last().timeoutMs)
        assertEquals(listOf(ready), revised.changeSelected(indices) { null }.steps)
        assertTrue(runCatching { source.changeSelected(setOf(0, 1, 2)) { null } }.isFailure)
        assertTrue(runCatching { source.changeSelected(setOf(-1)) { null } }.isFailure)
    }

    @Test fun undoRedoTrackOnlyTheDisplayedRevisionAndClearOnNewEdits() {
        val history = EditStack()
        val disabled = source.changeSelected(setOf(1)) { it.copy(enabled = false) }
        val removed = disabled.changeSelected(setOf(2)) { null }
        history.record(source, disabled)
        history.record(disabled, removed)
        assertNull(history.undo(source))
        assertEquals(disabled, history.undo(removed))
        history.record(removed, disabled, -1)
        assertEquals(source, history.undo(disabled))
        assertEquals(removed, history.redo(disabled))
        history.record(disabled, removed, 1)
        assertNull(history.redo(removed))
        history.record(removed, disabled, -1)
        val fork = disabled.copy(name = "新修改")
        history.record(disabled, fork)
        assertNull(history.redo(fork))
        val different = Script(game, "其他脚本", listOf(stop))
        val changed = different.copy(name = "其他修改")
        history.record(different, changed)
        history.record(changed, different, -1)
        assertNull(history.undo(different))
        assertEquals(changed, history.redo(different))
    }

    @Test fun editHistoryHasABoundedDepth() {
        val history = EditStack()
        val versions = (0..13).map { source.copy(name = "版本 $it") }
        versions.zipWithNext().forEach { (a, b) -> history.record(a, b) }
        for (i in 13 downTo 4) {
            assertEquals(versions[i-1], history.undo(versions[i]))
            history.record(versions[i], versions[i-1], -1)
        }
        assertNull(history.undo(versions[3]))
    }
}
