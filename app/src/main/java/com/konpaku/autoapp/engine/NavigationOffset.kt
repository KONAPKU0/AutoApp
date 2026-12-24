package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.delay
import kotlin.math.abs

internal const val AUTO_OFFSET="verifiedNavigationOffset"

/** Identifiable controls only. An arbitrary step title or an unlabeled icon is never consent. */
internal fun Step.offsetLabel():String? {
    val marker=outcome ?: return null
    val area=region ?: return null
    if (x !in area.left until area.right || y !in area.top until area.bottom ||
        riskyTrial(name) || marker.alternate!=null || marker.imageGroup!=null || marker.variants.isNotEmpty() ||
        marker.text.isBlank()==marker.image.isBlank() || '|' in marker.text ||
        riskyTrial(marker.text) || isLoadingLabel(marker.text) ||
        (marker.text.isNotBlank() && marker.text.count(Char::isLetter)<2) ||
        (marker.image.isNotBlank() && (marker.region==null || marker.threshold<.90f))) return null
    val label=when(kind) {
        Kind.TAP_TEXT -> {
            if (imageGroup!=null || enhance.filtersActive) return null
            text
        }
        Kind.TAP_IMAGE -> {
            val group=imageGroup ?: return null
            val anchor=group.anchor ?: return null
            val box=templateBox ?: return null
            if (group.box!=box || image.isBlank() || group.extra.isNotEmpty() ||
                enhance.method!=PictureMethod.TEMPLATE || enhance.fallback!=null ||
                x !in box.left until box.right || y !in box.top until box.bottom ||
                text.isNotEmpty() && !matchesText(text,anchor.text) ||
                anchor.dx !in -160..160 || anchor.dy !in -96..96) return null
            anchor.text
        }
        else -> return null
    }
    if (matchesText(label,marker.text) || !copy(kind=Kind.TAP_TEXT,text=label).permitsNavigation()) return null
    return label
}

/** A recording's usual search box extends 1/7 of a screen. Permit a small overshoot
 * only when the whole displacement also fits within 1/5 of each display dimension. */
internal fun Game.boundedShift(dx:Int,dy:Int):Boolean =
    dx in -minOf(240,width/5)..minOf(240,width/5) && dy in -minOf(140,height/5)..minOf(140,height/5) &&
        maxOf(abs(dx),abs(dy))>=6

