package com.konpaku.autoapp.data

import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.engine.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs

@Serializable
data class TargetLink(val key:String, val snapshot:String)

internal data class TargetUse(val script:Script, val at:StepAddress, val reason:String,
    val stamp:String, val proposal:Step?, val note:String, val passed:Boolean=false,val manualOnly:Boolean=false)
internal data class TargetPlan(val owner:Script, val at:StepAddress, val stamp:String,
    val aliases:Map<String,String>, val uses:List<TargetUse>)

private fun digest(text:String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }

private fun Step.eligibleButton():Boolean {
    if (kind !in setOf(Kind.TAP_IMAGE,Kind.TAP_TEXT) || before.isBlank() || modeChange() ||
        otherwiseImage.isNotBlank() || otherwiseText.isNotBlank() || reviewHint!=null ||
        lostJump || sharedGroup!=null || !enabled || !verifyResult || '|' in text) return false
    if (kind==Kind.TAP_IMAGE && (templateBox==null || image.isBlank())) return false
    val labels=listOf(name,text,imageGroup?.anchor?.text.orEmpty())
    return !Suggestions.privateScreen(labels) && labels.none { Safety.blocked(it) || Safety.approval(it) ||
        consequential.containsMatchIn(normalized(it)) || isLoadingLabel(it) }
}

internal fun Script.libraryButtons() = stepIndex().filter { row ->
    !row.disabled && row.at.step(this).eligibleButton() &&
        generateSequence(row.at.parent) { it.parent }.none {
            val parent=it.step(this)
            parent.sharedGroup!=null || parent.pageRoutes.isNotEmpty() || parent.demonstratedWidth!=0
        }
}

// A key belongs to one original capture. Reordering a list cannot retarget its references.
private fun Script.buttonKey(button:Step)=digest(id+"\n"+button.before)
private fun Step.detector()=Step("",kind,x=x,y=y,text=text,image=image,region=region,
    threshold=threshold,fuzzy=fuzzy,templateBox=templateBox,textAnchor=textAnchor,
    enhance=enhance,imageGroup=imageGroup,layoutVersion=layoutVersion)

private fun Store.ruleDigest(script:Script, button:Step)=digest(Json.encodeToString(
    button.detector().mapAssets { file(script,it).groupDigest() }))

internal fun Store.isAuxiliary(script:Script):Boolean {
    val helper=assist(script.game)
    return script.shared || helper.returnId==script.id || helper.popups.any { it.scriptId==script.id }
}

internal fun Step.withButton(button:Step):Step = copy(
    kind=button.kind,text=button.text,image=button.image,region=button.region,threshold=button.threshold,
    fuzzy=button.fuzzy,templateBox=button.templateBox,textAnchor=button.textAnchor,enhance=button.enhance,
    imageGroup=button.imageGroup, manual=true,aiNote=null,layoutVersion=button.layoutVersion,
    allowRetry=allowRetry && (!button.navigationTarget() || navigationTarget()))

private data class Signature(val text:String,val image:String)
private fun Step.signature(asset:(String)->File):Signature {
    val word=if(kind==Kind.TAP_TEXT) normalized(text).takeIf { it.length>=2 }.orEmpty() else ""
    val hash=if(image.isBlank()) "" else runCatching { asset(image).groupDigest() }.getOrDefault("")
    return Signature(word,hash)
}

private fun Store.identities(script:Script,button:Step):Set<Signature> = buildSet {
    add(button.signature { file(script,it) })
    for (revision in revisions(script)) {
        val previous=runCatching { revisionScript(script,revision) }.getOrNull() ?: continue
        val prior=previous.libraryButtons().singleOrNull { it.at.step(previous).before==button.before }
            ?.at?.step(previous) ?: continue
        add(prior.signature {
            val validated=file(script,it).name
            File(file(script,"versions"),"${revision.time}/$validated")
        })
    }
}

