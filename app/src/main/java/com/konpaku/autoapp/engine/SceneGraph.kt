package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Label
import kotlin.math.abs

/** Normalised coordinates in thousandths of a frame. Discard counters and duplicate labels:
 * a repeated row title alone must not identify either a page or a button. */
internal data class Landmark(val word:String, val x:Int, val y:Int) {
    val key=normalized(word)
}
internal data class Scene(val anchors:List<Landmark>) {
    private val byWord=anchors.groupBy { it.key }
    val title get() = anchors.minByOrNull { it.y*2+it.x }?.word ?: "未知页面"
    fun agrees(other:Scene):Boolean {
        if (anchors.size<2 || other.anchors.size<2) return false
        val pairs = anchors.mapNotNull { left ->
            other.byWord[left.key]?.singleOrNull { abs(it.x-left.x)<=55 && abs(it.y-left.y)<=55 }
                ?.let { left }
        }
        if (pairs.size*3 < 2*maxOf(anchors.size,other.anchors.size)) return false
        if (anchors.any { it.y<220 } && other.anchors.any { it.y<220 } &&
            pairs.none { it.y<220 }) return false
        return pairs.any { a -> pairs.any { b -> abs(b.x-a.x)+abs(b.y-a.y) >= 120 } }
    }

    fun neighbours(x:Int,y:Int):List<String> = anchors.sortedBy { abs(it.x-x)+abs(it.y-y) }
        .filter { abs(it.x-x)+abs(it.y-y) in 55..520 }.take(3).map {
            val direction = if (abs(it.x-x)>abs(it.y-y)) {
                if (it.x<x) "左侧" else "右侧"
            } else if (it.y<y) "上方" else "下方"
            "$direction「${it.word}」"
        }
}

internal fun landmarks(input:List<Landmark>):Scene? {
    val fixed = input.filter { it.word.length<=32 && it.key.length in 2..18 && it.key.all(Char::isLetter) &&
        !matchesText(it.word,"取消|返回|关闭|關閉|重试|領取|领取|前往|确认|確認|确定|OK|Cancel|Back|Close") }
        .groupBy { it.key }.values.mapNotNull { it.singleOrNull() }
        .sortedWith(compareBy({it.y},{it.x})).take(18)
    return Scene(fixed).takeIf { it.agrees(it) }
}

internal fun Game.scene(lines:List<Label>):Scene? {
    val words=lines.map { it.text }
    if (com.konpaku.autoapp.ai.Suggestions.privateScreen(words) || Safety.screenWarning(words) ||
        words.any { isLoadingLabel(it) }) return null
    return landmarks(lines.filter { it.score>=.85f && !Safety.approval(it.text) && !Safety.blocked(it.text) }.map {
        Landmark(it.text.trim(),it.box.centerX()*1000/width,it.box.centerY()*1000/height)
    })
}

internal data class PageEdge(val row:SimulationRow, val from:Int?,val to:Int?)
internal class SceneGraph(rows:List<SimulationRow>) {
    val pages = mutableListOf<Scene>()
    private fun group(scene:Scene?):Int? {
        if (scene==null) return null
        val found = pages.indices.filter { pages[it].agrees(scene) }
        if (found.size>1) return null
        return found.singleOrNull() ?: pages.size.also { pages.add(scene) }
    }
    val edges = rows.filter { it.origin!=null || it.destination!=null }
        .map { PageEdge(it,group(it.origin),group(it.destination)) }
    fun label(index:Int?) = index?.let { "P${it+1} · ${pages[it].title}" } ?: "未判定"
}
