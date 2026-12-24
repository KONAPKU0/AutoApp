package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.Vision

internal const val AUTO_OPTIMIZE_ICONS = "optimizeVerifiedIcons"

/** Only the appearance of a static, independently verifiable image target is tunable. */
internal fun Step.eligibleForOptimization(): Boolean {
    val marker = outcome ?: return false
    val crop = templateBox ?: return false
    return listSearch == null && (clicks == null || clicks.mode == com.konpaku.autoapp.data.ClickMode.ONCE) &&
        enabled && canCollectIcon() && sharedGroup == null && completionGuard == null &&
        after.isNotBlank() && after != before && !lostJump && !breakAfter &&
        crop.right - crop.left in 24..240 && crop.bottom - crop.top in 24..240 &&
        !enhance.filtersActive && enhance.method == PictureMethod.TEMPLATE && enhance.fallback == null &&
        marker.sense == ResultSense.APPEARS && marker.more.isEmpty() && marker.imageGroup == null &&
        marker.alternate == null && marker.variants.isEmpty() &&
        (marker.image.isNotBlank() || marker.text.isNotBlank())
}

/** Learning only runs after a clean actual result. The newest image is an independent holdout.
 * User-provided negatives are evaluated by checkIconHistory. The verified destination provides
 * an additional negative even when no explicit negative examples were selected. */
internal fun Store.optimizeSuccessfulIcon(
    script: Script, index: Int, step: Step, vision: Vision, version: Long,
): Boolean {
    if (script.steps.getOrNull(index) !== step || !step.eligibleForOptimization()) return false
    val samples = iconSamples(script,step)
    if (samples.size < 3) return false
    val key = maskTrialKey(script,index,version)
    if (maskTrials(script).any { it.index == index && it.key == key }) return false
    val history = checkIconHistory(script,step,this,vision) ?: return false
    val mask = history.suggestion?.takeIf { it.isTrialMask() } ?: return false
    val proposed = step.copy(enhance=mask, allowRetry=false)
    if (!rejectsDestination(script,step,proposed,this,vision)) return false
    if (maskTrialKey(script,index,version) != key) return false
    return prepareOptimization(script,index,key,mask,samples.size,1 + step.imageGroup?.negative.orEmpty().size,
        history.baseline,history.improved)
}

/** The script is never rewritten. Reserve before dispatch so cancellation or an absent
 * result leaves the overlay disabled even if the process is killed. */
internal class OptimizedIcon(
    private val script: Script, private val record: MaskTrialRecord, private val version: Long,
) {
    val mask = requireNotNull(record.mask)

    fun reserve(store: Store): OptimizedIcon? = runCatching {
        if (store.maskTrialKey(script,record.index,version) != record.key) return null
        val pending = store.reserveMaskTrial(script,record.index,record.key,record) ?: return null
        OptimizedIcon(script,pending.copy(mask=mask),version)
    }.getOrNull()

    fun confirm(store: Store): Boolean = runCatching {
        store.maskTrialKey(script,record.index,version) == record.key &&
            store.confirmMaskTrial(script,record.copy(mask=null),mask)
    }.getOrDefault(false)
}

internal fun Store.optimizedIcon(script: Script,index: Int,step: Step,version: Long): OptimizedIcon? =
    runCatching {
        if (script.steps.getOrNull(index) !== step || !step.eligibleForOptimization()) return null
        val row = maskTrials(script).singleOrNull {
            it.index == index && it.optimized && !it.revoked && it.mask?.isTrialMask() == true
        } ?: return null
        if (maskTrialKey(script,index,version) != row.key || iconSamples(script,step).size < 3) return null
        OptimizedIcon(script,row,version)
    }.getOrNull()
