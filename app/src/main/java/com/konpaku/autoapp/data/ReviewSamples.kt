package com.konpaku.autoapp.data

/** Short-lived pre-touch witnesses. Never serialized, exported or used to inject input. */
internal class ReviewSamples(private val budget: Int = 8 * 1024 * 1024) {
    private val frames = linkedMapOf<Pair<String, String>, List<ByteArray>>()
    private var bytes = 0

    @Synchronized fun remember(script: Script, step: Step, samples: List<ByteArray>) {
        if (step.before.isEmpty()) return
        val key = script.id to step.before
        bytes -= frames.remove(key).orEmpty().sumOf { it.size }
        val selected = samples.take(2).filter { it.isNotEmpty() && it.size <= budget }
        if (selected.isEmpty()) return
        frames[key] = selected
        bytes += selected.sumOf { it.size }
        while (bytes > budget || frames.size > 100)
            bytes -= frames.remove(frames.keys.first()).orEmpty().sumOf { it.size }
    }

    @Synchronized fun forStep(script: Script, step: Step) = frames[script.id to step.before].orEmpty()
}
