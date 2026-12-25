package com.konpaku.autoapp.device

import android.view.Surface
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.Player
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** Temporary profiles, not the user's selection, clock, service, notifications or Android alarms. */
internal suspend fun checkQueue(store:Store,source:Script,vision:Vision,screen:ByteArray):ScreenCheck {
    val title="定时队列"
    val ok=try {
        withTimeoutOrNull(20_000) {
            val zone=ZoneId.of("Asia/Shanghai")
            val now=Instant.parse("2026-12-14T00:00:00Z")
            val rule=BatchSchedule(ScheduleMode.AUTO,8,0,setOf(1))
            val ticket=AlarmTicket().plan(rule,now.minusSeconds(5),zone,true)
            check(ticket.decision(ticket.id,now,zone,true)==AlarmDecision.RUN)
            check(ticket.decision(ticket.id,now,zone,false)==AlarmDecision.REMIND)
            val next=ticket.plan(rule,now,zone,true,"2026-12-14")
            check(next.decision(ticket.id,now,zone,true)==AlarmDecision.IGNORE)
            val ledger=DailyLedger(File(store.root,"queue-check")) { now }
            val scripts=listOf("a","b").map { pkg ->
                Script(Game("demo.$pkg","样例$pkg"),"核对$pkg",listOf(
                    Step("核对完成",Kind.WAIT_IMAGE,image="marker.png",timeoutMs=8000)))
                    .also {
                        store.snapshot(it,"marker.png",store.file(source,"full.png").readBytes())
                        store.save(it)
                    }
            }
            val flows=scripts.map { FlowPlan(it.game,it.name,parts=listOf(FlowPart(it.id))) }
            val order=flows.reversed().map { it.id }
            ledger.configure(order,order.toSet())
            val batch=ledger.scheduledQueue(flows,scripts)
            check(batch.map { it.plan.id }==order)
            ledger.validate(batch,flows,scripts,true)
            ledger.beginBatch(batch)
            for ((position,run) in batch.withIndex()) {
                val progress=BatchProgress(ledger,run)
                val device=object:com.konpaku.autoapp.device.SimulatedFrameDevice() {
                    override fun start(pkg:String,width:Int,height:Int,dpi:Int):Int=error("仅供本地检查")
                    override fun stop()=Unit
                    override fun destroy()=Unit
                    override fun preview(surface:Surface?)=Unit
                    override fun valid(pkg:String)=pkg==run.plan.game.pkg
                    override fun localFrame(pkg: String) = frame()
                    override fun frame()=screen
                    override fun touch(action:Int,x:Int,y:Int,contact:Int)=action==3
                }
                lateinit var player:Player
                player=Player(device,vision,store,onPause={player.stop()},
                    shouldRun={ ledger.checkScheduledDay(run); progress.mayBegin(it) },
                    onResult={i,pass,msg,index,file,acted->progress.end(i,pass,msg,index,file,acted)})
                player.playQueue(run.queue,progress::begin)
                check(progress.verified==1)
                check(ledger.scheduledQueue(flows,scripts).map { it.plan.id }==order.drop(position+1))
            }
            val stats=Reports.group(ledger.snapshot.value.history,emptyList()).taskSummary()
            stats.verified==2 && stats.causes.isEmpty()
        }==true
    } catch (cancel:CancellationException) {throw cancel} catch (_:Exception) {false}
    return ScreenCheck(title,ok,if(ok)"模拟定时、两款样例按顺序完成、复查无重复" else "模拟队列或执行记录校验失败")
}
