package com.konpaku.autoapp.recorder

import android.graphics.BitmapFactory
import android.os.SystemClock
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.device.IGameDevice
import java.util.ArrayDeque
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Observes preview input, never injects it. Binder, JPEG decoding and disk I/O run off the UI thread.
 * Freeze the frame before each DOWN. Keep the first apparently settled frame after UP as a
 * witness for the next DOWN. If there is no next DOWN, keep the latest frame at finish instead.
 */
class Recorder(
    private val game: Game,
    private val device: IGameDevice,
    private val store: Store,
    private val onIssue: (String) -> Unit = {},
) {
    private data class Frame(val time: Long, val jpeg: ByteArray, val pixels: IntArray)

    private val draft = Script(game, "", emptyList())
    private val steps = mutableListOf<Step>()
    private val gestures = Gestures()
    private val writes = ArrayDeque<Pair<String, ByteArray>>()
    private var sampler: Job? = null
    private var latest: Frame? = null
    private var before: Frame? = null
    private var pendingSince: Long? = null
    private var settled: Frame? = null
    private var error: Throwable? = null
    @Volatile private var accepting = false
    @Volatile private var finishing = false
    val size: Int get() = synchronized(this) { steps.size }

    @Synchronized
    fun start() {
        check(sampler == null)
        accepting = true
        sampler = CoroutineScope(Dispatchers.IO).launch {
            try {
                var misses = 0
                while (isActive) {
                    if (accepting || finishing) {
                        val time = SystemClock.uptimeMillis()
                        val bytes = runCatching {
                            if (device.valid(game.pkg)) device.frame() else null
                        }.getOrNull()
                        if (bytes != null && bytes.isEmpty()) {
                            if (accepting) {
                                pause()
                                onIssue("登录或支付页面已暂停录制，请手动完成后再继续")
                            }
                            delay(140)
                            continue
                        }
                        val frame = bytes?.let { sample(time, it) }
                        if (frame != null) {
                            misses = 0
                            acceptFrame(frame)
                        } else if (++misses >= 4 && accepting) {
                            pause()
                            misses = 0
                            onIssue("游戏画面丢失，录制已暂停")
                        }
                    }
                    flush()
                    delay(140)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(this@Recorder) { error = e; accepting = false }
                onIssue("无法保存录制素材")
            }
        }
    }

    @Synchronized
    fun touch(action: Int, x: Int, y: Int, contact: Int) {
        if (!accepting || finishing) return
        val now = SystemClock.uptimeMillis()
        if (action == 0 && !gestures.touching) {
            completeAfter()
            before = latest?.takeIf { now - it.time <= 900 }
        }
        val step = gestures.feed(action, x, y, contact, now) ?: return
        val filename = before?.let {
            val name = "before-${steps.size}.jpg"
            writes.add(name to it.jpeg)
            name
        }.orEmpty()
        steps += step.copy(before = filename)
        before = null
        pendingSince = now
    }

    @Synchronized
    fun pause() {
        accepting = false
        completeAfter(last = true)
        if (steps.isNotEmpty()) steps[steps.lastIndex] = steps.last().copy(breakAfter = true)
        gestures.reset()
        before = null
        latest = null
    }

    @Synchronized
    fun resume() {
        if (!finishing && error == null && sampler?.isActive == true) accepting = true
    }

    @Synchronized
    fun cancel() {
        if (finishing) return
        finishing = true
        pause()
        writes.clear()
        sampler?.apply {
            invokeOnCompletion { CoroutineScope(Dispatchers.IO).launch { store.delete(draft) } }
            cancel()
        }
    }

    suspend fun finish(name: String): Script = withContext(Dispatchers.IO) {
        synchronized(this@Recorder) {
            check(!finishing)
            accepting = false
            finishing = true
            gestures.reset()
        }
        try {
            withTimeoutOrNull(1_650) {
                while (synchronized(this@Recorder) { pendingSince != null && settled == null && error == null }) delay(60)
            }
        } finally {
            sampler?.cancelAndJoin()
        }
        synchronized(this@Recorder) {
            error?.let { throw it }
            completeAfter(last = true)
            latest = null
            before = null
        }
        flush()
        val result = draft.copy(name = name, steps = steps.toList())
        if (steps.isNotEmpty()) store.saveRaw(result)
        result
    }

    private fun flush() {
        while (true) {
            val (name, bytes) = synchronized(this) { writes.pollFirst() } ?: return
            store.snapshot(draft, name, bytes)
        }
    }

    @Synchronized
    private fun acceptFrame(frame: Frame) {
        if (!accepting && !finishing) return
        val prev = latest
        latest = frame
        val at = pendingSince ?: return
        if (settled != null) return
        if (frame.time - at >= 1_400 ||
            (frame.time - at >= 280 && prev != null && prev.time > at && similar(prev.pixels, frame.pixels))) {
            settled = frame
        }
    }

    /** Called only while holding the recorder lock. */
    private fun completeAfter(last: Boolean = false) {
        val at = pendingSince ?: return
        pendingSince = null
        val first = settled
        settled = null
        val frame = (if (last) latest else first ?: latest)?.takeIf { it.time > at } ?: return
        val index = steps.lastIndex
        val name = "after-$index.jpg"
        writes.add(name to frame.jpeg)
        steps[index] = steps[index].copy(after = name)
    }

    private fun sample(time: Long, jpeg: ByteArray): Frame? {
        val opts = BitmapFactory.Options().apply { inSampleSize = 32 }
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        bitmap.recycle()
        return Frame(time, jpeg, pixels)
    }

    private fun similar(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size || a.isEmpty()) return false
        // Green is a cheap luminance proxy. Sampling a thumbnail avoids retaining a full bitmap.
        var diff = 0
        for (i in a.indices) diff += abs(((a[i] shr 8) and 255) - ((b[i] shr 8) and 255))
        return diff < a.size * 9
    }
}
