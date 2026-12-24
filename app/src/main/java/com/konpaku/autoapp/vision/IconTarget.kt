package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import com.konpaku.autoapp.data.MaskGrid
import com.konpaku.autoapp.data.Region
import kotlin.math.min

internal data class IconTarget(val box: Region, val search: Region, val profile: IconProfile)

/** Every crop contains the demonstrated point, including off-centre and screen-edge presses. */
internal fun iconBoxes(width: Int, height: Int, x: Int, y: Int): List<Region> {
    if (x !in 0 until width || y !in 0 until height || min(width, height) < 24) return emptyList()
    return listOf(112 to 64, 64 to 64, 144 to 92, 44 to 44).map { (w, h) ->
        val cw = min(w, width)
        val ch = min(h, height)
        val left = (x - cw / 2).coerceIn(0, width - cw)
        val top = (y - ch / 2).coerceIn(0, height - ch)
        Region(left, top, left + cw, top + ch)
    }.distinct()
}

private fun adaptiveBoxes(frame:Bitmap,x:Int,y:Int,training:List<Bitmap>):List<Region> {
    if (training.isEmpty() || x !in 0 until frame.width || y !in 0 until frame.height) return emptyList()
    val left=maxOf(0,x-88)
    val top=maxOf(0,y-60)
    val w=minOf(frame.width,x+88)-left
    val h=minOf(frame.height,y+60)-top
    fun pixels(image:Bitmap)=IntArray(w*h).also { image.getPixels(it,0,w,left,top,w,h) }
    return touchCrops(w,h,x-left,y-top,pixels(frame),training.map(::pixels)).map {
        Region(left+it.left,top+it.top,left+it.right,top+it.bottom)
    }
}

/** A template can only be accepted if the demonstrated point stays on the original
 * foreground. Test unfiltered RGB around the press even where the proposed mask is blank. */
internal fun preservedPress(frame:Bitmap,other:Bitmap,x:Int,y:Int,dx:Int,dy:Int):Boolean {
    val left=maxOf(0,x-4)
    val top=maxOf(0,y-4)
    val w=minOf(frame.width,x+5)-left
    val h=minOf(frame.height,y+5)-top
    if (w<2 || h<2 || left+dx<0 || top+dy<0 || left+w+dx>other.width || top+h+dy>other.height)
        return false
    val a=IntArray(w*h)
    val b=IntArray(w*h)
    frame.getPixels(a,0,w,left,top,w,h)
    other.getPixels(b,0,w,left+dx,top+dy,w,h)
    return stableTouch(a,b)
}

/** Use one fixed winner for the independent frame. Never tune on a rejection. */
internal fun Vision.bestIcon(
    frame: Bitmap, x: Int, y: Int, samples: List<Bitmap>, threshold: Float = .90f, scope:Region?=null,
): IconTarget? {
    val observations=mutableListOf<Bitmap>()
    for (sample in samples.take(4)) {
        if (sample.isRecycled || sample.width!=frame.width || sample.height!=frame.height) return null
        if (!frame.sameAs(sample) && observations.none { it.sameAs(sample) }) observations += sample
    }
    val validation=observations.firstOrNull() ?: return null
    val training=observations.drop(1)
    val dynamic=adaptiveBoxes(frame,x,y,training)
    val boxes=(dynamic+iconBoxes(frame.width,frame.height,x,y)).distinct()
    val minimum=maxOf(.90f,threshold)
    var best: IconTarget? = null
    var quality = Float.NEGATIVE_INFINITY
    for (box in boxes) {
        val search = Region(maxOf(0, box.left - 48), maxOf(0, box.top - 40),
            minOf(frame.width, box.right + 48), minOf(frame.height, box.bottom + 40))
        if (scope!=null && (box.left<scope.left || box.top<scope.top ||
                box.right>scope.right || box.bottom>scope.bottom)) continue
        val profile = optimizeIcon(frame,box,training,search,threshold=minimum) ?: continue
        if (!profile.unique || profile.scores.size!=training.size+1 || !profile.minLead.isFinite() ||
            profile.minLead<=.055f) continue
        val weakest = profile.scores.min()
        if (!weakest.isFinite() || weakest < minimum) continue
        val coverage = MaskGrid.decode(profile.settings.mask).percent
        val score=weakest+.12f*minOf(.25f,profile.minLead)-.00045f*coverage+
            (if (box in dynamic) .006f else 0f)
        if (score > quality) {
            best = IconTarget(box,scope ?: search,profile)
            quality = score
        }
    }
    val chosen=best ?: return null
    val box=chosen.box
    val area=chosen.search
    val bounds=android.graphics.Rect(area.left,area.top,area.right,area.bottom)
    val crop=Bitmap.createBitmap(frame,box.left,box.top,box.right-box.left,box.bottom-box.top)
    val rule=chosen.profile.settings
    try {
        var lead=chosen.profile.minLead
        var validationScore=0f
        // Use the actual replay region, including rivals outside the small ranking window.
        for (other in listOf(frame)+training+validation) {
            val hit=matchEnhanced(other,crop,bounds,rule,minimum) ?: return null
            val dx=hit.box.left-box.left
            val dy=hit.box.top-box.top
            val margin=hit.score-hit.secondScore
            if (!hit.score.isFinite() || hit.score<minimum || !margin.isFinite() || margin<=.055f ||
                kotlin.math.abs(dx)>6 || kotlin.math.abs(dy)>6 ||
                !preservedPress(frame,other,x,y,dx,dy) ||
                !com.konpaku.autoapp.engine.sameIconState(crop,other,hit.box)) return null
            lead=minOf(lead,margin)
            if (other===validation) validationScore=hit.score
        }
        val raw=match(validation,crop,bounds,checkRivals=true)?.takeIf {
            kotlin.math.abs(it.box.left-box.left)<=6 && kotlin.math.abs(it.box.top-box.top)<=6
        }?.score ?: 0f
        return chosen.copy(profile=chosen.profile.copy(scores=chosen.profile.scores+validationScore,
            originalScores=chosen.profile.originalScores+raw,minLead=lead,
            method=chosen.profile.method+" · 独立验证通过"))
    } finally { if(crop!==frame) crop.recycle() }
}
