package com.konpaku.autoapp.data

import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class TargetsTest {
    private val root=Files.createTempDirectory("button-library").toFile()
    private val store=Store(root)
    private val game=Game("demo.one","Example")
    private val button=Step("入口",Kind.TAP_TEXT,x=52,y=51,text="Menu",before="start.jpg")
    private val first=StepAddress(0)
    private fun register(name:String,step:Step=button,profile:Game=game):Script {
        val script=Script(profile,name,listOf(step))
        store.snapshot(script,"start.jpg",byteArrayOf(4,5,6))
        store.save(script)
        return script
    }
    private fun saved(script:Script)=store.scripts().single { it.id==script.id }
    // The device suite exercises the actual screenshot verifier. These tests isolate the commit.
    private fun accepted(source:Script):TargetPlan {
        val plan=store.findTargets(source,first)
        return plan.copy(uses=plan.uses.map { it.copy(passed=it.proposal!=null) })
    }
    @After fun clean() { root.deleteRecursively() }

    @Test fun identityRequiresSameProfileContentAndLocation() {
        val source=register("source")
        val other=register("same",button.copy(name="主页",text="MENU"))
        register("different dpi",profile=game.copy(dpi=240))
        register("other game",profile=game.copy(pkg="demo.two"))
        register("far",button.copy(x=370))
        register("other word",button.copy(text="Inbox"))
        register("disabled",button.copy(enabled=false))
        register("sensitive",button.copy(name="领取"))
        val plan=store.findTargets(source,first)
        assertEquals(other,plan.uses.single().script)
        assertTrue(runCatching { store.applyTargets(plan,setOf(0)) }.isFailure)
    }

    @Test fun oldIdentityFindsReferencesAfterRenameAndKeepsNestedRulesOnUndo() {
        val source=register("owner")
        val old=button.copy(delayMs=672,allowRetry=false,onTimeout=TimeoutAction.SKIP_SCRIPT,
            outcome=Outcome("Inbox"),x=55)
        val a=register("a",Step("loop",Kind.LOOP,yes=listOf(old)))
        val b=register("b")
        val changed=source.copy(steps=listOf(button.copy(text="Main Menu",fuzzy=false)))
        store.save(changed)
        val plan=accepted(changed)
        assertEquals(2,store.applyTargets(plan,plan.uses.indices.toSet()))
        val imported=saved(a).steps.single().yes.single()
        assertEquals(old.copy(text="Main Menu",fuzzy=false,manual=true),imported.copy(targetLink=null))
        assertNotNull(imported.targetLink)
        assertTrue(store.findTargets(changed,first).uses.all { it.proposal==null })
        assertTrue(store.previousPublication(changed).isEmpty())
        val undo=store.previousPublication(changed,true)
        assertEquals(2,Store(root).undoPublication(changed,undo))
        assertEquals(a,saved(a))
        assertEquals(b,saved(b))
    }

    @Test fun visualSimilarityAloneNeverAuthorizesAnUpdate() {
        val tile=button.copy(kind=Kind.TAP_IMAGE,image="icon.png",text="",templateBox=Region(30,30,70,70))
        val source=register("source",tile)
        val other=register("second",tile.copy(x=55))
        store.snapshot(source,tile.image,byteArrayOf(4))
        store.snapshot(other,tile.image,byteArrayOf(9))
        assertTrue(store.findTargets(source,first).uses.isEmpty())
        val plan=store.findTargets(source,first) { _,_->true }
        assertFalse(plan.uses.single().passed)
        assertTrue(runCatching { store.applyTargets(plan,setOf(0)) }.isFailure)
    }

    @Test fun rejectStaleFramesWithoutPartialCommit() {
        val source=register("source")
        val a=register("a")
        val b=register("b")
        val plan=accepted(source)
        store.snapshot(b,"start.jpg",byteArrayOf(12))
        assertTrue(runCatching { store.applyTargets(plan,setOf(0,1)) }.isFailure)
        assertEquals(a,saved(a))
        assertEquals(b,saved(b))
        assertTrue(store.previousPublication(source,true).isEmpty())
    }

    @Test fun localEditsRemainIndependentAndBlockStaleUndo() {
        val source=register("source")
        val a=register("a")
        store.applyTargets(accepted(source),setOf(0))
        val undo=store.previousPublication(source,true)
        val current=saved(a)
        val changed=current.copy(steps=listOf(current.steps.first().copy(text="Independent")))
        store.save(changed)
        val row=store.findTargets(source,first).uses.single()
        assertNull(row.proposal)
        assertTrue(row.note.contains("单独修改"))
        assertTrue(runCatching { store.undoPublication(source,undo) }.isFailure)
        assertEquals(changed,saved(a))
    }
}
