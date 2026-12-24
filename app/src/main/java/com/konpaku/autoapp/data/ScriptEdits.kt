package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.normalized
import com.konpaku.autoapp.recorder.manualResult
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class Revision(val time: Long, val name: String, val count: Int)

internal fun Step.mapAssets(rewrite: (String) -> String): Step {
    fun path(name: String) = if (name.isBlank()) "" else rewrite(name)
    fun Outcome.remap(): Outcome = copy(image = path(image),
        imageGroup = imageGroup?.copy(extra = imageGroup.extra.map(::path), negative = imageGroup.negative.map(::path)),
        variants = variants.map { it.copy(image = path(it.image)) },
        alternate = alternate?.let { it.copy(image = path(it.image)) }, more = more.map { it.remap() })
    return copy(
        image = path(image), otherwiseImage = path(otherwiseImage),
        imageGroup = imageGroup?.copy(extra = imageGroup.extra.map(::path), negative = imageGroup.negative.map(::path)),
        reviewHint = reviewHint?.copy(choices = reviewHint.choices.map { it.copy(image = path(it.image)) }),
        frames = frames.map(::path),
        alternate = alternate?.let { it.copy(image = path(it.image)) },
        variants = variants.map { it.copy(image = path(it.image)) },
        before = path(before), after = path(after), outcome = outcome?.remap(),
        yes = yes.map { it.mapAssets(rewrite) }, no = no.map { it.mapAssets(rewrite) }
    ).rebindCopiedAdvice(this)
}

/** Store writes via atomic replacement. Linking a snapshot keeps the old bytes without copying
 * every recording on each rename. If hard links are unavailable, fall back to private copies. */
internal class ScriptEdits(private val store: Store) {
    private val json = Json { ignoreUnknownKeys = true }
    private val pending = mutableSetOf<String>()
    private fun folder(script: Script) = store.file(script, "versions")
    private fun dirs(script: Script): List<File> = folder(script).listFiles().orEmpty()
        .filter { it.isDirectory && it.name.toLongOrNull() != null }.sortedByDescending { it.name.toLong() }

    private fun load(script: Script, dir: File): Script {
        val saved = json.decodeFromString<Script>(File(dir, "script.json").readText())
        check(saved.id == script.id && saved.version == script.version && saved.game.compatibleWith(script.game)) {
            "历史版本与当前游戏或画面不匹配"
        }
        return saved
    }

    fun revisions(script: Script): List<Revision> = dirs(script).mapNotNull { dir ->
        runCatching {
            val item = load(script, dir)
            Revision(dir.name.toLong(), item.name, item.steps.size)
        }.getOrNull()
    }

    fun beforeSave(previous: Script?, script: Script) {
        if (previous != null && previous != script && previous.id !in pending) archive(previous)
    }

    fun beforeOverwrite(previous: Script, name: String) {
        if (previous.id in pending) return
        if (previous.steps.any { it.references(name) }) {
            archive(previous)
            pending.add(previous.id)
        }
    }

    fun saved(script: Script) { pending.remove(script.id) }

    private fun Step.references(name: String): Boolean =
        image == name || otherwiseImage == name || before == name || after == name || name in frames || outcome?.image == name ||
            alternate?.image == name || outcome?.alternate?.image == name ||
            name in imageGroup?.assets.orEmpty() || name in outcome?.imageGroup?.assets.orEmpty() ||
            reviewHint?.choices.orEmpty().any { it.image == name } ||
            variants.any { it.image == name } || outcome?.variants.orEmpty().any { it.image == name } ||
            outcome?.more.orEmpty().any { part -> name == part.image || name == part.alternate?.image ||
            part.variants.any { it.image == name } || name in part.imageGroup?.assets.orEmpty() } ||
        yes.any { it.references(name) } || no.any { it.references(name) }

    private fun link(source: File, dest: File) {
        try {
            Files.createLink(dest.toPath(), source.toPath())
        } catch (_: Exception) {
            source.copyTo(dest)
        }
    }

