package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import org.junit.Assert.*
import org.junit.Test

class CompletionGuardDeviceTest {
    @Test fun matcherUsesBothPageAnchorsRejectsCompetingRowsAndNeverFallsBackToDisappearance() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
        val click=Step("领取",Kind.TAP_TEXT,400,190,text="一键领取",before="demo.jpg")
        val source=Script(Game("com.example.demo","Demo",480,288),"Test",listOf(click))
        fun label(text:String,x:Int,y:Int)=Label(text,Rect(x-20,y-8,x+20,y+8),.98f)
        val page=listOf(label("每日任务",80,50),label("本周进度",320,50))
        val before=page+label("一键领取",400,190)
        val done=page+label("暂无可领奖励",230,130)
        val evidence=click.suggestCompletion(before.statusWords(),done.statusWords())
        val script=source.withCompletion(0,1,evidence)
        val matcher=FrameMatcher(script,app.store,app.vision)
        val bitmap=Bitmap.createBitmap(480,288,Bitmap.Config.ARGB_8888)
        try {
            fun hit(words:List<Label>) = matcher.find(script.steps.single(),bitmap,words)
            assertEquals(true,hit(before)?.positive)
            assertEquals(false,hit(done)?.positive)
            assertNull(hit(page))
            assertNull(hit(done.drop(1)))
            assertNull(hit(done+label("领取",400,240)))
            assertNull(hit(done+label("Loading",380,260)))
            val parent=script.steps.single()
            val button=before.last()
            val tap=Hit(400,190)
            assertTrue(parent.confirmsTaskTap(click,tap,button,before))
            assertFalse(parent.confirmsTaskTap(click,tap,button,done))
            assertFalse(parent.confirmsTaskTap(click,tap,button,before.drop(1)))
            assertFalse(parent.confirmsTaskTap(click,tap,button.copy(text=""),before))
            assertFalse(parent.confirmsTaskTap(click,tap,button.copy(text="一键领取10"),before))
            assertFalse(parent.confirmsTaskTap(click,tap,button,before+label("取消",410,188)))
            assertFalse(parent.confirmsTaskTap(click,tap.copy(x=100),button,before))
            assertFalse(parent.confirmsTaskTap(click,tap.copy(positive=false),button,before))
            assertFalse(parent.confirmsTaskTap(click,tap,button,before+label("Pay",90,165)))
        } finally { bitmap.recycle() }
    }
}
