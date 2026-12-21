package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.canAssist
import com.konpaku.autoapp.engine.checkScript
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.*
import java.nio.file.Files
import java.util.zip.*

/** Deliberate allowlist. The archive has no log, failure, account, ledger history or preferences files. */
@Serializable
internal data class BackupProfile(val game: Game, val assist: GameAssist)

@Serializable
internal data class LibraryIndex(
    val version: Int,
    val games: List<Game>,
    val scripts: List<Script>,
    val recordings: List<Script>,
    val flows: List<FlowPlan>,
    val profiles: List<BackupProfile>,
    val selected: Set<String>,
    val settings: Map<String,GameDay>,
)

internal data class AssetUsage(val game: Game, val scripts: Int, val flows: Int, val images: Int, val bytes: Long)

internal data class ArchivePreview(
    val games: List<AssetUsage>, val recordings: Int, val profiles: Int, val selected: Int,
    val copyScripts: Int, val copyFlows: Int, val retainedGames: Int, val retainedProfiles: Int,
)

private const val INDEX = "autoapp.json"
private const val MAX_IMAGE = 16L * 1024 * 1024
private const val MAX_INDEX = 8L * 1024 * 1024
private const val MAX_TOTAL = 512L * 1024 * 1024
private const val MAX_ENTRIES = 8192
private val json = Json { encodeDefaults = true }
private val simpleId = Regex("[a-zA-Z0-9_-]{1,120}")
private val simpleImage = Regex("[a-zA-Z0-9_-]{1,150}[.](jpg|png)")
private val packageId = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")
private fun Game.checkGame() {
    require(pkg.length <= 255 && pkg.matches(packageId) && name.isNotBlank() && name.length <= 255 &&
        width in 240..2560 && height in 240..2560 && dpi in 80..640) { "游戏信息无效" }
}

private fun LibraryIndex.assets(): Map<String,Game> {
    require(version == 1 && games.size in 1..500 && scripts.size <= 2000 && flows.size <= 2000) { "备份格式或数量不支持" }
    val gameIds = games.map { it.pkg }.toSet()
    games.forEach { it.checkGame() }
    val byId = scripts.associateBy { it.id }
    require(gameIds.size == games.size && byId.size == scripts.size &&
        recordings.distinctBy { it.id }.size == recordings.size &&
        profiles.distinctBy { profileAssets(it.game).id }.size == profiles.size &&
        flows.distinctBy { it.id }.size == flows.size) { "备份包含重复记录" }
    require(gameIds.containsAll(settings.keys) && flows.map { it.id }.toSet().containsAll(selected)) { "托管配置缺少引用" }

    val result = linkedMapOf<String,Game>()
    fun add(id: String, game: Game, name: String) {
        if (name.isEmpty()) return
        require(name.matches(simpleImage) && !name.startsWith("failure",ignoreCase=true)) { "不支持的图片名称" }
        result["assets/$id/$name"] = game
        require(result.size < MAX_ENTRIES) { "图片数量过多，请分游戏备份" }
    }
    fun outcome(id: String, game: Game, target: Outcome) {
        add(id,game,target.image)
        target.imageGroup?.assets?.forEach { add(id,game,it) }
        target.alternate?.let { add(id,game,it.image) }
        target.variants.forEach { add(id,game,it.image) }
    }
    for (script in scripts + recordings) {
        script.checkGroups(byId::get)
        val game = script.game
        game.checkGame()
        require(script.id.matches(simpleId) && !script.id.startsWith("profile-") && game.pkg in gameIds &&
            byId[script.id]?.game?.compatibleWith(game) == true) { "脚本编号、游戏或原始录制不匹配" }
        // A user may have disabled every step. Validate their shape without changing their saved state.
        checkScript(if (script.steps.any { it.enabled }) script else
            script.copy(steps = script.steps + Step("占位检查", Kind.WAIT_TEXT, text = "检查")),1,null)
        fun visit(s: Step) {
            (listOf(s.before, s.after, s.image, s.otherwiseImage) + s.frames).forEach { add(script.id,game,it) }
            s.alternate?.let { add(script.id,game,it.image) }
            s.variants.forEach { add(script.id,game,it.image) }
            s.imageGroup?.assets?.forEach { add(script.id,game,it) }
            s.reviewHint?.choices?.forEach { add(script.id,game,it.image) }
            s.outcome?.let { outcome(script.id,game,it) }
            s.yes.forEach(::visit)
            s.no.forEach(::visit)
        }
        script.steps.forEach(::visit)
    }
    for (plan in flows) {
        plan.game.checkGame()
        require(plan.parts.all { it.id.matches(simpleId) }) { "流程位置无效" }
        plan.problem(scripts)?.let { error("流程「${plan.name.take(50)}」需要修复，$it") }
    }
    for ((game, config) in profiles) {
        game.checkGame()
        require(game.pkg in gameIds) { "主页配置缺少游戏" }
        config.validate()
        config.pages.forEach {
            it.checkPage(game)
            add(profileAssets(game).id, game, it.image)
        }
        (listOf(config.returnId) + config.popups.map { it.scriptId }).filter(String::isNotEmpty).forEach {
            val s = byId[it]
            require(s != null && s.game.compatibleWith(game) && s.canAssist()) { "主页或弹窗脚本已失效" }
        }
        config.anchors.forEach {
            val region = it.region
            require(it.image.isNotEmpty() && it.text.isNotBlank() && it.threshold in .5f..1f &&
                region != null && region.left >= 0 && region.top >= 0 &&
                region.right in (region.left+1)..game.width && region.bottom in (region.top+1)..game.height) { "主页标志无效" }
            outcome(profileAssets(game).id,game,it)
        }
    }
    return result
}

