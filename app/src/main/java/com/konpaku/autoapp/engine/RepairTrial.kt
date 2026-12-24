package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.*
import kotlinx.coroutines.CancellationException

// A saved result cannot grant permission to make a purchase, spend stamina or repeat
// a reward claim. Include nearby visual labels as well as the original step metadata.
private val restrictedTrial = Regex(
    "确认|確認|確定|确定|同意|出击|出擊|战斗|戰鬥|挑战|挑戰|派遣|代行|抽奖|抽獎|领取|領取|使用|钻石|鑽石|体力|體力|" +
    "删除|刪除|解散|分解|强化|強化|重置|提交|购买|購買|兑换|兌換|出售|放弃|放棄|消費|消耗|支払|出撃|受取|" +
    "削除|実行|購入|交換|決定|招募|召唤|召喚|開戦|充值|消費|購買|課金|招集|放棄|開啟寶箱|" +
    "spend|buy|purchase|confirm|claim|collect|summon|dispatch|battle|delete|sell|reset|redeem",
    RegexOption.IGNORE_CASE)

internal fun riskyTrial(value: String) = Safety.approval(value) || Safety.blocked(value) ||
    consequential.containsMatchIn(normalized(value)) || restrictedTrial.containsMatchIn(normalized(value))

internal fun Step.allowsMaskTrial(): Boolean {
    val marker = outcome ?: return false
    return mayRepairOnce() && enabled && !manual && after.isNotBlank() && after != before &&
        !riskyTrial(name) && marker.text.split('|').none { riskyTrial(it) || isLoadingLabel(it) } &&
        marker.alternate == null &&
        marker.variants.isEmpty() && marker.imageGroup == null &&
        (marker.image.isNotBlank() || marker.text.isNotBlank())
}

internal fun safeTrialLabels(labels: List<Label>, step: Step): Boolean {
    val area = Rect(step.x - 96,step.y - 64,step.x + 96,step.y + 64)
    return labels.none { Rect.intersects(area,it.box) && riskyTrial(it.text) }
}

/** The post-action recording is a negative only if it proves the configured destination.
 * Reject still-visible icons, close calls, ambiguous appearances and an unchanged core. */
internal fun TemplateCorrection.rejectsDestination(store: Store, vision: Vision): Boolean {
    return rejectsDestination(incident.script,incident.step,revised,store,vision)
}

internal fun rejectsDestination(script: Script, old: Step, revised: Step, store: Store, vision: Vision): Boolean {
    val matcher = FrameMatcher(script,store,vision)
    val after = BitmapFactory.decodeFile(store.file(script,revised.after).path) ?: return false
    try {
        val labels = matcher.read(after)
        if (!safeLearningScreen(labels) ||
            !matcher.arrived(requireNotNull(revised.outcome),after,labels) || matcher.vetoed) return false
        val icon = BitmapFactory.decodeFile(store.file(script,revised.image).path) ?: return false
        try {
            val roi = requireNotNull(revised.region).let { Rect(it.left,it.top,it.right,it.bottom) }
            for (candidate in listOf(old,revised)) {
                if (!vision.disprovesIcon(after,icon,roi,candidate.enhance,candidate.threshold)) return false
            }
        } finally { icon.recycle() }
        val before = BitmapFactory.decodeFile(store.file(script,revised.before).path) ?: return false
        return try {
            before.width == after.width && before.height == after.height &&
                !revised.sameCore(before,after,0,0,MaskGrid.empty)
        } finally { before.recycle() }
    } finally { after.recycle() }
}

/** Previously verified settings must pass the same source and failure checks again.
 * Do not silently substitute another rendering when a remembered mask stops working. */
internal fun Vision.replayMask(
    value: Enhancement, source: Bitmap, frame: Bitmap, template: Bitmap, roi: Rect, minimum: Float,
): IconProfile? {
    if (!value.isTrialMask()) return null
    val scores = listOf(source,frame).map {
        val hit = matchEnhanced(it,template,roi,value,minimum) ?: return null
        if (!hit.score.isFinite() || hit.score < minimum || !hit.secondScore.isFinite() ||
            hit.secondScore >= hit.score - .055f) return null
        hit.score
    }
    return IconProfile(value,scores,emptyList(),true,"本机已验证蒙版")
}

internal class RepairTrial(
    val fix: TemplateCorrection, private val pending: MaskTrialRecord, private val gameVersion: Long,
) {
    val reused get() = pending.successes > 0

    /** Called only after OutcomeWatch has verified the actual post-tap result. */
    fun confirmed(store: Store): Boolean = runCatching {
        val script = fix.incident.script
        store.maskTrialKey(script,pending.index,gameVersion) == pending.key &&
            store.confirmMaskTrial(script,pending,fix.revised.enhance)
    }.getOrDefault(false)
}

internal suspend fun TemplateIncident.beginMaskTrial(
    device: IGameDevice, store: Store, vision: Vision, version: Long,
    onRollback: () -> Unit = {},
): RepairTrial? {
    if (!step.allowsMaskTrial()) return null
    try {
        val key = store.maskTrialKey(script,index,version)
        val prior = store.maskTrials(script).singleOrNull { it.index == index && it.key == key }
        val lease = if (prior != null) {
            if (prior.optimized || prior.mask == null || prior.revoked) return null
            store.reserveMaskTrial(script,index,key,prior) ?: return null
        } else null
        val fix = trustedRepair(device,store,vision,prior?.mask)
        if (fix == null) {
            if (lease != null) onRollback()
            return null
        }
        val pending = lease ?: store.reserveMaskTrial(script,index,key,null) ?: return null
        return RepairTrial(fix,pending,version)
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { return null }
}
