package com.konpaku.autoapp.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.graphics.Bitmap
import java.nio.FloatBuffer
import kotlin.math.sqrt

/** The backbone ends at global pooling. No classifier labels, session state or game pixels are persisted. */
internal class MobileFeatures(assets:AssetManager):AutoCloseable {
    private val env=OrtEnvironment.getEnvironment()
    private val session=OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        options.addConfigEntry("session.intra_op.allow_spinning","0")
        env.createSession(assets.open("visual/mobile.onnx").use { it.readBytes() },options)
    }
    private var closed=false

    @Synchronized fun encode(bitmap:Bitmap):FloatArray? {
        if (closed || bitmap.isRecycled || bitmap.width<8 || bitmap.height<8 ||
            bitmap.config==Bitmap.Config.HARDWARE) return null
        val scaled=Bitmap.createScaledBitmap(bitmap,128,128,true)
        val rgb=IntArray(128*128)
        try { scaled.getPixels(rgb,0,128,0,0,128,128) } finally { if (scaled!==bitmap) scaled.recycle() }
        val input=FloatBuffer.allocate(rgb.size*3)
        val mean=floatArrayOf(.485f,.456f,.406f)
        val std=floatArrayOf(.229f,.224f,.225f)
        for (channel in 0..2) {
            val shift=16-8*channel
            for (pixel in rgb) input.put(((pixel ushr shift and 255)/255f-mean[channel])/std[channel])
        }
        input.rewind()
        return OnnxTensor.createTensor(env,input,longArrayOf(1,3,128,128)).use { data ->
            session.run(mapOf(session.inputNames.single() to data)).use { result ->
                val raw=(result[0] as OnnxTensor).floatBuffer
                if (raw.remaining()!=576) return null
                val v=FloatArray(576)
                raw.get(v)
                val norm=sqrt(v.fold(0f) { sum,x -> sum+x*x })
                if (norm<1e-5f || !norm.isFinite()) return null
                for (i in v.indices) v[i]/=norm
                v
            }
        }
    }

    @Synchronized override fun close() {
        if (!closed) { closed=true; session.close() }
    }
}

internal data class SearchVector(val small:FloatArray, val pooled:FloatArray?) {
    fun similarity(other:SearchVector):Float? {
        val base=IconEmbedding.compare(small,listOf(other.small))?.positive ?: return null
        val a=pooled ?: return base
        val b=other.pooled ?: return base
        if (a.size!=576 || b.size!=576) return base
        var score=0f
        for(i in a.indices) score+=a[i]*b[i]
        return if (score.isFinite()) score.coerceIn(-1f,1f) else base
    }
}
