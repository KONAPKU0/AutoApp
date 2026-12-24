package com.konpaku.autoapp.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Only these two current files can change. Every other destination must be new. */
private val mutableFiles = listOf("games.json","ledger/tasks.json")
private const val TRANSACTION = ".library-restore"
private val safeAddition = Regex("(?:scripts/[a-zA-Z0-9_-]{1,120}/(?:script[.]json|recording[.]json|assist[.]json|[a-zA-Z0-9_-]{1,150}[.](?:png|jpg))|flows/[a-zA-Z0-9_-]{1,120}/flow[.]json)")

/** Called before loading games or the ledger. The marker is local, never part of a ZIP. */
internal fun recoverLibraryImport(root: File) {
    recoverPublication(root)
    undoIfPending(root)
    root.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("incoming-[0-9a-zA-Z_-]+")) }
        .forEach { it.deleteRecursively() }
}

private fun undoIfPending(root: File) {
    val work = File(root,TRANSACTION)
    val marker = File(work,"pending")
    if (marker.exists()) {
        marker.readLines().forEach { path ->
            check(safeAddition.matches(path))
            val new = File(root,path)
            if (new.isFile) check(new.delete())
            new.parentFile?.delete() // Only empty directories.
        }
        mutableFiles.forEach { path ->
            val old = File(work,"before/$path")
            val dest = File(root,path)
            if (old.isFile) {
                dest.parentFile!!.mkdirs()
                val temp = old.copyTo(File(work,"reset.tmp"), overwrite=true)
                Files.move(temp.toPath(), dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } else if (dest.exists()) check(dest.delete())
        }
        check(marker.delete())
    }
    if (work.exists()) check(work.deleteRecursively()) { "未能清理上次导入" }
}

private fun allocate(root: File, kind: String, ids: List<String>, avoid: Set<String> = emptySet()): Map<String,String> {
    val reserved = root.resolve(kind).list().orEmpty().toMutableSet() + avoid
    val all = (reserved + ids).toMutableSet()
    return ids.associateWith { id ->
        if (id !in reserved) id else generateSequence { UUID.randomUUID().toString() }.first { all.add(it) }
    }
}

/** Stage and validate complete objects, then publish additions and commit the ledger last. */
internal fun importLibrary(store: Store, ledger: DailyLedger, incoming: IncomingLibrary, restoreSelection: Boolean) =
    synchronized(store) { synchronized(ledger) {
        val root = store.root
        val txn = File(root,TRANSACTION)
        require(!File(txn,"pending").exists()) { "请重启 AutoApp 完成上次恢复" }
        undoIfPending(root)
        val pending = File(txn,"pending")
        val stage = File(txn,"new")
        val staging = Store(stage)
        val index = incoming.index
        val oldGames = store.games()
        val state = ledger.snapshot.value
        val currentOrder = state.ordered(store.flows()).map { it.id }
        val scripts = allocate(root,"scripts",index.scripts.map { it.id })
        // Old completion records can outlive a deleted flow. Never bind them to an imported flow.
        val flows = allocate(root,"flows",index.flows.map { it.id },
            state.records.map { it.planId }.toSet() + state.selected + state.order)
        val skipProfiles = index.profiles.map { profileAssets(it.game).id }
            .filter { File(root,"scripts/$it/assist.json").isFile }.toSet()
        fun ref(id: String) = if (id.isBlank()) "" else scripts.getValue(id)
        fun copyName(name: String, duplicate: Boolean) = if (duplicate) "$name（导入）" else name
        try {
            val targets = ImportedTargetLinks(index.scripts,::ref)
            val rebound = index.scripts.sortedByDescending { it.shared }.map {
                val id = ref(it.id)
                targets.rebind(it).rebindGroups(::ref).copy(id = id, name = copyName(it.name,id != it.id)).also(staging::save)
            }
            index.recordings.forEach { staging.saveRaw(targets.rebind(it).rebindGroups(::ref).copy(id = ref(it.id))) }
            index.flows.forEach { plan ->
                val id = flows.getValue(plan.id)
                staging.persistFlow(plan.copy(id=id, name=copyName(plan.name,id!=plan.id), launchId=ref(plan.launchId),
                    parts=plan.parts.map { it.copy(scriptId=ref(it.scriptId)) }),rebound)
            }
            index.profiles.forEach { (game,config) ->
                if (profileAssets(game).id !in skipProfiles) {
                    staging.saveAssist(game,config.copy(returnId=ref(config.returnId),
                        popups=config.popups.map { it.copy(scriptId=ref(it.scriptId),
                            learnedFrom=scripts[it.learnedFrom] ?: it.learnedFrom) }))
                }
            }
            incoming.media.forEach { (key, source) ->
                val original = key.substringAfter('/').substringBefore('/')
                if (original !in skipProfiles) {
                    val id = scripts[original] ?: original
                    val file = File(stage,"scripts/$id/" + key.substringAfterLast('/'))
                    require(source.isFile && file.parentFile!!.isDirectory) { "预览已过期，请重新选择备份" }
                    Files.move(source.toPath(),file.toPath())
                }
            }
            val additions = stage.walkTopDown().filter { it.isFile }.map {
                it.relativeTo(stage).invariantSeparatorsPath
            }.toList()
            require(additions.all { safeAddition.matches(it) && !File(root,it).exists() }) { "目标素材重名，未导入" }
            mutableFiles.forEach { path ->
                val old = File(root,path)
                if (old.isFile) old.copyTo(File(txn,"before/$path"))
            }
            txn.mkdirs()
            val temp = File(txn,"to-commit")
            FileOutputStream(temp).use { stream ->
                stream.write(additions.joinToString("\n").toByteArray())
                stream.fd.sync()
            }
            Files.move(temp.toPath(),pending.toPath(),StandardCopyOption.ATOMIC_MOVE)
            additions.forEach { path ->
                val dest = File(root,path)
                dest.parentFile!!.mkdirs()
                Files.move(File(stage,path).toPath(),dest.toPath())
            }
            store.saveGames(oldGames + index.games)
            val selection = if (restoreSelection) index.selected.map { flows.getValue(it) }.toSet() else emptySet()
            ledger.appendPreferences(currentOrder + index.flows.map { flows.getValue(it.id) },
                selection,index.settings) { check(pending.delete()) { "无法完成导入" } }
        } finally {
            undoIfPending(root)
        }
    } }
