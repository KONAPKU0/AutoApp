package com.konpaku.autoapp.vision

import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class IconEmbeddingTest {
    private val bytes by lazy {
        val relative = "src/main/assets/visual/icon.bin"
        listOf(File(relative),File("app/$relative")).first { it.isFile }.readBytes()
    }

    @Test fun trainingAndPhoneFeatureLayoutsAgree() {
        val model = requireNotNull(IconEmbedding.decode(bytes))
        val pixels = IntArray(64*64) {
            val x = it%64 - 32
            val y = it/64 - 32
            when {
                minOf(abs(x),abs(y)) < 4 && maxOf(abs(x),abs(y)) <= 15 -> 0xf5bb2b
                x*x+y*y <= 24*24 -> 0x264ea5
                (3*(x+32)+y+32)%35 < 10 -> 0x8d2d6f
                else -> 0x18344c
            }
        }
        val vector = requireNotNull(model.encodePixels(pixels,64,64))
        // RGB downsampled in OpenCV using INTER_AREA, then evaluated by the trainer.
        assertArrayEquals(floatArrayOf(.0932675f,.1619596f,-.06769664f,.1669171f,
            -.03925213f,.1834808f,.09569098f,.0796556f),vector.copyOf(8),.0001f)
        assertEquals(1f, IconEmbedding.compare(vector,listOf(vector))!!.positive,.0001f)
        val path = "src/main/assets/visual/search.bin"
        val search = listOf(File(path),File("app/$path")).first { it.isFile }.readBytes()
        assertNull(IconEmbedding.decode(search))
        assertNull(IconEmbedding.decode(bytes,true))
        val query = IconEmbedding.decode(search,true)!!.encodePixels(pixels,64,64)!!
        assertArrayEquals(floatArrayOf(.0177773f,-.01333214f,.01572588f,.0772864f,
            -.21914153f,-.03198217f,.1206357f,.13353194f),query.copyOf(8),.0001f)
        assertNull(IconEmbedding.compare(query,listOf(vector)))
        assertEquals(1f,IconEmbedding.compare(query,listOf(query))!!.positive,.0001f)
        assertNull(model.encodePixels(IntArray(64*64),64,64))
    }

    @Test fun invalidDataReturnsNoEvidence() {
        val a = FloatArray(IconEmbedding.DIM).also { it[0]=1f }
        assertNull(IconEmbedding.decode(bytes.copyOf(100)))
        assertNull(IconEmbedding.decode(bytes.clone().apply { this[0] = 0 }))
        assertNull(IconEmbedding.decode(bytes.clone().apply { for (i in 16..19) this[i] = -1 }))
        assertNull(IconEmbedding.compare(a,emptyList()))
        assertNull(IconEmbedding.compare(floatArrayOf(1f),listOf(a)))
        assertNull(IconEmbedding.compare(a,listOf(a),listOf(a.clone().apply { this[2] = Float.NaN })))
    }

    @Test fun nearestExamplesVetoOnlyWithAClearMargin() {
        val a = FloatArray(IconEmbedding.DIM).also { it[0]=1f }
        val b = FloatArray(IconEmbedding.DIM).also { it[1]=1f }
        assertTrue(IconEmbedding.compare(a,listOf(b),listOf(b,a))!!.reject)
        assertTrue(IconEmbedding.compare(a,listOf(a),listOf(a))!!.ambiguous)
        assertFalse(IconEmbedding.compare(a,listOf(b,a),listOf(b))!!.ambiguous)
        assertTrue(IconEmbedding.compare(a,listOf(b))!!.ambiguous)
        assertFalse(IconEmbedding.compare(a,listOf(b))!!.reject)
    }
}
