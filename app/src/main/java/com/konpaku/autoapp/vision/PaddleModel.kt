package com.konpaku.autoapp.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.os.ParcelFileDescriptor
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

/** Pinned output avoids constructing one Java array per character and a 3-D array per text line. */
internal class PaddleModel(assets: AssetManager, private val detector: Boolean) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(3)
        options.setInterOpNumThreads(1)
        options.setMemoryPatternOptimization(false)
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        val name = if (detector) "det" else "rec"
        // Models are uncompressed APK assets. Pass a direct view of the exact ZIP entry
        // to ORT instead of allocating and pinning large byte arrays on every cold start.
        val model = assets.openFd("ocr/$name.onnx").use { asset ->
            ParcelFileDescriptor.AutoCloseInputStream(asset.parcelFileDescriptor.dup()).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
            }
        }
        env.createSession(model, options)
    }
    private val inputName = session.inputNames.single()
    private val outputName = session.outputNames.single()
    private var input = FloatBuffer.allocate(0)
    private var output = FloatBuffer.allocate(0)
    private var pixels = ByteArray(0)
    private var channel = FloatArray(0)

    // The mobile ONNX exports consume BGR, with these per-channel normalization constants.
    private val tables = Array(3) { c ->
        val mean = if (detector) floatArrayOf(.485f, .456f, .406f)[c] else .5f
        val std = if (detector) floatArrayOf(.229f, .224f, .225f)[c] else .5f
        FloatArray(256) { (it / 255f - mean) / std }
    }

    private fun FloatBuffer.fit(count: Int): FloatBuffer {
        val buffer = if (capacity() >= count) this else
            ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.clear()
        buffer.limit(count)
        return buffer
    }

    /** Returned buffer is valid only until this session's next inference. */
    fun run(image: Mat, w: Int, h: Int, outputShape: LongArray): FloatBuffer {
        val area = w * h
        input = input.fit(area * 3)
        output = output.fit(outputShape.fold(1) { acc, value -> acc * value.toInt() })
        if (pixels.size < area * 3) {
            pixels = ByteArray(area * 3)
            channel = FloatArray(area)
        }
        Mat().scoped { scaled ->
            Imgproc.resize(image, scaled, Size(w.toDouble(), h.toDouble()))
            scaled.get(0, 0, pixels)
        }
        for (c in 0..2) {
            val table = tables[c]
            for (i in 0 until area) channel[i] = table[pixels[i * 3 + c].toInt() and 255]
            input.put(channel, 0, area)
        }
        input.rewind()
        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, h.toLong(), w.toLong())).use { x ->
            OnnxTensor.createTensor(env, output, outputShape).use { y ->
                session.run(mapOf(inputName to x), mapOf(outputName to y)).close()
            }
        }
        output.rewind()
        return output
    }

    fun releaseWorkBuffers() {
        input = FloatBuffer.allocate(0)
        output = FloatBuffer.allocate(0)
        pixels = ByteArray(0)
        channel = FloatArray(0)
    }

    override fun close() {
        session.close()
        releaseWorkBuffers()
    }
}
