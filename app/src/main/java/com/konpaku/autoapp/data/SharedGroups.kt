package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.checkScript
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A group is a finite, local snapshot. Publishing changes only selected snapshots.
 * Playback never follows another script ID or reads a possibly changing source. */
@Serializable
data class SharedGroup(val sourceId: String, val revision: String)

internal fun Script.groupAddresses(): List<StepAddress> = buildList {
    fun collect(block: List<Step>, parent: StepAddress?, branch: Boolean) {
        block.forEachIndexed { index, step ->
            val address = StepAddress(index, parent, branch)
            if (step.sharedGroup != null) add(address)
            collect(step.yes, address, true)
            collect(step.no, address, false)
        }
    }
    collect(steps, null, true)
}

internal fun Script.usesGroup(id: String) =
    groupAddresses().any { it.step(this).sharedGroup?.sourceId == id }

internal fun Script.checkGroups(lookup: (String) -> Script?) {
    val owners = mutableMapOf<String, Script>()
    for (address in groupAddresses()) {
        val step = address.step(this)
        val link = requireNotNull(step.sharedGroup)
        require(!shared && id != link.sourceId &&
            generateSequence(address.parent) { it.parent }.none { it.step(this).sharedGroup != null }) {
            "公共步骤组不能相互引用，请先解除引用"
        }
        require(step.kind == Kind.LOOP && step.yes.isNotEmpty() && step.no.isEmpty() &&
            link.revision.matches(Regex("[0-9a-f]{64}"))) { "无效的公共步骤引用" }
        val source = owners.getOrPut(link.sourceId) {
            requireNotNull(lookup(link.sourceId)) { "找不到公共步骤组，请重新选择" }
        }
        require(source.shared && source.game.compatibleWith(game)) { "请引用同一游戏、同一画面规格的公共步骤组" }
    }
}

/** Imported groups must bind to the imported copy, never to an existing local ID. */
internal fun Script.rebindGroups(remap: (String) -> String?): Script {
    if (groupAddresses().isEmpty()) return this
    fun map(step: Step): Step = step.copy(
        sharedGroup = step.sharedGroup?.let { group -> remap(group.sourceId)?.let { group.copy(sourceId = it) } },
        yes = step.yes.map(::map), no = step.no.map(::map))
    return copy(steps = steps.map(::map))
}

private fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }

internal fun File.groupDigest(): String {
    val hash = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            hash.update(buffer, 0, count)
        }
    }
    return hash.digest().hex()
}

/** Restoring a revision and importing a group assign new asset names. Compare content instead. */
private fun Store.revisionOf(script: Script, steps: List<Step>): String {
    val hashes = mutableMapOf<String,String>()
    val normalized = steps.map { step ->
        step.mapAssets { name ->
            hashes.getOrPut(name) {
                val asset = file(script, name)
                require(asset.isFile && asset.extension in listOf("jpg","png")) { "缺少素材，请检查「${script.name}」" }
                asset.groupDigest() + "." + asset.extension
            }
        }
    }
    return MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(normalized).toByteArray()).hex()
}

private fun Store.snapshotSteps(target: Script, source: Script) =
    ScriptEdits(this).importSteps(target, source, file(source, "script.json").parentFile!!)

internal fun Store.publicationDigest(script: Script): String =
    file(script,"script.json").groupDigest() + revisionOf(script, script.steps)

internal fun Store.insertGroup(target: Script, source: Script, at: Int): Script = synchronized(this) {
    require(!target.shared && source.shared && source.id != target.id && source.game.compatibleWith(target.game)) {
        "请在同游戏、同规格的普通脚本中引用公共步骤组"
    }
    val saved = scripts().associateBy { it.id }
    require(saved[target.id] == target && saved[source.id] == source) { "脚本已更改，请重新选择" }
    require(at in 0..target.steps.size && source.groupAddresses().isEmpty())
    val helper = assist(target.game)
    require(helper.returnId != target.id && helper.popups.none { it.scriptId == target.id }) {
        "主页和弹窗辅助脚本不支持引用，请使用普通脚本"
    }
    checkScript(source, 1, null)
    val link = SharedGroup(source.id, revisionOf(source, source.steps))
    val block = Step(source.name, Kind.LOOP, manual = true, sharedGroup = link, yes = snapshotSteps(target, source))
    val revised = target.insertSteps(at, 0, listOf(block))
    checkScript(revised, 1, null)
    save(revised)
    revised
}

