package com.konpaku.autoapp.data

import com.konpaku.autoapp.ui.withReference
import com.konpaku.autoapp.ui.RecognitionRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayEvidenceTest {
    @get:Rule val folder=TemporaryFolder()
    private val marker=Outcome(text="Next")
    private val action=Step("打开",Kind.TAP_TEXT,text="Open",outcome=marker)
    private val script=Script(Game("example.demo","示例"),"脚本",listOf(action))
    private val point=StepAddress(0)
    private val before=byteArrayOf(1,2,3)
    private val after=byteArrayOf(4,5,6)

    private fun store()=Store(folder.root).apply { replayEvidence.enabled=true }

    @Test fun renameInsertAndCopyKeepHistoryWithItsOriginalOwnerAcrossReloads() {
        val db=store()
        db.save(script)
        val cache=db.replayEvidence
        cache.save(script,point,marker,before,after)
        val renamed=point.replace(script,action.copy(name="打开界面"))
        val changed=renamed.insertSteps(0,0,listOf(Step("等待",Kind.WAIT_TEXT,text="Ready")))
        db.save(changed)
        val loaded=store().scripts().single()
        val shifted=StepAddress(1)
        assertArrayEquals(before,cache.history(loaded,shifted,marker)?.target)
        assertNull(cache.read(loaded,shifted,marker))
        assertNull(cache.history(loaded,point,null))
        val clipboard=StepClipboard(folder.newFolder())
        clipboard.copy(db,loaded,setOf(1))
        val pasted=clipboard.paste(db,loaded,1)
        db.save(pasted)
        val reopened=store().scripts().single()
        assertNull(cache.history(reopened,shifted,marker))
        assertArrayEquals(after,cache.history(reopened,StepAddress(2),marker)?.result)
        db.save(reopened.duplicateStep(2))
        assertNull(cache.history(store().scripts().single(),StepAddress(3),marker))
    }

    @Test fun branchParameterAndPriorPostconditionSeparateHistoryFromProof() {
        val db=store()
        val cache=db.replayEvidence
        val child=StepAddress(0,point)
        val parameterized=action.copy(parameter="目标")
        val branch=Step("按页选择",Kind.IF,text="A",yes=listOf(parameterized),no=listOf(parameterized.copy()))
        val chain=script.copy(steps=listOf(branch))
        db.save(chain)
        fun Script.bind(value:String, slot:String="slot")=bindArguments(mapOf("目标" to value),slot)
        cache.save(chain.bind("X"),child,marker,before,after)
        assertNotNull(cache.read(store().scripts().single().bind("X"),child,marker))
        assertNull(cache.history(chain.bind("X"),child.copy(positive=false),marker))
        assertNull(cache.history(chain.bind("Y"),child,marker))
        assertNull(cache.read(chain.bind("Y"),child,marker))
        assertArrayEquals(after,cache.otherContext(chain,child)?.result)
        assertNull(cache.otherContext(chain,child.copy(positive=false)))
        assertNull(cache.history(chain.bind("X","other"),child,marker))
        val newBranch=point.replace(chain,branch.copy(text="B")).bind("X")
        assertNotNull(cache.history(newBranch,child,marker))
        assertNull(cache.read(newBranch,child,marker))
        val original=script.copy(id="checks",steps=listOf(action,action.copy()))
        db.save(original)
        val second=StepAddress(1)
        cache.save(original,second,marker,before,after)
        val changed=point.replace(original,action.copy(outcome=marker.copy(text="Other")))
        assertNotNull(cache.history(changed,second,marker))
        assertNull(cache.read(changed,second,marker))
    }

    @Test fun unboundFlowPositionsAndNestedReorderingUseIndependentHistory() {
        val db=store()
        val nested=script.copy(steps=listOf(Step("条件",Kind.IF,text="A",yes=listOf(action)),Step("末步")))
        db.save(nested)
        val first=FlowPart(nested.id)
        val second=FlowPart(nested.id)
        val child=StepAddress(0,point)
        val cache=db.replayEvidence
        cache.save(first.bind(nested),child,marker,before,after)
        assertNull(cache.history(second.bind(nested),child,marker))
        assertNull(cache.read(nested,child,marker))
        db.save(nested.move(0,1))
        val moved=db.scripts().single()
        val location=StepAddress(0,StepAddress(1))
        assertNotNull(cache.history(first.bind(moved),location,marker))
        assertNull(cache.history(second.bind(moved),location,marker))
        db.save(moved.duplicateStep(1))
        val withCopy=first.bind(db.scripts().single())
        assertNull(cache.history(withCopy,StepAddress(0,StepAddress(2)),marker))
        assertNotNull(cache.history(withCopy,location,marker))
    }

    @Test fun incidentFollowsItsStepEvenWithoutSuccessfulSampleCollection() {
        val db=Store(folder.root)
        db.save(script)
        val file=db.failure(script,1,"未命中",before)
        assertEquals(file,db.incidentFor(script,point))
        val shifted=script.insertSteps(0,0,listOf(action.copy()))
        db.save(shifted)
        val reopened=db.scripts().single()
        assertNull(db.incidentFor(reopened,point))
        assertEquals(file,db.incidentFor(reopened,StepAddress(1)))
        assertNull(db.incidentFor(reopened,StepAddress(0,point)))
        assertEquals(0L,db.replayEvidence.used())
    }

    @Test fun referenceOnlyConditionAndExtraArtworkAreIndependentAndReversible() {
        val db=store()
        val box=Region(50,60,95,110)
        val first=Step("点击",Kind.TAP_IMAGE,image="day.png",templateBox=box,x=75,y=80,
            before="base.jpg",after="old.jpg")
        val original=script.copy(steps=listOf(first,Step("检查",Kind.WAIT_TEXT,text="Next")))
        db.save(original)
        for(name in listOf("base.jpg","old.jpg","day.png","night.png","replacement.png"))
            db.snapshot(original,name,before)
        val stack=EditStack()
        val replaced=first.withReference("replacement.png")
        assertEquals(first.copy(after="replacement.png",frames=listOf("old.jpg")),replaced)
        assertNull(replaced.outcome)
        val changed=point.replace(original,replaced)
        stack.record(original,changed)
        db.save(changed)
        val condition=RecognitionRule.result(marker).copy(text="Done").applyResult(marker)
        val updated=point.replace(changed,replaced.copy(outcome=condition))
        stack.record(changed,updated)
        db.save(updated)
        val target=RecognitionRule.target(updated.steps.first()).withGroup(listOf("night.png"),null,listOf("wrong.png"))
        val final=point.replace(updated,target.applyTarget(updated.steps.first()))
        assertEquals("day.png",final.steps.first().image)
        assertEquals(listOf("night.png"),final.steps.first().imageGroup?.extra)
        assertEquals(listOf("wrong.png"),final.steps.first().imageGroup?.negative)
        assertEquals("Done",final.steps.first().outcome?.text)
        assertEquals(first.x,final.steps.first().x)
        stack.record(updated,final)
        var current=final
        repeat(3) {
            val revision=requireNotNull(stack.undo(current))
            stack.record(current,revision,-1)
            db.save(revision)
            current=revision
        }
        assertEquals(original,store().scripts().single())
        assertArrayEquals(before,db.file(original,"old.jpg").readBytes())
        assertArrayEquals(before,db.file(original,"day.png").readBytes())
    }

    @Test fun optInCompletePairsOnlyAndPrivateCleanup() {
        val root=folder.root
        val unrelated=File(root,"scripts").apply { mkdir() }
        val cache=ReplayEvidence(root)
        cache.save(script,point,marker,before,after)
        assertEquals(0L,cache.used())
        cache.enabled=true
        cache.save(script,point,null,before,null)
        cache.save(script,point,marker,before,null)
        cache.save(script,point,marker,null,after)
        assertEquals(0L,cache.used())
        cache.save(script,point,marker,before,after)
        val reopened=ReplayEvidence(root)
        assertNull(reopened.read(script,point,marker))
        reopened.enabled=true
        val pair=requireNotNull(reopened.read(script,point,marker))
        assertArrayEquals(before,pair.target)
        assertArrayEquals(after,pair.result)
        assertTrue(reopened.clear())
        assertEquals(0L,cache.used())
        assertTrue(unrelated.isDirectory)
    }

    @Test fun stepEditsParentConditionsAndImplicitCompletionInvalidateFrames() {
        val cache=ReplayEvidence(folder.root).apply { enabled=true }
        val parent=Step("选择",Kind.IF,text="A",yes=listOf(action.copy(outcome=null)))
        val chain=script.copy(steps=listOf(parent))
        val child=StepAddress(0,point)
        cache.save(chain,child,marker,before,after)
        assertNotNull(cache.read(chain,child,marker))
        assertNull(cache.read(chain.copy(id="other"),child,marker))
        assertNull(cache.read(chain.copy(game=chain.game.copy(width=640)),child,marker))
        assertNull(cache.read(chain.copy(steps=listOf(parent.copy(text="B"))),child,marker))
        assertNull(cache.read(chain.copy(steps=listOf(parent.copy(yes=listOf(action)))),child,marker))
        assertNull(cache.read(chain,child,marker.copy(text="Other")))
        assertNull(cache.read(chain,child.copy(positive=false),marker))
    }

    @Test fun capEvictsOlderEntriesAndBrokenFramesAreIgnored() {
        val cache=ReplayEvidence(folder.root,budget=100L).apply { enabled=true }
        cache.save(script,point,marker,before,after)
        assertNotNull(cache.read(script,point,marker))
        val wait=script.copy(id="wait",steps=listOf(Step("等待",Kind.WAIT_TEXT,text="Open")))
        cache.save(wait,point,null,before,null)
        assertNull(cache.read(script,point,marker))
        val single=requireNotNull(cache.read(wait,point,null))
        assertArrayEquals(before,single.target)
        assertNull(single.result)
        assertTrue(cache.used() in 1L..100L)
        folder.root.walkTopDown().single { it.isFile }.writeBytes(byteArrayOf(9))
        assertNull(cache.read(wait,point,null))
    }
}
