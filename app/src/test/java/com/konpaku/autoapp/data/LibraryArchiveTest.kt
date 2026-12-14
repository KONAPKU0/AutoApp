package com.konpaku.autoapp.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class LibraryArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private val src by lazy { Store(temp.newFolder("source")) }
    private val dst by lazy { Store(temp.newFolder("device")) }
    private val ledger by lazy { DailyLedger(File(dst.root,"ledger")) }
    private val archive by lazy { LibraryArchive(dst,ledger) }
    private val game = Game("sample.local","演示游戏")
    private val region = Region(5,6,70,80)
    private val marker = ImageMarker("state.png",region)
    private val wait = Step("检查页面", Kind.WAIT_IMAGE,image="ready.png",region=region,variants=listOf(marker))
    private val script = Script(game,"日常",listOf(Step("检查",Kind.IF,text="入口",otherwiseText="回到主页",yes=listOf(wait))))
    private val helper = Script(game,"关闭公告",listOf(Step("关闭",Kind.TAP_TEXT,text="关闭",before="pre.jpg",
        region=region,outcome=Outcome("主界面",variants=listOf(marker)))))
    private val plan = FlowPlan(game,"每日流程",parts=listOf(FlowPart(script.id,days=setOf(2,5))))
    private val profile = GameAssist(anchors=listOf(Outcome("入口","mark.png",region),Outcome("活动","mark2.png",region)),
        returnId=helper.id,popups=listOf(PopupRule("公告内容",helper.id)))
    private val day = GameDay("Asia/Tokyo",4,true)

    private fun pack(): ByteArray {
        src.saveGames(listOf(game,Game("sample.other","不导出")))
        src.save(script)
        src.save(helper)
        src.saveRaw(script.copy(steps=listOf(Step("原始",before="raw.jpg"))))
        src.saveFlow(plan)
        src.saveAssist(game,profile)
        val cfg = DailyLedger(File(src.root,"ledger"))
        cfg.setDay(game,day)
        cfg.configure(listOf(plan.id),setOf(plan.id))
        listOf("ready.png","raw.jpg","state.png").forEach { src.snapshot(script,it,it.toByteArray()) }
        listOf("pre.jpg","state.png").forEach { src.snapshot(helper,it,it.toByteArray()) }
        listOf("mark.png","mark2.png").forEach { src.snapshot(profileAssets(game),it,it.toByteArray()) }
        src.snapshot(script,"unused.jpg","PRIVATE".toByteArray())
        src.recordResult(script,"PRIVATE")
        src.failure(script,1,"PRIVATE","PRIVATE".toByteArray())
        File(src.root,"credential").writeText("PRIVATE")
        val output = ByteArrayOutputStream()
        LibraryArchive(src,cfg).export(output,game.pkg)
        return output.toByteArray()
    }

    private fun entries(bytes: ByteArray): Map<String,ByteArray> {
        val map = linkedMapOf<String,ByteArray>()
        ZipInputStream(bytes.inputStream()).use { stream ->
            while (true) {
                val next = stream.nextEntry ?: break
                map[next.name] = stream.readBytes()
            }
        }
        return map
    }

    private fun zip(items: Map<String,ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { stream ->
            items.forEach { (name,content) ->
                stream.putNextEntry(ZipEntry(name))
                stream.write(content)
                stream.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun exportsOnlyReferencedAssetsAndTheSelectedGame() {
        val content = entries(pack())
        assertEquals(8,content.size)
        assertTrue(content.keys.none { it.contains("failure") || it.contains("unused") })
        assertTrue(content.values.none { it.decodeToString().contains("PRIVATE") })
        assertFalse(content.getValue("autoapp.json").decodeToString().contains("sample.other"))
    }

    @Test fun roundTripRestoresRawNestedImagesRulesSettingsAndOrder() {
        archive.inspect(pack().inputStream()) { require(it.length() > 0) }.use {
            val preview = it.preview(dst)
            assertEquals(7,preview.games.single().images)
            assertTrue(dst.games().isEmpty())
            archive.install(it,true)
        }
        assertEquals(listOf(game),dst.games())
        assertEquals(setOf(script,helper),dst.scripts().toSet())
        assertEquals("raw.jpg",dst.raw(script)!!.steps.single().before)
        assertEquals("raw.jpg",dst.file(script,"raw.jpg").readText())
        assertEquals("state.png",dst.file(helper,"state.png").readText())
        assertEquals(profile,dst.assist(game))
        assertEquals(listOf(plan),dst.flows())
        assertEquals(day,ledger.snapshot.value.setting(game))
        assertEquals(listOf(plan.id),ledger.snapshot.value.order)
        assertEquals(setOf(plan.id),ledger.snapshot.value.selected)
        assertTrue(ledger.snapshot.value.history.isEmpty())
        assertEquals(7,archive.inventory().single().images)
    }

    @Test fun cancellationLeavesDeviceStorageUntouched() {
        archive.inspect(pack().inputStream()) { }.use { assertEquals(1,it.preview(dst).selected) }
        assertTrue(dst.scripts().isEmpty())
        assertTrue(dst.root.listFiles().orEmpty().none { it.name.startsWith("incoming-") })
    }

    @Test fun conflictingIdsBecomeCopiesAndNeverReplaceLocalContent() {
        dst.saveGames(listOf(game.copy(width=1920,height=1080)))
        dst.save(script.copy(name="保留我"))
        dst.save(helper)
        dst.saveFlow(plan)
        dst.snapshot(script,"ready.png","local".toByteArray())
        ledger.setDay(game,GameDay(resetHour=8))
        archive.inspect(pack().inputStream()) { }.use {
            assertEquals(2,it.preview(dst).copyScripts)
            assertEquals(1,it.preview(dst).copyFlows)
            archive.install(it)
        }
        assertEquals("保留我",dst.scripts().single { it.id == script.id }.name)
        assertEquals("local",dst.file(script,"ready.png").readText())
        assertEquals(1920,dst.games().single().width)
        val copy = dst.flows().single { it.id != plan.id }
        val copyId = copy.parts.single().scriptId
        assertNotEquals(script.id,copyId)
        assertEquals("ready.png",dst.file(dst.scripts().single { it.id == copyId },"ready.png").readText())
        assertNotEquals(helper.id,dst.assist(game).returnId)
        assertEquals(dst.assist(game).returnId,dst.assist(game).popups.single().scriptId)
        assertTrue(ledger.snapshot.value.selected.isEmpty())
        assertEquals(8,ledger.snapshot.value.setting(game).resetHour)
    }

    @Test fun keptHomeProfileWins() {
        dst.saveAssist(game,GameAssist())
        archive.inspect(pack().inputStream()) { }.use { archive.install(it) }
        assertEquals(GameAssist(),dst.assist(game))
        assertFalse(dst.file(profileAssets(game),"mark.png").exists())
    }

    @Test fun unexpectedEntriesMissingAssetsAndBadReferencesAreRejectedBeforePublication() {
        val files = entries(pack())
        val data = Json.decodeFromString<LibraryIndex>(files.getValue("autoapp.json").decodeToString())
        val missing = data.copy(flows=listOf(plan.copy(parts=listOf(FlowPart("missing")))))
        val badPath = data.copy(recordings=listOf(script.copy(steps=listOf(Step("原始",before="../secret.jpg")))))
        for (invalid in listOf(files + ("../outside" to byteArrayOf(1)),
            files - "assets/${script.id}/raw.jpg",
            files + ("autoapp.json" to Json.encodeToString(missing).toByteArray()),
            files + ("autoapp.json" to Json.encodeToString(badPath).toByteArray()))) {
            assertThrows(Exception::class.java) { archive.inspect(zip(invalid).inputStream()) { }.close() }
        }
        assertFalse(File(dst.root,"outside").exists())
        assertTrue(dst.scripts().isEmpty())
    }

    @Test fun invalidImageAndTruncatedZipFailWithoutPublishing() {
        val bytes = pack()
        assertThrows(Exception::class.java) { archive.inspect(bytes.inputStream()) { error("invalid content") }.close() }
        assertThrows(Exception::class.java) { archive.inspect(bytes.copyOf(bytes.size/2).inputStream()) { }.close() }
        assertTrue(dst.scripts().isEmpty())
    }

    @Test fun lateFailureRestoresCurrentGamesAndDoesNotTouchExistingLedger() {
        val original = listOf(Game("sample.prior","旧游戏"))
        dst.saveGames(original)
        val invalid = File(dst.root,"ledger/tasks.json")
        invalid.parentFile!!.mkdirs()
        invalid.writeText("unreadable")
        archive.inspect(pack().inputStream()) { }.use {
            assertThrows(IllegalStateException::class.java) { archive.install(it) }
        }
        assertEquals(original,dst.games())
        assertEquals("unreadable",invalid.readText())
        assertTrue(dst.flows().isEmpty())
        assertTrue(dst.scripts().isEmpty())
        assertFalse(File(dst.root,".library-restore").exists())
    }

    @Test fun restartRollsBackOnlyAnInterruptedTransaction() {
        val txn = File(dst.root,".library-restore")
        val target = "scripts/${script.id}/script.json"
        dst.save(script)
        dst.save(helper)
        txn.mkdirs()
        File(txn,"pending").writeText(target)
        recoverLibraryImport(dst.root)
        recoverLibraryImport(dst.root)
        assertEquals(listOf(helper),dst.scripts())
    }
}
