package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import org.junit.Assert.*
import org.junit.Test

class NavigationOffsetTest {
    private val task=Step("打开任务",Kind.TAP_TEXT,340,192,text="任務",region=Region(310,166,368,218),
        before="a.png",after="b.png",outcome=Outcome("進度"))

    @Test fun requiresTheRecordedPositiveAndNegativeWithExplicitCompletion() {
        assertEquals("任務",task.offsetLabel())
        for (step in listOf(task.copy(before=""),task.copy(after="a.png"),task.copy(outcome=null),
                task.copy(outcome=Outcome("進度|確認")),task.copy(outcome=Outcome("任務")),
                task.copy(outcome=Outcome("Loading...")),task.copy(outcome=Outcome("Confirm")),
                task.copy(outcome=Outcome("100")),
                task.copy(outcome=Outcome("進度","button.png")),task.copy(verifyResult=false),
                task.copy(outcome=Outcome(image="c.png",threshold=.96f)),task.copy(region=null))) {
            assertNull(step.offsetLabel())
        }
        val crop=Outcome(image="c.png",region=Region(4,2,150,58),threshold=.92f)
        assertEquals("任務",task.copy(outcome=crop).offsetLabel())
    }

    @Test fun cannotTurnAClaimAnOptionalSkipOrANameIntoAnOffsetTap() {
        for (step in listOf(task.copy(text="领取"),task.copy(text="任務|领取"),task.copy(text=""),
                task.copy(kind=Kind.TAP),task.copy(name="确认购买"),task.copy(name="战斗派遣"),
                task.copy(onTimeout=TimeoutAction.SKIP_STEP),task.copy(onTimeout=TimeoutAction.PAUSE),
                task.copy(otherwiseText="达成"),task.copy(otherwiseImage="c.png"),
                task.copy(allowRetry=false),task.copy(enabled=false))) {
            assertNull(step.offsetLabel())
        }
    }

    @Test fun anImageNeedsItsOwnRecordedNavigationAnchor() {
        val box=Region(315,172,355,208)
        val bare=task.copy(kind=Kind.TAP_IMAGE,text="",image="icon.png",templateBox=box)
        fun group(text:String,offset:Int=90)=ImageGroup(box,anchor=WordAnchor(text,offset,0))
        assertNull(bare.offsetLabel())
        assertNull(bare.copy(text="任務").offsetLabel())
        assertNull(bare.copy(imageGroup=group("领取")).offsetLabel())
        assertNull(bare.copy(imageGroup=group("任務",236)).offsetLabel())
        assertNull(bare.copy(imageGroup=group("任務"),text="购买").offsetLabel())
        assertEquals("任務",bare.copy(imageGroup=group("任務")).offsetLabel())
    }

    @Test fun displacementIsBoundedInBothAxesAndScaledForSmallScreens() {
        val game=Game("example.offset","test",520,320)
        assertTrue(game.boundedShift(-46,18))
        assertTrue(game.boundedShift(100,-60))
        assertFalse(game.boundedShift(2,1))
        assertFalse(game.boundedShift(120,0))
        assertFalse(game.boundedShift(0,-68))
        assertFalse(game.copy(width=3840).boundedShift(241,12))
        assertFalse(game.boundedShift(Int.MIN_VALUE,10))
    }

    @Test fun offsetEvidenceIsVisibleInRunPathAndCannotGrantRetries() {
        val entries=readPath(listOf("100\t1\t2\tSHIFT\t按钮偏移 12 px"))
        assertTrue(entries.single().route)
        val watch=OutcomeWatch(0,false)
        for (time in 1L..6L) assertEquals(OutcomeWatch.Decision.WAIT,watch.inspect(time*5000,false,true))
        assertEquals(OutcomeWatch.Decision.WAIT,watch.inspect(31_000,true,false))
        assertEquals(OutcomeWatch.Decision.VERIFIED,watch.inspect(32_000,true,false))
    }
}
