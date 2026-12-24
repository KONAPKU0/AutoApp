package com.konpaku.autoapp.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class TargetSafetyTest {
    private val root=Files.createTempDirectory("targets").toFile()
    private val store=Store(root)
    private val game=Game("test.menu","Demo")
    private val button=Step("入口",Kind.TAP_TEXT,x=55,y=52,text="Menu",before="before.jpg")
    private val address=StepAddress(0)
    private fun add(name:String,step:Step=button):Script {
        val script=Script(game,name,listOf(step))
        store.snapshot(script,button.before,byteArrayOf(1,3,5))
        store.save(script)
        return script
    }
    private fun checked(source:Script):TargetPlan {
        val plan=store.findTargets(source,address)
        return plan.copy(uses=plan.uses.map { it.copy(passed=it.proposal!=null) })
    }
    private fun fromDisk(s:Script)=store.scripts().single { it.id==s.id }
    @After fun clean() { root.deleteRecursively() }

    @Test fun bulkSelectionProtectsIndependentEditsAndAdaptedRegions() {
        val source=add("owner")
        val old=add("plain")
        val manual=add("manual",button.copy(manual=true,threshold=.98f))
        val adapted=add("adapted",button.copy(layoutVersion=10,region=Region(15,18,92,85)))
        val plan=checked(source)
        assertEquals(3,plan.uses.count { it.passed })
        assertEquals(old,plan.uses[plan.bulkSelection().single()].script)
        assertEquals(1,store.applyTargets(plan,plan.bulkSelection()))
        assertEquals(manual,fromDisk(manual))
        assertEquals(adapted,fromDisk(adapted))
        assertNotNull(fromDisk(old).steps.single().targetLink)
        val next=checked(source)
        assertEquals(1,store.applyTargets(next,setOf(next.uses.indexOfFirst { it.script==manual })))
        assertNotNull(fromDisk(manual).steps.single().targetLink)
    }

    @Test fun duplicateArchiveRebindsNestedTargetsWithoutCrossingTheTwoCopies() {
        store.saveGames(listOf(game))
        val source=add("owner")
        val recipient=add("copy",Step("循环",Kind.LOOP,yes=listOf(button)))
        store.applyTargets(checked(source),setOf(0))
        val original=fromDisk(recipient)
        val ledger=DailyLedger(File(root,"ledger"))
        val archive=LibraryArchive(store,ledger)
        val bytes=ByteArrayOutputStream()
        archive.export(bytes,game.pkg)
        archive.inspect(bytes.toByteArray().inputStream()) { }.use { archive.install(it) }
        val copy=store.scripts().single { it.name=="copy（导入）" }
        val owner=store.scripts().single { it.name=="owner（导入）" }
        val prior=requireNotNull(original.steps.single().yes.single().targetLink)
        val current=requireNotNull(copy.steps.single().yes.single().targetLink)
        assertNotEquals(prior.key,current.key)
        assertEquals(prior.snapshot,current.snapshot)
        assertEquals(original,store.findTargets(source,address).uses.single().script)
        assertEquals(copy,store.findTargets(owner,address).uses.single().script)
        assertEquals(source,fromDisk(source))
    }

    @Test fun missingOrForeignOriginKeepsPrivateDetectorWithoutAStaleLink() {
        val source=add("owner")
        val other=add("other")
        store.applyTargets(checked(source),setOf(0))
        val saved=fromDisk(other)
        val detached=saved.copy(steps=listOf(saved.steps.single().copy(targetLink=null)))
        val foreign=source.copy(game=game.copy(dpi=220))
        val ambiguous=source.copy(steps=listOf(button,button))
        for (library in listOf(listOf(saved),listOf(saved,foreign),listOf(saved,ambiguous))) {
            assertEquals(detached,ImportedTargetLinks(library) { it }.rebind(saved))
        }
    }
}
