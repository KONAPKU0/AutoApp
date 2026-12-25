package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.resultMarker
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val REPLAY_EVIDENCE = "replayEvidence"
internal data class ReplayFrames(val target: ByteArray, val result: ByteArray?)

/** Private to the library root, outside all script directories. One atomic record per position
 * makes it impossible to mix the start of one play with the end of a later one. */
internal class ReplayEvidence(root: File, private val budget: Long = 48L * 1024 * 1024) {
    @Volatile var enabled = false
    private val folder = File(root,"replay-evidence")
    private val frameLimit = 12 * 1024 * 1024

    private fun digest(text:String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun owner(script:Script,address:StepAddress):String {
        val id = address.step(script).sampleOrigin ?: address.toString()
        return digest(script.id + "/" + id + "/" + Json.encodeToString(script.game))
    }

    fun contextId(script:Script,address:StepAddress):String {
        val context = script.id + "/" + script.sampleSlot +
            "/" + Json.encodeToString<Map<String,String>>(script.runtimeArgs.toSortedMap())
        return owner(script,address)+"-"+digest(context)
    }

    private fun file(script:Script, address:StepAddress, legacy:Boolean=false): File {
        if (!legacy) return File(folder,contextId(script,address)+".bin")
        val id = address.step(script).sampleOrigin ?: address.toString()
        return File(folder,digest(script.executionKey + "/" + id) + ".bin")
    }

    // Keep local identities out of serialization, exports, script comparisons and shared groups.
    // A pre-10 script uses its original address only as the initial identity. After an edit,
    // the index remembers those identities independently of the current order.
    private fun visit(script: Script, consume: (StepAddress, Step) -> Unit) {
        fun block(steps:List<Step>, parent:StepAddress?, yes:Boolean) {
            steps.forEachIndexed { index, step ->
                val at = StepAddress(index,parent,yes)
                consume(at,step)
                block(step.yes,at,true)
                block(step.no,at,false)
            }
        }
        block(script.steps,null,true)
    }

    fun attach(script:Script, index:File, manifest:String) {
        val indexed = index.isFile
        val saved = if (indexed) runCatching {
            val lines = index.readLines()
            require(lines.first() == digest(manifest))
            lines.drop(1).iterator()
        }.getOrNull() else null
        visit(script) { at,step ->
            step.sampleOrigin=when {
                !indexed -> at.toString()
                saved?.hasNext() == true -> saved.next()
                else -> UUID.randomUUID().toString()
            }
        }
    }

    fun index(previous: Script?, script: Script, manifest: String, hasIncident:Boolean=false): ByteArray? {
        if (!enabled && !folder.exists() && !hasIncident) {
            visit(script) { at,step -> step.sampleOrigin=at.toString() }
            return null
        }
        // Pasting an identical copy *before* its source cannot take the source's identity.
        val retained=mutableSetOf<String>()
        visit(script) { _,step -> step.sampleOrigin?.let(retained::add) }
        val seen=mutableSetOf<String>()
        return buildString {
            appendLine(digest(manifest))
            visit(script) { at,step ->
                val old = previous?.let { runCatching { at.step(it) }.getOrNull() }
                val oldIdentity = old?.takeIf { it.copy(name=step.name) == step }?.sampleOrigin
                val id = (step.sampleOrigin ?: oldIdentity?.takeUnless { it in retained })?.takeIf { seen.add(it) }
                    ?: UUID.randomUUID().toString().also { seen.add(it) }
                step.sampleOrigin=id
                appendLine(id)
            }
        }.toByteArray()
    }

    private fun signature(script:Script, address:StepAddress, marker:Outcome?, legacy:Boolean=false): String = digest(buildString {
        append(Json.encodeToString(script.game))
        append(Json.encodeToString<Map<String,String>>(script.runtimeArgs.toSortedMap()))
        append(Json.encodeToString(address.step(script)))
        // A tap may inherit its completion condition from the next wait.
        append(Json.encodeToString(marker))
        var cursor=address
        while (true) {
            if (!legacy) {
                val previous=cursor.block(script).steps.getOrNull(cursor.index-1)
                if (previous?.enabled==true && previous.verifyResult)
                    previous.resultMarker(cursor.step(script))?.let { append(Json.encodeToString(it)) }
            }
            val parent=cursor.parent ?: break
            if (!legacy) append(if(cursor.positive) 'Y' else 'N')
            append(Json.encodeToString(parent.step(script).copy(yes=emptyList(),no=emptyList())))
            cursor=parent
        }
    })

    private fun files() = folder.listFiles().orEmpty().filter { it.isFile }
    @Synchronized fun used(): Long = files().sumOf { it.length() }
    @Synchronized fun clear(): Boolean = files().map { it.delete() }.all { it }

    @Synchronized fun save(
        script:Script, address:StepAddress, marker:Outcome?, target:ByteArray?, result:ByteArray?,
    ) {
        if (!enabled || target==null || target.size !in 1..frameLimit ||
            (marker==null) != (result==null) || (result!=null && result.size !in 1..frameLimit)) return
        // Caching must never turn a successful operation into a retry on a full disk.
        runCatching {
            val step=address.step(script)
            if (marker==null && step.kind !in setOf(Kind.WAIT_TEXT, Kind.WAIT_IMAGE, Kind.IF)) return
            if (marker!=null && (!step.verifyResult || step.kind !in setOf(Kind.TAP_TEXT, Kind.TAP_IMAGE, Kind.TAP))) return
            if (step.sampleOrigin==null) step.sampleOrigin=address.toString()
            val destination=file(script,address)
            val key=signature(script,address,marker)
            val required=74L+target.size+(result?.size ?: 0)
            if (required>budget) return
            folder.mkdirs()
            val old=files().sortedBy { it.lastModified() }
            var total=old.sumOf { it.length() }
            for (file in old) {
                if (total+required <= budget) break
                val bytes=file.length()
                if (file.delete()) total-=bytes
            }
            if (total+required>budget) return
            val tmp=File.createTempFile("sample-", ".tmp", folder)
            try {
                DataOutputStream(tmp.outputStream().buffered()).use { out ->
                    out.writeUTF(key)
                    out.writeInt(target.size)
                    out.writeInt(result?.size ?: 0)
                    out.write(target)
                    if (result!=null) out.write(result)
                }
                Files.move(tmp.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        }
    }

    @Synchronized fun read(script:Script, address:StepAddress, marker:Outcome?) =
        load(script,address,marker,false)

    /** A candidate for the editor only. Never supply unverified material to offline simulation. */
    @Synchronized fun history(script:Script, address:StepAddress, marker:Outcome?) =
        load(script,address,marker,true)

    /** The editor can still find a previous sample after a flow's arguments were overwritten.
     * Keep this explicitly separate from the active position and all simulation results. */
    @Synchronized fun otherContext(script:Script, address:StepAddress) =
        load(script,address,null,preview=true,other=true)

    private fun load(script:Script, address:StepAddress, marker:Outcome?, preview:Boolean, other:Boolean=false): ReplayFrames? {
        if (!enabled) return null
        return runCatching {
            val current=file(script,address)
            val source=if (other) {
                if (address.step(script).sampleOrigin==null) return null
                val prefix=owner(script,address)+"-"
                files().filter { it != current && it.name.startsWith(prefix) && it.extension=="bin" }
                    .maxByOrNull { it.lastModified() } ?: return null
            } else if (current.isFile) current else {
                if (script.runtimeSlot.isEmpty() && script.sampleSlot.isNotEmpty()) return null
                file(script,address,legacy=true)
            }
            if (!source.isFile || source.length() !in 75L..minOf(budget,74L+2*frameLimit)) return null
            DataInputStream(source.inputStream().buffered()).use { input ->
                val strict = !preview || (!other && current != source) || address.step(script).sampleOrigin==null
                val key=input.readUTF()
                if (strict && key!=signature(script,address,marker,legacy=current!=source)) return null
                val before=input.readInt()
                val after=input.readInt()
                require(before in 1..frameLimit && after in 0..frameLimit)
                if (strict) require((marker==null) == (after==0))
                require(source.length()==74L+before+after)
                ReplayFrames(ByteArray(before).also { input.readFully(it) },
                    if (after>0) ByteArray(after).also { input.readFully(it) } else null)
            }
        }.getOrNull()
    }
}
