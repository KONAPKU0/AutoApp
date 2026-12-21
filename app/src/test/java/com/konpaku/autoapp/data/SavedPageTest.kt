package com.konpaku.autoapp.data

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SavedPageTest {
    @get:Rule val temp = TemporaryFolder()
    private val game = Game("example.pages","Demo")
    private val page = SavedPage("邮箱","page-inbox.png","Inbox",Region(40,40,120,80),WordAnchor("Tasks",180,60))
    private val target = Step("入口",Kind.TAP_TEXT,text="Enter")
    private val script = Script(game,"Demo",listOf(target))
    private val bytes = byteArrayOf(1,2,3)
    private val store by lazy {
        Store(temp.newFolder()).also {
            it.saveGames(listOf(game))
            it.save(script)
            it.snapshot(profileAssets(game),page.image,bytes)
            it.saveAssist(game,GameAssist(pages = listOf(page)))
        }
    }

    @Test fun insertAndFinishCopyIndependentAssetsAndSurviveRemoval() {
        assertTrue(store.assist(game.copy(dpi = 240)).pages.isEmpty())
        assertTrue(store.assist(game.copy(pkg = "example.other")).pages.isEmpty())
        val inserted = store.applyPage(script,page,0,false)
        val wait = inserted.steps.first()
        assertTrue(wait.kind == Kind.WAIT_IMAGE && wait.manual && wait.stableObservation)
        assertEquals(page.word, wait.imageGroup?.anchor)
        assertEquals(target,inserted.steps.last())
        assertTrue(runCatching { store.applyPage(script,page,0,true) }.isFailure)
        val result = store.applyPage(inserted,page,1,true).steps.last().outcome!!
        assertEquals(wait.imageGroup,result.imageGroup)
        assertNotEquals(wait.image,result.image)
        store.removePage(game,page)
        assertTrue(store.assist(game).pages.isEmpty())
        assertFalse(store.file(profileAssets(game),page.image).exists())
        listOf(wait.image,result.image).forEach { assertArrayEquals(bytes,store.file(script,it).readBytes()) }
    }

    @Test fun removingPageRetainsEveryKindOfSharedHomeAsset() {
        val marker = ImageMarker(page.image,page.box)
        val base = Outcome(text="Home",image="home.png",region=page.box)
        store.snapshot(profileAssets(game),base.image,bytes)
        val anchors = listOf(
            base.copy(image=page.image),
            base.copy(alternate=marker),
            base.copy(variants=listOf(marker)),
            base.copy(imageGroup=ImageGroup(page.box,extra=listOf(page.image))),
            base.copy(imageGroup=ImageGroup(page.box,negative=listOf(page.image))),
        )
        for (anchor in anchors) {
            store.saveAssist(game,GameAssist(anchors=listOf(anchor),pages=listOf(page)))
            store.removePage(game,page)
            assertTrue(store.assist(game).pages.isEmpty())
            assertArrayEquals(bytes,store.file(profileAssets(game),page.image).readBytes())
        }
    }

    @Test fun archiveRestoresPageAndItsCropToEmptyProfile() {
        fun archive(s: Store) = LibraryArchive(s,DailyLedger(File(s.root,"ledger")))
        val out = ByteArrayOutputStream()
        archive(store).export(out,game.pkg)
        val next = Store(temp.newFolder())
        val importer = archive(next)
        importer.inspect(out.toByteArray().inputStream()) {}.use { importer.install(it) }
        assertEquals(page,next.assist(game).pages.single())
        assertArrayEquals(bytes,next.file(profileAssets(game),page.image).readBytes())
    }

    @Test fun rejectsDuplicateOrMalformedLandmarks() {
        assertTrue(runCatching { GameAssist(pages=listOf(page,page)).validate() }.isFailure)
        for (bad in listOf(page.copy(image="../page.png"),page.copy(box=Region(-1,0,20,20)),
            page.copy(word=WordAnchor("Tasks",2,0)),page.copy(word=WordAnchor("Inbox",150,10)))) {
            assertTrue(runCatching { bad.checkPage(game) }.isFailure)
        }
    }
}
