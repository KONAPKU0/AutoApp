package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Every route starts from the page library's positioned crop and separate OCR landmark.
 * A fuzzy match, fallback image, script title or AI suggestion can never supply a tap. */
internal class NavigationVision(
    private val script:Script, private val store:Store, private val vision:Vision,
    private val cfg:GameAssist=store.assist(script.game),
) {
    private val game=script.game
    private val pages=FrameMatcher(profileAssets(game),store,vision)
    private val markers=cfg.pages.map { it.name to it.waitFor(game) }

    private inline fun <T> recorded(source:Script, name:String, inspect:(Bitmap)->T):T {
        val file=store.file(source,name)
        check(file.length() in 1L..8_388_608L)
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(file.path,bounds)
        check(bounds.outWidth==game.width && bounds.outHeight==game.height)
        val image=checkNotNull(BitmapFactory.decodeFile(file.path))
        return try { inspect(image) } finally { image.recycle() }
    }

    private fun read(screen:Bitmap):List<Label> {
        val lines=pages.read(screen)
        check(safeLearningScreen(lines) && noticeHeading(lines,game)==null &&
            selectPopup(cfg.popups,popupWords(lines))==null) { "有弹窗、敏感内容或加载标志，停止找回" }
        return lines
    }

    internal fun page(screen:Bitmap, labels:List<Label>):String? {
        val matches=markers.filter { (_,marker) -> pages.find(marker,screen,labels)?.positive==true }
        check(matches.size<=1) { "多个页面同时命中，停止找回" }
        return matches.singleOrNull()?.first
    }

    internal fun button(step:Step,labels:List<Label>):Hit {
        check(step.permitsNavigation())
        val label=checkNotNull(labels.singleOrNull { matchesText(it.text,step.text) }) { "没有唯一导航文字" }
        val box=label.box
        val hit=Hit(box.centerX(),box.centerY())
        check(label.score>=.90f && box.contains(step.x,step.y) && box.width() in 12..420 &&
            box.height() in 8..120 && pages.navigationVisible(step,hit,labels) &&
            labels.none { it !== label && it.box.contains(hit.x,hit.y) } &&
            (step.region?.let { hit.x in it.left until it.right && hit.y in it.top until it.bottom }!=false)) {
            "导航位置与录制不一致"
        }
        return hit
    }

    /** Called explicitly by the editor, before an edge can be added to the local allowlist. */
    fun propose(source:Script,index:Int):NavEdge {
        check(source.game.compatibleWith(game) && !source.shared && cfg.pages.size>=2)
        val step=source.steps[index]
        val proof=store.navProof(source,index)
        val result=step.resultMarker(source.steps.getOrNull(index+1))
        val matcher=FrameMatcher(source,store,vision)
        val from=recorded(source,step.before) { image ->
            val labels=read(image)
            button(step,labels)
            check(result==null || !matcher.arrived(result,image,labels,beforeTap=true))
            checkNotNull(page(image,labels)) { "未识别出起始页面" }
        }
        val to=recorded(source,step.after) { image ->
            val labels=read(image)
            check(result==null || matcher.arrived(result,image,labels))
            checkNotNull(page(image,labels)) { "未识别出到达页面" }
        }
        check(from!=to) { "操作前后属于同一页面" }
        return NavEdge(source.id,index,from,to,proof)
    }

    /** Locating the missing step in its original frame determines its expected page.
     * Only a second, ordinary Player lookup can execute the step when we return. */
    suspend fun returnTo(
        target:Step, permit:NavigationPermit, capture:suspend ()->Bitmap,
        tap:suspend (NavEdge,Step,Hit)->Unit, arrived:(NavEdge)->Unit,
    ) {
        check(target.navigationGoal())
        val sources=store.boundNavigation(script,permit,cfg)
        val matcher=FrameMatcher(script,store,vision)
        val expected=recorded(script,target.before) { image ->
            val labels=read(image)
            check(matcher.find(target,image,labels)?.positive==true) { "原画面无法核对目标" }
            checkNotNull(page(image,labels)) { "原画面没有唯一的目标页面" }
        }
        fun here(image:Bitmap,labels:List<Label>):String {
            check(matcher.find(target,image,labels)==null) { "目标或跳过条件已经出现" }
            return checkNotNull(page(image,labels)) { "当前位置不在页面库" }
        }
        val first=capture()
        val start=try { here(first,read(first)) } finally { first.recycle() }
        val path=checkNotNull(permit.edges.uniqueRoute(start,expected)) {
            if (start==expected) "已在目标页面，请核对目标" else "没有唯一且已批准的短路径"
        }
        for (edge in path) {
            val source=sources.getValue(edge)
            val step=source.steps[edge.index]
            val (sourceEvidence,sourceLabels)=recorded(source,step.before) { origin ->
                val labels=read(origin)
                check(page(origin,labels)==edge.from)
                button(step,labels) to labels
            }
            var previous:Hit?=null
            repeat(2) { pass ->
                delay(240)
                val now=capture()
                try {
                    val labels=read(now)
                    check(here(now,labels)==edge.from) { "起点已改变" }
                    check(pages.sameLabels(sourceLabels,labels)) { "导航页文字或弹窗已改变" }
                    val hit=button(step,labels)
                    check(abs(hit.x-sourceEvidence.x)<=8 && abs(hit.y-sourceEvidence.y)<=8 &&
                        recorded(source,step.before) { pages.sameTarget(it,now,hit) }) { "导航按钮外观已改变" }
                    if (pass==1) {
                        check(previous==hit && store.navigationPermit(script)==permit &&
                            store.assist(game)==cfg && store.boundNavigation(script,permit,cfg)[edge]==source) {
                            "导航授权或画面发生变化"
                        }
                        // OCR and binding checks may outlast a transition. Require one last fresh capture.
                        val fresh=capture()
                        try { check(pages.samePage(now,fresh,hit)) { "导航画面不稳定" } }
                        finally { fresh.recycle() }
                        tap(edge,step,hit)
                    }
                    previous=hit
                } finally { now.recycle() }
            }
            val deadline=SystemClock.uptimeMillis()+8_000L
            var seen=0
            while (seen<2) {
                delay(330)
                val image=capture()
                try {
                    val labels=pages.read(image)
                    if (labels.any { isLoadingLabel(it.text) }) seen=0
                    else {
                        check(safeLearningScreen(labels) && noticeHeading(labels,game)==null &&
                            selectPopup(cfg.popups,popupWords(labels))==null) { "导航后出现意外弹窗" }
                        val next=page(image,labels)
                        check(next==null || next==edge.from || next==edge.to) { "到达了其他页面" }
                        seen=if (next==edge.to) seen+1 else 0
                    }
                    check(SystemClock.uptimeMillis()<deadline) { "导航结果未核实，不会重复点击" }
                } finally { image.recycle() }
            }
            arrived(edge)
        }
    }
}
