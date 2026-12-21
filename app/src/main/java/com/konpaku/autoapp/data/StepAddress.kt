package com.konpaku.autoapp.data

/** A location in one editor revision. Never persist a position as an action identifier. */
internal data class StepAddress(
    val index: Int,
    val parent: StepAddress? = null,
    val positive: Boolean = true,
) : java.io.Serializable {
    val root: Int get() = parent?.root ?: index
    fun block(script: Script): Script {
        val owner = parent?.step(script) ?: return script
        return script.copy(steps = if (positive) owner.yes else owner.no)
    }

    fun step(script: Script): Step = block(script).steps[index]

    fun label(script: Script): String {
        val number = "第 ${index + 1} 步"
        if (parent == null) return number
        val branch = when {
            parent.step(script).pageRoutes.isNotEmpty() -> "页面操作"
            parent.step(script).kind == Kind.LOOP -> "循环"
            positive -> "匹配"
            else -> "否则"
        }
        return "${parent.label(script)} › $branch · $number"
    }

    fun replace(script: Script, updated: Step): Script {
        val group = block(script)
        val edited = group.replaceSibling(index, updated)
        if (parent == null) return edited
        val owner = parent.step(script)
        return parent.replace(script, if (positive) owner.copy(yes = edited.steps) else owner.copy(no = edited.steps))
    }

    fun removeChild(script: Script): Script {
        require(parent != null)
        val owner = parent.step(script)
        val children = block(script).changeSelected(setOf(index)) { null }.steps
        return parent.replace(script, if (positive) owner.copy(yes = children) else owner.copy(no = children))
    }
}