private fun LibraryIndex.usage(media: Map<String,File>): List<AssetUsage> {
    val groups = assets().entries.groupBy { it.value.pkg }
    return games.map { game ->
        val refs = groups[game.pkg].orEmpty()
        AssetUsage(game, scripts.count { it.game.pkg == game.pkg }, flows.count { it.game.pkg == game.pkg },
            refs.size, refs.sumOf { media.getValue(it.key).length() })
    }
}

/** On-disk private staging. Nothing under scripts/ or flows/ changes until commit(). */
internal class IncomingLibrary(
    private val work: File, internal val index: LibraryIndex, internal val media: Map<String,File>,
) : Closeable {
    fun preview(store: Store): ArchivePreview {
        val existing = store.games().map { it.pkg }.toSet()
        return ArchivePreview(index.usage(media), index.recordings.size, index.profiles.size, index.selected.size,
            index.scripts.count { File(store.root, "scripts/${it.id}").exists() },
            index.flows.count { File(store.root, "flows/${it.id}").exists() },
            index.games.count { it.pkg in existing },
            index.profiles.count { File(store.root,"scripts/${profileAssets(it.game).id}/assist.json").exists() })
    }
    override fun close() { work.deleteRecursively() }
}

/** Streams a single game or the complete user library. Does not walk arbitrary app files. */
internal class LibraryArchive(private val store: Store, private val ledger: DailyLedger) {
    private fun collect(pkg: String?): Pair<LibraryIndex, Map<String,File>> {
        val current = ledger.snapshot.value
        val games = store.games().filter { pkg == null || it.pkg == pkg }
        val ids = games.map { it.pkg }.toSet()
        val scripts = store.scripts().filter { it.game.pkg in ids }
        val flows = current.ordered(store.flows()).filter { it.game.pkg in ids }
        val configs = (games + scripts.map { it.game }).distinctBy { profileAssets(it).id }.mapNotNull { game ->
            val path = File(store.root, "scripts/${profileAssets(game).id}/assist.json")
            if (path.isFile) BackupProfile(game,store.assist(game)) else null
        }
        val recordings = scripts.mapNotNull {
            if (store.file(it,"recording.json").isFile) requireNotNull(store.raw(it)) { "原始录制无法读取" } else null
        }
        val index = LibraryIndex(1,games,scripts,recordings,flows,configs,
            current.selected.intersect(flows.map { it.id }.toSet()), current.settings.filterKeys { it in ids })
        val media = index.assets().keys.associateWith { name ->
            val file = File(store.root,"scripts/" + name.removePrefix("assets/"))
            require(file.isFile && file.length() in 1..MAX_IMAGE &&
                file.canonicalFile == File(store.root.canonicalFile,"scripts/" + name.removePrefix("assets/"))) {
                "素材缺失或过大，请检查 ${file.name}"
            }
            file
        }
        return index to media
    }