    private fun archive(script: Script) {
        val dirs = dirs(script)
        val stamp = maxOf(System.currentTimeMillis(), (dirs.firstOrNull()?.name?.toLong() ?: 0L) + 1)
        val root = folder(script)
        val stage = File(root, ".new-" + UUID.randomUUID())
        check(stage.mkdirs()) { "无法保存脚本历史" }
        try {
            val names = mutableSetOf<String>()
            script.steps.forEach { step ->
                step.mapAssets { name ->
                    val source = store.file(script, name)
                    if (source.isFile && names.add(name)) link(source, File(stage, name))
                    name
                }
            }
            File(stage, "script.json").writeText(json.encodeToString(script))
            val target = File(root, stamp.toString()).toPath()
            // On Windows a scanner can hold a newly written snapshot open for a moment.
            var attempts = 0
            while (true) {
                try {
                    Files.move(stage.toPath(), target, StandardCopyOption.ATOMIC_MOVE)
                    break
                } catch (busy: java.nio.file.AccessDeniedException) {
                    if (File.separatorChar != '\\' || ++attempts > 4) throw busy
                    Thread.sleep(20L * attempts)
                }
            }
            dirs.drop(11).forEach { it.deleteRecursively() }
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    internal fun importSteps(target: Script, source: Script, folder: File): List<Step> {
        val renamed = mutableMapOf<String, String>()
        return source.steps.map { step ->
            step.mapAssets { name ->
                renamed.getOrPut(name) {
                    val current = store.file(target, name) // validates name before resolving below
                    val input = File(folder, name)
                    require(input.isFile && input.extension in listOf("jpg", "png")) { "素材缺失，请检查原录制" }
                    if (current.isFile && Files.isSameFile(input.toPath(), current.toPath())) name
                    else {
                        val prefix = if (manualResult(name)) "frame-" else "edit-"
                        val alias = prefix + UUID.randomUUID() + "." + input.extension
                        link(input, store.file(target, alias))
                        alias
                    }
                }
            }
        }
    }

    /** Copy a selected revision without overwriting any of the current version's assets. */
    fun restore(script: Script, revision: Revision): Script {
        val dir = File(folder(script), revision.time.toString())
        val old = load(script, dir)
        return old.copy(steps = importSteps(script, old, dir))
    }

    fun preview(script: Script, revision: Revision): Script =
        load(script, File(folder(script), revision.time.toString()))

    /** Merge a new capture without changing its source or the destination's recording.json. */
    fun splice(script: Script, index: Int, replaceCount: Int, recording: Script): Script {
        require(script.game.compatibleWith(recording.game)) { "请选择相同游戏和画面规格" }
        require(index in 0..script.steps.size && replaceCount in 0..(script.steps.size - index))
        require(recording.steps.isNotEmpty()) { "未录制新步骤" }
        val source = requireNotNull(store.file(recording, "script.json").parentFile)
        val inserted = importSteps(script, recording, source)
        return script.insertSteps(index, replaceCount, inserted)
    }
}

/** Keep the action and its optional pop-up handling together. No blind else branch. */
internal fun Script.guardRange(index: Int, count: Int, yesLabel: String, noLabel: String, alternateCount: Int = 0): Script {
    require(index in steps.indices)
    require(validPair(yesLabel, noLabel)) { "请输入两组不同的页面标志" }
    return guardRange(index, count, Step(name = "判断「${yesLabel.trim()}」", kind = Kind.IF,
        text = yesLabel.trim(), otherwiseText = noLabel.trim(), timeoutMs = steps[index].timeoutMs), alternateCount)
}

internal fun Script.guardRange(index: Int, count: Int, rule: Step, alternateCount: Int): Script {
    require(index in steps.indices && count in 1..(steps.size - index))
    require(alternateCount in 0..(steps.size - index - count))
    require(rule.kind == Kind.IF && rule.completionGuard == null && rule.pageRoutes.isEmpty())
    val selected = steps.subList(index, index + count)
    require(selected.any { it.enabled }) { "请先启用要执行的操作" }
    fun branch(from: Int, length: Int) =
        steps.protectTimeoutTargets(steps.subList(from, from + length), (from until from + length).toList())
    val gate = rule.copy(yes = branch(index, count), no = branch(index + count, alternateCount))
    val updated = insertSteps(index, count + alternateCount, listOf(gate))
    // The editor showed the final sibling list. This new gate's own timeout targets
    // are relative to that list, not to a single pasted step.
    return updated.copy(steps = updated.steps.toMutableList().apply { set(index, gate) })
}

internal fun validPair(first: String, second: String): Boolean {
    val labels = (first.split('|') + second.split('|')).map(::normalized)
    return labels.none(String::isEmpty) && labels.distinct().size == labels.size
}

internal fun Script.move(from: Int, to: Int): Script {
    require(from in steps.indices && to in steps.indices)
    if (from == to) return this
    val order = steps.indices.toMutableList().apply { add(to, removeAt(from)) }
    return copy(steps = reordered(order))
}
