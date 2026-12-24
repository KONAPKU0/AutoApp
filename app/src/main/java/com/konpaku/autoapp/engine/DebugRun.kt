package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step

/** Snapshot identity, not just a step number, identifies one paused operation. */
internal data class DebugPoint(
    val script: Script,
    val index: Int,
    val step: Step,
    val next: Step?,
    val nested: Boolean,
    val dispatched: Boolean = false,
    val restricted: Boolean = false
) {
    val canSkip: Boolean get() = !restricted && !dispatched && !nested &&
        step.kind !in setOf(Kind.IF,Kind.LOOP,Kind.STOP)
    val canEdit: Boolean get() = canSkip && (step.kind.isTap() || step.kind.isWait())
}

private fun Kind.isWait() = this == Kind.WAIT_IMAGE || this == Kind.WAIT_TEXT

/** One interactive run. No debug state is attached to stored scripts, batch jobs or alarms. */
internal class DebugRun(
    private var script: Script, breakpoints: Set<Int>, val start: Int, val section: TrialSection? = null
) {
    private val stops = breakpoints.toSet()
    private var stopNext = section == null && stops.isEmpty()
    private var command: Command? = null
    enum class Command { REPLACE, SKIP }
    var completedRoot = -1
        private set
    fun completed(index:Int) { completedRoot=index }
    var skipped = 0
        private set
    @Volatile var point: DebugPoint? = null
        private set
    init {
        section?.let {
            it.validate(script)
            require(it.first == start && stops.isEmpty()) { "区间起点与调试设置不一致" }
        }
        require(script.steps.getOrNull(start)?.enabled == true) { "请选择启用的起点" }
        require(stops.all { it >= start && script.steps.getOrNull(it)?.enabled == true }) { "断点与当前脚本不符" }
    }

    @Synchronized fun enter(index: Int, step: Step, next: Step?, nested: Boolean): Boolean {
        check(command == null)
        check(section?.allows(index) != false) { "已到达区间边界" }
        point = DebugPoint(script,index,step,next,nested)
        val pause = stopNext || (!nested && index in stops)
        stopNext = false
        return pause
    }

    @Synchronized fun leave() { point = null }

    /** The binder can throw after receipt, so latch before the first DOWN is attempted. */
    @Synchronized fun dispatch() {
        val current = checkNotNull(point)
        check(!current.dispatched || section?.real == true) { "触控已经发出，不能重复执行" }
        point = current.copy(dispatched=true)
    }

    @Synchronized fun restrict() {
        point = point?.copy(restricted=true)
    }

    @Synchronized fun resume() {
        point = point?.copy(restricted=false)
    }

    private fun requireActive(expected: DebugPoint) {
        check(point === expected && command == null) { "暂停位置已变化，请重新检查" }
    }

    @Synchronized fun stepOnce(expected: DebugPoint) {
        requireActive(expected)
        stopNext = true
    }

    @Synchronized fun skip(expected: DebugPoint) {
        requireActive(expected)
        check(expected.canSkip) { "当前步骤不能跳过" }
        stopNext = true
        command = Command.SKIP
    }

    @Synchronized fun validateEdit(expected: DebugPoint, replacement: Step): Script {
        requireActive(expected)
        val old = expected.step
        check(expected.canEdit && old == script.steps[expected.index]) { "当前步骤不能现场修复" }
        require((old.kind.isTap() && replacement.kind in setOf(Kind.TAP_IMAGE,Kind.TAP_TEXT)) ||
            (old.kind.isWait() && replacement.kind.isWait())) { "只能修复同类目标" }
        require(replacement.image.isEmpty() || replacement.image == old.image ||
            replacement.image.matches(Regex("[A-Za-z0-9_-]{1,150}[.](png|jpg)"))) { "无效的目标素材" }
        // No edits to the gesture, branches, result checks, delays or recovery behaviour.
        val target = old.copy(kind=replacement.kind,text=replacement.text,image=replacement.image,
            region=replacement.region,threshold=replacement.threshold,fuzzy=replacement.fuzzy,
            templateBox=replacement.templateBox,textAnchor=replacement.textAnchor,x=replacement.x,y=replacement.y,imageGroup=replacement.imageGroup,
            enhance=replacement.enhance,manual=true,allowRetry=old.allowRetry && replacement.allowRetry,
            reviewHint=null,
            alternate=old.alternate.takeIf { replacement.kind==Kind.WAIT_IMAGE })
        require(!old.modeChange() || target.modeChange()) { "保留模式开关保护，请停止后同步调整目标与完成区域" }
        require(target == replacement.copy(manual=true,reviewHint=null)) { "调试中仅可修改目标和识别设置，其他改动请在停止后保存" }
        return script.copy(steps=script.steps.toMutableList().apply { set(expected.index,target) })
            .also { checkScript(it,1,null) }
    }

    @Synchronized fun replace(expected: DebugPoint, candidate: Script) {
        requireActive(expected)
        val next = candidate.steps.getOrNull(expected.index) ?: error("脚本步骤已改变")
        require(candidate == validateEdit(expected,next)) { "修复脚本不一致" }
        script = candidate
        point = expected.copy(script=candidate,step=next)
        command = Command.REPLACE
    }

    @Synchronized fun consume(): Command? {
        val signal = command
        command = null
        if (signal == Command.SKIP) skipped++
        return signal
    }
}
