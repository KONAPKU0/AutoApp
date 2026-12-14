package com.konpaku.autoapp.vision

import java.nio.FloatBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class CtcDecoderTest {
    private val decoder = CtcDecoder(listOf("领", "領", "る", "A"))
    private fun decode(vararg ids: Int): Pair<String, Float> {
        val scores = FloatBuffer.allocate(decoder.classes * ids.size)
        ids.forEachIndexed { frame, id -> scores.put(frame * decoder.classes + id, .85f) }
        return decoder.decode(scores)
    }

    @Test fun ctcBlankSeparatesRepeatedCharacters() {
        val (text, score) = decode(1, 1, 0, 1, 2, 3, 5, 4, 4)
        assertEquals("领领領る A", text)
        assertEquals(.85f, score, .0001f)
    }

    @Test fun blankProducesNoResult() {
        assertEquals("" to 0f, decode(0, 0, 0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun mismatchedDictionaryIsRejected() {
        decoder.decode(FloatBuffer.allocate(7))
    }
}