    fun inventory(): List<AssetUsage> {
        if (store.games().isEmpty()) return emptyList()
        val (index, media) = collect(null)
        return index.usage(media)
    }

    fun export(out: OutputStream, pkg: String? = null) {
        val (index, media) = collect(pkg)
        val manifest = json.encodeToString(index).toByteArray()
        require(manifest.size <= MAX_INDEX && media.values.sumOf { it.length() } + manifest.size <= MAX_TOTAL) {
            "备份太大，请按游戏分别导出"
        }
        ZipOutputStream(out.buffered()).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            zip.putNextEntry(ZipEntry(INDEX))
            zip.write(manifest)
            zip.closeEntry()
            media.forEach { (name,file) ->
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun inspect(input: InputStream, checkImage: (File) -> Unit): IncomingLibrary {
        store.root.mkdirs()
        val work = Files.createTempDirectory(store.root.toPath(), "incoming-").toFile()
        try {
            val source = File(work,"input.zip")
            source.outputStream().buffered().use { input.copyBounded(it, MAX_TOTAL + 16 * 1024 * 1024) }
            ZipFile(source).use { zip ->
                require(zip.size() in 1..MAX_ENTRIES) { "备份条目数量异常" }
                val files = zip.entries().asSequence().toList()
                require(files.distinctBy { it.name }.size == files.size && files.none { it.isDirectory }) { "备份含重复或无效条目" }
                val indexEntry = requireNotNull(zip.getEntry(INDEX)) { "未找到 AutoApp 备份清单" }
                val manifest = ByteArrayOutputStream()
                zip.extract(indexEntry,manifest,MAX_INDEX)
                val index = json.decodeFromString<LibraryIndex>(manifest.toString("UTF-8"))
                val expected = index.assets().keys
                require(files.map { it.name }.toSet() == expected + INDEX) { "备份的图片清单与内容不符" }
                var total = indexEntry.size
                val media = linkedMapOf<String,File>()
                files.filter { it.name != INDEX }.forEachIndexed { i, entry ->
                    require(entry.size in 1..MAX_IMAGE && total + entry.size <= MAX_TOTAL) { "备份图片过大" }
                    total += entry.size
                    // Do not ever resolve a ZIP path on disk, even after cross-reference validation.
                    val image = File(work, "asset-$i")
                    image.outputStream().buffered().use { zip.extract(entry,it,MAX_IMAGE) }
                    checkImage(image)
                    media[entry.name] = image
                }
                source.delete()
                return IncomingLibrary(work,index,media)
            }
        } catch (failure: Throwable) {
            work.deleteRecursively()
            if (failure is StackOverflowError) throw IllegalArgumentException("备份嵌套过深")
            throw failure
        }
    }

    fun install(incoming: IncomingLibrary, restoreSelection: Boolean = false) =
        importLibrary(store,ledger,incoming,restoreSelection)
}

private fun InputStream.copyBounded(out: OutputStream, max: Long): Long {
    val buffer = ByteArray(32768)
    var copied = 0L
    while (true) {
        val size = read(buffer)
        if (size < 0) break
        copied += size
        require(copied <= max) { "备份超出大小限制" }
        out.write(buffer,0,size)
    }
    return copied
}

private fun ZipFile.extract(entry: ZipEntry, out: OutputStream, limit: Long) {
    require(entry.size in 1..limit) { "备份条目大小异常" }
    val crc = CRC32()
    val size = getInputStream(entry).use { it.copyBounded(CheckedOutputStream(out,crc),entry.size) }
    require(size == entry.size && crc.value == entry.crc) { "备份校验失败" }
}
