package com.konpaku.autoapp.data

/** The path is for display only. Rebuild the same branch, even if two taps are identical. */
internal class DeferredReview(
    val address: StepAddress,
    val path: String,
    val step: Step,
    val hint: ReviewHint,
    val resolve: (ReviewChoice?) -> Step,
) {
    val index get() = address.root
}

internal fun Script.deferredReviews(): List<DeferredReview> = buildList {
    val script = this@deferredReviews
    fun visit(address: StepAddress, step: Step) {
        step.reviewHint?.let { hint ->
            add(DeferredReview(address, address.label(script), step, hint) { choice ->
                val edited = choice?.applyTo(step) ?: step.copy(reviewHint = null)
                address.replace(script, edited).steps[address.root]
            })
        }
        step.yes.forEachIndexed { i, child -> visit(StepAddress(i, address), child) }
        step.no.forEachIndexed { i, child -> visit(StepAddress(i, address, false), child) }
    }
    steps.forEachIndexed { index, step -> visit(StepAddress(index), step) }
}

/** The edited step is resolved on successful save. Continue in order, wrapping at the end. */
internal fun List<DeferredReview>.nextAfter(address: StepAddress): StepAddress? {
    val at = indexOfFirst { it.address == address }
    if (at == -1 || size < 2) return null
    return this[(at + 1) % size].address
}
