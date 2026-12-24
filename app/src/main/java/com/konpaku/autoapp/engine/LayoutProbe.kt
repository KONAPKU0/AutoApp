package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.ai.DialogReview
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.*
import kotlin.math.abs

internal fun Label.layoutUnique(threshold:Float) = score.isFinite() && secondScore.isFinite() &&
    score>=maxOf(.94f,threshold) && score-secondScore>.055f

internal data class LayoutScreen(val frame:Bitmap,val labels:List<Label>)
private data class Position(val hit:Hit,val label:Label)
internal data class LayoutProof(val region:Region,val dx:Int,val dy:Int,val score:Float)

private fun FrameMatcher.position(step:Step, screen:LayoutScreen):Position? {
    val hit=find(step,screen.frame,screen.labels) ?: return null
    val label=evidence ?: return null
    if (!hit.positive || hit.approval || vetoed || !label.score.isFinite() || label.score<.9f ||
        !safeIconPage(screen.labels,hit.x,hit.y)) return null
    if (step.kind==Kind.TAP_TEXT) {
        if (matchCount!=1 || !matchesText(label.text,step.text) || !label.box.contains(hit.x,hit.y) ||
            screen.labels.count { matchesButton(it.text,step.text,step.fuzzy) }!=1) return null
    } else if (!label.layoutUnique(step.threshold)) return null
    val result=requireNotNull(step.outcome)
    if (arrived(result,screen.frame,screen.labels,true) || vetoed) return null
    return Position(hit,label)
}

/** Exclude the candidate itself from page identification. A repeated button is not a landmark. */
private fun Game.contextOf(screen:LayoutScreen,exclude:Region):Scene? {
    val area=Rect(exclude.left,exclude.top,exclude.right,exclude.bottom)
    return scene(screen.labels.filterNot { Rect.intersects(it.box,area) })
}

internal fun FrameMatcher.proveLayout(game:Game,step:Step,version:Long,
                                     original:LayoutScreen,first:LayoutScreen,second:LayoutScreen,
                                     destination:LayoutScreen):LayoutProof? {
    if (!step.layoutEligible() || version<=0L) return null
    val search=step.layoutSearch(game) ?: return null
    val baseline=game.contextOf(original,search) ?: return null
    for (screen in listOf(first,second)) {
        val live=game.contextOf(screen,search) ?: return null
        if (!baseline.agrees(live) || find(step,screen.frame,screen.labels)!=null || vetoed) return null
    }
    val previous=position(step,original) ?: return null
    if (abs(previous.hit.x-step.x)>12 || abs(previous.hit.y-step.y)>12) return null
    val expanded=step.realigned(search,version)
    val a=position(expanded,first) ?: return null
    val b=position(expanded,second) ?: return null
    if (abs(a.hit.x-b.hit.x)>2 || abs(a.hit.y-b.hit.y)>2) return null
    val dx=a.hit.x-previous.hit.x
    val dy=a.hit.y-previous.hit.y
    val bounds=Rect(a.label.box).apply { union(b.label.box) }
    val region=step.adjustedLayout(game,Region(bounds.left,bounds.top,bounds.right,bounds.bottom),dx,dy) ?: return null
    val candidate=step.realigned(region,version)
    for ((frame,expected) in listOf(original to previous,first to a,second to b)) {
        if (position(candidate,frame)?.hit!=expected.hit) return null
    }
    if (!arrived(requireNotNull(step.outcome),destination.frame,destination.labels) || vetoed ||
        find(candidate,destination.frame,destination.labels)!=null || vetoed) return null
    return LayoutProof(region,dx,dy,minOf(a.label.score,b.label.score))
}

/** Only reads the owned display. Two further captures are required when the user confirms. */
internal suspend fun Store.scanLayout(game:Game,version:Long,device:IGameDevice,vision:Vision,
                                      only:List<LayoutChange>?=null,
                                      progress:suspend (Int,Int)->Unit={ _,_-> }):LayoutRefresh =
    withContext(Dispatchers.Default) {
        check(version>0L) { "无法核对游戏版本" }
        val settings=assist(game)
        val screenMatcher=FrameMatcher(profileAssets(game),this@scanLayout,vision)
        fun grab():Bitmap {
            check(device.valid(game.pkg)) { "游戏窗口已改变" }
            val bytes=checkNotNull(device.frame()) { "无法读取游戏画面" }
            return checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)) { "无法读取游戏画面" }
        }
        fun inspect(bitmap:Bitmap):LayoutScreen {
            val lines=screenMatcher.read(bitmap)
            check(safeLearningScreen(lines) && DialogReview.detect(lines.map { it.text },false)==null &&
                noticeHeading(lines,game)==null && selectPopup(settings.popups,popupWords(lines))==null) {
                "请先关闭弹窗，等待加载完成"
            }
            return LayoutScreen(bitmap,lines)
        }
        val initial=grab()
        try {
            val first=inspect(initial)
            delay(500)
            val fresh=grab()
            try {
                val second=inspect(fresh)
                val candidates=scripts().filter {
                    it.game.compatibleWith(game) && !isAuxiliary(it) && (only==null || only.any { row->row.script==it })
                }.flatMap { script ->
                    script.libraryButtons().filter { entry ->
                        entry.at.step(script).layoutEligible() && (only==null || only.any {
                            it.script==script && it.address==entry.at
                        })
                    }.map { script to it.at }
                }
                val stamps=mutableMapOf<String,String>()
                val changes=mutableListOf<LayoutChange>()
                var unchanged=0
                for ((index,pair) in candidates.withIndex()) {
                    ensureActive()
                    val (script,at)=pair
                    val step=at.step(script)
                    try {
                        val matcher=FrameMatcher(script,this@scanLayout,vision,inspectModel=true)
                        if (matcher.position(step,first)!=null && matcher.position(step,second)!=null) unchanged++
                        else {
                            val hash=stamps.getOrPut(script.id) { publicationDigest(script) }
                            readTargetFrame(script,step.before) { before ->
                                val original=inspect(before)
                                val scene=game.contextOf(original,requireNotNull(step.layoutSearch(game)))
                                if (scene!=null && scene.agrees(game.contextOf(first,requireNotNull(step.layoutSearch(game))) ?: return@readTargetFrame)) {
                                    readTargetFrame(script,step.after) { after ->
                                        val proof=matcher.proveLayout(game,step,version,original,first,second,inspect(after))
                                        if (proof!=null) changes+=LayoutChange(script,hash,at,proof.region,proof.dx,proof.dy,proof.score)
                                    }
                                }
                            }
                        }
                    } catch (e:CancellationException) { throw e }
                    catch (_:Exception) { /* Ambiguous or unreadable captures remain manual. */ }
                    progress(index+1,candidates.size)
                }
                check(device.valid(game.pkg)) { "游戏窗口已改变" }
                LayoutRefresh(game,version,changes,candidates.size,unchanged)
            } finally { fresh.recycle() }
        } finally { initial.recycle() }
    }

internal fun LayoutRefresh.requireSameProof(confirmed:LayoutRefresh,selected:Set<Int>) {
    check(game==confirmed.game && version==confirmed.version && selected.isNotEmpty() &&
        confirmed.changes.size==selected.size && selected.all { i ->
            val prior=changes[i]
            confirmed.changes.singleOrNull { it.script==prior.script && it.address==prior.address }?.let {
                it.stamp==prior.stamp && it.region==prior.region && abs(it.dx-prior.dx)<=2 && abs(it.dy-prior.dy)<=2
            } == true
        }) { "画面或脚本发生变化，已取消整批更新。请重新检测" }
}
