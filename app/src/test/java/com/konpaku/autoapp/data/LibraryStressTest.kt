package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.PopupBudget
import com.konpaku.autoapp.engine.checkScript
import com.konpaku.autoapp.engine.popupDigest
import com.konpaku.autoapp.engine.requireHelper
import com.konpaku.autoapp.engine.selectPopup
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Offline integration tests. All persistence is real, but player results and calendar time are simulated. */
class LibraryStressTest {
    @get:Rule val temp = TemporaryFolder()
    private val jp = Game("test.game.jp","示例甲",1280,720,160)
    private val portrait = jp.copy(width=720,height=1280)
    private val tw = Game("test.game.tw","示例乙",1920,1080,240)
    private val japan = GameDay("Asia/Tokyo",4)
    private val taiwan = GameDay("Asia/Taipei",5,true)
    private val leapInstant = Instant.parse("2028-02-28T19:30:00Z")
    private val leapDay = LocalDate.of(2028,2,29)
    private val roi = Region(1,1,260,160)
    // A synthetic 32 × 24 PNG with a centered teal square. No desktop graphics API needed.
    private val png = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAACAAAAAYCAIAAAAUMWhjAAAAJElEQVR4nGNgGAWDFpiun00SGrVg1IJRC0YtGLVgeFowCugGAH0bfxCquHwAAAAAAElFTkSuQmCC"
    )

    private fun scriptFor(game: Game,id: String) =
        Script(game,"检查 $id",listOf(Step("页面就绪",Kind.WAIT_TEXT,text="ホーム|主頁|Home")),id=id)

    private fun routine(script: Script, id: String, calendar: FlowCalendar = FlowCalendar()): FlowPlan {
        val a = FlowPart(script.id,id="first",calendar=calendar)
        val b = FlowPart(script.id,id="second",repeatCount=2,requiresId=a.id)
        val c = FlowPart(script.id,id="third",requiresId=b.id)
        return FlowPlan(script.game,"三段日常",id=id,parts=listOf(a,b,c))
    }

    private fun verified(progress: BatchProgress, run: BatchRun, index: Int) {
        val item = run.items[index]
        assertTrue(progress.mayBegin(index))
        progress.begin(index,item.script,item.rounds)
        progress.end(index,true,"",item.script.steps.size,"",false)
    }

    @Test fun importMixedOrientationsWithCollisionsPreservesCalendarMarkersPopupBindingAndReport() {
        val src = Store(temp.newFolder("source"))
        src.saveGames(listOf(jp,tw))
        val ledger = DailyLedger(File(src.root,"ledger")) { leapInstant }
        ledger.setDay(jp,japan)
        ledger.setDay(tw,taiwan)
        val marker = ImageMarker("secondary.png",roi,.96f)
        val wait = Step("确认完成",Kind.WAIT_IMAGE,image="main.png",region=roi,variants=listOf(marker))
        val branch = Step("是否已完成",Kind.IF,text="待领取",otherwiseText="已領取",no=listOf(wait),variants=listOf(marker))
        val normal = scriptFor(jp,"jp-wide").copy(steps=listOf(branch),recovery=Recovery(maxMinutes=15))
        val vertical = scriptFor(portrait,"jp-tall")
        val other = scriptFor(tw,"tw-wide")
        val retry = Script(jp,"重新连接",listOf(Step("重试",Kind.TAP_TEXT,text="再試行",region=roi,
            before="prior.png",outcome=Outcome(text="ホーム",variants=listOf(marker)))),id="jp-retry")
        val reconnect = PopupRule("通信エラー",retry.id,kind=PopupKind.NETWORK,limit=2,stepsDigest=retry.popupDigest())
        val manual = PopupRule("確認してください","",kind=PopupKind.MANUAL)
        listOf(normal,vertical,other,retry).forEach(src::save)
        src.saveRaw(normal.copy(steps=listOf(Step("演示",before="original.png"))))
        listOf("main.png","secondary.png","original.png").forEach { src.snapshot(normal,it,png) }
        listOf("prior.png","secondary.png").forEach { src.snapshot(retry,it,png) }
        src.saveAssist(jp,GameAssist(popups=listOf(reconnect)))
        src.saveAssist(portrait,GameAssist(popups=listOf(manual)))
        val limited = FlowCalendar("2028-02-27","2028-03-02",setOf(27,29,2),interval=2)
        val wideFlow = routine(normal,"jp-flow",limited)
        val tallFlow = routine(vertical,"portrait")
        val otherFlow = routine(other,"tw-flow",FlowCalendar(monthDays=setOf(28)))
        val plans = listOf(otherFlow,wideFlow,tallFlow)
        plans.forEach(src::saveFlow)
        ledger.configure(plans.map { it.id },plans.map { it.id }.toSet())
        // Completion on another device must not suppress any task after import.
        ledger.finish(ledger.forPlan(otherFlow,src.scripts()),0,true)
        val bytes = ByteArrayOutputStream().also { LibraryArchive(src,ledger).export(it) }.toByteArray()

        val target = Store(temp.newFolder("target"))
        target.saveGames(listOf(jp))
        target.save(scriptFor(jp,normal.id))
        target.save(scriptFor(jp,retry.id))
        target.saveFlow(wideFlow)
        val folder = File(target.root,"ledger")
        val out = DailyLedger(folder) { leapInstant }
        out.configure(listOf(wideFlow.id),emptySet())
        val archive = LibraryArchive(target,out)
        archive.inspect(bytes.inputStream()) { assertArrayEquals(png,it.readBytes()) }.use {
            val summary = it.preview(target)
            assertEquals(2,summary.copyScripts)
            assertEquals(1,summary.copyFlows)
            assertEquals(2,summary.profiles)
            assertEquals(5,summary.games.sumOf { row -> row.images })
            archive.install(it,restoreSelection=true)
        }
        val reopened = Store(target.root)
        val restored = DailyLedger(folder) { leapInstant }
        val scripts = reopened.scripts()
        val flows = reopened.flows()
        scripts.forEach { checkScript(it,1,null) }
        assertTrue(restored.snapshot.value.records.isEmpty())
        assertTrue(restored.snapshot.value.history.isEmpty())
        assertEquals(listOf(manual),reopened.assist(portrait).popups)
        assertThrows(IllegalStateException::class.java) {
            selectPopup(listOf(manual),listOf(manual.title to .98f))
        }
        val popup = reopened.assist(jp).popups.single()
        assertNotEquals(retry.id,popup.scriptId)
        val helper = scripts.single { it.id == popup.scriptId }
        popup.requireHelper(helper)
        assertEquals(popup,selectPopup(listOf(popup),listOf("通信エラー" to .99f)))
        val budget = PopupBudget()
        repeat(2) { budget.take(popup,false) }
        assertThrows(IllegalStateException::class.java) { budget.take(popup,false) }
        assertThrows(IllegalStateException::class.java) {
            popup.requireHelper(helper.copy(steps=listOf(helper.steps.single().copy(text="Retry"))))
        }
        assertArrayEquals(png,reopened.file(helper,"secondary.png").readBytes())

        val runs = restored.planBatch(flows,scripts,BatchMode.REMAINING)
        assertEquals(listOf(tw,jp,portrait),runs.map { it.plan.game })
        assertEquals(listOf(leapDay.minusDays(1),leapDay,leapDay),runs.map { it.date })
        assertTrue(runs.first().skipGameOnError)
        val run = runs[1]
        assertNotEquals(wideFlow.id,run.plan.id)
        assertEquals(limited,run.plan.parts.first().calendar)
        assertEquals(listOf("","first","second"),run.items.map { it.part?.requiresId })
        assertEquals(listOf(1,2,1),run.items.map { it.rounds })
        assertTrue(run.plan.todaysParts(leapDay.plusDays(1)).isEmpty())
        assertEquals(3,run.plan.todaysParts(leapDay.plusDays(2)).size)
        assertTrue(run.plan.todaysParts(leapDay.plusDays(4)).isEmpty())
        val imported = run.items.first().script
        assertNotEquals(normal.id,imported.id)
        assertEquals(normal.steps,imported.steps)
        assertEquals(15,imported.recovery.maxMinutes)
        assertEquals("original.png",reopened.raw(imported)!!.steps.single().before)
        assertArrayEquals(png,reopened.file(imported,"secondary.png").readBytes())
        restored.validate(runs,flows,scripts,managed=true)
        restored.beginBatch(runs)
        runs.forEach { batch ->
            val progress = BatchProgress(restored,batch)
            batch.items.indices.forEach { verified(progress,batch,it) }
            assertEquals(3,progress.verified)
        }
        val finished = DailyLedger(folder) { leapInstant }
        assertTrue(finished.planBatch(flows,scripts,BatchMode.REMAINING).isEmpty())
        val report = Reports.group(finished.snapshot.value.history,emptyList()).single()
        assertEquals(2,report.games)
        assertEquals(9,report.breakdown[TaskState.VERIFIED])
        assertFalse(report.active)
    }

    @Test fun invalidCalendarDependencyOrCrossGameReferenceCannotEnterLibrary() {
        val store = Store(temp.newFolder())
        val archive = LibraryArchive(store,DailyLedger(File(store.root,"ledger")))
        val wide = scriptFor(jp,"wide")
        val tall = scriptFor(portrait,"tall")
        val other = scriptFor(tw,"other")
        val plan = routine(wide,"regular")
        val first = plan.parts.first()
        for (bad in listOf(
            first.copy(calendar=FlowCalendar(start="2027-02-29")),
            first.copy(calendar=FlowCalendar(interval=3)),
            first.copy(requiresId="third"),
            first.copy(scriptId=tall.id),
            first.copy(scriptId=other.id),
        )) {
            val invalid = plan.copy(parts=listOf(bad)+plan.parts.drop(1))
            val index = LibraryIndex(1,listOf(jp,tw),listOf(wide,tall,other),emptyList(),
                listOf(invalid),emptyList(),setOf(plan.id),emptyMap())
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("autoapp.json"))
                zip.write(Json.encodeToString(index).toByteArray())
                zip.closeEntry()
            }
            assertThrows(Exception::class.java) {
                archive.inspect(bytes.toByteArray().inputStream()) { }.close()
            }
            assertTrue(store.games().isEmpty())
            assertTrue(store.flows().isEmpty())
            assertTrue(store.root.listFiles().orEmpty().none { it.name.startsWith("incoming-") })
        }
    }

    @Test fun interruptedBatchSurvivesTwoRestartsAndResumesOnlyAfterReview() {
        val folder = temp.newFolder()
        val script = scriptFor(jp,"task")
        val plan = routine(script,"run")
        fun open() = DailyLedger(folder) { leapInstant }
        fun next(ledger: DailyLedger) = ledger.planBatch(listOf(plan),listOf(script),BatchMode.REMAINING)
        val first = open()
        first.setDay(jp,japan)
        first.configure(listOf(plan.id),setOf(plan.id))
        val run = next(first).single()
        first.beginBatch(listOf(run))
        val progress = BatchProgress(first,run)
        verified(progress,run,0)
        assertTrue(progress.mayBegin(1))
        progress.begin(1,script,2)
        progress.step(1)
        // Simulate losing the process while the second position is running, before touching the third.
        val recovered = open()
        val history = recovered.snapshot.value.history.associateBy { it.partId }
        assertEquals(TaskState.VERIFIED,history.getValue("first").state)
        assertEquals(TaskState.REVIEW,history.getValue("second").state)
        assertEquals(TaskState.SKIPPED,history.getValue("third").state)
        assertEquals(1,history.getValue("second").step)
        assertNull(recovered.snapshot.value.record(plan,run.date,plan.parts[2]))
        assertThrows(IllegalStateException::class.java) { next(recovered) }
        recovered.resolve(recovered.snapshot.value.records.single { it.state == TaskState.REVIEW },false)
        val again = open()
        val retry = next(again).single()
        assertEquals(listOf("second","third"),retry.items.map { it.part?.id })
        again.beginBatch(listOf(retry))
        val resume = BatchProgress(again,retry)
        verified(resume,retry,0)
        verified(resume,retry,1)
        val finished = open()
        assertTrue(next(finished).isEmpty())
        assertEquals(3,finished.snapshot.value.records.count { it.state == TaskState.VERIFIED })
        assertEquals(2,Reports.group(finished.snapshot.value.history,emptyList()).size)
        assertEquals(1,finished.snapshot.value.history.count { it.state == TaskState.REVIEW })
    }

    @Test fun ninetyGameDaysKeepOnlyLatestFiveHundredEventsWithoutDroppingCurrentEvidence() {
        // Two games, three positions each, 90 daily batches. Verify one position per game and
        // stop before the other two. This exercises 540 real scheduled rows and 540 file commits.
        val folder = temp.newFolder()
        val initial = Instant.parse("2028-02-01T12:00:00Z")
        var now = initial
        fun open() = DailyLedger(folder) { now }
        var ledger = open()
        val scripts = listOf(scriptFor(jp,"jp"),scriptFor(tw,"tw"))
        val flows = scripts.map { routine(it,"flow-" + it.id) }
        val order = flows.map { it.id }.reversed()
        ledger.setDay(jp,japan)
        ledger.setDay(tw,taiwan)
        ledger.configure(order,order.toSet())
        val expected = mutableListOf<Triple<String,String,String>>()
        repeat(90) { day ->
            now = initial.plusSeconds(day * 86400L)
            val runs = ledger.planBatch(flows,scripts,BatchMode.REMAINING)
            assertEquals(order,runs.map { it.plan.id })
            assertEquals(6,runs.sumOf { it.items.size })
            ledger.validate(runs,flows,scripts,managed=true)
            ledger.beginBatch(runs)
            // The ledger moves a changed entry to the end; closing untouched entries keeps order.
            for (run in runs) for (part in run.plan.parts.drop(1)) {
                expected.add(Triple(run.runId,run.plan.id,part.id))
            }
            for (run in runs) {
                now = now.plusSeconds(1)
                verified(BatchProgress(ledger,run),run,0)
                expected.add(Triple(run.runId,run.plan.id,"first"))
            }
            ledger.closePending(runs,"模拟手动结束")
            if ((day+1)%5 == 0) ledger = open()
            val snapshot = ledger.snapshot.value
            assertEquals(minOf(500,(day+1)*6),snapshot.history.size)
            assertEquals(2,snapshot.records.count { it.date == runs.first().date.toString() })
            val remaining = ledger.planBatch(flows,scripts,BatchMode.REMAINING)
            assertEquals(4,remaining.sumOf { it.items.size })
            assertTrue(remaining.all { BatchProgress(ledger,it).mayBegin(0) })
        }
        val state = ledger.snapshot.value
        assertEquals(540,expected.size)
        assertEquals(expected.takeLast(500),state.history.map { Triple(it.runId,it.planId,it.partId) })
        assertTrue(state.history.all { it.state == if (it.partId == "first") TaskState.VERIFIED else TaskState.SKIPPED })
        assertEquals(30,state.records.size)
        assertTrue(state.records.all { it.state == TaskState.VERIFIED && it.partId == "first" })
        val reports = Reports.group(state.history,emptyList())
        assertEquals(84,reports.size)
        assertEquals(6,reports.first().items.size)
        assertEquals(2,reports.first().games)
        assertEquals(2,reports.first().breakdown[TaskState.VERIFIED])
        assertEquals(4,reports.first().breakdown[TaskState.SKIPPED])
        assertTrue(folder.listFiles().orEmpty().none { it.extension=="tmp" })
    }

    @Test fun fourYearLocalCalendarMatchesDailyBatchesAcrossDstAndLeapDay() {
        val from = LocalDate.of(2027,1,1)
        val zone = ZoneId.of("America/New_York")
        val gameDay = GameDay(zone.id,4)
        val script = scriptFor(jp,"clock")
        val calendar = FlowCalendar(from.toString(),"2030-12-31",setOf(1,15,29,31),interval=2)
        val plan = routine(script,"clock-plan",calendar)
        val state = LedgerSnapshot(settings=mapOf(jp.pkg to gameDay))
        repeat(1461) { day ->
            val date = from.plusDays(day.toLong())
            val refresh = date.atTime(4,0).atZone(zone).toInstant()
            assertEquals(date.minusDays(1),gameDay.dateAt(refresh.minusMillis(1)))
            assertEquals(date,gameDay.dateAt(refresh))
            val enabled = day%2 == 0 && date.dayOfMonth in setOf(1,15,29,31)
            val runs = state.prepare(listOf(plan),listOf(script),BatchMode.REMAINING,refresh)
            assertEquals(if (enabled) 3 else 0,runs.sumOf { it.items.size })
            assertEquals(plan.queue(listOf(script),date),runs.flatMap { it.queue })
        }
    }
}
