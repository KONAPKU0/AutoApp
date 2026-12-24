package com.konpaku.autoapp.engine

import android.graphics.BitmapFactory
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Vision
import kotlinx.coroutines.CancellationException

internal const val AUTO_REPAIR = "verifiedMaskOnTimeout"

internal fun Step.mayRepairOnce() = localIcon() && canCalibrateIcon() &&
    onTimeout == TimeoutAction.INHERIT && sharedGroup == null && !breakAfter &&
    !Safety.approval(name) && !Safety.blockedDescription(name) && !enhance.autoMaskDisabled

/** Every saved success is a holdout. The proposed mask was fitted only to the
 * recorded source and incident. Neither one is permitted to authorize a tap. */
internal suspend fun TemplateIncident.trustedRepair(
    device: IGameDevice, store: Store, vision: Vision, previous: Enhancement? = null,
): TemplateCorrection? {
    if (!step.allowsMaskTrial()) return null
    try {
        val files = store.iconSamples(script,step)
        if (files.size < 2) return null
        val report = TemplateCorrection.inspect(this,store,vision,automatic=true,previousMask=previous) ?: return null
        val fix = try { report.correction } finally { report.source.recycle(); report.failure.recycle() }
        if (fix == null || !fix.score.isFinite() || fix.score < .95f || fix.revised.allowRetry) return null
        if (!fix.revised.enhance.isTrialMask() || !fix.rejectsDestination(store,vision)) return null
        val matcher = FrameMatcher(script,store,vision)
        for (file in files) {
            val bitmap = BitmapFactory.decodeFile(file.path) ?: return null
            try {
                val hit = fix.find(matcher,bitmap,matcher.read(bitmap),store,vision) ?: return null
                if (hit != Hit(step.x,step.y) || (matcher.evidence?.score ?: 0f) < .94f) return null
            } finally { bitmap.recycle() }
        }
        fix.verify(device,store,vision)
        return fix
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { return null }
}
