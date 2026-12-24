package com.konpaku.autoapp.data

import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.engine.*
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Local editor hints. Never serialized into a script, sent to AI, or read by Player. */
@Serializable
internal data class Correction(
    val game: String, val source: Kind, val label: String, val x: Int, val y: Int, val imageHash: String,
    val summary: String, val word: String = "", val mask: String = "",
    val delay: Long? = null, val wait: Long? = null,
)

@Serializable
private data class LocalEdits(val version: Int = 1, val entries: List<Correction>)

internal const val REMEMBER_EDITS = "rememberStepEdits"
private val Script.scopeKey get() = with(game) { "$pkg/$width/$height/$dpi" }
private val format = Json { encodeDefaults=true; ignoreUnknownKeys=true }
private val Store.correctionsFile get() = File(root,"corrections-v1.json")
private val supported = setOf(Kind.TAP_TEXT,Kind.TAP_IMAGE,Kind.WAIT_IMAGE,Kind.WAIT_TEXT,Kind.IF)

private fun Step.safeForMemory(): Boolean {
    if (!enabled || sharedGroup!=null || pageRoutes.isNotEmpty() || lostJump) return false
    val words = listOf(name,text,otherwiseText,outcome?.text.orEmpty(),imageGroup?.anchor?.text.orEmpty())
        .flatMap { it.split('|') }.filter { it.isNotBlank() }
    return !Suggestions.privateScreen(words) && words.none {
        it.length>80 || '@' in it || Regex("[0-9]{7,}").containsMatchIn(it) ||
            Safety.blocked(it) || Safety.approval(it) || consequential.containsMatchIn(normalized(it))
    }
}

private fun Store.fingerprint(script:Script,step:Step):String {
    if (step.image.isEmpty()) return ""
    val image = file(script,step.image)
    if (!image.isFile || image.length() !in 1L..4_194_304L) return ""
    return MessageDigest.getInstance("SHA-256").digest(image.readBytes()).joinToString("") { "%02x".format(it) }
}

private fun Step.location():Pair<Int,Int>? {
    if (kind.isTap()) return x to y
    val box = templateBox ?: region ?: return null
    return (box.left+box.right)/2 to (box.top+box.bottom)/2
}

private fun Step.modeLabel() = when(kind) {
    Kind.TAP_TEXT, Kind.WAIT_TEXT -> if (image.isBlank()) "文字" else "文字优先"
    Kind.TAP_IMAGE, Kind.WAIT_IMAGE -> "图片"
    Kind.IF -> "条件"
    else -> "原触点"
}

private fun Store.readEdits():List<Correction> = runCatching {
    val file = correctionsFile
    if (!file.isFile || file.length() !in 1L..512_000L) return emptyList()
    format.decodeFromString<LocalEdits>(file.readText()).takeIf { it.version==1 }?.entries.orEmpty().take(96)
}.getOrDefault(emptyList())

internal fun Store.forgetEdits() = synchronized(this) {
    check(!correctionsFile.exists() || correctionsFile.delete()) { "清除失败" }
}

