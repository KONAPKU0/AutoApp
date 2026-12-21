package com.konpaku.autoapp.data

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedGroupsTest {
    @get:Rule val temp = TemporaryFolder()
    private val game = Game("example.shared", "Demo")
    private val store by lazy { Store(temp.newFolder()) }
    private val base = Step("入口", Kind.WAIT_TEXT, text = "Menu")
    private val group = Script(game,"首页", listOf(base), shared = true)
    private val changed = group.copy(steps = listOf(base.copy(text = "Updated"), base))
    private val a = Script(game,"A",listOf(base))
    private val b = Script(game,"B",listOf(base))
    private fun saved(s: Script) = store.scripts().single { it.id == s.id }
    private fun rejected(action: () -> Unit) = assertTrue(runCatching(action).isFailure)

    @Before fun seed() {
        store.saveGames(listOf(game))
        listOf(group, a, b).forEach(store::save)
    }

    @Test fun insertsAsOneStepAndPublishesOnlySelectedLocations() {
        val first = store.insertGroup(a,group,0)
        val linked = store.insertGroup(first,group,2)
        val other = store.insertGroup(b,group,0)
        assertEquals(2,linked.groupAddresses().size)
        assertEquals(1,linked.steps.first().count)
        assertEquals(Kind.LOOP,linked.steps.first().kind)
        store.save(changed)
        val plan = store.publication(changed)
        assertTrue(plan.uses.all { it.suggested })
        val selected = plan.uses.indexOfFirst { it.script == linked && it.address.index == 2 }
        assertEquals(1,store.publish(plan,setOf(selected)))
        assertEquals(group.steps,saved(a).steps.first().yes)
        assertEquals(changed.steps,saved(a).steps.last().yes)
        assertEquals(other,saved(b))
        assertEquals(1,store.undoPublication(changed))
        assertEquals(linked,saved(a))
        assertEquals(changed,saved(group))
        assertTrue(store.previousPublication(changed).isEmpty())
    }

    @Test fun nestedPositionsPublishTogetherAndUndoSurvivesRestart() {
        val inserted = store.insertGroup(a,group,1)
        val branched = inserted.guardRange(1,1,"Menu","Inbox")
        store.save(branched)
        val linked = store.insertGroup(b,group,0)
        store.save(changed)
        val plan = store.publication(changed)
        assertEquals(2,store.publish(plan,plan.uses.indices.toSet()))
        assertEquals(changed.steps,saved(a).steps.last().yes.single().yes)
        assertEquals(changed.steps,saved(b).steps.first().yes)
        assertEquals(2,Store(store.root).undoPublication(changed))
        assertEquals(branched,saved(a))
        assertEquals(linked,saved(b))
    }

    @Test fun localEditsRequireDetachingAndMissingSourcesRestoreAsStandaloneCopies() {
        val linked = store.insertGroup(a,group,0)
        val local = StepAddress(0,StepAddress(0)).replace(linked,base.copy(name = "local"))
        store.save(local)
        store.save(changed)
        val plan = store.publication(changed)
        assertTrue(plan.uses.single().localEdits)
        assertFalse(plan.uses.single().suggested)
        rejected { store.publish(plan,setOf(0)) }
        rejected { store.save(changed.copy(shared = false)) }
        rejected { store.delete(changed) }
        store.publish(plan,setOf(0),detach = true)
        val detached = saved(a)
        assertEquals("local",detached.steps.first().yes.single().name)
        assertFalse(detached.usesGroup(group.id))
        store.delete(changed)
        val restored = store.restore(detached,store.revisions(detached).first())
        assertFalse(restored.usesGroup(group.id))
        assertEquals("local",restored.steps.first().yes.single().name)
    }

    @Test fun stalePreviewAndModifiedTargetsCancelTheEntireBatch() {
        val linked = store.insertGroup(a,group,1)
        val original = store.insertGroup(b,group,1)
        store.save(changed)
        val plan = store.publication(changed)
        store.save(original.copy(name = "local"))
        rejected { store.publish(plan,setOf(0,1)) }
        assertEquals(linked,saved(a))
        store.publish(store.publication(changed),setOf(0,1))
        val updated = saved(a)
        store.save(saved(b).copy(name = "new local"))
        rejected { store.undoPublication(changed) }
        assertEquals(updated,saved(a))
        assertEquals("new local",saved(b).name)
    }

    @Test fun rejectsCrossGameDisplayMismatchMissingGroupsAndCycles() {
        rejected { store.insertGroup(a.copy(game = game.copy(pkg = "other.game")),group,0) }
        rejected { store.insertGroup(a.copy(game = game.copy(dpi = 320)),group,0) }
        rejected { store.insertGroup(group,group,1) }
        rejected { store.insertGroup(a,b,1) }
        val linked = store.insertGroup(a,group,1)
        rejected { store.save(linked.copy(shared = true)) }
        val block = linked.steps.last()
        rejected { store.save(linked.copy(steps = listOf(block.copy(yes = listOf(block))))) }
        rejected { store.save(linked.copy(steps = listOf(block.copy(
            sharedGroup = block.sharedGroup!!.copy(sourceId = "missing"))))) }
        rejected { store.save(linked.copy(game = game.copy(height = 700))) }
    }

    @Test fun importedCopiesBindToTheirOwnSourcesAndContentHashesSurviveAssetAliases() {
        val related = ImageGroup(Region(30,50,90,100),listOf("evening.png"),WordAnchor("Menu",0,48))
        val photo = group.copy(steps = listOf(Step("图",Kind.WAIT_IMAGE,image = "icon.png",imageGroup = related)))
        store.snapshot(photo,"icon.png",byteArrayOf(1,2,3))
        store.snapshot(photo,"evening.png",byteArrayOf(4,1,2))
        store.save(photo)
        val linked = store.insertGroup(a,photo,0)
        val copiedImage = linked.steps.first().yes.single().image
        assertNotEquals("icon.png",copiedImage)
        assertFalse(store.publication(photo).uses.single().localEdits)
        store.snapshot(photo,"icon.png",byteArrayOf(4,5,6))
        assertTrue(store.publication(photo).uses.single().suggested)
        assertArrayEquals(byteArrayOf(1,2,3),store.file(linked,copiedImage).readBytes())
        val out = ByteArrayOutputStream()
        val archive = LibraryArchive(store,DailyLedger(File(store.root,"ledger")))
        archive.export(out,game.pkg)
        archive.inspect(out.toByteArray().inputStream()) {}.use { archive.install(it) }
        val restored = store.scripts().filter { it.name.endsWith("（导入）") }
        val newGroup = restored.single { it.shared }
        val newScript = restored.single { it.usesGroup(newGroup.id) }
        val imported = requireNotNull(newScript.steps.first().yes.single().imageGroup)
        assertEquals(related.anchor,imported.anchor)
        assertArrayEquals(byteArrayOf(4,1,2),store.file(newScript,imported.extra.single()).readBytes())
        assertFalse(newScript.usesGroup(group.id))
        val plan = store.publication(newGroup)
        assertTrue(plan.uses.single().suggested)
        store.publish(plan,setOf(0))
        assertEquals(linked,saved(a))
        val revised = saved(newScript)
        assertArrayEquals(byteArrayOf(4,5,6),store.file(revised,revised.steps.first().yes.single().image).readBytes())
        store.undoPublication(newGroup)
        val undone = saved(newScript)
        assertArrayEquals(byteArrayOf(1,2,3),store.file(undone,undone.steps.first().yes.single().image).readBytes())
    }

    @Test fun failedCommitAndProcessDeathRestoreAllManifests() {
        val invalid = b.copy(steps = listOf(Step("bad",Kind.LOOP,yes = listOf(base),
            sharedGroup = SharedGroup("missing","0".repeat(64)))))
        rejected { store.commitPublication(group,listOf(a to a.copy(name = "updated"), b to invalid)) }
        assertEquals(a,saved(a))
        assertEquals(b,saved(b))
        val work = File(store.root,".group-update")
        val manifest = store.file(a,"script.json")
        manifest.copyTo(File(work,"before/${a.id}/script.json"))
        File(work,"pending").writeText("${group.id}\n${a.id}")
        manifest.writeText("interrupted write")
        recoverLibraryImport(store.root)
        assertEquals(a,saved(a))
        assertFalse(work.exists())
    }

    @Test fun versionPreviewListsChangedAndRemovedPositionsWithoutCloningAssets() {
        store.save(changed)
        val revision = store.revisions(changed).first()
        val old = store.revisionScript(changed,revision)
        val changes = changed.changesTo(old)
        assertEquals(2,changes.size)
        assertTrue(changes.last().contains("移除"))
        assertEquals(changed,saved(group))
    }
}
