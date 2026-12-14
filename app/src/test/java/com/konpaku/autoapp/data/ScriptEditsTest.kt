package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.checkScript
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptEditsTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { Store(folder.root) }
    private val game = Game("test.local", "示例")
    private val open = Step("打开任务", Kind.TAP_TEXT, text = "任务")
    private val claim = Step("领奖", Kind.TAP_TEXT, text = "领取")
    private val back = Step("返回", Kind.TAP_TEXT, text = "返回")
    private val script = Script(game, "测试", listOf(open, claim, back))

    @Test fun orderingAndLegacyEnablement() {
        assertTrue(Json.decodeFromString<Step>("""{"name":"旧录制"}""").enabled)
        val moved = script.move(2, 0)
        assertEquals(listOf(back, open, claim), moved.steps)
        assertEquals(script, moved.move(0, 2))
        val disabled = moved.copy(steps = moved.steps + open.copy(enabled = false))
        store.save(disabled)
        assertEquals(disabled, Store(folder.root).scripts().single())
        assertThrows(IllegalArgumentException::class.java) { script.move(-1, 2) }
    }

    @Test fun conditionalRangeHasTwoObservedPathsAndRetainsTheRest() {
        val guarded = script.guardRange(1, 1, "领取|一键领取", "已领取")
        checkScript(guarded, 1, null)
        val step = guarded.steps[1]
        assertEquals(Kind.IF, step.kind)
        assertEquals("已领取", step.otherwiseText)
        assertEquals(listOf(claim), step.yes)
        assertTrue(step.no.isEmpty())
        assertEquals(open, guarded.steps.first())
        assertEquals(back, guarded.steps.last())
        val alternate = script.guardRange(1, 1, "受取", "受取済", 1)
        assertEquals(listOf(back), alternate.steps.last().no)
        assertEquals(2, alternate.steps.size)
        assertFalse(validPair("Present|Gifts", "ＧＩＦＴＳ"))
        assertFalse(validPair("领取", ""))
        assertFalse(validPair("确定", "未领取"))
        assertThrows(IllegalArgumentException::class.java) { script.guardRange(1, 3, "领取", "已领取") }
        assertThrows(IllegalArgumentException::class.java) { script.guardRange(0, 2, "领取", "已领取", 2) }
    }

    @Test fun replaceRangeRebasesNestedAssetsAndKeepsRawAndSourceSeparate() {
        store.saveRaw(script)
        store.save(script)
        val alt = open.copy(image = "target-0.png", before = "before-0.jpg", after = "after-0.jpg",
            outcome = Outcome(image = "result.png"))
        val branch = Step("分支", Kind.IF, image = "target-0.png", otherwiseImage = "other.png",
            yes = listOf(alt), no = listOf(back))
        val draft = Script(game, "片段", listOf(branch, alt))
        store.snapshot(script, "target-0.png", byteArrayOf(0))
        listOf("target-0.png", "before-0.jpg", "after-0.jpg", "result.png", "other.png")
            .forEachIndexed { i, file -> store.snapshot(draft, file, byteArrayOf((i + 1).toByte())) }
        val merged = store.splice(script, 1, 1, draft)
        store.save(merged)
        store.delete(draft)
        assertEquals(script.id, merged.id)
        assertEquals(script.name, merged.name)
        assertEquals(script, store.raw(merged))
        assertEquals(4, merged.steps.size)
        assertEquals(back, merged.steps.last())
        val replacement = merged.steps[1]
        val click = merged.steps[2]
        assertEquals(click, replacement.yes.single())
        assertEquals(replacement.image, click.image)
        assertNotEquals(alt.image, click.image)
        listOf("target-0.png", click.image, click.before, click.after, click.outcome!!.image, replacement.otherwiseImage)
            .forEachIndexed { i, name -> assertArrayEquals(byteArrayOf(i.toByte()), store.file(merged, name).readBytes()) }
        assertEquals(script, store.restore(merged, store.revisions(merged).single()))
    }

    @Test fun insertingAtBothEndsAndRejectingWrongGameOrMissingCapture() {
        val one = Script(game, "片段", listOf(open))
        assertEquals(listOf(open) + script.steps, store.splice(script, 0, 0, one).steps)
        assertEquals(script.steps + open, store.splice(script, 3, 0, one).steps)
        assertThrows(IllegalArgumentException::class.java) { store.splice(script, 3, 1, one) }
        assertThrows(IllegalArgumentException::class.java) { store.splice(script, 1, 0, one.copy(steps = emptyList())) }
        assertThrows(IllegalArgumentException::class.java) { store.splice(script, 0, 1, one.copy(game = game.copy(dpi = 200))) }
        val missing = one.copy(steps = listOf(open.copy(image = "lost.png")))
        assertThrows(IllegalArgumentException::class.java) { store.splice(script, 0, 1, missing) }
        assertThrows(IllegalArgumentException::class.java) {
            store.splice(script, 0, 1, one.copy(steps = listOf(open.copy(before = "../other.png"))))
        }
    }

    @Test fun revisionRestoresBytesEvenWhenAnalyzerOverwritesBeforeSave() {
        val original = script.copy(steps = listOf(open.copy(image = "target-0.png", outcome = Outcome(image = "outcome-0.png"))))
        val edited = original.copy(name = "重识别")
        store.snapshot(original, "target-0.png", byteArrayOf(11))
        store.snapshot(original, "outcome-0.png", byteArrayOf(12))
        store.save(original)
        store.snapshot(original, "target-0.png", byteArrayOf(21))
        store.snapshot(original, "outcome-0.png", byteArrayOf(22))
        store.save(edited)
        val reload = Store(folder.root)
        val restored = reload.restore(edited, reload.revisions(edited).single())
        assertEquals(original.name, restored.name)
        val old = restored.steps.single()
        assertArrayEquals(byteArrayOf(11), reload.file(restored, old.image).readBytes())
        assertArrayEquals(byteArrayOf(12), reload.file(restored, old.outcome!!.image).readBytes())
        assertArrayEquals(byteArrayOf(21), reload.file(edited, "target-0.png").readBytes())
        reload.save(restored)
        val redo = reload.restore(restored, reload.revisions(restored).first())
        assertEquals(edited.name, redo.name)
        assertArrayEquals(byteArrayOf(22), reload.file(redo, redo.steps.single().outcome!!.image).readBytes())
    }

    @Test fun historyIsBoundedAndANoopIsNotAnEdit() {
        store.save(script)
        store.save(script)
        assertTrue(store.revisions(script).isEmpty())
        repeat(20) { store.save(script.copy(name = "第$it 版")) }
        val revisions = store.revisions(script)
        assertEquals(12, revisions.size)
        assertEquals("第18 版", revisions.first().name)
        assertEquals("第7 版", revisions.last().name)
        assertTrue(revisions.zipWithNext().all { (a, b) -> a.time > b.time })
    }

    @Test fun croppingPreservesTheOriginalTouchAtScreenEdges() {
        val corner = open.copy(x = 5, y = 15)
        assertNull(Region(50, 50, 100, 70).aroundTap(corner, game))
        val selected = Region(0, 0, 44, 25)
        val box = requireNotNull(selected.aroundTap(corner, game))
        assertEquals(Region(0, 0, 78, 30), box)
        assertEquals(Region(0, 0, 110, 62), box.padded(game))
        val end = open.copy(x = 1274, y = 710)
        val right = requireNotNull(Region(1200, 697, 1278, 720).aroundTap(end, game))
        assertEquals(1280, right.right)
        assertEquals(720, right.bottom)
    }
}
