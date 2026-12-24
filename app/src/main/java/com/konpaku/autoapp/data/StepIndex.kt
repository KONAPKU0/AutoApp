package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.isTap
import com.konpaku.autoapp.engine.normalized
import com.konpaku.autoapp.engine.resultMarker

internal enum class StepFilter(val title:String) {
    ALL("全部"), REVIEW("待处理"), INCOMPLETE("缺完成检查"), OPTIONAL("超时跳过"), DISABLED("已停用")
}

internal data class StepEntry(val at: StepAddress, val name:String, val path:String, val terms:String,
                             val missing:Boolean, val deferred:Boolean, val optional:Boolean, val disabled:Boolean) {
    fun matches(query:String,filter:StepFilter):Boolean {
        val matches=when(filter) {
            StepFilter.ALL -> true
            StepFilter.REVIEW -> deferred
            StepFilter.INCOMPLETE -> missing && !disabled
            StepFilter.OPTIONAL -> optional
            StepFilter.DISABLED -> disabled
        }
        if (!matches) return false
        val q=normalized(query)
        if (q.startsWith("#")) return q.drop(1).toIntOrNull()==at.root+1
        return q in terms || q.toIntOrNull()==at.root+1
    }
}

internal fun Script.stepIndex() = buildList {
    val source=this@stepIndex
    fun visit(group:List<Step>,parent:StepAddress?,yes:Boolean,active:Boolean,routed:Boolean=false) {
        group.forEachIndexed { i,s ->
            val at=StepAddress(i,parent,yes)
            val enabled=active && s.enabled
            val after=s.resultMarker(group.getOrNull(i+1).takeUnless { routed })
            val terms=listOf(s.name,s.text,s.otherwiseText,s.outcome?.text.orEmpty(),
                s.imageGroup?.anchor?.text.orEmpty(),s.reviewHint?.detail.orEmpty())
            add(StepEntry(at,s.name,at.label(source),normalized(terms.joinToString("|")),
                s.kind.isTap() && (!s.verifyResult || after==null),s.reviewHint!=null,s.onTimeout.skips,!enabled))
            if(s.pageRoutes.isEmpty()) visit(s.yes,at,true,enabled)
            visit(s.no,at,false,enabled,s.pageRoutes.isNotEmpty())
        }
    }
    visit(steps,null,true,true)
}

/** Walk the whole tree, even if an edit just removed the current step from the filter. */
internal fun List<StepEntry>.nextMatch(after: StepAddress?, matches: Set<StepAddress>): StepAddress? {
    if (matches.isEmpty()) return null
    val cursor = indexOfFirst { it.at == after }
    for (offset in 1..size) {
        val at = get((cursor + offset) % size).at
        if (at != after && at in matches) return at
    }
    return null
}