/** Called after the script itself was committed. Only an explicit single-step editor save teaches. */
internal fun Store.learnEdit(script:Script, old:Step, new:Step): Unit = synchronized(this) {
    if (script.shared || !new.manual || old.kind !in supported || !old.safeForMemory() || !new.safeForMemory())
        return@synchronized
    val (x,y) = old.location() ?: if (old.kind==Kind.IF && old.text.isNotBlank()) 0 to 0 else return@synchronized
    val hash = fingerprint(script,old)
    if (old.image.isNotBlank() && hash.isEmpty() || old.text.isBlank() && hash.isEmpty()) return@synchronized
    val changes = buildList {
        if (old.modeLabel()!=new.modeLabel()) add(old.modeLabel()+" → "+new.modeLabel())
        if (old.text!=new.text) add(if (new.text.isBlank()) "移除文字" else "文字改为「"+new.text.take(40)+"」")
        if (old.fuzzy!=new.fuzzy) add(if (new.fuzzy) "模糊匹配" else "精确匹配")
        if (old.threshold!=new.threshold) add("调整匹配阈值")
        if (old.image!=new.image && old.image.isNotBlank() && new.image.isNotBlank()) add("更换模板")
        if (old.templateBox!=new.templateBox || old.region!=new.region || old.x!=new.x || old.y!=new.y)
            add("调整定位范围")
        if (old.enhance.mask!=new.enhance.mask) add(if (new.enhance.mask.isEmpty()) "移除蒙版" else "调整蒙版")
        else if (old.enhance!=new.enhance) add("调整图像处理")
        if (old.imageGroup!=new.imageGroup) add("调整模板组")
        if (old.outcome!=new.outcome || old.verifyResult!=new.verifyResult) add("调整完成检查")
        if (old.otherwiseText!=new.otherwiseText || old.otherwiseImage!=new.otherwiseImage) add("调整备用条件")
        if (old.delayMs!=new.delayMs) add("延时 "+new.delayMs+" ms")
        if (old.timeoutMs!=new.timeoutMs) add("等待 "+new.timeoutMs+" ms")
        if (old.onTimeout!=new.onTimeout || old.skipCount!=new.skipCount || old.jumpBy!=new.jumpBy)
            add("超时 · "+new.onTimeout.title)
    }
    if (changes.isEmpty()) return@synchronized
    val word = new.text.takeIf {
        old.kind==Kind.TAP_TEXT && new.kind==old.kind && old.image==new.image && '|' !in old.text &&
            it!=old.text && normalized(it).length>=2 && '|' !in it && new.fuzzy && matchesButton(old.text,it,true)
    }.orEmpty()
    val mask = new.enhance.mask.takeIf {
        old.kind==Kind.TAP_IMAGE && old.kind==new.kind && old.templateBox==new.templateBox &&
            old.image==new.image && old.enhance.mask!=it && !new.enhance.weighted &&
            old.imageGroup==null && new.imageGroup==null && hash.isNotEmpty()
    }.orEmpty()
    val entry = Correction(script.scopeKey,old.kind,normalized(old.text),x,y,hash,
        changes.joinToString(" · "),word,mask,
        new.delayMs.takeIf { it>old.delayMs && it<=60_000L },
        new.timeoutMs.takeIf { it>old.timeoutMs && it<=120_000L && old.onTimeout==TimeoutAction.INHERIT &&
            new.onTimeout==TimeoutAction.INHERIT })
    val rows = (listOf(entry)+readEdits()).distinct().take(96)
    writeCorrections(format.encodeToString(LocalEdits(entries=rows)).toByteArray())
}

internal fun Store.editsFor(script:Script, step:Step):List<Correction> {
    if (script.shared || step.kind !in supported || !step.safeForMemory()) return emptyList()
    val (x,y) = step.location() ?: if (step.kind==Kind.IF && step.text.isNotBlank()) 0 to 0 else return emptyList()
    val entries = synchronized(this) { readEdits() }
    if (entries.isEmpty()) return emptyList()
    val hash = fingerprint(script,step)
    if (step.image.isNotBlank() && hash.isEmpty()) return emptyList()
    return entries.filter { row ->
        row.game==script.scopeKey && row.source==step.kind && row.imageHash==hash &&
            abs(row.x-x)<=18 && abs(row.y-y)<=18 &&
            (row.label==normalized(step.text) ||
                row.word.isNotEmpty() && matchesButton(step.text,row.word,true))
    }.take(3)
}

/** A deliberately narrow editor-only patch. No timeout policies, outcomes, coordinates or retries. */
internal fun Correction.propose(step:Step):Step {
    if (step.kind!=source || !step.safeForMemory() || source==Kind.IF || step.onTimeout!=TimeoutAction.INHERIT)
        return step
    var result = step
    if (source==Kind.TAP_TEXT && '|' !in step.text && word!=step.text && normalized(word).length>=2 &&
        '|' !in word && matchesButton(step.text,word,true))
        result = result.copy(text=word,fuzzy=true)
    if (source==Kind.TAP_IMAGE && imageHash.isNotEmpty() && mask.isNotEmpty() &&
        step.imageGroup==null && !step.enhance.imageActive && !step.enhance.autoMaskDisabled)
        runCatching { step.enhance.copy(mask=mask) }.getOrNull()?.let { result=result.copy(enhance=it) }
    delay?.takeIf { it>step.delayMs && it<=60_000L }?.let { result=result.copy(delayMs=it) }
    wait?.takeIf { it>step.timeoutMs && it<=120_000L }?.let { result=result.copy(timeoutMs=it) }
    return if (result.safeForMemory()) result else step
}
