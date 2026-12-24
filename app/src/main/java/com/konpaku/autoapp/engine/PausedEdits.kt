package com.konpaku.autoapp.engine

import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.delay
import java.util.IdentityHashMap

/** Splice only the currently executing sibling list; no other branch or parent cursor moves. */
internal fun InsertionPoint.mergeInserted(actions: List<Step>): Script {
    require(actions.isNotEmpty())
    val items = block.insertSteps(address.index, 0, actions).steps
    check(items.count { it.lostJump } <= block.steps.count { it.lostJump }) { "补录会改变跳转目标" }
    val parent = address.parent
    val update = if (parent == null) script.copy(steps = items) else {
        val owner = parent.step(script)
        parent.replace(script, if (address.positive) owner.copy(yes = items) else owner.copy(no = items))
    }
    checkScript(update,1,null)
    return update
}

internal fun InsertionPoint.afterInsertion(update: Script): StepAddress {
    val changed = address.block(update).steps
    val size = changed.size - block.steps.size
    check(size > 0 && changed.drop(address.index + size) == block.steps.drop(address.index) &&
        mergeInserted(changed.subList(address.index,address.index + size)) == update) { "补录位置已改变" }
    return address.copy(index = address.index + size)
}

/** Rebind suspended owners so a later iteration sees the edit. The current iteration keeps
 * its original local cursor, including all completed siblings. */
internal fun IdentityHashMap<Step,Step>.bindRevision(
    previous: Script, updated: Script, address: StepAddress, resume: StepAddress = address,
) {
    require(address.parent == resume.parent && address.positive == resume.positive)
    fun bind(a: Step, b: Step) { if (a !== b) put(a,b) }
    val old = address.block(previous).steps
    val next = resume.block(updated).steps
    val added = resume.index - address.index
    require(added >= 0 && old.size + added == next.size)
    for (i in old.indices) bind(old[i], next[if (i < address.index) i else i + added])
    var parent = address.parent
    while (parent != null) {
        bind(parent.step(previous), parent.step(updated))
        parent = parent.parent
    }
}

/** No gesture fields cross this boundary. An already dispatched tap may change only its receipt. */
internal class ReceiptPoint private constructor(
    val script: Script, val address: StepAddress, val marker: Outcome,
) {
    val block = address.block(script)
    val step = address.step(script)

    fun withMarker(result: Outcome): Script {
        val update = address.replace(script, step.copy(outcome = result, manual = true))
        checkScript(update,1,null)
        return update
    }

    suspend fun verify(result: Outcome, device: IGameDevice, store: Store, vision: Vision) {
        val matcher = FrameMatcher(script,store,vision,scripted = true)
        if (step.before.isNotBlank()) {
            val original = BitmapFactory.decodeFile(store.file(script, step.before).path)
            if (original != null) try {
                check(!matcher.arrived(result,original,matcher.read(original),beforeTap = true)) {
                    "录制时点击前已满足该条件，请换个结果标志"
                }
            } finally { original.recycle() }
        }
        repeat(2) { i ->
            if (i != 0) delay(250)
            check(device.valid(script.game.pkg)) { "游戏已离开虚拟屏" }
            val data = checkNotNull(device.frame()) { "无法获取当前画面" }
            val frame = checkNotNull(BitmapFactory.decodeByteArray(data,0,data.size)) { "无法读取当前画面" }
            try {
                val labels = matcher.read(frame)
                check(labels.none { isLoadingLabel(it.text) } && matcher.arrived(result,frame,labels)) {
                    "新的完成条件未在现场连续匹配，请再调整"
                }
            } finally { frame.recycle() }
        }
        check(device.valid(script.game.pkg)) { "虚拟屏已断开" }
    }

    companion object {
        fun at(script: Script, active: Step, index: Int, marker: Outcome): ReceiptPoint? {
            if (!active.enabled || !active.kind.isTap() || !active.verifyResult || active.sharedGroup != null) return null
            val address = if (script.steps.getOrNull(index) === active) StepAddress(index)
                else script.stepIndex().singleOrNull { it.at.step(script) === active }?.at ?: return null
            if (address.root != index) return null
            var parent = address.parent
            while (parent != null) {
                val owner = parent.step(script)
                if (owner.sharedGroup != null || owner.pageRoutes.isNotEmpty() || owner.completionGuard != null ||
                    owner.demonstratedWidth != 0 || owner.kind !in setOf(Kind.IF, Kind.LOOP)) return null
                parent = parent.parent
            }
            return ReceiptPoint(script,address,marker)
        }
    }
}
