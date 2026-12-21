package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction

/** All page markers must observe the same capture. A miss never means "the last page". */
internal fun Step.uniquePage(matches: (Step) -> Boolean): Int? {
    var selected: Int? = null
    yes.forEachIndexed { i, marker ->
        if (matches(marker)) {
            check(selected == null) { "同时匹配多个页面，请重新选择页面标志" }
            selected = i
        }
    }
    return selected
}

internal fun Step.actionsAtPage(page: Int): List<Step> {
    val slot = pageRoutes[page]
    return if (slot == -1) emptyList() else listOf(no[slot])
}

internal fun Step.checkPageRoutes() {
    require(kind == Kind.IF && stableObservation && onTimeout == TimeoutAction.PAUSE &&
        pageRoutes.size in 2..8 && pageRoutes.size == yes.size && no.isNotEmpty() &&
        pageRoutes.all { it == -1 || it in no.indices } && no.indices.all { it in pageRoutes } &&
        text.isBlank() && image.isBlank() && otherwiseText.isBlank() && otherwiseImage.isBlank() &&
        variants.isEmpty() && alternate == null && sharedGroup == null) {
        "页面分支需要 2 至 8 个页面，未知状态须暂停"
    }
    require(yes.map { it.name }.distinct().size == yes.size && yes.map { it.image }.distinct().size == yes.size &&
        yes.all {
            val group = it.imageGroup
            it.kind == Kind.WAIT_IMAGE && it.enabled && it.stableObservation && it.name.isNotBlank() &&
                it.threshold >= .90f && it.region != null && group?.anchor != null &&
                group.extra.isEmpty() && group.negative.isEmpty() && it.variants.isEmpty() &&
                it.alternate == null && it.yes.isEmpty() && it.no.isEmpty() && it.onTimeout == TimeoutAction.PAUSE
        }) { "每个页面都需要独立的图片与定位文字" }
    require(no.all { it.enabled && !it.lostJump && it.onTimeout != TimeoutAction.JUMP &&
        it.onTimeout != TimeoutAction.SKIP_NEXT }) { "分支动作不可跳到其他页面的步骤" }
}
