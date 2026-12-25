package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.konpaku.autoapp.vision.Label
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Synthetic frames only. No device service, game or test account is required. */
class OfflineSimulationDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir,"simulation-${UUID.randomUUID()}")
    private val store = Store(root)
    private val game = Game("example.simulation","Demo",480,288)
    private val frame = Region(0,0,480,288)
    private val crop = Region(40,40,120,80)
    private val area = Region(28,30,132,90)
    private val target = Step("目标",Kind.TAP_IMAGE,x=80,y=60,image="button.png",templateBox=crop,
        region=area,threshold=.97f,before="before-0.jpg",after="after-0-900.jpg",
        outcome=Outcome(image="finished.png",region=area,threshold=.97f))
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun sharedButtonsRejectTwoIdenticalPeaksInAWideAreaOnInspectionAndPlayback() {
        val broad=target.copy(region=frame)
        val script=Script(game,"共享图标",listOf(broad))
        save(script,false)
        val inspection=FrameMatcher(script,store,app.vision,verifyingTarget=true)
        val playback=FrameMatcher(script,store,app.vision)
        val linked=broad.copy(targetLink=TargetLink("a".repeat(64),"b".repeat(64)))
        val image=Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(image)
            store.readTargetFrame(script,broad.before) { canvas.drawBitmap(it,0f,0f,null) }
            assertNotNull(inspection.find(broad,image,emptyList()))
            assertNotNull(playback.find(linked,image,emptyList()))
            val original=Bitmap.createBitmap(image,crop.left,crop.top,crop.right-crop.left,crop.bottom-crop.top)
            try { canvas.drawBitmap(original,240f,40f,null) } finally { original.recycle() }
            assertNull(inspection.find(broad,image,emptyList()))
            assertTrue(inspection.vetoed)
            assertNull(playback.find(linked,image,emptyList()))
            assertTrue(playback.vetoed)
            val fallback=linked.copy(kind=Kind.TAP_TEXT,text="Menu")
            assertNull(playback.find(fallback,image,emptyList()))
            assertTrue(playback.vetoed)
            val labels=listOf(Label("Menu",Rect(40,40,120,80),.99f),Label("Menu",Rect(240,40,320,80),.99f))
            assertNull(playback.find(fallback,image,labels))
            assertTrue(playback.vetoed)
        } finally { image.recycle() }
    }

    @Test fun widenedTextRegionRefusesAmbiguousOrPartialLabelsAtPlayback() {
        val user=Step("普通入口",Kind.TAP_TEXT,x=70,y=70,text="Menu",region=Region(10,10,270,150),
            layoutVersion=12,fuzzy=true)
        val script=Script(game,"改版",listOf(user))
        val matcher=FrameMatcher(script,store,app.vision)
        val bitmap=Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888)
        try {
            val a=Label("Menu",Rect(20,50,125,90),.98f)
            val b=a.copy(box=Rect(150,50,240,90))
            assertNotNull(matcher.find(user,bitmap,listOf(b)))
            assertNull(matcher.find(user,bitmap,listOf(a,b)))
            assertNull(matcher.find(user,bitmap,listOf(b.copy(text="Menu40"))))
        } finally { bitmap.recycle() }
    }

    @Test fun layoutPatchRequiresStablePageAndAgreementAcrossBothFrames() {
        val script=Script(game,"页面改版",listOf(target))
        save(script,false)
        save(script,true)
        val matcher=FrameMatcher(script,store,app.vision,inspectModel=true)
        val landmarks=listOf(Label("Inventory",Rect(260,20,380,50),.97f),
            Label("Chapter",Rect(250,190,352,218),.98f))
        val images=mutableListOf<Bitmap>()
        fun image()=Bitmap.createBitmap(game.width,game.height,Bitmap.Config.ARGB_8888).also { images.add(it) }
        try {
            val old=image()
            val finish=image()
            store.readTargetFrame(script,target.before) { Canvas(old).drawBitmap(it,0f,0f,null) }
            store.readTargetFrame(script,target.after) { Canvas(finish).drawBitmap(it,0f,0f,null) }
            fun shifted(dx:Int):LayoutScreen {
                val current=image()
                Canvas(current).drawBitmap(old,dx.toFloat(),0f,null)
                return LayoutScreen(current,landmarks)
            }
            val original=LayoutScreen(old,landmarks)
            val after=LayoutScreen(finish,landmarks)
            val first=shifted(32)
            val another=shifted(32)
            val proof=requireNotNull(matcher.proveLayout(game,target,100,original,first,another,after))
            assertEquals(32,proof.dx)
            assertEquals(0,proof.dy)
            assertTrue(proof.region.right>area.right)
            assertNull(matcher.proveLayout(game,target,100,original,first,shifted(41),after))
            assertNull(matcher.proveLayout(game,target,100,original,first,another.copy(labels=landmarks.take(1)),after))
            assertNull(matcher.proveLayout(game,target,100,original,first,another,original))
            assertNull(matcher.proveLayout(game,target,100,original,first,original,after))
        } finally { images.forEach { it.recycle() } }
    }

    @Test fun targetLibraryRequiresBothSourceAndRecipientEvidenceBeforePublishing() = runBlocking {
        val source=Script(game,"来源",listOf(target))
        val good=Script(game,"正例",listOf(target.copy(timeoutMs=9400)))
        val other=Script(game,"反例",listOf(target.copy(after=target.before)))
        for (script in listOf(source,good,other)) {
            save(script,false)
            save(script,true)
            store.save(script)
        }
        val plan=store.testTargets(source,StepAddress(0),app.vision)
        val yes=plan.uses.indexOfFirst { it.script==good }
        val no=plan.uses.indexOfFirst { it.script==other }
        assertTrue(plan.uses[yes].note,plan.uses[yes].passed)
        assertFalse(plan.uses[no].passed)
        assertTrue(runCatching { store.applyTargets(plan,setOf(yes,no)) }.isFailure)
        assertTrue(store.scripts().contains(good))
        assertEquals(1,store.applyTargets(plan,setOf(yes)))
        val updated=store.scripts().single { it.id==good.id }
        assertEquals(9400L,updated.steps.single().timeoutMs)
        assertNotNull(updated.steps.single().targetLink)
        assertNotEquals(target.image,updated.steps.single().image)
        assertTrue(store.scripts().contains(other))
        assertFalse(store.file(updated,"history.txt").exists())
    }

    @Test fun titleAndStableAnchorsSurviveScalingButLoadingAndLowConfidenceAbstain() {
        fun sample(scale:Int)=listOf(Label("Daily Tasks",Rect(20*scale,10*scale,140*scale,34*scale),.97f),
            Label("任務一覧",Rect(300*scale,180*scale,400*scale,216*scale),.95f))
        val page=requireNotNull(game.scene(sample(1)))
        assertTrue(page.agrees(requireNotNull(game.copy(width=960,height=576).scene(sample(2)))))
        assertNull(game.scene(sample(1)+Label("Loading",Rect(310,230,400,260),.96f)))
        assertNull(game.scene(listOf(sample(1)[0],sample(1)[1].copy(score=.4f))))
    }

    @Test fun localRetrievalIdentifiesSimilarButtonsWithoutAuthorizingAnAction() = runBlocking {
        val second = target.copy(name="另一个按钮",image="another.png")
        val script = Script(game,"图标检索",listOf(target,second))
        save(script,false)
        store.snapshot(script,second.image,store.file(script,target.image).readBytes())
        val positions = script.simulationPositions()
        val hints = script.neighbours(positions,store,app.vision.retrieval)
        assertEquals(2,hints.size)
        assertTrue(hints.getValue(positions.first()).contains(positions.last().label(script)))
        val repeated=script.copy(steps=List(5) { target } + second)
        val addresses=repeated.simulationPositions()
        val distinct=repeated.neighbours(addresses,store,app.vision.retrieval)
        assertTrue(distinct.getValue(addresses.first()).contains(addresses.last().label(repeated)))
        assertTrue(script.neighbours(positions,store,null).isEmpty())
        assertFalse(store.file(script,"history.txt").exists())
    }

    @Test fun pageCropsAreNotIndependentScreenshots() = runBlocking {
        val markers = listOf("First","Second").map {
            SavedPage(it,"page-$it.png","Tasks",crop,WordAnchor("Menu",120,0))
                .waitFor(game).copy(name=it,onTimeout=TimeoutAction.PAUSE)
        }
        val branch = Step("页面",Kind.IF,yes=markers,no=listOf(Step("停止",Kind.STOP)),
            pageRoutes=listOf(0,-1),stableObservation=true,onTimeout=TimeoutAction.PAUSE)
        val script = Script(game,"检查",listOf(branch))
        val image = Bitmap.createBitmap(80,40,Bitmap.Config.ARGB_8888)
        try {
            for (marker in markers) store.snapshot(script,marker.image,image.cropPng(Region(0,0,80,40)))
        } finally { image.recycle() }
        val row = OfflineSimulation(script,store,app.vision).run().rows.first()
        assertEquals(SimulationStatus.CHECK,row.status)
        assertEquals(2,row.notes.count { "没有独立样图" in it })
        assertEquals(0,row.tested)
    }

    @Test fun switchingProfilesDoesNotLeakSameNamedTemplatesOrStatus() = runBlocking {
        withTimeout(90_000) {
            val profiles=(1..3).map { id ->
                val candidate=if (id==2) target.copy(outcome=Outcome(image=target.image,region=area,threshold=.97f)) else target
                val script=Script(game.copy(pkg="example.profile$id"),"日常",listOf(candidate))
                save(script,false)
                save(script,true)
                store.save(script)
                script
            }
            repeat(5) {
                for((i,script) in profiles.withIndex()) {
                    val report=OfflineSimulation(script,store,app.vision).run()
                    assertEquals(if (i==1) SimulationStatus.FAILED else SimulationStatus.MATCH,report.rows.single().status)
                    assertFalse(store.file(script,"history.txt").exists())
                }
            }
            assertEquals(profiles.toSet(),store.scripts().toSet())
        }
    }

    private fun save(script: Script, end: Boolean, variant: Boolean = false): ByteArray {
        val picture = Bitmap.createBitmap(480,288,Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(picture)
            canvas.drawColor(Color.rgb(155,168,135))
            val p = Paint()
            for (i in 0..11) for (j in 0..7) if ((i+j)%2 == 0)
                canvas.drawCircle(20f + i*40,18f + j*36,3f,p)
            if (end) {
                p.color = Color.RED
                canvas.drawRect(45f,43f,75f,77f,p)
                p.color = Color.WHITE
                canvas.drawCircle(95f,60f,13f,p)
            } else {
                p.color = Color.YELLOW
                canvas.drawCircle(78f,60f,19f,p)
                p.color = Color.BLUE
                canvas.drawRect(73f,46f,86f,66f,p)
            }
            if (variant) canvas.drawRect(307f,216f,324f,239f,p)
            else {
                store.snapshot(script,if (end) "finished.png" else target.image,picture.cropPng(crop))
                store.snapshot(script,if (end) target.after else target.before,picture.cropPng(frame))
            }
            return picture.cropPng(frame)
        } finally { picture.recycle() }
    }

    @Test fun flowHandoffRequiresOneSampleMatchingBothScriptsOrRemainsUnverified() = runBlocking {
        val before = Script(game,"前项",listOf(target))
        val after = Script(game,"后项",listOf(target.copy(kind=Kind.WAIT_IMAGE,image="finished.png",outcome=null)))
        save(after,true)
        save(after,false)
        val check = OfflineSimulation(before,store,app.vision)
        assertTrue(check.handoff(after).startsWith("未验证"))
        save(before,true)
        val result = check.handoff(after)
        assertTrue(result,result.startsWith("样图衔接命中"))
        assertTrue(check.handoff(after.copy(steps=listOf(target))).startsWith("未验证"))
        val wrong = before.copy(steps=listOf(target.copy(outcome=Outcome(image=target.image,region=area))))
        save(before,false)
        assertTrue(OfflineSimulation(wrong,store,app.vision).handoff(after).startsWith("未验证"))
    }

    @Test fun findsPreexistingCompletionAndTestsBothNestedBranchesWithoutWritingResults() = runBlocking {
        val wrong = target.copy(outcome=Outcome(image="button.png",region=area,threshold=.97f))
        val conditional = Step("分支",Kind.IF,before=target.before,image=target.image,otherwiseImage="finished.png",
            region=area,threshold=.97f,yes=listOf(Step("循环",Kind.LOOP,count=5,yes=listOf(target))),
            no=listOf(wrong))
        val script = Script(game,"模拟",listOf(conditional))
        save(script,false)
        save(script,true)
        store.save(script)
        val report = OfflineSimulation(script,store,app.vision).run()
        assertEquals(4,report.rows.size)
        assertEquals(true,report.rows.first().source.side)
        assertEquals(SimulationStatus.CONTROL,report.rows[1].status)
        assertEquals(SimulationStatus.MATCH,report.rows[2].status)
        assertEquals(SimulationStatus.FAILED,report.rows.last().status)
        assertTrue(report.rows.last().source.detail.contains("点击前"))
        assertEquals(script,store.scripts().single())
        assertFalse(store.file(script,"history.txt").exists())
    }

    @Test fun deduplicatesWitnessesAndDoesNotScoreFailureAsProof() = runBlocking {
        val script = Script(game,"历史",listOf(target))
        save(script,false)
        save(script,true)
        store.save(script)
        val good = save(script,false,true)
        store.reviewSamples.remember(script,target,listOf(good,good))
        store.failure(script,1,"模拟用例",save(script,true,true))
        val report = OfflineSimulation(script,store,app.vision).run()
        assertEquals(1,report.tested)
        assertEquals(1,report.passed)
        assertEquals(1,report.incidents)
        assertEquals(SimulationStatus.CHECK,report.rows.single().status)
    }

    @Test fun clearerLateFrameIsOfferedButDoesNotRewriteTheWrongPrimaryResult() = runBlocking {
        val changed = target.copy(after="after-0-300.jpg",frames=listOf(target.after))
        val script = Script(game,"卡顿",listOf(changed))
        val prior = save(script,false)
        save(script,true)
        store.snapshot(script,changed.after,prior)
        store.save(script)
        val row = OfflineSimulation(script,store,app.vision).run().rows.single()
        assertEquals(SimulationStatus.MATCH,row.source.status)
        assertEquals(SimulationStatus.FAILED,row.result?.status)
        assertTrue(row.notes.any { "关键帧" in it })
        assertEquals(changed,store.scripts().single().steps.single())
    }

    @Test fun cancellationStopsAtFrameBoundaryAndAllowsFreshInspection() = runBlocking {
        val script = Script(game,"中止",listOf(target,target.copy(before="missing.jpg")))
        save(script,false)
        save(script,true)
        store.save(script)
        val sim = OfflineSimulation(script,store,app.vision)
        val visited = mutableListOf<Int>()
        val task = launch {
            sim.run { count,_,_ ->
                visited += count
                cancel()
            }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(listOf(1),visited)
        val report = sim.run()
        assertEquals(SimulationStatus.MATCH,report.rows.first().status)
        assertEquals(SimulationStatus.FAILED,report.rows.last().status)
    }
}
