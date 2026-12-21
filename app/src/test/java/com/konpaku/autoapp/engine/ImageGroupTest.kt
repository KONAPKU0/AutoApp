package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageGroupTest {
    @get:Rule val folder = TemporaryFolder()
    private val game = Game("example.icons","Demo")
    private val box = Region(10,40,60,80)
    private val group = ImageGroup(box, listOf("night.png"), WordAnchor("任务",68,2))
    private val tap = Step("图标", Kind.TAP_IMAGE,x=30,y=52,image="day.png",templateBox=box,imageGroup=group)
    private val wait = tap.copy(kind=Kind.WAIT_IMAGE)
    private val script = Script(game,"Demo",listOf(tap,wait))

    @Test fun groupCannotSupplyCoordinatesToOtherKindsOrContainUntrustedFiles() {
        checkScript(script,1,null)
        for (invalid in listOf(tap.copy(kind=Kind.TAP),tap.copy(templateBox=null),
            tap.copy(imageGroup=group.copy(extra=listOf("../sample.png"))),
            tap.copy(imageGroup=group.copy(extra=listOf("day.png"))),
            tap.copy(imageGroup=group.copy(extra=List(4) { "t$it.png" })),
            tap.copy(imageGroup=group.copy(anchor=WordAnchor("Loading",0,0))),
            tap.copy(imageGroup=group.copy(anchor=WordAnchor("任务",999,0)))))
            assertThrows(IllegalArgumentException::class.java) { checkScript(script.copy(steps=listOf(invalid)),1,null) }
        assertFalse(tap.copy(region=box,before="start.jpg",outcome=Outcome(text="任务")).canCalibrateIcon())
    }

    @Test fun editorPreservesGroupAndClearsItWhenReplacingThePrimary() {
        val rule = RecognitionRule.target(tap)
        assertEquals(tap,rule.applyTarget(tap))
        assertEquals(group,tap.resultMarker(wait)?.imageGroup)
        assertEquals(group,script.livePoint(1,wait,false)?.marker?.imageGroup)
        assertNull(rule.withGroup(emptyList(),null).applyTarget(tap).imageGroup)
        assertNull(rule.withImage(Replacement("new.png",box,byteArrayOf()),box).applyTarget(tap).imageGroup)
        assertNull(rule.switchMode(MatchMode.TEXT).applyTarget(tap).imageGroup)
    }

    @Test fun crossScriptCopyRebindsExtraImagesEvenInAnInheritedOutcome() {
        val store = Store(folder.root)
        val source = script.copy(steps=listOf(tap.copy(outcome=tap.resultMarker(wait))))
        val target = Script(game,"Other",listOf(Step("等待",Kind.WAIT_TEXT,text="任务")))
        store.snapshot(source,"day.png",byteArrayOf(1))
        store.snapshot(source,"night.png",byteArrayOf(2))
        assertTrue(source.audit { it != "night.png" }.issues.any { it.blocking })
        store.save(target)
        val merged = store.splice(target,0,1,source)
        val copy = merged.steps.single()
        val alias = requireNotNull(copy.imageGroup).extra.single()
        assertNotEquals("night.png",alias)
        assertEquals(copy.imageGroup,copy.outcome?.imageGroup)
        store.delete(source)
        assertArrayEquals(byteArrayOf(2),store.file(merged,alias).readBytes())
        checkScript(merged,1,null)
    }
}
