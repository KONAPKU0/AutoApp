package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Generated frames and OCR boxes only. No display interaction. */
class PageLearningDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir,"page-learning-${UUID.randomUUID()}")
    private val store = Store(root)
    private val game = Game("example.learning","Demo",480,288)
    private val full = Region(0,0,480,288)
    @After fun cleanup() { root.deleteRecursively() }

    private fun frame(overlay: Boolean = false): Bitmap {
        val image = Bitmap.createBitmap(480,288,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint()
        if (!overlay) {
            canvas.drawColor(Color.rgb(170,165,130))
            paint.color = Color.BLACK
            for (i in 0..11) for (j in 0..7) if ((i+j)%2 == 0)
                canvas.drawCircle(20f + i*40,18f + j*36,3f,paint)
            paint.color = Color.YELLOW
            canvas.drawCircle(78f,60f,19f,paint)
            paint.color = Color.BLUE
            canvas.drawRect(73f,46f,86f,66f,paint)
        } else {
            canvas.drawColor(Color.DKGRAY)
            paint.color = Color.WHITE
            canvas.drawRect(64f,36f,416f,252f,paint)
            paint.color = Color.RED
            canvas.drawCircle(390f,60f,16f,paint)
            paint.color = Color.BLACK
            paint.strokeWidth = 4f
            canvas.drawLine(381f,51f,399f,69f,paint)
            canvas.drawLine(399f,51f,381f,69f,paint)
        }
        return image
    }

    @Test fun pageNeedsBothIndependentLandmarksAndTwoSteadyFrames() {
        val first = frame()
        val second = frame()
        val labels = listOf(Label("Tasks",Rect(40,40,120,80),.98f),Label("Inbox",Rect(195,90,267,120),.98f))
        try {
            fun sample(old: List<Label>) = pageSample(game,"Demo",store,app.vision,first,old,second,labels)
            assertNull(sample(labels.take(1)))
            assertNull(sample(labels + labels.first()))
            assertNull(sample(labels + Label("Loading",Rect(0,250,90,277),.95f)))
            val confirmed = requireNotNull(sample(labels))
            val match = FrameMatcher(profileAssets(game),store,app.vision,
                drafts=mapOf(confirmed.page.image to confirmed.png))
            val wait = confirmed.page.waitFor(game)
            val alternate = wait.copy(imageGroup=wait.imageGroup!!.let { group ->
                group.copy(anchor=group.anchor!!.copy(text="Other"))
            })
            val route = Step("选择页面",Kind.IF,yes=listOf(wait,alternate),no=listOf(Step("结束",Kind.STOP)),
                pageRoutes=listOf(0,-1),stableObservation=true,onTimeout=TimeoutAction.PAUSE)
            assertEquals(0,match.find(route,second,labels)?.page)
            val changed=labels.map { if (it.text==confirmed.page.word.text) it.copy(text="Other") else it }
            assertEquals(1,match.find(route,second,changed)?.page)
            assertTrue(route.actionsAtPage(1).isEmpty())
            assertNull(match.find(route,second,emptyList()))
            assertTrue(runCatching { match.find(route.copy(yes=listOf(wait,wait)),second,labels) }.isFailure)
            assertNotNull(match.find(wait,second,labels))
            assertNull(match.find(wait,second,labels.take(1)))
            assertNull(match.find(wait,second,listOf(Label("Inbox",Rect(370,180,450,210),.99f))))
        } finally { first.recycle(); second.recycle() }
    }

    @Test fun pausedDemonstrationRequiresIndependentReturnEvidenceAndExplicitSave() {
        val home = frame()
        val opened = frame(true)
        val tap = Step("点击",Kind.TAP,390,60,before="before-0.jpg")
        val target = Step("Tasks",Kind.TAP_TEXT,78,60,text="Tasks",before="tasks.jpg",region=Region(24,20,140,100))
        val source = Script(game,"Paused",listOf(target))
        val recorded = listOf(Label("Tasks",Rect(42,40,114,80),.99f))
        val title = Label("公告",Rect(175,45,247,72),.99f)
        val point = requireNotNull(InsertionPoint.at(source,target,0,1,false))
        val learner = LiveNoticeLearning(point,store,app.vision)
        try {
            val bg = home.cropPng(full)
            store.snapshot(source,target.before,bg)
            store.save(source)
            fun analyze(lines: List<Label>, after: List<Label> = recorded, press: Step = tap) =
                learner.evaluate(press,opened,lines,home,recorded,home,after)
            val lines = listOf(title)
            assertTrue(runCatching { analyze(lines,emptyList()) }.isFailure)
            assertTrue(runCatching { analyze(lines,press=tap.copy(x=330)) }.isFailure)
            assertTrue(runCatching { analyze(lines+recorded) }.isFailure)
            for (risk in listOf("選択","確認","购买","领取","Login")) {
                assertTrue(risk,runCatching { analyze(lines+Label(risk,Rect(200,180,290,210),.99f)) }.isFailure)
            }
            val (sample,mark) = analyze(lines)
            val demo = LiveNotice(point,sample,mark,opened.cropPng(full),bg,"temporary-recording")
            assertTrue(mark.contains('×'))
            assertTrue(store.assist(game).popups.isEmpty())
            assertEquals(listOf(source),store.scripts())
            val rule = demo.save(store)
            assertEquals(rule,store.assist(game).forRoute(source.id).popups.single())
            val helper = store.scripts().single { it.id == rule.scriptId }
            rule.requireHelper(helper)
            assertEquals(source,store.scripts().single { it.id == source.id })
            val matcher = FrameMatcher(helper,store,app.vision)
            assertEquals(Hit(390,60),matcher.find(helper.steps.single(),opened,lines))
            assertNull(matcher.find(helper.steps.single(),opened,emptyList()))
            assertTrue(runCatching { demo.save(store) }.isFailure)
            assertEquals(2,store.scripts().size)
        } finally { home.recycle(); opened.recycle() }
    }

    @Test fun discoverOnlyWhenClosingAnActionableNoticeRestoresThePreviousPage() {
        val home = frame()
        val open = frame(true)
        val box = Region(367,41,413,79)
        val title = Label("公告",Rect(175,45,247,72),.99f)
        val labels = listOf(title)
        val step = Step("关闭",Kind.TAP_IMAGE,x=390,y=60,templateBox=box,image="icon.png",
            region=Region(348,32,435,90),delayMs=350,before="before-1.jpg",after="after-1-1800.jpg",
            outcome=Outcome(image="out.png",region=Region(22,20,145,98),threshold=.96f))
        val first = Step("打开",Kind.TAP,before="before-0.jpg")
        val script = Script(game,"Demo",listOf(first,step))
        try {
            assertTrue(restoredAfterOverlay(home,open,home,box))
            assertFalse(restoredAfterOverlay(home,home,home,box))
            assertFalse(restoredAfterOverlay(open,open,home,box))
            store.snapshot(script,first.before,home.cropPng(full))
            store.snapshot(script,step.before,open.cropPng(full))
            store.snapshot(script,step.after,home.cropPng(full))
            store.snapshot(script,"out.png",home.cropPng(Region(40,40,120,80)))
            store.snapshot(script,step.image,open.cropPng(box))
            val learner = NoticeLearning(script,store,app.vision)
            assertNull(learner.suggest(1,open,emptyList()))
            assertNull(learner.suggest(1,open,labels+title))
            assertNull(learner.suggest(1,open,labels+Label("领取",Rect(80,90,216,140),.99f)))
            val sample = requireNotNull(learner.detect(1,title.text,open,labels))
            assertTrue(store.assist(game).popups.isEmpty())
            val match = FrameMatcher(script,store,app.vision,drafts=mapOf(sample.action.image to sample.crop))
            assertEquals(Hit(390,60),match.find(sample.action,open,labels))
            assertNull(match.find(sample.action,open,emptyList()))
            assertNull(match.find(sample.action,home,labels))
            store.snapshot(script,first.before,open.cropPng(full))
            assertNull(learner.detect(1,title.text,open,labels))
        } finally { home.recycle(); open.recycle() }
    }
}
