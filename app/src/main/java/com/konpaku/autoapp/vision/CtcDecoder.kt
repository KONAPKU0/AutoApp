package com.konpaku.autoapp.vision

import java.nio.FloatBuffer

/** PP-OCR orders the CTC symbols as blank, the dictionary in file order, then ASCII space. */
internal class CtcDecoder(private val dictionary: List<String>) {
    val classes = dictionary.size + 2
    private val row = FloatArray(classes)

    fun decode(probabilities: FloatBuffer): Pair<String, Float> {
        require(probabilities.remaining() % classes == 0)
        val text = StringBuilder()
        var total = 0f
        var count = 0
        var previous = 0
        while (probabilities.hasRemaining()) {
            probabilities.get(row)
            var best = 0
            for (i in 1 until classes) if (row[i] > row[best]) best = i
            if (best != 0 && best != previous) {
                text.append(if (best == classes - 1) " " else dictionary[best - 1])
                total += row[best]
                count++
            }
            previous = best
        }
        return text.toString().trim() to if (count == 0) 0f else (total / count).coerceIn(0f, 1f)
    }
}
