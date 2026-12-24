package com.konpaku.autoapp.engine

import android.graphics.BitmapFactory
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.delay

/** Tied to one suspended lookup. There is deliberately no insertion point for a pending touch. */
internal class InsertionPoint private constructor(
    val script: Script, val index: Int, val round: Int,
    val address: StepAddress = StepAddress(index), private val scene: ByteArray? = null
) {
    val nested get() = address.parent != null
    val block = address.block(script)
    val target get() = block.steps[address.index]

    suspend fun verifyEdit(update:Script, device:IGameDevice, store:Store, vision:Vision) {
        require(update == retarget(address.step(update))) { "目标或步骤已改变" }
        verifyNext(address.block(update),address.index,device,store,vision,reference=scene,manual=true)
    }

    companion object {
        fun at(script: Script, step: Step, index: Int, round: Int, dispatched: Boolean): InsertionPoint? {
            if (dispatched || script.steps.getOrNull(index) !== step || !step.manualDestination()) return null
            return InsertionPoint(script,index,round)
        }

        /** Only ordinary, uniquely located IF/LOOP children can be changed in place. */
        fun child(script:Script,step:Step,index:Int,round:Int,dispatched:Boolean,scene:ByteArray?):InsertionPoint? {
            if (dispatched || scene==null || scene.isEmpty() || !step.manualDestination() ||
                step.sharedGroup!=null || step.kind.isTap() && (!step.verifyResult || step.outcome==null)) return null
            val address=script.stepIndex().singleOrNull { it.at.step(script) === step }?.at ?: return null
            if (address.parent==null || address.root!=index) return null
            var owner: StepAddress?=address.parent
            while (owner!=null) {
                val container=owner.step(script)
                if (!container.enabled || container.sharedGroup!=null || container.pageRoutes.isNotEmpty() ||
                    container.demonstratedWidth!=0 || container.completionGuard!=null || container.kind !in setOf(Kind.IF,Kind.LOOP)) return null
                owner=owner.parent
            }
            return InsertionPoint(script,index,round,address,scene)
        }
    }

    /** Optional blocks skip only when their own first target is absent. No skip after a gesture. */
    fun plan(capture: Script, optional: Boolean): Script {
        require(capture.game == script.game && capture.steps.size in 1..999)
        val items = capture.steps.mapIndexed { i, part ->
            require(part.manualDestination() && part.kind.isTap() && part.before.isNotBlank() &&
                part.reviewHint == null && part.enabled && part.verifyResult &&
                part.otherwiseText.isEmpty() && part.otherwiseImage.isEmpty()) {
                "第 ${i+1} 个补录操作需单独检查，请结束回放后在编辑器处理"
            }
            val marker = part.outcome ?: if (i == capture.steps.lastIndex) target.asMarker() else null
            require(marker != null && marker.text.split('|').none {
                isLoadingLabel(it)
            }) { "补录第 ${i+1} 步缺少可靠结果，请核对独立录制" }
            val skip = optional && i == 0
            part.copy(outcome = marker, allowRetry = false, onTimeout = when {
                !skip -> TimeoutAction.PAUSE
                capture.steps.size == 1 -> TimeoutAction.SKIP_STEP
                else -> TimeoutAction.SKIP_NEXT
            }, skipCount = if (skip) maxOf(1, capture.steps.lastIndex) else 1,
                timeoutMs = if (skip) 3000 else part.timeoutMs)
        }
        return capture.copy(steps=items).also { checkScript(it,1,null) }
    }
}

internal fun Step.manualDestination() = enabled && kind in setOf(Kind.TAP_TEXT,Kind.TAP_IMAGE,Kind.WAIT_TEXT,Kind.WAIT_IMAGE) &&
    !lostJump && text.split('|').none { isLoadingLabel(it) }

// Automatic checkpoint recovery and notice learning keep their stricter rules.
internal fun Step.safeDestination() = manualDestination() && !Safety.blockedDescription(name) && !Safety.approval(name) &&
    text.split('|').none { Safety.approval(it) || isLoadingLabel(it) || Safety.blocked(it) } &&
    !consequential.containsMatchIn(normalized(name + text))

/** Reuse the debugger's strict edit contract. Neither an action nor an unverified
 * screen transition may be introduced by the live editor. */
internal fun InsertionPoint.retarget(replacement: Step): Script {
    require(target.manualDestination() && replacement.manualDestination()) { "该操作需停止后编辑" }
    val slot=address.index
    val next=block.steps.getOrNull(slot+1)
    require(!target.kind.isTap() || target.verifyResult &&
        target.resultMarker(next) != null) { "点击步骤需要有效的完成检查" }
    val guard = DebugRun(block, emptySet(), slot)
    guard.enter(slot, target, next, false)
    val checked=guard.validateEdit(checkNotNull(guard.point),replacement)
    if (!nested) return checked
    return address.replace(script,checked.steps[slot]).also { checkScript(it,1,null) }
}

/** Never transplant a template file name between scripts without importing that asset. */
internal fun Step.asMarker() = Outcome(if (kind == Kind.WAIT_TEXT || kind == Kind.TAP_TEXT) text else "",
    image, region, threshold, enhance = enhance, imageGroup = imageGroup)