/** One ephemeral repair. No target, region or sample is written back to the script. */
internal class NavigationOffset(
    private val script:Script, private val step:Step, private val store:Store, private val vision:Vision,
) {
    private val game=script.game
    private val matcher=FrameMatcher(script,store,vision)
    private val word=requireNotNull(step.offsetLabel())
    private val marker=requireNotNull(step.outcome)
    private val cfg=store.assist(game)
    private val isIcon=step.kind==Kind.TAP_IMAGE
    private lateinit var selected:Hit
    private lateinit var destination:Rect
    private fun Region.rect()=Rect(left,top,right,bottom)

    private fun read(image:Bitmap):List<Label> {
        val labels=matcher.read(image)
        check(safeLearningScreen(labels) && noticeHeading(labels,game)==null &&
            selectPopup(cfg.popups,popupWords(labels))==null) { "有敏感内容、加载或弹窗" }
        return labels
    }

    private fun unique(lines:List<Label>):Label {
        val candidates=lines.filter { normalized(word) in normalized(it.text) }
        return checkNotNull(candidates.singleOrNull()?.takeIf {
            matchesText(it.text,word) && it.score>=.90f && it.box.width() in 12..420 && it.box.height() in 8..120
        }) { "没有唯一清晰的导航文字" }
    }

    private fun load(name:String):Bitmap {
        val file=store.file(script,name)
        check(file.length() in 1L..8_388_608L)
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(file.path,bounds)
        check(bounds.outWidth in 1..game.width && bounds.outHeight in 1..game.height)
        return checkNotNull(BitmapFactory.decodeFile(file.path))
    }

    private fun Rect.around(dx:Int,dy:Int):Rect = Rect(
        maxOf(0,left+dx-minOf(12,(width()-1)/2)), maxOf(0,top+dy-minOf(12,(height()-1)/2)),
        minOf(game.width,right+dx+minOf(12,(width()-1)/2)), minOf(game.height,bottom+dy+minOf(12,(height()-1)/2))
    )

    // The destination must disprove the visible target as well as its recorded crop.
    private fun locate(image:Bitmap):Hit {
        val live=read(image)
        val moved=unique(live)
        check(matcher.find(step,image,live)==null && !matcher.vetoed &&
            !matcher.arrived(marker,image,live,beforeTap=true)) { "原目标、排除样本或完成条件已出现" }
        val before=load(step.before)
        try {
            val original=read(before)
            val label=unique(original)
            val old=matcher.find(step,before,original)
            check(old!=null && old.positive && !old.approval && !matcher.vetoed &&
                (!isIcon || old==Hit(step.x,step.y)) &&
                safeTrialLabels(original,step) && (isIcon ||
                (label.box.contains(step.x,step.y) && matcher.evidence?.text==label.text)) &&
                !matcher.arrived(marker,before,original,beforeTap=true)) { "录制原图无法确认入口" }
            val anchors=original-label
            val others=live-moved
            check(matcher.sameLabels(anchors,others) &&
                game.scene(anchors)?.agrees(game.scene(others) ?: error("缺少页面地标"))==true) { "页面地标已改变" }
            val dx=moved.box.centerX()-label.box.centerX()
            val dy=moved.box.centerY()-label.box.centerY()
            val area=requireNotNull(step.region).rect()
            val box=if (isIcon) requireNotNull(step.templateBox).rect() else label.box
            val predicted=Rect(box).apply { offset(dx,dy) }
            check(game.boundedShift(dx,dy) &&
                abs(moved.box.width()-label.box.width())<=maxOf(5,label.box.width()/6) &&
                abs(moved.box.height()-label.box.height())<=maxOf(4,label.box.height()/6) &&
                (if (isIcon) !area.contains(predicted) else !area.contains(moved.box.centerX(),moved.box.centerY())) &&
                Rect(area).apply { inset(-64,-48) }.contains(predicted.centerX(),predicted.centerY())) {
                "不属于原框附近的偏移"
            }
            val template=if (isIcon) load(step.image)
                else Bitmap.createBitmap(before,box.left,box.top,box.width(),box.height())
            try {
                check(template.width==box.width() && template.height==box.height())
                val filter=if (isIcon) step.enhance else Enhancement()
                val threshold=if (isIcon) maxOf(.95f,step.threshold) else .93f
                val scope=Rect(area).apply {
                    inset(-64-box.width()/2,-48-box.height()/2)
                    check(intersect(0,0,game.width,game.height))
                }
                val best=checkNotNull(vision.matchEnhanced(image,template,scope,filter,threshold)) { "外观未通过" }
                val tx=best.box.left-box.left
                val ty=best.box.top-box.top
                check(best.score>=threshold && best.secondScore.isFinite() && best.secondScore<best.score-.055f &&
                    best.box.width()==box.width() && best.box.height()==box.height() &&
                    abs(tx-dx)<=4 && abs(ty-dy)<=4 && game.boundedShift(tx,ty)) { "外观不唯一或与文字不一致" }
                val hit=Hit(step.x+tx,step.y+ty)
                check((isIcon || moved.box.contains(hit.x,hit.y)) && others.none { it.box.contains(hit.x,hit.y) } &&
                    Rect(area).apply { inset(-64,-48) }.contains(hit.x,hit.y) &&
                    safeTrialLabels(live,step.copy(x=hit.x,y=hit.y)) &&
                    step.copy(templateBox=Region(box.left,box.top,box.right,box.bottom))
                        .sameCore(before,image,tx,ty,MaskGrid.empty)) { "触点或按钮状态已改变" }
                if (isIcon) {
                    val adjusted=step.copy(region=Region(scope.left,scope.top,scope.right,scope.bottom))
                    check(matcher.find(adjusted,image,live)==hit && !matcher.vetoed) { "图标锚点或反例未通过" }
                }
                val after=load(step.after)
                try {
                    val result=read(after)
                    check(result.none { normalized(word) in normalized(it.text) } &&
                        matcher.arrived(marker,after,result) && !matcher.vetoed &&
                        (matcher.evidence?.score ?: 0f)>=.88f &&
                        vision.disprovesIcon(after,template,box.around(0,0),filter,threshold) &&
                        vision.disprovesIcon(after,template,box.around(tx,ty),filter,threshold)) { "录制完成页反例未通过" }
                    destination=Rect(checkNotNull(matcher.evidence).box)
                } finally { after.recycle() }
                return hit
            } finally { if (template!==before) template.recycle() }
        } finally { before.recycle() }
    }

    fun probe(missed:ByteArray) {
        val frame=checkNotNull(BitmapFactory.decodeByteArray(missed,0,missed.size))
        try { selected=locate(frame) } finally { frame.recycle() }
    }

    /** Observation alone can complete a shifted tap. Never run popup actions in this state. */
    fun arrived(image:Bitmap, lines:List<Label>):Boolean {
        if (lines.any { isLoadingLabel(it.text) }) return false
        check(safeLearningScreen(lines) && noticeHeading(lines,game)==null &&
            selectPopup(cfg.popups,popupWords(lines))==null) { "偏移后出现弹窗或敏感页面，请手动核对" }
        if (lines.any { normalized(word) in normalized(it.text) } ||
            !matcher.arrived(marker,image,lines) || matcher.vetoed) return false
        val found=matcher.evidence ?: return false
        return found.score>=.88f && abs(found.box.centerX()-destination.centerX())<=16 &&
            abs(found.box.centerY()-destination.centerY())<=16
    }

    suspend fun confirm(capture:suspend ()->Bitmap, record:(String)->Unit):Hit {
        repeat(2) { i ->
            delay(230)
            val image=capture()
            try {
                check(locate(image)==selected) { "偏移目标未稳定" }
                if (i==1) {
                    record("「$word」偏移 (${selected.x-step.x}, ${selected.y-step.y}) px · 原图、反例与两帧现场通过，待验证")
                    val fresh=capture()
                    try { check(matcher.samePage(image,fresh,selected)) { "派发前画面发生变化" } }
                    finally { fresh.recycle() }
                }
            } finally { image.recycle() }
        }
        return selected
    }
}
