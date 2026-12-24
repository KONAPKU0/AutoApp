package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.requireSameProof
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class LayoutRefreshTest {
    private val game=Game("demo.refresh","Example")
    private val button=Step("菜单",Kind.TAP_TEXT,text="Menu",x=130,y=84,
        before="before.jpg",after="after.jpg",outcome=Outcome("Inbox"),region=Region(80,50,180,118))
    private val store=Store(Files.createTempDirectory("new-layout").toFile())
    @After fun cleanup() { store.root.deleteRecursively() }
    private fun script(name:String):Script {
        val value=Script(game,name,listOf(button))
        store.snapshot(value,button.before,byteArrayOf(5))
        store.snapshot(value,button.after,byteArrayOf(7))
        store.save(value)
        return value
    }
    private fun change(script:Script) = LayoutChange(script,store.publicationDigest(script),StepAddress(0),
        Region(80,50,240,118),60,0,.97f)

    @Test fun expandOnlyInsideBoundedNeighbourhood() {
        val tile=Region(174,66,234,102)
        assertTrue(button.layoutEligible())
        assertEquals(Region(80,50,240,118),button.adjustedLayout(game,tile,60,0))
        assertNull(button.adjustedLayout(game,tile,1,0))
        assertNull(button.adjustedLayout(game,tile,250,0))
        assertNull(button.adjustedLayout(game,tile.copy(right=490),60,0))
        assertFalse(button.copy(name="领取奖励").layoutEligible())
        assertFalse(button.copy(name="派遣").layoutEligible())
        assertFalse(button.copy(outcome=null).layoutEligible())
        assertFalse(button.copy(otherwiseText="Finished").layoutEligible())
        assertFalse(button.copy(verifyResult=false).layoutEligible())
    }

    @Test fun aDifferentSecondScanOrAppUpdateCancelsTheBatch() {
        val source=script("example")
        val entry=change(source)
        val plan=LayoutRefresh(game,210,listOf(entry),1,0)
        plan.requireSameProof(plan,setOf(0))
        assertTrue(runCatching {
            plan.requireSameProof(plan.copy(changes=listOf(entry.copy(dx=66))),setOf(0))
        }.isFailure)
        assertTrue(runCatching { store.applyLayout(plan,setOf(0),211) }.isFailure)
        store.snapshot(source,"before.jpg",byteArrayOf(3))
        assertTrue(runCatching { store.applyLayout(plan,setOf(0),210) }.isFailure)
        assertEquals(source,store.scripts().single())
    }

    @Test fun saveOnlyChosenRegionsAndRestoreAtomicallyWithoutAPlaybackRecord() {
        val a=script("first")
        val b=script("second")
        val c=script("third")
        val plan=LayoutRefresh(game,210,listOf(change(a),change(b),change(c)),3,0)
        assertEquals(2,store.applyLayout(plan,setOf(0,2),210))
        val library=store.scripts().associateBy { it.name }
        assertEquals(b,library.getValue("second"))
        for (source in listOf(a,c)) {
            val updated=library.getValue(source.name)
            assertEquals(button.copy(region=plan.changes[0].region,layoutVersion=210,manual=true),updated.steps.single())
            assertFalse(store.file(updated,"history.txt").exists())
            assertFalse(store.stabilityFile(updated).exists())
        }
        val profile=profileAssets(game)
        val undo=store.previousPublication(profile,true)
        assertEquals(2,Store(store.root).undoPublication(profile,undo))
        assertEquals(setOf(a,b,c),store.scripts().toSet())
    }
}
