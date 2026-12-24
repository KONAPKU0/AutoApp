package com.konpaku.autoapp.vision

import com.konpaku.autoapp.data.Region
import kotlin.math.abs

private fun delta(a:Int,b:Int) = maxOf(
    abs((a and 255)-(b and 255)), abs((a shr 8 and 255)-(b shr 8 and 255)),
    abs((a shr 16 and 255)-(b shr 16 and 255)))

/**
 * Find a connected contour close to the finger. Vote with stationary edge pixels only.
 * The search window is local to the button and excludes the independent validation frame.
 * No unique component, clipped edges or a drifting effect leaves the centred boxes in play.
 */
internal fun touchCrops(width:Int,height:Int,x:Int,y:Int,source:IntArray,others:List<IntArray>):List<Region> {
    if (width !in 24..192 || height !in 24..144 || x !in 0 until width || y !in 0 until height ||
        others.isEmpty() || source.size!=width*height || others.any { it.size!=source.size }) return emptyList()
    val columns=(width+3)/4
    val rows=(height+3)/4
    val votes=IntArray(columns*rows)
    for (j in 1 until height-1) for (i in 1 until width-1) {
        val k=j*width+i
        if (maxOf(delta(source[k-1],source[k+1]),delta(source[k-width],source[k+width]))<40) continue
        if (others.any { delta(source[k],it[k])>32 ||
                maxOf(delta(it[k-1],it[k+1]),delta(it[k-width],it[k+width]))<28 }) continue
        votes[j/4*columns+i/4]++
    }
    val near=mutableListOf<Pair<Int,Region>>()
    for (seed in votes.indices) {
        if (votes[seed]<2) continue
        val queue=ArrayDeque<Int>()
        queue.addLast(seed)
        votes[seed]=0
        var left=width
        var top=height
        var right=0
        var bottom=0
        var cells=0
        var distance=Int.MAX_VALUE
        while (queue.isNotEmpty()) {
            val k=queue.removeFirst()
            val a=k%columns
            val b=k/columns
            left=minOf(left,a*4)
            right=maxOf(right,a*4+4)
            top=minOf(top,b*4)
            bottom=maxOf(bottom,b*4+4)
            cells++
            distance=minOf(distance,(a*4+2-x)*(a*4+2-x)+(b*4+2-y)*(b*4+2-y))
            for (j in maxOf(0,b-1)..minOf(rows-1,b+1))
                for (i in maxOf(0,a-1)..minOf(columns-1,a+1)) {
                    val n=j*columns+i
                    if (votes[n]>=2) {
                        votes[n]=0
                        queue.addLast(n)
                    }
                }
        }
        if (cells<6 || distance>24*24 || right-left !in 8..132 || bottom-top !in 8..90) continue
        near += distance to Region(left,top,minOf(right,width),minOf(bottom,height))
    }
    val sorted=near.sortedBy { it.first }
    val (distance,bounds)=sorted.firstOrNull() ?: return emptyList()
    if (sorted.drop(1).any { it.first-distance<32 }) return emptyList()
    fun axis(start:Int,end:Int,touch:Int,limit:Int,padding:Int):Pair<Int,Int> {
        val a=minOf(start-padding,touch-4)
        val b=maxOf(end+padding,touch+5)
        val size=(b-a).coerceIn(24,limit)
        val pos=((a+b-size)/2).coerceIn(0,limit-size)
        return pos to pos+size
    }
    return listOf(3,8).map { padding ->
        val (l,r)=axis(bounds.left,bounds.right,x,width,padding)
        val (t,b)=axis(bounds.top,bounds.bottom,y,height,padding)
        Region(l,t,r,b)
    }.filter { it.right-it.left<=148 && it.bottom-it.top<=106 &&
        x in it.left until it.right && y in it.top until it.bottom }.distinct()
}

/** Reject a press on a disappearing target. A stronger match elsewhere is never a substitute. */
internal fun stableTouch(before:IntArray,after:IntArray):Boolean {
    if (before.size!=after.size || before.size<4) return false
    return before.indices.count { delta(before[it],after[it])<=42 }*5>=before.size*4
}
