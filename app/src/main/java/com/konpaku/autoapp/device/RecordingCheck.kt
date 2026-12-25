package com.konpaku.autoapp.device

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.Player
import com.konpaku.autoapp.recorder.Analyzer
import com.konpaku.autoapp.recorder.RecordingChange
import com.konpaku.autoapp.recorder.recordingPlan
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Use only generated labels and a disposable store. The simulated device has no real display. */
internal suspend fun recordingCheck(vision:Vision, store:Store):ScreenCheck {
    val title="录制分支"
    fun failure(reason:String)=ScreenCheck(title,false,reason)
    return try {
        withTimeoutOrNull(25_000) {
            val game=Game("local.recording","演示",512,400)
            val raw=Script(game,"领取演示",listOf(Step("点击",x=256,y=150,
                before="before-0.jpg",after="after-0.jpg",timeoutMs=6_000)))
            fun sample(text:String,file:String):ByteArray {
                val page=Bitmap.createBitmap(512,400,Bitmap.Config.ARGB_8888)
                return try {
                    val label=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize=48f
                        textAlign=Paint.Align.CENTER
                        color=Color.WHITE
                    }
                    Canvas(page).apply {
                        drawColor(Color.rgb(24,34,46))
                        drawText(text,256f,166f,label)
                    }
                    ByteArrayOutputStream().also { check(page.compress(Bitmap.CompressFormat.JPEG,98,it)) }
                        .toByteArray().also { store.snapshot(raw,file,it) }
                } finally { page.recycle() }
            }
            val pending=sample("领取奖励","before-0.jpg")
            val received=sample("已领取","after-0.jpg")
            val script=Analyzer(vision,store).analyze(raw)
            val plan=script.recordingPlan(raw)
            val proposal=plan.proposals.indexOfFirst { it.kind==RecordingChange.BRANCH }
            if (proposal<0) return@withTimeoutOrNull failure("未能区分示例的领取与已领状态")
            val guarded=plan.applyTo(script,setOf(proposal))
            var taps=0
            var downs=0
            var skipped=false
            var verified=false
            val simulated=object:com.konpaku.autoapp.device.SimulatedFrameDevice() {
                override fun start(pkg:String,width:Int,height:Int,dpi:Int):Int=error("模拟设备")
                override fun preview(surface:Surface?)=Unit
                override fun stop()=Unit
                override fun destroy()=Unit
                override fun valid(pkg:String)=pkg==game.pkg
                override fun localFrame(pkg: String) = frame()
                override fun frame()=if(taps==0) pending else received
                override fun touch(action:Int,x:Int,y:Int,contact:Int)=when(action) {
                    0 -> ++downs==1 && x in 150..360 && y in 112..188
                    1 -> ++taps==1
                    3 -> true
                    else -> false
                }
            }
            lateinit var player: Player
            player=Player(simulated,vision,store,onPause={player.stop()},
                onProgress={ round,_,name ->
                    if (round==2 && name==guarded.steps.single().no.single().name) skipped=true
                },onResult={ _,ok,_,_,_,_ -> verified=ok })
            player.playQueue(listOf(guarded to 2))
            if (downs==1 && taps==1 && skipped && verified)
                ScreenCheck(title,true,"自动生成分支，首轮点 1 次，次轮已领跳过")
            else failure("模拟回放未通过两轮状态核对")
        } ?: failure("模拟回放超时")
    } catch (e:CancellationException) { throw e }
    catch (_:Exception) { failure("生成或检查示例分支失败") }
}
