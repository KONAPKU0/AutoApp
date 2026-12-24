package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*

internal fun Step.acceptsVariant() = when (kind) {
    Kind.WAIT_IMAGE, Kind.WAIT_TEXT -> true
    Kind.IF -> numberRule == null && completionGuard == null && pageRoutes.isEmpty() && no.all { it.kind == Kind.WAIT_IMAGE || it.kind == Kind.WAIT_TEXT }
    else -> false
}

internal fun Script.learnState(index: Int, marker: ImageMarker): Script {
    val current = steps[index]
    require(current.enabled)
    val next = steps.getOrNull(index + 1)
    val result = current.resultMarker(next)
    fun Step.add(): Step {
        require(acceptsVariant())
        val updated = (variants + marker).distinct()
        require(updated.size <= 8) { "备用状态已满，请先在脚本体检中移除旧状态" }
        return copy(variants = updated)
    }
    val items = steps.toMutableList()
    when {
        current.kind == Kind.IF && current.acceptsVariant() -> {
            // Recheck the exact same observation in both branches, never replace unrelated waits.
            fun Step.sameWait() = (kind == Kind.WAIT_IMAGE || kind == Kind.WAIT_TEXT) &&
                image == current.otherwiseImage && text == current.otherwiseText && region == current.region
            fun List<Step>.withState() = map { if (it.sameWait()) it.add() else it }
            items[index] = current.add().copy(yes = current.yes.withState(), no = current.no.withState())
            if (next?.sameWait() == true) items[index+1] = next.add()
        }
        current.acceptsVariant() -> items[index] = current.add()
        current.kind.isTap() && current.verifyResult && result != null -> {
            if (current.outcome == null) items[index+1] = requireNotNull(next).add()
            else items[index] = current.copy(outcome = result.copy(variants = (result.variants + marker).distinct()))
        }
        else -> error("请先录制明确的等待条件")
    }
    return copy(steps = items).also { checkScript(it,1,null) }
}

internal fun Script.withoutState(image: String): Script {
    fun Step.clean(): Step = copy(variants = variants.filterNot { it.image == image },
        outcome = outcome?.copy(variants = outcome.variants.filterNot { it.image == image }),
        yes = yes.map { it.clean() }, no = no.map { it.clean() })
    return copy(steps = steps.map { it.clean() })
}

internal data class HealthIssue(
    val index: Int, val reason: String, val blocking: Boolean = false,
    val address: StepAddress? = if (index >= 0) StepAddress(index) else null,
)
internal data class ScriptAudit(
    val taps: Int, val checked: Int, val issues: List<HealthIssue>, val variants: Map<String,Int>
) {
    val score get() = (100 - issues.sumOf { if (it.blocking) 30L else 6L }.toInt()).coerceAtLeast(0)
}

internal fun Script.audit(exists: (String) -> Boolean): ScriptAudit {
    val issues = mutableListOf<HealthIssue>()
    val states = linkedMapOf<String,Int>()
    var taps = 0
    var checked = 0
    val definedNumbers = mutableSetOf<String>()
    runCatching { checkScript(this,1,null) }.exceptionOrNull()?.let {
        issues += HealthIssue(-1,it.message ?: "脚本结构无效",true)
    }
    fun scan(items:List<Step>, parent:StepAddress? = null, positive:Boolean = true) {
        items.forEachIndexed { i, step ->
            if (!step.enabled) return@forEachIndexed
            // Immutable page markers must be edited through the page condition.
            val address = if (parent != null && positive && parent.step(this@audit).pageRoutes.isNotEmpty()) parent
                else StepAddress(i,parent,positive)
            val index = address.root
            fun warn(text:String, bad:Boolean=false) { issues += HealthIssue(index,text,bad,address) }
            step.numberRule?.let { rule ->
                if (rule.source.isNotEmpty() && rule.source !in definedNumbers)
                    warn("未找到前置变量「${rule.source}」，请检查数值来源和启用顺序")
                definedNumbers += rule.name
            }
            if (step.lostJump) warn("「${step.name}」原跳转目标失效，超时将暂停，请重新设置")
            val result = step.resultMarker(items.getOrNull(i+1))
            val variants = step.variants + step.outcome?.variants.orEmpty()
            variants.forEach { states.putIfAbsent(it.image,index) }
            val files = listOfNotNull(step.image, step.otherwiseImage, step.before, step.after,
                step.outcome?.image,step.alternate?.image,step.outcome?.alternate?.image) + variants.map { it.image } +
                step.frames + step.imageGroup?.assets.orEmpty() + step.outcome?.imageGroup?.assets.orEmpty()
            if (files.any { it.isNotBlank() && !exists(it) }) warn("缺少画面素材，请恢复版本或重录",true)
            if (step.kind.isTap()) {
                taps++
                if (step.verifyResult && result != null) checked++
                else warn(if (Regex("领取|領取|受取|claim|确认|確定", RegexOption.IGNORE_CASE).containsMatchIn(step.name+step.text))
                    "领取或确认后缺少验证，请补充结果标志" else "点击后缺少结果验证")
                if (step.kind == Kind.TAP) warn("依赖坐标，建议改用局部图片或文字")
                if (step.timeoutMs < 3000) warn("动态加载时可能来不及识别")
            }
            if (step.kind == Kind.IF || step.kind == Kind.LOOP) { scan(step.yes,address); scan(step.no,address,false) }
        }
    }
    scan(steps)
    val last = steps.indexOfLast { it.enabled }
    fun hasProof(items:List<Step>):Boolean {
        val end = items.lastOrNull { it.enabled } ?: return false
        if (end.onTimeout.skips) return false
        return when (end.kind) {
            Kind.WAIT_TEXT, Kind.WAIT_IMAGE -> true
            Kind.IF -> if (end.pageRoutes.isEmpty()) hasProof(end.yes) && (end.completionGuard != null || hasProof(end.no))
                else end.no.all { hasProof(listOf(it)) }
            Kind.LOOP -> hasProof(end.yes)
            else -> end.verifyResult && end.outcome != null
        }
    }
    if (last >= 0 && !recovery.returnHome && !hasProof(steps))
        issues += HealthIssue(last,"末尾缺少明确的结束画面，建议加上主页或结果验证")
    return ScriptAudit(taps,checked,issues.distinct(),states)
}
