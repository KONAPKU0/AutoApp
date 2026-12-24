package com.konpaku.autoapp.data

/** Named values are literal OCR targets or bounded loop counts. Never interpret expressions. */
internal data class Parameter(
    val name: String, val loop: Boolean, val default: String, val required: Boolean
) {
    val label get() = if (loop) "循环次数" else "目标文字"
    fun effective(values: Map<String,String>) = values[name] ?: if (required) "" else default
}

internal val Step.acceptsParameter: Boolean get() = when (kind) {
    Kind.TAP_TEXT, Kind.WAIT_TEXT -> text.isNotBlank() && pageRoutes.isEmpty()
    Kind.LOOP -> demonstratedWidth == 0
    else -> false
}

internal fun Script.parameterSteps(): List<StepAddress> = buildList {
    fun visit(block: List<Step>, parent: StepAddress?, yes: Boolean, editable: Boolean) {
        block.forEachIndexed { index, step ->
            val address = StepAddress(index,parent,yes)
            if (step.parameter.isNotEmpty() || editable && step.acceptsParameter) add(address)
            // Page selectors and learned guards have fixed witnesses, not free-form targets.
            val children = editable && step.completionGuard == null && step.demonstratedWidth == 0
            visit(step.yes,address,true,children && step.pageRoutes.isEmpty())
            visit(step.no,address,false,children)
        }
    }
    visit(steps,null,true,true)
}

internal fun Script.hasParameters(): Boolean {
    fun has(steps: List<Step>): Boolean = steps.any { it.parameter.isNotEmpty() || has(it.yes) || has(it.no) }
    return has(steps)
}

private val parameterName = Regex("""[\p{L}\p{N}_-]{1,24}""")

internal fun Script.parameters(): List<Parameter> {
    if (!hasParameters()) return emptyList()
    val defs = linkedMapOf<String,Parameter>()
    for (address in parameterSteps()) {
        val step = address.step(this)
        val name = step.parameter
        if (name.isEmpty()) continue
        require(name.matches(parameterName)) { "参数名限 1 到 24 个文字、数字、下划线或短横线" }
        require(step.acceptsParameter) { "「${step.name}」已不支持参数，请先解除绑定" }
        var node = address
        while (true) {
            val parent = node.parent ?: break
            val owner = parent.step(this)
            require(owner.completionGuard == null && owner.demonstratedWidth == 0 &&
                !(node.positive && owner.pageRoutes.isNotEmpty())) { "不可替换固定的判断或演示步骤「$name」" }
            node = parent
        }
        val loop = step.kind == Kind.LOOP
        val definition = Parameter(name,loop,if (loop) step.count.toString() else step.text,step.parameterRequired)
        val old = defs.put(name,definition)
        require(old == null || old == definition) { "同名参数「$name」的类型、默认值和必填设置必须相同" }
    }
    require(defs.size <= 48) { "每个脚本最多 48 个参数" }
    return defs.values.toList()
}

internal fun Script.parameterProblem(values: Map<String,String>): String? {
    val defs = try { parameters() } catch (e: IllegalArgumentException) { return e.message ?: "脚本参数错误" }
    val unknown = values.keys - defs.map { it.name }.toSet()
    if (unknown.isNotEmpty()) return "参数「${unknown.first()}」已不在脚本中，请重置参数"
    for (item in defs) {
        val value = item.effective(values)
        if (value.isBlank()) return "请填写「${item.name}」"
        if (item.loop && (value.toIntOrNull() ?: 0) !in 1..999) return "「${item.name}」应为 1 到 999 的整数"
        if (!item.loop && (value.length > 128 || value.any { it.isISOControl() } || value.split('|').any { it.isBlank() }))
            return "「${item.name}」请填写 1 到 128 个字符，多个目标用 | 分隔"
    }
    return null
}

internal fun Script.bindArguments(values: Map<String,String>, slot: String): Script {
    require(runtimeSlot.isEmpty() && slot.isNotBlank()) { "参数只能应用于原脚本" }
    parameterProblem(values)?.let { throw IllegalArgumentException(it) }
    if (values.isEmpty()) return this
    fun apply(step: Step): Step {
        val target = values[step.parameter]
        val result = when {
            target == null -> step
            step.kind == Kind.LOOP -> step.copy(count=target.toInt())
            step.text == target -> step
            // Never let the old target's fallback image silently satisfy a new value.
            else -> step.copy(text=target,image="",alternate=null,variants=emptyList(),imageGroup=null,
                templateBox=step.textAnchor ?: step.templateBox.takeIf { step.image.isEmpty() },
                enhance=step.enhance.withoutAutoMask(),targetLink=null)
        }
        return result.copy(yes=result.yes.map(::apply),no=result.no.map(::apply))
    }
    return copy(steps=steps.map(::apply),runtimeSlot=slot,runtimeArgs=values.toMap())
}

internal fun FlowPart.bind(script: Script): Script {
    require(script.id == scriptId) { "流程位置与原脚本不一致" }
    return script.bindArguments(arguments,id)
}

internal val Script.executionKey get() = if (runtimeSlot.isEmpty()) id else "$id#$runtimeSlot"

/** A slot still belongs to the same task, but its old result proves nothing about new inputs.
 * Keep the original record until the user explicitly resolves the change. */
internal fun TaskRecord.forRequestedInputs(values: Map<String,String>): TaskRecord {
    if (isLaunch || values == positionArguments || (state != TaskState.VERIFIED && state != TaskState.REVIEW))
        return this
    val previous = if (state == TaskState.REVIEW && reason.isNotBlank()) "。原记录 · $reason" else ""
    val keys = (values.keys + positionArguments.keys).filter { values[it] != positionArguments[it] }
    val changes = keys.take(3).joinToString("、") { name ->
        "$name · ${positionArguments[name]?.take(16) ?: "默认值"} → ${values[name]?.take(16) ?: "默认值"}"
    }
    return copy(positionArguments=values,state=TaskState.REVIEW,
        reason="参数已变更（$changes），请核实新目标是否完成$previous")
}
