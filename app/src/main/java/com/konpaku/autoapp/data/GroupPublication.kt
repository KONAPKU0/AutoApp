package com.konpaku.autoapp.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val LAST = "last-publication.json"
private const val TARGETS = "last-targets.json"
private const val JOURNAL = ".group-update"
private val entry = Regex("[a-zA-Z0-9_-]{1,120}")

@Serializable
internal data class PublishedTarget(val id: String, val name: String, val before: Long, val after: String)

internal fun Store.previousPublication(source: Script, targets: Boolean = false): List<PublishedTarget> {
    val record = file(source, if (targets) TARGETS else LAST)
    return if (record.isFile) Json.decodeFromString<List<PublishedTarget>>(record.readText()) else emptyList()
}

/** A publish creates new aliases, never overwrites an old asset. Reverting the manifests
 * restores the entire operation after an I/O error or process death. */
internal fun recoverPublication(root: File) {
    val work = File(root, JOURNAL)
    val marker = File(work, "pending")
    if (marker.exists()) {
        val ids = marker.readLines()
        val history = if (File(work, "targets").exists()) TARGETS else LAST
        check(ids.isNotEmpty() && ids.all { entry.matches(it) })
        fun restore(id: String, name: String) {
            val backup = File(work, "before/$id/$name")
            val dest = File(root, "scripts/$id/$name")
            if (backup.isFile) {
                val temp = backup.copyTo(File(work, "retry"), overwrite = true)
                Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } else check(name == history && (!dest.exists() || dest.delete()))
        }
        ids.drop(1).forEach { restore(it, "script.json") }
        restore(ids.first(), history)
        check(marker.delete())
    }
    if (work.exists()) work.deleteRecursively()
}

internal fun Store.commitPublication(source: Script, changes: List<Pair<Script,Script>>, undo: Boolean = false,
                                     targets:Boolean = false) {
    val work = File(root, JOURNAL)
    val marker = File(work, "pending")
    val history = if (targets) TARGETS else LAST
    val record = file(source, history)
    require(changes.isNotEmpty() && !work.exists()) { "请重启 AutoApp 完成上一次批量更新" }
    val ids = listOf(source.id) + changes.map { it.first.id }
    require(ids.distinct().size == ids.size && ids.all { entry.matches(it) })
    try {
        if (record.isFile) record.copyTo(File(work, "before/${source.id}/$history"))
        for ((before, after) in changes) {
            require(before.id == after.id && before != after)
            file(before,"script.json").copyTo(File(work,"before/${before.id}/script.json"))
        }
        val manifest = File(work, "indices")
        if (targets) File(work, "targets").writeText("1")
        manifest.writeText(ids.joinToString("\n"))
        Files.move(manifest.toPath(), marker.toPath(), StandardCopyOption.ATOMIC_MOVE)
        val batch = changes.map { (before, after) ->
            save(after)
            val previous = revisions(after).first()
            check(revisionScript(after, previous) == before) { "历史已更改，已取消更新" }
            PublishedTarget(after.id, after.name, previous.time, publicationDigest(after))
        }
        if (undo) check(record.delete())
        else {
            val staged = File(work, "new")
            staged.writeText(Json.encodeToString(batch))
            Files.move(staged.toPath(), record.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        check(marker.delete())
    } finally { recoverPublication(root) }
}

internal fun Store.undoPublication(source: Script, expectedTargets:List<PublishedTarget>? = null): Int = synchronized(this) {
    val saved = scripts().associateBy { it.id }
    val profile=source==profileAssets(source.game) && expectedTargets!=null && source.id !in saved
    require(profile || (source.shared || expectedTargets!=null) && saved[source.id] == source)
    val batch = previousPublication(source,targets=expectedTargets!=null)
    require(expectedTargets==null || batch==expectedTargets) { "上次批量操作已改变，请重新核对" }
    require(batch.isNotEmpty()) { "没有可撤销的批量更新" }
    val changes = batch.map { item ->
        val current = saved[item.id]
        require(current != null && source.game.compatibleWith(current.game) &&
            publicationDigest(current) == item.after) {
            "「${item.name}」已修改或删除，请从各脚本历史单独恢复"
        }
        val revision = requireNotNull(revisions(current).firstOrNull { it.time == item.before }) {
            "找不到「${item.name}」的原版本，未撤销本次更新"
        }
        current to restore(current, revision)
    }
    commitPublication(source, changes, undo = true, targets=expectedTargets!=null)
    changes.size
}
