package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.resultMarker
import java.io.File
import java.util.UUID

/** A tap may inherit its completion check from the next wait. When an edit changes the
 * adjacency, keep that check or prevent adopting a new one. breakAfter never stops playback. */
private fun Step.relink(old: Step?, new: Step?): Step {
    if (old === new || !kind.isTap() || outcome != null || !verifyResult || breakAfter) return this
    val marker = resultMarker(old)
    val next = resultMarker(new)
    return when {
        marker == next -> this
        marker != null -> copy(outcome = marker)
        else -> copy(breakAfter = true)
    }.inheritSample(this)
}

internal fun Script.reordered(order: List<Int>) = steps.protectTimeoutTargets(order.mapIndexed { index, i ->
    steps[i].relink(steps.getOrNull(i + 1), order.getOrNull(index + 1)?.let(steps::get))
}, order)

internal fun Script.insertSteps(at: Int, replace: Int, inserted: List<Step>): Script {
    require(at in 0..steps.size && replace in 0..(steps.size - at) && inserted.isNotEmpty())
    val tail = steps.drop(at + replace)
    val result = steps.take(at).toMutableList()
    if (result.isNotEmpty()) result[result.lastIndex] = result.last().relink(steps.getOrNull(at), inserted.first())
    result.addAll(inserted)
    result[result.lastIndex] = result.last().relink(null, tail.firstOrNull())
    result.addAll(tail)
    val retained = result.indices.map { i ->
        when {
            i < at -> i
            i < at + inserted.size -> null
            else -> i - inserted.size + replace
        }
    }
    val updated = steps.protectTimeoutTargets(result, retained)
    // A count clipped by the old end of a pasted block must not skip unrelated following steps.
    val pasted = result.indices.map { i -> (i - at).takeIf { it in inserted.indices } }
    return copy(steps = inserted.protectTimeoutTargets(updated, pasted, end = at + inserted.size))
}

internal fun Script.selection(indices: Set<Int>): List<Step> {
    require(indices.isNotEmpty() && indices.all { it in steps.indices }) { "请选择步骤" }
    return reordered(indices.sorted())
}

internal fun Script.changeSelected(indices: Set<Int>, transform: (Step) -> Step?): Script {
    require(indices.isNotEmpty() && indices.all { it in steps.indices })
    val retained = steps.mapIndexedNotNull { index, step ->
        val item = if (index in indices) transform(step)?.copy(manual=true)?.inheritSample(step) else step
        item?.let { index to it }
    }
    require(retained.isNotEmpty()) { "脚本至少保留一步" }
    val revised = retained.mapIndexed { i, (original, item) ->
        val next = retained.getOrNull(i + 1)
        if (next?.first == original + 1) item else item.relink(steps.getOrNull(original + 1), next?.second)
    }
    return copy(steps = steps.protectTimeoutTargets(revised, retained.map { it.first }))
}

/** Private to the app. Keep an independent copy of all referenced nested assets. */
internal class StepClipboard(private val cache: File) {
    private var snapshot: Script? = null
    private val buffer = Store(cache)
    val size get() = snapshot?.steps?.size ?: 0
    fun accepts(script: Script) = snapshot?.game?.compatibleWith(script.game) == true

    fun copy(store: Store, source: Script, indices: Set<Int>) {
        val fragment = source.copy(steps=source.selection(indices))
        val target = Script(source.game,"片段",emptyList())
        val old = snapshot
        val steps = ScriptEdits(buffer).importSteps(target,fragment,store.file(source,"script.json").parentFile!!)
        snapshot = target.copy(steps=steps)
        old?.let { buffer.delete(it) }
    }

    fun paste(store: Store, into: Script, at: Int, newName: String? = null): Script {
        val source = requireNotNull(snapshot) { "请先复制步骤" }
        require(accepts(into)) { "需要同一款游戏和相同画面规格" }
        require(at in 0..into.steps.size)
        val dest = if (newName == null) into else Script(into.game,newName,emptyList(),id=UUID.randomUUID().toString())
        val inserted = ScriptEdits(store).importSteps(dest,source,buffer.file(source,"script.json").parentFile!!)
        return if (newName != null) dest.copy(steps=inserted)
            else dest.insertSteps(at, 0, inserted)
    }
}

internal class EditStack {
    private val past=ArrayDeque<Script>()
    private val future=ArrayDeque<Script>()
    private var current:Script?=null
    fun undo(script:Script): Script? = if(current==script) past.lastOrNull() else null
    fun redo(script:Script): Script? = if(current==script) future.lastOrNull() else null
    fun record(old:Script, new:Script, history:Int=0) {
        if (old==new) return
        if (current!=old) { past.clear(); future.clear() }
        when(history) {
            -1 -> { require(past.last()==new); past.removeLast(); future.addLast(old) }
            1 -> { require(future.last()==new); future.removeLast(); past.addLast(old) }
            else -> { past.addLast(old); future.clear() }
        }
        while(past.size>10) past.removeFirst()
        current=new
    }
}
