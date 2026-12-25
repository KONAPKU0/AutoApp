package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.optimizeIcon
import com.konpaku.autoapp.vision.Label
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** The stub consumes real matcher outputs but never sends an event to the phone display. */
class IconPlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir, "icon-play-${UUID.randomUUID()}")
    private val store = Store(root)
    private val game = Game("example.icon", "Demo", 480, 288)
    private val box = Region(96, 110, 184, 178)
    private val area = Region(40, 60, 330, 228)
    private val step = Step("打开图标", Kind.TAP_IMAGE, x = 151, y = 137, image = "icon.png",
        before = "source.png", after = "destination.png", templateBox = box, region = area, timeoutMs = 9000,
        outcome = Outcome(image = "end.png", region = Region(343, 12, 464, 122), threshold = .95f))
    private val script = Script(game, "Icons", listOf(step))
    private val vision get() = app.vision
    @After fun cleanup() { root.deleteRecursively() }

    private fun Bitmap.png() = ByteArrayOutputStream().use {
        check(compress(Bitmap.CompressFormat.PNG,100,it))
        it.toByteArray()
    }

    private fun scene(bg: Int, dx: Int = 0, end: Boolean = false, duplicate: Boolean = false): Bitmap {
        val bitmap = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(22,31,41))
        paint.color = Color.rgb(212, 155, 72)
        for (i in 0..11) for (j in 0..7)
            if ((i + j) % 2 == 0) canvas.drawCircle(20f + i * 40, 18f + j * 36, 3f, paint)
        if (end) {
            paint.color = Color.YELLOW
            canvas.drawCircle(400f, 60f, 27f, paint)
            paint.color = Color.BLUE
            canvas.drawRect(388f, 39f, 402f, 70f, paint)
        } else {
            paint.color = bg
            canvas.drawRect(40f,60f,330f,228f,paint)
            fun icon(x: Float) {
                paint.color = Color.rgb(37,76,187)
                canvas.drawCircle(x,144f,29f,paint)
                paint.color = Color.rgb(246,179,34)
                canvas.drawRect(x-17f,129f,x+16f,157f,paint)
                paint.color = Color.rgb(80,27,77)
                canvas.drawCircle(x-5f,139f,7f,paint)
                canvas.drawRect(x+7f,141f,x+13f,155f,paint)
            }
            icon(140f + dx)
            if (duplicate) icon(260f)
        }
        return bitmap
    }

    private inner class Device(val frames: List<ByteArray>, val destination: ByteArray) : com.konpaku.autoapp.device.SimulatedFrameDevice() {
        val touches = mutableListOf<Pair<Int,Int>>()
        var onUp: () -> Unit = {}
        var scans = 0
        override fun start(pkg:String,width:Int,height:Int,dpi:Int): Int = error("Unexpected launch")
        override fun stop() = Unit
        override fun destroy() = Unit
        override fun preview(surface:Surface?) = Unit
        override fun valid(pkg:String) = pkg == game.pkg
        override fun localFrame(pkg: String) = frame()
        override fun frame() = if (touches.isEmpty()) frames[scans++ % frames.size] else destination
        override fun touch(action:Int,x:Int,y:Int,contact:Int):Boolean {
            if (action == 1) {
                touches += x to y
                onUp()
            }
            return true
        }
    }

    private fun fixture(dx: Int, run: suspend (Device, Script) -> Unit) = runBlocking {
        val source = scene(Color.BLACK)
        val a = scene(Color.rgb(150,100,76),dx)
        val b = scene(Color.rgb(85,157,101),dx)
        val end = scene(Color.BLACK, end = true)
        val icon = Bitmap.createBitmap(source,96,110,88,68)
        val result = Bitmap.createBitmap(end,368,28,64,64)
        try {
            store.snapshot(script, "source.png",source.png())
            store.snapshot(script, "icon.png",icon.png())
            store.snapshot(script, "end.png",result.png())
            store.snapshot(script, "destination.png",end.png())
            val profile = requireNotNull(vision.optimizeIcon(source,box,listOf(a,b),area))
            val actual = if (dx == 0) script else script.copy(steps = listOf(step.copy(enhance = profile.settings)))
            store.save(actual)
            withTimeout(30_000) { run(Device(listOf(a.png(), b.png()),end.png()),actual) }
        } finally { listOf(source,a,b,end,icon,result).forEach { it.recycle() } }
    }

    @Test fun sameIconAlternatingBetweenTwoHeightsGetsOneTapAndNoCalibration() = fixture(0) { demo, source ->
        val icon = step.copy(region = Region(80,88,200,198))
        val original = scene(Color.BLACK)
        val shifted = scene(Color.BLACK)
        try {
            val canvas = Canvas(shifted)
            canvas.drawRect(72f,90f,202f,198f,Paint().apply { color = Color.BLACK })
            canvas.drawBitmap(original,Rect(96,110,184,178),Rect(96,113,184,181),null)
            val device = Device(listOf(original.png(),shifted.png()),demo.destination)
            val moving = source.copy(steps = listOf(icon))
            val player = Player(device,vision,store,onPause = { error(it) },adaptIcons = true)
            assertEquals("已完成 1 轮",player.play(moving))
            assertEquals(listOf(icon.x to icon.y),device.touches)
            assertTrue(store.iconSamples(moving,icon).isEmpty())
        } finally { original.recycle(); shifted.recycle() }
    }

    @Test fun movingIconNeverAcceptsWeakAmbiguousDistantOrConsequentialMatches() {
        val target = step.copy(region = Region(80,88,200,198))
        val a = Hit(151,137)
        val b = Hit(151,141)
        val first = Label("",Rect(96,110,184,178),.97f,.5f)
        val next = Label("",Rect(96,114,184,182),.98f,.5f)
        assertTrue(target.sameMovingIcon(a,b,first,next))
        assertFalse(target.sameMovingIcon(a,b,first,next.copy(score=.93f)))
        assertFalse(target.sameMovingIcon(a,b,first.copy(secondScore=.96f),next))
        assertFalse(target.sameMovingIcon(a,b,first,next.copy(secondScore=.94f)))
        assertFalse(target.sameMovingIcon(a,b.copy(y=155),first,next))
        assertFalse(target.sameMovingIcon(a,b.copy(approval=true),first,next))
        assertFalse(target.sameMovingIcon(a,b.copy(positive=false),first,next))
        assertFalse(target.copy(name="领取奖励").sameMovingIcon(a,b,first,next))
        assertFalse(target.copy(name="確認").sameMovingIcon(a,b,first,next))
        assertFalse(target.copy(text="任务",allowRetry=true).sameMovingIcon(a,b,first,next))
        assertFalse(target.copy(lostJump=true).sameMovingIcon(a,b,first,next))
        assertFalse(target.copy(outcome=null).sameMovingIcon(a,b,first,next))
        assertFalse(target.copy(threshold=.99f).sameMovingIcon(a,b,first,next))
        assertFalse(step.sameMovingIcon(a,b,first,next)) // Unrestricted search area.
        assertFalse(motionAllowed(listOf(Label("消耗",Rect(77,124,90,154),.99f)),a))
        assertFalse(motionAllowed(listOf(Label("確認購買",Rect(322,10,431,60),.99f)),a))
        assertFalse(motionAllowed(listOf(Label("領取",Rect(135,124,166,154),.99f)),a))
        assertTrue(motionAllowed(listOf(Label("消耗",Rect(322,10,431,60),.99f)),a))
    }

    @Test fun versionChangeRequiresANewVerifiedReplayAndReadableTemplates() = fixture(0) { demo, actual ->
        fun inspect(version:Long, saved:VersionMemory) = store.reviewUpdate(listOf(actual),version,saved) { s,file ->
            val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(store.file(s,file).path,options)
            options.outWidth > 0 && options.outHeight > 0
        }
        val before = inspect(1,VersionMemory())
        val after = inspect(2,before.memory)
        assertTrue(after.scripts.isNotEmpty())
        val device = Device(listOf(store.file(actual,"source.png").readBytes()),demo.destination)
        val player = Player(device,vision,store,onPause={ error(it) },versionFor={ 2L })
        assertEquals("已完成 1 轮",player.play(actual))
        assertEquals(listOf(151 to 137),device.touches)
        val verified = inspect(2,after.memory)
        assertTrue(verified.scripts.toString(),verified.scripts.isEmpty())
        store.snapshot(actual,"icon.png",byteArrayOf(0,1,2))
        assertTrue(inspect(2,verified.memory).scripts.isNotEmpty())
        assertEquals(1,device.touches.size)
    }

    @Test fun historyFitsOneFrameAndChecksIndependentSuccessWithoutInput() = fixture(0) { device, actual ->
        store.rememberIcon(actual,step,device.frames.first(),null)
        assertNull(checkIconHistory(actual,step,store,vision)?.suggestion)
        store.rememberIcon(actual,step,device.frames.last(),null)
        val report = requireNotNull(checkIconHistory(actual,step,store,vision))
        assertTrue(report.message,report.suggestion?.weighted == true)
        assertTrue(report.comparison.first().startsWith("原图"))
        assertEquals(1,report.comparison.count { it.endsWith("入选") })
        assertTrue(report.comparison.last().startsWith("独立验证"))
        val grouped = step.copy(imageGroup=ImageGroup(box,negative=listOf("icon.png")))
        device.frames.forEach { store.rememberIcon(actual,grouped,it,null) }
        val blocked = requireNotNull(checkIconHistory(actual,grouped,store,vision))
        assertNull(blocked.suggestion)
        assertTrue(blocked.comparison.toString(),blocked.comparison.any { it.contains("反例未排除") })
        assertEquals(actual,store.scripts().single())
        assertTrue(device.touches.isEmpty())
    }

    @Test fun duplicateOnNewestFrameCannotTrainOrSelectAnotherCandidate() = fixture(0) { device, actual ->
        val duplicate = scene(Color.rgb(85,157,101), duplicate = true)
        try {
            store.rememberIcon(actual,step,device.frames.first(),null)
            store.rememberIcon(actual,step,duplicate.png(),null)
            val report = requireNotNull(checkIconHistory(actual,step,store,vision))
            assertNull(report.suggestion)
            assertEquals(1,report.comparison.count { it.endsWith("入选") })
            assertTrue(report.message,report.message.contains("独立验证"))
            assertTrue(device.touches.isEmpty())
        } finally { duplicate.recycle() }
    }

    @Test fun disabledStateInsideAnIgnoredRegionVetoesPerfectWeightedMatch() = fixture(0) { device, actual ->
        val disabled = scene(Color.BLACK)
        try {
            val cells = BooleanArray(MaskGrid.WIDTH * MaskGrid.HEIGHT) { i ->
                val x = i % MaskGrid.WIDTH
                val y = i / MaskGrid.WIDTH
                x in 35..93 && y in 17..47
            }
            val target = step.copy(enhance = Enhancement(mask = MaskGrid.excluding(cells).encode(), weighted = true))
            val matcher = FrameMatcher(actual,store,vision)
            assertNotNull(matcher.find(target,disabled,emptyList()))
            Canvas(disabled).drawRect(123f,130f,158f,158f,Paint().apply { color = Color.LTGRAY })
            assertNull(matcher.find(target,disabled,emptyList()))
            assertTrue(matcher.vetoed)
            assertTrue(device.touches.isEmpty())
        } finally { disabled.recycle() }
    }

    @Test fun fallbackOcrUsesRecordedPointWhenWordMoves() = fixture(0) { device, actual ->
        val moved = scene(Color.BLACK)
        try {
            val tap = step.copy(kind=Kind.TAP_TEXT,text="图鉴",textAnchor=Region(100,120,170,155))
            val word = Label("图鉴",Rect(182,142,252,177),.98f)
            assertEquals(Hit(233,159),FrameMatcher(actual,store,vision).find(tap,moved,listOf(word)))
            assertTrue(device.touches.isEmpty())
        } finally { moved.recycle() }
    }

    @Test fun freshFrameUsesMaskedLocationAndOriginalOffset() = fixture(5) { device, actual ->
        val player = Player(device,vision,store,onPause = { error(it) },adaptIcons = false,versionFor = { 7L })
        assertEquals("已完成 1 轮",player.play(actual))
        assertEquals(listOf(156 to 137),device.touches)
        assertTrue(store.iconSamples(actual,actual.steps.single()).isEmpty())
        val track = Stability(store,actual,7L).track(actual.steps.single())
        assertEquals(1,track.passed)
        assertTrue(track.outdated(8L))
        assertTrue(track.samples.single().confirm > 0)
    }

    @Test fun reviewChecksIndependentFramesAndCanApplyOnlyTheVerifiedMask() = fixture(0) { device, actual ->
        val initial = mutableListOf<ReviewItem>()
        OfflineReview(actual, store, vision).run { initial += it }
        assertTrue(initial.single().needsReview)
        assertNull(initial.single().repeat?.score)
        store.reviewSamples.remember(actual,step,device.frames)
        val rows = mutableListOf<ReviewItem>()
        val plan = OfflineReview(actual, store, vision).run { rows += it }
        assertEquals(rows.single().detail, 2, rows.single().repeat?.tested)
        assertFalse(rows.single().repeat!!.reliable)
        assertEquals(1, plan.proposals.size)
        val better = plan.applyTo(actual,setOf(0))
        assertTrue(better.steps.single().enhance.weighted)
        assertEquals(step,better.steps.single().copy(enhance = step.enhance))
        OfflineReview(better, store, vision).run { assertEquals(100,it.repeat?.score) }
        assertEquals(actual,store.scripts().single())
        assertTrue(device.touches.isEmpty())
    }

    @Test fun rawMismatchCanLearnOnlyAfterVerifiedResult() = fixture(0) { device, actual ->
        val player = Player(device,vision,store,onPause = { error(it) })
        assertEquals("已完成 1 轮",player.play(actual))
        assertEquals(listOf(151 to 137), device.touches)
        assertTrue(device.scans >= 3)
        assertTrue(store.recalledIcon(actual,step)?.weighted == true)
        assertEquals(1,store.iconSamples(actual,step).size)
        assertEquals(actual,store.scripts().single())
    }

    @Test fun pausedTemplateRepairChecksTwoLiveFramesResumesOnlyOnceAndIsUndoable() = fixture(0) { device, original ->
        coroutineScope {
            val actual = original.copy(steps = listOf(step.copy(timeoutMs = 3000)))
            store.save(actual)
            val paused = CompletableDeferred<Unit>()
            val player = Player(device, vision, store, adaptIcons = false, onPause = {
                if (!paused.complete(Unit)) error(it)
            })
            val run = async { player.play(actual) }
            try {
                paused.await()
                val incident = requireNotNull(player.templateIncident)
                val record = requireNotNull(Reports.latest(store,actual))
                val report = requireNotNull(TemplateCorrection.inspect(incident,store,vision))
                val repair = requireNotNull(report.correction) { report.message }
                assertTrue(repair.score > (report.previous ?: 0f))
                val seen = device.scans
                repair.verify(device,store,vision)
                assertEquals(seen + 2, device.scans)
                assertTrue(device.touches.isEmpty())
                val updated = repair.save(store,actual,record)
                assertFalse(updated.steps.single().allowRetry)
                assertTrue(updated.steps.single().enhance.weighted)
                assertEquals(step.outcome, updated.steps.single().outcome)
                player.useCorrection(repair)
                assertTrue(runCatching { player.useCorrection(repair) }.isFailure)
                player.resume()
                assertEquals("已完成 1 轮", run.await())
                assertEquals(listOf(151 to 137),device.touches)
                val prior = store.restore(updated,store.revisions(updated).first()).steps.single()
                assertEquals(step.enhance, prior.enhance)
                assertEquals(step.allowRetry, prior.allowRetry)
            } finally { player.stop() }
        }
    }

    @Test fun maskTrialNeedsTwoIndependentSuccessesAndTwoSafeLiveFrames() = fixture(0) { device, original ->
        val target = step.copy(region=Region(70,88,207,200))
        val actual = original.copy(steps=listOf(target))
        store.save(actual)
        val reason = target.name + " · 等待目标超时"
        val image = store.failure(actual,1,reason,device.frames.first())
        val incident = requireNotNull(TemplateIncident.at(actual,0,target,false,image,reason))
        assertTrue(target.mayRepairOnce())
        store.rememberIcon(actual,target,device.frames.last(),null)
        assertNull(incident.trustedRepair(device,store,vision))
        assertEquals(0,device.scans)
        val third = scene(Color.rgb(110,120,156))
        try { store.rememberIcon(actual,target,third.png(),null) } finally { third.recycle() }
        assertEquals(2,store.iconSamples(actual,target).size)
        val changed = Device(listOf(device.frames.first(),device.destination),device.destination)
        assertNull(incident.trustedRepair(changed,store,vision))
        assertTrue(changed.touches.isEmpty())
        val fix = requireNotNull(incident.trustedRepair(device,store,vision))
        assertEquals(2,device.scans)
        assertFalse(fix.revised.allowRetry)
        assertEquals(target.outcome,fix.revised.outcome)
        assertTrue(device.touches.isEmpty())
        assertEquals(actual,store.scripts().single())
    }

    @Test fun localRepairCommitsAfterResultAndWithdrawsOnNextMismatch() = fixture(0) { device, original ->
        val target = step.copy(region=Region(70,88,207,200),timeoutMs=3_000)
        val actual = original.copy(steps=listOf(target))
        store.save(actual)
        val third = scene(Color.rgb(110,120,156))
        store.rememberIcon(actual,target,device.frames.last(),null)
        try { store.rememberIcon(actual,target,third.png(),null) } finally { third.recycle() }
        var pendingOnRelease = false
        device.onUp = { pendingOnRelease = store.maskTrials(actual).singleOrNull()?.let {
            it.mask == null && it.successes == 0
        } == true }
        val player = Player(device,vision,store,onPause={ error(it) }).apply { autoRepair = true }
        assertEquals("已完成 1 轮",player.play(actual))
        assertTrue(pendingOnRelease)
        assertEquals(listOf(151 to 137),device.touches)
        val accepted = store.maskTrials(actual).single()
        assertTrue(accepted.mask?.weighted == true)
        assertEquals(1,accepted.successes)
        assertNull(store.recalledIcon(actual,target))
        val changed = Device(listOf(device.frames.first(),device.destination),device.destination)
        val reason = target.name + " · 等待目标超时"
        val image = store.failure(actual,1,reason,device.frames.first())
        val incident = requireNotNull(TemplateIncident.at(actual,0,target,false,image,reason))
        assertNull(incident.beginMaskTrial(changed,store,vision,0))
        assertNull(store.maskTrials(actual).single().mask)
        assertNull(incident.beginMaskTrial(changed,store,vision,0))
        assertTrue(changed.touches.isEmpty())
        assertEquals(actual,store.scripts().single())
    }

    @Test fun competingPeaksAndDesaturatedIconsAreNotNegatives() {
        val icon = Bitmap.createBitmap(48,48,Bitmap.Config.ARGB_8888)
        val frame = Bitmap.createBitmap(80,48,Bitmap.Config.ARGB_8888)
        val region = Rect(0,0,80,48)
        val settings = Enhancement(weighted=true,mask=MaskGrid.excluding(
            BooleanArray(MaskGrid.WIDTH*MaskGrid.HEIGHT) { it<128 }).encode())
        try {
            fun color(x: Int,y: Int) = if ((x%16 < 6) xor (y%13 < 4)) Color.YELLOW else Color.BLUE
            for (y in 0 until 48) for (x in 0 until 80) {
                frame.setPixel(x,y,color(x,y))
                if (x<48) icon.setPixel(x,y,color(x,y))
            }
            assertNull(vision.matchEnhanced(frame,icon,region,settings))
            assertFalse(vision.disprovesIcon(frame,icon,region,settings,.92f))
            for (y in 0 until 48) for (x in 0 until 48)
                frame.setPixel(x,y,if(color(x,y)==Color.BLUE) Color.BLACK else Color.WHITE)
            assertFalse(vision.disprovesIcon(frame,icon,Rect(0,0,48,48),settings.copy(iconGray=true),.92f))
        } finally { frame.recycle(); icon.recycle() }
    }

    @Test fun destinationMustDisproveTheIconBeforeAnyTrial() = fixture(0) { device, original ->
        val target = step.copy(region=Region(70,88,207,200))
        val actual = original.copy(steps=listOf(target))
        store.save(actual)
        device.frames.forEach { store.rememberIcon(actual,target,it,null) }
        val reason = target.name + " · 等待目标超时"
        val image = store.failure(actual,1,reason,device.frames.first())
        val incident = requireNotNull(TemplateIncident.at(actual,0,target,false,image,reason))
        // The result really is visible but the target remains clickable on this page.
        val frame = scene(Color.BLACK)
        val result = scene(Color.BLACK,end=true)
        try {
            val roi = Rect(343,12,464,122)
            Canvas(frame).drawBitmap(result,roi,roi,null)
            store.snapshot(actual,target.after,frame.png())
            assertNull(incident.beginMaskTrial(device,store,vision,0))
            assertEquals(0,device.scans)
            assertTrue(store.maskTrials(actual).isEmpty())
            assertTrue(device.touches.isEmpty())
        } finally { frame.recycle(); result.recycle() }
    }

    @Test fun trialWhoseTapDidNotReachExpectedResultDoesNotLearnOrRepeat() = fixture(0) { demo, original ->
        val target = step.copy(region=Region(70,88,207,200),timeoutMs=3_000)
        val actual = original.copy(steps=listOf(target))
        store.save(actual)
        val third = scene(Color.rgb(110,120,156))
        store.rememberIcon(actual,target,demo.frames.last(),null)
        try { store.rememberIcon(actual,target,third.png(),null) } finally { third.recycle() }
        val stuck = Device(listOf(demo.frames.first()),demo.frames.first())
        val paused = CompletableDeferred<String>()
        val player = Player(stuck,vision,store,onPause={ paused.complete(it) }).apply { autoRepair=true }
        coroutineScope {
            val run = async { player.play(actual) }
            try {
                val message = paused.await()
                assertTrue(message,message.contains("已恢复原规则"))
                assertEquals(listOf(151 to 137),stuck.touches)
                assertNull(store.maskTrials(actual).single().mask)
                assertNull(store.recalledIcon(actual,target))
                assertEquals(actual,store.scripts().single())
            } finally { player.stop(); run.await() }
        }
    }

    @Test fun duplicateOrChangedPageOrReplacedCaptureCannotAuthorizeRepair() = fixture(0) { device, actual ->
        val reason = step.name + " · 等待目标超时"
        val image = store.failure(actual,1,reason,device.frames.first())
        val incident = requireNotNull(TemplateIncident.at(actual,0,step,false,image,reason))
        val record = requireNotNull(Reports.latest(store,actual))
        val fix = requireNotNull(TemplateCorrection.inspect(incident,store,vision)?.correction)
        val duplicate = scene(Color.rgb(150,100,76), duplicate = true)
        try {
            for (frame in listOf(duplicate.png(),device.destination)) {
                val interrupted = Device(listOf(device.frames.first(),frame), device.destination)
                assertTrue(runCatching { fix.verify(interrupted,store,vision) }.isFailure)
                assertTrue(interrupted.touches.isEmpty())
            }
            store.snapshot(actual,image,duplicate.png())
            assertTrue(runCatching { fix.save(store,actual,record) }.isFailure)
            assertEquals(actual,store.scripts().single())
        } finally { duplicate.recycle() }
    }

    @Test fun noCorrectionForOtherPageOrDuplicatedIcon() = fixture(0) { _, actual ->
        val different = scene(Color.WHITE).also { it.eraseColor(Color.BLACK) }
        val duplicate = scene(Color.BLACK,duplicate = true)
        try {
            for (frame in listOf(different, duplicate)) {
                val model = IconCalibration(actual,step,store,vision)
                repeat(2) { assertNull(model.propose(frame,frame.png(),emptyList())) }
            }
            assertNull(store.recalledIcon(actual,step))
        } finally { different.recycle(); duplicate.recycle() }
    }

    @Test fun pausedOnReleaseCannotTeachAnUnattendedCalibration() = fixture(0) { device, actual ->
        coroutineScope {
            val player = Player(device,vision,store,onPause = { error(it) })
            val paused = CompletableDeferred<Unit>()
            device.onUp = { player.pause(); paused.complete(Unit) }
            val run = async { player.play(actual) }
            paused.await()
            player.awaitPaused()
            player.resume()
            assertEquals("已完成 1 轮",run.await())
            assertEquals(1, device.touches.size)
            assertTrue(store.iconSamples(actual,step).isEmpty())
            assertNull(store.recalledIcon(actual,step))
        }
    }

    @Test fun newBadgeOrFixedReplacementOrNearbyRedemptionCannotTeachMask() = fixture(0) { _, actual ->
        val a = scene(Color.rgb(150,100,76))
        val b = scene(Color.rgb(85,157,101))
        val other = scene(Color.BLACK).also { it.eraseColor(Color.BLACK) }
        try {
            val fixed = IconCalibration(actual,step,store,vision)
            repeat(2) { assertNull(fixed.propose(a,a.png(),emptyList())) }
            assertFalse(safeIconPage(listOf(Label("兌 換", Rect(120,126,156,148), .99f)),step.x,step.y))
            val good = IconCalibration(actual,step,store,vision)
            assertNull(good.propose(a,a.png(),emptyList()))
            val mask = requireNotNull(good.propose(b,b.png(),emptyList())).enhance
            val hit = Hit(step.x, step.y)
            assertTrue(good.confirms(b,hit,mask))
            assertFalse(good.confirms(other,hit,mask))
            for (frame in listOf(a,b)) Canvas(frame).drawRect(129f,133f,151f,155f,Paint().apply { color = Color.GREEN })
            assertFalse(good.confirms(b,hit,mask))
            val changed = IconCalibration(actual,step,store,vision)
            for (frame in listOf(a,b)) assertNull(changed.propose(frame,frame.png(),emptyList()))
        } finally { a.recycle(); b.recycle(); other.recycle() }
    }
}
