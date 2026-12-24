package com.konpaku.autoapp.data

import kotlinx.serialization.Serializable

/** Both image names stay in Step.image/otherwiseImage so copies and revisions own their assets. */
@Serializable
data class ConditionStyle(
    val region: Region?, val threshold: Float, val enhance: Enhancement = Enhancement(),
    val templateBox: Region? = null,
)

internal fun Step.branchSide(second: Boolean): Step {
    val t = if (second) otherwiseText else text
    val img = if (second) otherwiseImage else image
    val style = if (second) secondCondition ?: ConditionStyle(region, threshold)
        else ConditionStyle(region, threshold, enhance, templateBox)
    return Step(name, if (t.isEmpty() && img.isNotBlank()) Kind.WAIT_IMAGE else Kind.WAIT_TEXT,
        text = t, image = img, region = style.region, threshold = style.threshold,
        enhance = style.enhance, templateBox = style.templateBox,
        before = before, after = after, frames = frames)
}

internal fun Step.withConditions(first: Step, second: Step): Step {
    require(kind == Kind.IF && completionGuard == null && pageRoutes.isEmpty())
    val keepAlternates = second == branchSide(true)
    return copy(text = first.text, image = first.image, region = first.region, threshold = first.threshold,
        enhance = first.enhance, templateBox = first.templateBox,
        otherwiseText = second.text, otherwiseImage = second.image,
        secondCondition = ConditionStyle(second.region, second.threshold, second.enhance, second.templateBox),
        alternate = alternate.takeIf { keepAlternates }, variants = if (keepAlternates) variants else emptyList())
}
