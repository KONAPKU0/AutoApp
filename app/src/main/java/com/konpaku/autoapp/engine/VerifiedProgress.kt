package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.IGameDevice
import com.konpaku.autoapp.vision.Vision
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Local only. A checkpoint attests to the latest observed boundary, never to the next tap. */
@Serializable
internal data class VerifiedProgress(
    val id: String, val date: String, val stamp: Long, val revision: String, val round: Int,
    val rounds: Int, val next: Int, val fromQueue: Boolean, val nonce: String = UUID.randomUUID().toString(),
) {
    /** A manual decision in the ledger takes precedence over any checkpoint in the editor. */
    fun queueRecord(script: Script, ledger: LedgerSnapshot, plans: List<FlowPlan>): TaskRecord? {
        if (!fromQueue || script.id != id) return null
        val pending = ledger.records.singleOrNull {
            it.scriptId == id && it.pkg == script.game.pkg && it.date == date && it.rounds == rounds &&
                it.state == TaskState.REVIEW && !it.isLaunch
        } ?: return null
        if (round != pending.completedRounds + 1) return null
        if (ledger.history.any { it.scriptId == id && it.startedAt > pending.startedAt && it.state != TaskState.SKIPPED })
            return null
        val plan = plans.singleOrNull { it.id == pending.planId && it.game == script.game } ?: return null
        val day = runCatching { java.time.LocalDate.parse(date) }.getOrNull() ?: return null
        return pending.takeIf {
            plan.todaysParts(day).any { part ->
                part.id == pending.partId && part.scriptId == id && part.repeatCount == rounds &&
                    part.arguments == script.runtimeArgs && pending.positionArguments == part.arguments &&
                    (script.runtimeSlot.isEmpty() || script.runtimeSlot == part.id)
            }
        }
    }

    fun marker(script: Script): Outcome? {
        if (id != script.id || round !in 1..rounds || rounds !in 1..999 || next !in script.steps.indices ||
            !script.steps[next].safeDestination() || (next == 0 && (!fromQueue || round == 1))) return null
        val previous = if (next == 0) script.steps.lastIndex else next-1
        val step = script.steps[previous]
        if (!step.enabled || step.breakAfter || !step.safeDestination()) return null
        val marker = when (step.kind) {
            Kind.WAIT_IMAGE,Kind.WAIT_TEXT -> script.livePoint(previous,step,false)?.marker
            else -> script.livePoint(previous,step,true)?.marker
        }
        return marker?.takeIf { it.text.isNotBlank() || it.image.isNotBlank() }
    }

    suspend fun verify(script: Script, remote: IGameDevice, store: Store, vision: Vision) =
        verifyNext(script,next,remote,store,vision,checkNotNull(marker(script)) { "断点不可用" })
}

/** One file for the installation. Starting a new run invalidates every older pending boundary. */
internal class ProgressJournal(private val store: Store, private val day: (Game) -> String) {
    private val file = File(store.root,"last-verified.json")
    private var active: Script? = null
    private var revision: String? = null
    private var modified = -1L
    private val codec = Json { ignoreUnknownKeys = true }
    private fun signature(script: Script) = MessageDigest.getInstance("SHA-256")
        .digest((codec.encodeToString(script) + if (script.runtimeSlot.isEmpty()) "" else
            codec.encodeToString(script.runtimeSlot) + codec.encodeToString<Map<String,String>>(script.runtimeArgs.toSortedMap()))
            .toByteArray()).joinToString("") { "%02x".format(it) }

    private fun stamp(script: Script) = store.file(script,"script.json").lastModified()
    private fun current(script: Script) =
        codec.decodeFromString<Script>(store.file(script,"script.json").readText()).let {
            if (script.runtimeSlot.isEmpty()) it else it.bindArguments(script.runtimeArgs,script.runtimeSlot)
        } == script

    fun read(script: Script): VerifiedProgress? = synchronized(store) {
        runCatching {
            if (!file.isFile || file.length() !in 1..4096L) return null
            codec.decodeFromString<VerifiedProgress>(file.readText()).takeIf {
                it.id == script.id && it.date == day(script.game) && it.stamp == stamp(script) &&
                    it.marker(script) != null && it.revision == signature(script) && current(script)
            }
        }.getOrNull()
    }

    fun consume(script: Script, expected: VerifiedProgress) = synchronized(store) {
        check(read(script) == expected && file.delete()) { "断点已失效或已使用，未恢复" }
    }

    fun invalidate() = synchronized(store) {
        check(!file.exists() || file.delete()) { "旧断点未能清除，已暂停以防重复执行" }
    }

    fun save(script: Script, round: Int, rounds: Int, next: Int, fromQueue: Boolean) = synchronized(store) {
        invalidate()
        if (next !in script.steps.indices || (next == 0 && (!fromQueue || round == 1))) return@synchronized
        if (active !== script) {
            active = script
            modified = stamp(script)
            revision = if (modified > 0L && current(script)) signature(script) else null
        }
        val digest = revision ?: return@synchronized
        if (stamp(script) != modified) return@synchronized
        val point = VerifiedProgress(script.id,day(script.game),modified,digest,round,rounds,next,fromQueue)
        if (point.marker(script) == null) return@synchronized
        val temp = File.createTempFile("cursor-",".tmp",store.root)
        try {
            temp.writeText(codec.encodeToString(point))
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }
}
