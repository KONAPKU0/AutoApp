package com.konpaku.autoapp.ai

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.*
import java.security.MessageDigest
import java.util.UUID

internal data class Anchor(val box:Region, val confidence:Float, val label:String="")

internal fun Diagnosis.mayRetarget():Boolean {
    val s = step ?: return false
    if (!s.enabled || !hasFrame || !timeout || popup || pending || loading || disconnected ||
        sensitive || changedPage || target !in setOf(Finding.MISSING, Finding.MOVED) ||
        result !in setOf(Finding.MISSING,Finding.UNKNOWN)) return false
    if (s.kind != Kind.WAIT_IMAGE && s.kind != Kind.WAIT_TEXT && !s.navigationTarget()) return false
    if (s.kind.isTap() && (!s.verifyResult || s.outcome == null && result == Finding.UNKNOWN)) return false
    return !Safety.blocked(s.name) && s.text.split('|').none { Safety.blocked(it) || Safety.approval(it) || isLoadingLabel(it) }
}

internal fun Diagnosis.chooseAnchor(game:Game, hits:List<Anchor>, graphic:Anchor?): Anchor? {
    if (!mayRetarget()) return null
    val s = requireNotNull(step)
    val alternatives = hits.filter { it.confidence >= .6f && matchesText(it.label,s.text) }
    val anchor = when {
        alternatives.isNotEmpty() -> alternatives.singleOrNull()?.takeIf { it.confidence >= .87f }
        s.kind in setOf(Kind.TAP_TEXT,Kind.WAIT_TEXT) -> null
        else -> graphic?.takeIf { it.confidence >= .90f && s.image.isNotBlank() }
    } ?: return null
    val b=anchor.box
    if (b.left<0 || b.top<0 || b.right>game.width || b.bottom>game.height ||
        b.right-b.left !in 10..game.width/2 || b.bottom-b.top !in 8..game.height/3) return null
    if (hits.any { line ->
        val r=line.box
        r.left < b.right+30 && r.right > b.left-30 && r.top < b.bottom+20 && r.bottom > b.top-20 &&
            (Safety.blocked(line.label) || Safety.approval(line.label) || isLoadingLabel(line.label))
    }) return null
    return anchor
}

internal data class Repair(val anchor:Anchor, val bytes:ByteArray, val fingerprint:ByteArray)

internal fun ByteArray.fingerprint():ByteArray = MessageDigest.getInstance("SHA-256").digest(this)

/** Caller has explicitly confirmed the selected crop. No updates to the execution in progress. */
internal fun Store.confirmRepair(script:Script,record:TaskRecord,info:Diagnosis,repair:Repair):Script = synchronized(this) {
    val index=record.step-1
    val s=script.steps[index]
    require(info.step == s && info.mayRetarget() && record.state == TaskState.FAILED &&
        record.reason.startsWith(s.name+" · 等待目标超时")) { "只允许修复尚未发出操作的步骤" }
    val name=Reports.image(this,script,record)
    require(name.isNotBlank() && name!="failure.jpg" &&
        scripts().singleOrNull { it.id==script.id } == script &&
        file(script,"script.json").lastModified()<=record.startedAt) { "脚本已修改，请重新诊断" }
    val frame=file(script,name).readBytes()
    require(repair.fingerprint.contentEquals(frame.fingerprint())) { "异常现场已改变，请重新检查" }
    val adjusted=s.retargeted(script.game,repair,"repair-"+UUID.randomUUID())
    val change=script.copy(steps=script.steps.toMutableList().apply { this[index]=adjusted })
    checkScript(change,1,null)
    if(adjusted.image.isNotBlank()) snapshot(script,adjusted.image,repair.bytes)
    if(adjusted.before.isNotBlank()) snapshot(script,adjusted.before,frame)
    save(change)
    change
}

/** Identical geometry for the offline replay and for the saved step. */
internal fun Step.retargeted(game: Game, repair: Repair, base: String): Step {
    val box = repair.anchor.box
    val viaText = repair.anchor.label.isNotEmpty()
    val click = kind.isTap()
    val oldBox = if (viaText) textAnchor ?: templateBox.takeIf { image.isEmpty() } else templateBox
    val offset = if (click && oldBox != null) copy(textAnchor = oldBox).recordedTextHit(box) else null
    return copy(
        templateBox = box.takeIf { offset != null }, textAnchor = null, imageGroup = null, manual = true,
        enhance = Enhancement(), x = if (click) offset?.x ?: (box.left+box.right)/2 else x,
        y = if (click) offset?.y ?: (box.top+box.bottom)/2 else y,
        region = box.padded(game),
        kind = if (!viaText) kind else if (click) Kind.TAP_TEXT else Kind.WAIT_TEXT,
        text = if (viaText) repair.anchor.label else text,
        image = if (viaText) "" else "$base.png",
        before = if (before.isNotBlank()) "$base.jpg" else "",
        threshold = if (viaText) threshold else maxOf(.92f,threshold),
        allowRetry = if (click) false else allowRetry
    )
}