internal fun Store.findTargets(owner:Script,at:StepAddress,nearIcon:(Script,Step)->Boolean={_,_->false}):TargetPlan {
    val button=at.step(owner)
    val catalog=owner.libraryButtons()
    require(button.targetLink==null && !isAuxiliary(owner) && catalog.singleOrNull {
        it.at.step(owner).before==button.before }?.at==at) { "来源必须是唯一的普通按钮录制，请检查重复步骤" }
    val library=scripts()
    check(library.any { it==owner }) { "脚本已修改，请重新打开" }
    val stamp=publicationDigest(owner)
    val key=owner.buttonKey(button)
    val known=identities(owner,button)
    val renames=mutableMapOf<String,String>()
    val template=button.detector().mapAssets { path ->
        renames.getOrPut(path) { "target-${UUID.randomUUID()}."+file(owner,path).extension }
    }
    val uses=mutableListOf<TargetUse>()
    for (target in library) {
        if (target.id==owner.id || !target.game.compatibleWith(owner.game) || isAuxiliary(target)) continue
        val version by lazy { runCatching { publicationDigest(target) }.getOrDefault("") }
        for (entry in target.libraryButtons()) {
            val old=entry.at.step(target)
            if (old.targetLink!=null && old.targetLink.key!=key) continue
            val signature=old.signature { file(target,it) }
            var manualOnly=false
            val proof=when {
                old.targetLink!=null -> "已关联"
                abs(old.x-button.x)>32 || abs(old.y-button.y)>32 -> continue
                signature.image!="" && known.any { it.image==signature.image } -> "同图同位置"
                signature.text!="" && known.any { it.text==signature.text } -> "同文同位置"
                old.kind==Kind.TAP_IMAGE && button.kind==Kind.TAP_IMAGE &&
                    abs(old.x-button.x)<=12 && abs(old.y-button.y)<=12 && nearIcon(target,old) -> {
                    manualOnly=true
                    "相似图标 · 请人工核对"
                }
                else -> continue
            }
            val draft=old.withButton(template)
            val box=draft.templateBox
            val reason=when {
                version.isEmpty() -> "缺少素材"
                old.targetLink!=null && (abs(old.x-button.x)>32 || abs(old.y-button.y)>32) -> "原触点距来源过远"
                old.targetLink!=null && old.targetLink.snapshot!=ruleDigest(target,old) -> "本地已单独修改，请先解除关联"
                old.imageGroup!=null && old.targetLink==null -> "本地有独立模板组，保留原设置"
                box!=null && (old.x !in box.left until box.right || old.y !in box.top until box.bottom) -> "原触点在新模板外"
                draft.modeChange() -> "可能与已有状态标志冲突"
                else -> ""
            }
            val proposed=if (reason.isNotEmpty()) null else draft.copy(targetLink=TargetLink(key,
                ruleDigest(owner,old.withButton(button))))
            val changed=old.targetLink==null || proposed?.targetLink!=old.targetLink
            uses+=TargetUse(target,entry.at,proof,version,proposed.takeIf { changed },
                if (!changed) "已是当前版本" else reason,manualOnly=manualOnly)
        }
    }
    return TargetPlan(owner,at,stamp,renames,uses)
}

internal fun Store.applyTargets(plan:TargetPlan,selected:Set<Int>):Int = synchronized(this) {
    val current=scripts().associateBy { it.id }
    val source=plan.owner
    check(current[source.id]==source && !isAuxiliary(source) && publicationDigest(source)==plan.stamp) {
        "来源或素材已改变，请重新验证"
    }
    require(selected.isNotEmpty() && selected.all { it in plan.uses.indices })
    val changes=selected.map { plan.uses[it] }.groupBy { it.script.id }.values.map { rows ->
        val old=rows.first().script
        require(current[old.id]==old && old.game.compatibleWith(source.game) && !isAuxiliary(old) &&
            publicationDigest(old)==rows.first().stamp) { "「${old.name}」已发生变化，请重新验证" }
        var updated=old
        for (row in rows) {
            require(row.passed && row.proposal!=null && row.script==old) { "仅可更新回测通过的步骤" }
            updated=row.at.replace(updated,row.proposal)
        }
        checkScript(updated,1,null)
        old to updated
    }
    for ((old,_) in changes) for ((path,alias) in plan.aliases) {
        check(!file(old,alias).exists())
        snapshot(old,alias,file(source,path).readBytes())
    }
    commitPublication(source,changes,targets=true)
    changes.size
}