/** Import once, before assigning the original target's asset paths as the final result. */
internal suspend fun InsertionPoint.prepare(
    capture: Script, optional: Boolean, store: Store, vision: Vision, remote: IGameDevice,
): Script {
    require(capture.id != script.id) { "补录素材必须与原脚本独立" }
    // Validate the original captures before importing any files. The final inferred marker
    // is the one case where targets and outcomes may come from different directories.
    val selected = plan(capture,optional)
    val inferred = capture.steps.last().outcome == null
    validateInsertion(selected,script,inferred,store,vision)
    val slot = address.index
    verifyNext(block,slot,remote,store,vision,selected.steps.last().outcome,
        previousSource = if (inferred) script else capture, manual=true)
    // Splice into a temporary empty block only to import the referenced assets.
    // Timeout destinations are remapped once, by mergeInserted on the actual branch.
    val imported = store.splice(block.copy(steps=emptyList()),0,0,capture)
    val inserted = plan(imported,optional)
    return mergeInserted(inserted.steps)
}

/** Recorded taps must match their own screenshots. Verify that their result was not already present. */
private fun validateInsertion(script: Script, parent: Script, inferredLast: Boolean, store: Store, vision: Vision) {
    val matcher = FrameMatcher(script,store,vision,scripted=true)
    for (i in script.steps.indices) {
        val step = script.steps[i]
        val image = checkNotNull(BitmapFactory.decodeFile(store.file(script,step.before).path)) { "找不到补录的来源图" }
        try {
            val labels = matcher.read(image)
            if (i > 0) check(matcher.arrived(requireNotNull(script.steps[i-1].outcome),image,labels)) {
                "第 ${i} 步的结果未在下一步画面中出现"
            }
            val hit = matcher.find(step,image,labels)
            val results = if (inferredLast && i == script.steps.lastIndex) FrameMatcher(parent,store,vision,scripted=true) else matcher
            check(hit != null && matcher.matchCount <= 1 && hit.positive &&
                kotlin.math.abs(hit.x-step.x) <= 32 && kotlin.math.abs(hit.y-step.y) <= 32 &&
                !results.arrived(requireNotNull(step.outcome),image,labels,beforeTap=true)) {
                "补录识别不唯一或结果提前出现，未改动原脚本"
            }
        } finally { image.recycle() }
    }
}

/** Only a missing marker may be polled during a restart. A safety failure always needs attention. */
internal class ScenePending(reason: String) : IllegalStateException(reason)

/** Read only the currently attached display, never inject, handle a popup, or speculate about a skip. */
internal suspend fun verifyNext(
    script: Script, index: Int, device: IGameDevice, store: Store, vision: Vision, previous: Outcome? = null,
    previousSource: Script = script, reference:ByteArray? = null, manual: Boolean = false,
) {
    val target = script.steps[index]
    check(if (manual) target.manualDestination() else target.safeDestination()) { "目标需要人工确认" }
    val matcher = FrameMatcher(script,store,vision,scripted=manual)
    val previousMatcher = if (previousSource === script) matcher else FrameMatcher(previousSource,store,vision,scripted=manual)
    val rules = store.assist(script.game).popups
    var prior: Hit? = null
    repeat(2) { i ->
        if (i == 1) delay(300)
        if (!device.valid(script.game.pkg)) throw ScenePending("游戏已离开虚拟屏")
        val bytes = device.frame() ?: throw ScenePending("无法读取虚拟屏")
        if (bytes.isEmpty()) throw ManualScreen()
        val frame = checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)) { "画面不可用" }
        try {
            check(frame.width == script.game.width && frame.height == script.game.height) { "画面规格已变化" }
            val labels = matcher.read(frame)
            if (!manual) check(!Suggestions.privateScreen(labels.map { it.text }) &&
                labels.none { Safety.approval(it.text) || Safety.blocked(it.text) } &&
                selectPopup(rules, popupWords(labels)) == null) { "现场需手动核对" }
            if (labels.any { isLoadingLabel(it.text) }) throw ScenePending("游戏仍在加载")
            if (previous != null) {
                check(previous.text.isBlank() || labels.count { matchesText(it.text,previous.text) } <= 1) {
                    "上一个标志不唯一，需手动核对"
                }
                if (!previousMatcher.arrived(previous,frame,labels)) throw ScenePending("未匹配上一个已确认标志")
            }
            val hit = matcher.find(target,frame,labels) ?: throw ScenePending("未找到第 ${index+1} 步目标")
            check(matcher.matchCount <= 1 && hit.positive && (manual || !hit.approval && safeIconPage(labels,hit.x,hit.y)) &&
                (prior == null || hit == prior)) { "尚未回到第 ${index + 1} 步的目标画面" }
            if (reference!=null) {
                val paused=checkNotNull(BitmapFactory.decodeByteArray(reference,0,reference.size)) { "无法核对暂停现场" }
                try {
                    val old=matcher.read(paused)
                    check(matcher.samePage(paused,frame,hit) && matcher.sameLabels(old,labels) &&
                        matcher.find(target,paused,old)==hit && matcher.matchCount<=1) {
                        "子步骤现场已改变。请停止后核对分支，未应用修复"
                    }
                } finally { paused.recycle() }
            }
            val result = target.resultMarker(script.steps.getOrNull(index+1))
            check(result == null || !matcher.arrived(result,frame,labels,beforeTap = true)) {
                "结果已出现，请人工检查是否执行过此步"
            }
            prior = hit
        } finally { frame.recycle() }
    }
    check(device.valid(script.game.pkg)) { "虚拟屏已断开" }
}
