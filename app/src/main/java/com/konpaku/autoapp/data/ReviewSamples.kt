package com.konpaku.autoapp.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID

/** Local pre-touch witnesses. A cache miss must never prevent saving or using a recording.
 * Per-script disk cache is private to the icon cache, separate from script assets and exports. */
internal class ReviewSamples(
    private val budget: Int = 8 * 1024 * 1024,
    private val store: Store? = null,
    private val diskBudget: Long = 24L * 1024 * 1024
) {
    private val frames = linkedMapOf<Pair<String, String>, List<ByteArray>>()
    private var bytes = 0

    private fun name(script: Script, step: Step) =
        UUID.nameUUIDFromBytes(("${script.game.pkg}/${script.game.width}/${script.game.height}/" +
            step.before).toByteArray()).toString() + ".bin"

    @Synchronized fun remember(script: Script, step: Step, samples: List<ByteArray>) {
        if (step.before.isEmpty()) return
        val key = script.id to name(script,step)
        bytes -= frames.remove(key).orEmpty().sumOf { it.size }
        val selected = samples.asSequence().filter { it.isNotEmpty() && it.size <= budget }
            .take(2).toList().let { if (it.sumOf { b -> b.size } > budget) it.take(1) else it }
        store?.let { cache -> runCatching {
            val dir = File(cache.iconDirectory(script), "witnesses")
            val filename = name(script,step)
            if (selected.isEmpty()) File(dir,filename).delete()
            else {
                val out = ByteArrayOutputStream()
                DataOutputStream(out).use { data ->
                    data.writeInt(selected.size)
                    selected.forEach { data.writeInt(it.size); data.write(it) }
                }
                cache.saveWitness(script,filename,out.toByteArray())
                var kept = 0L
                dir.listFiles().orEmpty().filter { it.extension == "bin" }
                    .sortedByDescending { it.lastModified() }.forEach {
                        kept += it.length()
                        if (kept > diskBudget) it.delete()
                    }
            }
        } }
        if (selected.isEmpty()) return
        frames[key] = selected
        bytes += selected.sumOf { it.size }
        while (bytes > budget || frames.size > 100)
            bytes -= frames.remove(frames.keys.first())!!.sumOf { it.size }
    }

    @Synchronized fun forStep(script: Script, step: Step): List<ByteArray> {
        frames[script.id to name(script,step)]?.let { return it }
        val storage = store ?: return emptyList()
        if (step.before.isBlank()) return emptyList()
        return runCatching {
            val file = File(storage.iconDirectory(script), "witnesses/" + name(script,step))
            if (!file.isFile || file.length() > budget + 12L) return emptyList()
            DataInputStream(file.inputStream().buffered()).use { data ->
                var remaining = budget
                val count = data.readInt()
                require(count in 1..2)
                List(count) {
                    val size = data.readInt()
                    require(size in 1..remaining)
                    remaining -= size
                    ByteArray(size).also { data.readFully(it) }
                }.also { require(data.read() == -1) }
            }
        }.getOrDefault(emptyList())
    }
}
