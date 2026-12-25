package com.konpaku.autoapp.device

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/** The producer owns sequence numbers. Equal pixels on different frames are valid. */
internal data class FrameStamp(val session: Long, val number: Long, val arrivedMs: Long) {
    fun follows(old: FrameStamp?) = old == null || (session == old.session && number > old.number)
}

internal data class FrameSample(val bytes: ByteArray, val stamp: FrameStamp, val localOnly: Boolean)

internal fun IGameDevice.sample(pkg: String = ""): FrameSample? {
    val meta = LongArray(4)
    val bytes = snapshot(pkg, meta) ?: return null
    return FrameSample(bytes, FrameStamp(meta[0],meta[1],meta[2]),meta[3] != 0L)
}

/** Diagnostics and instrumentation supply a new synthetic observation per call. */
internal abstract class SimulatedFrameDevice : IGameDevice.Stub() {
    private val number = AtomicLong()
    override fun snapshot(pkg: String, stamp: LongArray): ByteArray? {
        val image = frame() ?: return null
        stamp[0] = 1
        stamp[1] = number.incrementAndGet()
        stamp[2] = SystemClock.uptimeMillis()
        stamp[3] = if (image.isEmpty()) 1 else 0
        return if (image.isEmpty() && pkg.isNotBlank()) localFrame(pkg) else image
    }
}
