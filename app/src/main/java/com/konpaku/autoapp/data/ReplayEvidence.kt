package com.konpaku.autoapp.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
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

    private fun file(script:Script, address:StepAddress) =
        File(folder, digest(script.executionKey + "/" + address.toString()) + ".bin")

    private fun signature(script:Script, address:StepAddress, marker:Outcome?): String = digest(buildString {
        append(Json.encodeToString(script.game))
        append(Json.encodeToString<Map<String,String>>(script.runtimeArgs.toSortedMap()))
        append(Json.encodeToString(address.step(script)))
        // A tap may inherit its completion condition from the next wait.
        append(Json.encodeToString(marker))
        var parent=address.parent
        while (parent!=null) {
            append(Json.encodeToString(parent.step(script).copy(yes=emptyList(),no=emptyList())))
            parent=parent.parent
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

    @Synchronized fun read(script:Script, address:StepAddress, marker:Outcome?): ReplayFrames? {
        if (!enabled) return null
        return runCatching {
            val source=file(script,address)
            if (!source.isFile || source.length() !in 75L..minOf(budget,74L+2*frameLimit)) return null
            DataInputStream(source.inputStream().buffered()).use { input ->
                if (input.readUTF()!=signature(script,address,marker)) return null
                val before=input.readInt()
                val after=input.readInt()
                require(before in 1..frameLimit && (if (marker==null) after==0 else after in 1..frameLimit))
                require(source.length()==74L+before+after)
                ReplayFrames(ByteArray(before).also { input.readFully(it) },
                    if (after>0) ByteArray(after).also { input.readFully(it) } else null)
            }
        }.getOrNull()
    }
}