internal data class GroupUsage(val script: Script, val address: StepAddress, val localEdits: Boolean, val changed: Boolean) {
    val suggested get() = changed && !localEdits
}

internal data class Publication(
    val source: Script, val revision: String, val uses: List<GroupUsage>, val undo: List<String>,
)

internal fun Store.publication(source: Script): Publication {
    require(source.shared)
    val revision = runCatching { revisionOf(source, source.steps) }.getOrDefault("")
    val uses = scripts().flatMap { script ->
        script.groupAddresses().mapNotNull { address ->
            val block = address.step(script)
            val ref = block.sharedGroup?.takeIf { it.sourceId == source.id } ?: return@mapNotNull null
            val local = runCatching { revisionOf(script, block.yes) }.getOrNull()
            GroupUsage(script, address, local != ref.revision, revision.isNotBlank() && revision != ref.revision)
        }
    }
    return Publication(source, revision, uses, previousPublication(source).map { it.name })
}

internal fun Store.publish(plan: Publication, selected: Set<Int>, detach: Boolean = false): Int = synchronized(this) {
    val source = plan.source
    val current = scripts().associateBy { it.id }
    require(selected.isNotEmpty() && selected.all { it in plan.uses.indices })
    require(source.shared && current[source.id] == source && (detach || revisionOf(source, source.steps) == plan.revision)) {
        "来源已更改，请重新核对"
    }
    if (!detach) checkScript(source, 1, null)
    val groups = selected.map { plan.uses[it] }.groupBy { it.script.id }
    val changes = groups.map { (id, rows) ->
        val original = rows.first().script
        require(original == current[id] && original.game.compatibleWith(source.game)) { "「${original.name}」已更改，请重新选择" }
        val snapshots by lazy { snapshotSteps(original, source) }
        var revised = original
        for (use in rows) {
            val block = use.address.step(revised)
            val link = requireNotNull(block.sharedGroup)
            require(link.sourceId == source.id)
            val replacement = if (detach) block.copy(sharedGroup = null) else {
                require(use.suggested && revisionOf(original, block.yes) == link.revision) {
                    "「${original.name}」已在本地修改，请保留为独立副本或先撤销本地修改"
                }
                // Keep the parent position, activation, jump targets, local delay and repeat count.
                block.copy(yes = snapshots, sharedGroup = link.copy(revision = plan.revision))
            }
            revised = use.address.replace(revised, replacement)
        }
        if (revised.steps.any { it.enabled }) checkScript(revised, 1, null)
        original to revised
    }
    commitPublication(source, changes)
    changes.size
}

/** A preview never imports an image. Changes inside a nested group appear at its parent. */
internal fun Script.changesTo(old: Script): List<String> = buildList {
    if (name != old.name) add("名称 · $name → ${old.name}")
    if (recovery != old.recovery) add("恢复和运行设置有变动")
    if (shared != old.shared) add(if (old.shared) "设为公共步骤组" else "取消公共标记")
    for (i in 0 until maxOf(steps.size, old.steps.size)) {
        val now = steps.getOrNull(i)
        val target = old.steps.getOrNull(i)
        if (now == target) continue
        val change = when {
            now == null -> "恢复「${target?.name}」"
            target == null -> "移除「${now.name}」"
            now.name != target.name -> "${now.name} → ${target.name}"
            now.enabled != target.enabled -> if (target.enabled) "启用「${target.name}」" else "停用「${target.name}」"
            now.yes != target.yes || now.no != target.no -> "更新「${target.name}」内的子步骤"
            else -> "更新「${target.name}」的设置"
        }
        add("第 ${i+1} 步 · $change")
    }
}
