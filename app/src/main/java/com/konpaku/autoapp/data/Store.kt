package com.konpaku.autoapp.data

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** App-private store. Call on an IO dispatcher for non-trivial scripts or images. */
class Store(internal val root: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "library-v2")) {
        replayEvidence.enabled = context.getSharedPreferences("display", Context.MODE_PRIVATE)
            .getBoolean(REPLAY_EVIDENCE, false)
    }
    internal val replayEvidence = ReplayEvidence(root)

    private val scripts = File(root, "scripts")
    private val plans = File(root, "flows")
    internal val reviewSamples = ReviewSamples(store = this)
    internal fun saveWitness(script: Script, name: String, bytes: ByteArray) {
        require(name.matches(Regex("[a-f0-9-]{36}[.]bin")))
        write(File(iconDirectory(script), "witnesses/$name"), bytes)
    }
    internal fun stabilityFile(script: Script) = File(dir(script.id), "stability.json")
    internal fun saveStability(script: Script, bytes: ByteArray) = write(stabilityFile(script), bytes)
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun dir(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,120}"))) { "无效脚本 ID" }
        return File(scripts, id)
    }

    internal fun iconDirectory(script: Script) = File(dir(script.id), "icon-cache")

    internal fun trialLog(script: Script) = File(iconDirectory(script), "mask-trials.json")
    internal fun saveTrialLog(script: Script, bytes: ByteArray) = write(trialLog(script), bytes)

    internal fun writeIcon(script: Script, name: String, bytes: ByteArray) {
        require(name.matches(Regex("[a-f0-9]{32}(-[0-2]\\.jpg|\\.json)")))
        write(File(iconDirectory(script), name), bytes)
    }

    fun file(script: Script, name: String): File {
        require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name) {
            "无效素材名"
        }
        val folder = dir(script.id)
        folder.mkdirs()
        return File(folder, name)
    }

    internal fun writeCorrections(bytes: ByteArray) = write(File(root,"corrections-v1.json"),bytes)
    internal fun writeNavigation(script: Script, bytes: ByteArray) =
        write(File(file(script,"navigation-local"),"approval.json"),bytes)

    private fun write(destination: File, bytes: ByteArray) {
        val parent = destination.parentFile!!
        parent.mkdirs()
        val tmp = File.createTempFile("new", ".tmp", parent)
        try {
            tmp.writeBytes(bytes)
            // Windows can briefly hold the old test file open after a read. Never fall
            // back to a non-atomic write, and propagate real access failures.
            var retries = 0
            while (true) {
                try {
                    Files.move(tmp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    break
                } catch (e: java.nio.file.AccessDeniedException) {
                    if (File.separatorChar != '\\' || retries == 4) throw e
                    Thread.sleep(15L shl retries++)
                }
            }
        } finally {
            tmp.delete()
        }
    }

    private inline fun <reified T> encode(file: File, obj: T) = write(file, json.encodeToString(obj).toByteArray())

    fun games(): List<Game> = File(root, "games.json").let {
        if (it.exists()) json.decodeFromString<List<Game>>(it.readText()) else emptyList()
    }

    fun saveGames(games: List<Game>) = encode(File(root, "games.json"), games.distinctBy { it.pkg })

    private fun readScript(source: File): Script? {
        if (!source.isFile) return null
        return runCatching {
            val manifest=source.readText()
            json.decodeFromString<Script>(manifest).also { script ->
                if (source.name=="script.json") replayEvidence.attach(script,File(source.parentFile,"replay-index.txt"),manifest)
            }
        }.getOrNull()
            ?.takeIf { it.id == source.parentFile?.name && it.version == 2 }
    }

    fun scripts(): List<Script> = scripts.listFiles().orEmpty().map { File(it, "script.json") }
        .sortedByDescending(File::lastModified).mapNotNull(::readScript)

    private val edits = ScriptEdits(this)

    internal fun revisions(script: Script) = edits.revisions(script)

    /** Caller commits the restored working copy with save only after user confirmation. */
    internal fun restore(script: Script, revision: Revision): Script {
        val restored = edits.restore(script, revision)
        // A detached group can outlive its source in history. Restore it as an independent copy.
        val library = scripts()
        val retained = library.filter { it.shared && it.game.compatibleWith(script.game) }.map { it.id }.toSet()
        val shared = restored.shared || (script.shared && library.any { it.usesGroup(script.id) })
        return restored.rebindGroups { id -> id.takeIf { !shared && it in retained } }.copy(shared = shared)
    }

    internal fun revisionScript(script: Script, revision: Revision) = edits.preview(script, revision)

    fun splice(script: Script, index: Int, replaceCount: Int, recording: Script): Script =
        edits.splice(script, index, replaceCount, recording)

    @Synchronized
    fun save(script: Script) {
        require(script.runtimeSlot.isEmpty() && script.runtimeArgs.isEmpty()) { "传入参数后只能临时修改。请在原脚本里保存更改" }
        require(script.version == 2)
        val path = file(script, "script.json")
        val previous = readScript(path)
        if (previous?.shared == true && !script.shared)
            require(scripts().none { it.usesGroup(script.id) }) { "请在「批量更新引用」中先解除引用" }
        script.checkGroups { id -> readScript(File(dir(id), "script.json")) }
        edits.beforeSave(previous, script)
        val manifest=json.encodeToString(script)
        write(path,manifest.toByteArray())
        // A failure to update optional history must never prevent saving a script.
        runCatching {
            replayEvidence.index(previous,script,manifest,file(script,"failure-link.txt").isFile)
                ?.let { write(File(path.parentFile,"replay-index.txt"),it) }
        }
        edits.saved(script)
    }

    @Synchronized
    fun delete(script: Script) {
        require(scripts().none { it.usesGroup(script.id) }) { "请在「批量更新引用」中先解除引用" }
        val cfg = assist(script.game)
        require(cfg.returnId != script.id && cfg.popups.none { it.scriptId == script.id }) {
            "请先在「主页与弹窗」中移除此脚本"
        }
        val owner = flows().firstOrNull { it.uses(script.id) }
        require(owner == null) { "请先从「${owner?.name}」移除此脚本" }
        dir(script.id).deleteRecursively()
    }

    private fun planDir(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,120}"))) { "无效流程编号" }
        return File(plans, id)
    }

    fun flows(): List<FlowPlan> = plans.listFiles().orEmpty().map { File(it, "flow.json") }
        .filter { it.isFile }.sortedByDescending { it.lastModified() }.mapNotNull { file ->
            runCatching { json.decodeFromString<FlowPlan>(file.readText()) }.getOrNull()
                ?.takeIf { it.version == 1 && it.id == file.parentFile?.name }
        }

    fun saveFlow(plan: FlowPlan) = persistFlow(plan,scripts())

    internal fun persistFlow(plan: FlowPlan, library: List<Script>) {
        plan.problem(library,storageOnly=true)?.let { error(it) }
        encode(File(planDir(plan.id), "flow.json"), plan)
    }

    fun deleteFlow(plan: FlowPlan) { planDir(plan.id).deleteRecursively() }

    fun recordFlow(plan: FlowPlan, result: String, segments: List<String>) {
        val folder = planDir(plan.id)
        if (!File(folder, "flow.json").isFile) return
        val log = File(folder, "history.txt")
        val previous = if (log.isFile) log.readLines().takeLast(49) else emptyList()
        val line = System.currentTimeMillis().toString() + "\t" + result.lineSequence().first().take(180)
        write(log, (previous + line).joinToString("\n").toByteArray())
        write(File(folder, "last-run.txt"), (segments + line).joinToString("\n").toByteArray())
    }

    fun lastFlow(plan: FlowPlan): String = File(planDir(plan.id), "history.txt")
        .takeIf { it.isFile }?.readLines()?.lastOrNull()?.substringAfter('\t').orEmpty()

    internal fun saveRaw(script: Script) = encode(file(script, "recording.json"), script)
    fun raw(script: Script): Script? = readScript(file(script, "recording.json"))

    @Synchronized
    internal fun snapshot(script: Script, name: String, bytes: ByteArray) {
        require(name.endsWith(".jpg") || name.endsWith(".png"))
        val path = file(script, name)
        // Re-analysis may replace generated crops before the new script is committed.
        if (name != "failure.jpg" && path.isFile) {
            readScript(file(script, "script.json"))?.let { edits.beforeOverwrite(it, name) }
        }
        write(path, bytes)
    }

    internal fun recordResult(script: Script, result: String) {
        val log = file(script, "history.txt")
        val entries = if (log.isFile) log.readLines().takeLast(49) else emptyList()
        val line = System.currentTimeMillis().toString() + "\t" + result.lineSequence().first().take(256)
        write(log, (entries + line).joinToString("\n").toByteArray())
    }

    internal fun saveTrace(script: Script, entries: List<String>, verified:Boolean=false) {
        val bytes = entries.takeLast(160).joinToString("\n").toByteArray()
        write(file(script,"last-run.tsv"),bytes)
        if (verified && entries.none { "\tISSUE\t" in it }) write(file(script,"verified-run.tsv"),bytes)
    }

    fun assist(game: Game): GameAssist {
        val f = file(profileAssets(game), "assist.json")
        return if (f.exists()) json.decodeFromString<GameAssist>(f.readText()).also { cfg ->
            cfg.validate()
            cfg.pages.forEach { it.checkPage(game) }
        }
            else GameAssist()
    }

    fun saveAssist(game: Game, value: GameAssist) {
        value.validate()
        value.pages.forEach { it.checkPage(game) }
        encode(file(profileAssets(game), "assist.json"), value)
    }

    @Synchronized
    internal fun failure(script: Script, index: Int, detail: String, frame: ByteArray?, timeline:ByteArray?=null,
                         trace:List<String> = emptyList()): String {
        val now = System.currentTimeMillis()
        val name = if (frame == null) "" else "failure-$now.jpg"
        if (frame != null) {
            snapshot(script, name, frame)
            snapshot(script, "failure.jpg", frame)
            dir(script.id).listFiles().orEmpty().filter { it.name.matches(Regex("failure-[0-9]+[.]jpg")) }
                .sortedByDescending { it.name }.drop(20).forEach { it.delete() }
            runCatching {
                val dest=file(script,"incidents").resolve("$name.bin")
                if (timeline != null) write(dest,timeline) else dest.delete()
                trimIncidents(script)
            }
        } else file(script, "failure.jpg").delete()
        write(file(script, "failure-detail.txt"), "$now\t$index\t$name\t${detail.lineSequence().first().replace('\t',' ').take(200)}".toByteArray())
        runCatching {
            val contents = listOf("$now\t$index") + trace.takeLast(160)
            write(file(script,"failure-path.tsv"), contents.joinToString("\n").toByteArray())
        }
        runCatching {
            val link=file(script,"failure-link.txt")
            if (frame!=null && index in 1..script.steps.size) {
                val identity=replayEvidence.contextId(script,StepAddress(index-1))
                write(link,"$name\t$identity".toByteArray())
            } else link.delete()
        }
        return name
    }

    /** Failure logs identify a top-level step. Do not attribute one to every child or to
     * whichever action was later pasted into its former position. */
    internal fun incidentFor(script:Script,address:StepAddress):String? {
        if (address.parent!=null) return null
        val event=Reports.latest(this,script) ?: return null
        val path=Reports.image(this,script,event).takeIf { it.isNotBlank() } ?: return null
        val link=file(script,"failure-link.txt")
        if (link.isFile) return path.takeIf { link.readText()=="$path\t"+replayEvidence.contextId(script,address) }
        return path.takeIf { script.sampleSlot.isEmpty() && event.step==address.index+1 &&
            event.startedAt>=file(script,"script.json").lastModified() }
    }

    /** Consume an interrupted position before launching further steps. Never mark it done. */
    @Synchronized internal fun claimResume(script: Script, record: TaskRecord) {
        require(record.state == TaskState.REVIEW && record.scriptId == script.id && record.pkg == script.game.pkg)
        val last = file(script,"history.txt")
        val stamp = if (last.isFile) last.readLines().lastOrNull()?.substringBefore('\t')?.toLongOrNull() else null
        check(stamp == null || stamp <= record.updatedAt) { "此后又运行过脚本，请改为人工核对" }
        val token = file(script,"resumed-at.txt")
        check(!token.exists() || token.readText().toLong() < record.startedAt) { "此断点已使用，请在托管页核实结果" }
        write(token,record.startedAt.toString().toByteArray())
    }

    fun lastResult(script: Script): String = file(script, "history.txt")
        .takeIf { it.isFile }?.readLines()?.lastOrNull()?.substringAfter('\t').orEmpty()
}
