package com.konpaku.autoapp.recorder

import android.os.SystemClock
import com.konpaku.autoapp.ai.AssistOptions
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.ReviewSource
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.device.IGameDevice
import java.util.ArrayDeque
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
 * Keep observing after UP. A stationary screen can still be a transition or a frozen game.
 */
class Recorder(
    private val game: Game,
    private val device: IGameDevice,
    private val store: Store,
    private val onIssue: (String) -> Unit = {},
) {
    private val draft = Script(game, "", emptyList())
    private val steps = mutableListOf<Step>()
    private val gestures = Gestures()
    private val writes = ArrayDeque<Pair<String, ByteArray>>()
    private var sampler: Job? = null
    private var latest: CapturedFrame? = null
    private var before: CapturedFrame? = null
    internal var iconSamples: IconSamples? = null
        private set
    private var witnesses: List<CapturedFrame> = emptyList()
    internal var advisor: LiveAdvisor? = null
        private set

    internal fun assist(vision: Vision, options: AssistOptions) {
        check(sampler == null && advisor == null && iconSamples == null)
        if (options.mask || options.review) iconSamples = IconSamples()
        if (options.realtime) advisor = LiveAdvisor(game, vision, options)
    }

    private var timeline: FrameTimeline? = null
    private var epoch = 0
    private var error: Throwable? = null
    @Volatile private var accepting = false
    @Volatile private var finishing = false
    val size: Int get() = synchronized(this) { steps.size }

    @Synchronized internal fun canWaitForTarget(): Boolean =
        accepting && !finishing && !gestures.touching && timeline != null

    @Synchronized internal fun freezeTarget(since: Long): Boolean {
        if (!targetCaptured(since)) return false
        // Commit the pair the user saw instead of waiting through the next animation.
        completeAfter()
        return true
    }

    @Synchronized internal fun targetCaptured(since: Long): Boolean =
        accepting && !finishing && timeline?.capturedPair(since,SystemClock.uptimeMillis()) == true

    @Synchronized fun undoLast(): Boolean {
        if (finishing || gestures.touching || steps.isEmpty()) return false
        epoch++
        val index = steps.lastIndex
        advisor?.forget(index)
        iconSamples?.take(index)
        iconSamples?.clearWindow()
        timeline = null
        witnesses = emptyList()
        if (!accepting) latest = null
        before = null
        gestures.reset()
        steps.removeAt(index)
        // The preceding step and replacement may be separated by an unrecorded navigation.
        if (steps.isNotEmpty()) steps[steps.lastIndex] = steps.last().copy(breakAfter=true)
        return true
    }

    @Synchronized fun flagLastTap(): Int {
        val step = steps.lastOrNull() ?: return 0
        if (step.kind != Kind.TAP) return 0
        steps[steps.lastIndex] = step.copy(reviewHint = step.reviewHint ?:
            com.konpaku.autoapp.data.ReviewHint("录制时标记了这次点击，请核对目标和结果"))
        return steps.size
    }

    @Synchronized
    fun start() {
        check(sampler == null)
        accepting = true
        sampler = CoroutineScope(Dispatchers.IO).launch {
            try {
                var misses = 0
                while (isActive) {
                    val generation = synchronized(this@Recorder) { epoch }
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
                        val frame = bytes?.let { captureSample(time, it, game, iconSamples!=null && !finishing) }
                        if (frame != null) {
                            misses = 0
                            acceptFrame(frame, generation)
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
        if (action==3) {
            epoch++
            iconSamples?.clearWindow()
            before=null
            latest=null
            witnesses=emptyList()
            advisor?.clear()
        }
        if (action == 0 && !gestures.touching && contact in 0..15) {
            epoch++ // Ignore an in-flight capture that began on the other side of DOWN.
            advisor?.clear()
            completeAfter()
            before = latest?.takeIf { now - it.time <= 900 }
            witnesses = iconSamples?.drain(before,x,y).orEmpty()
            latest = null
        }
        val step = gestures.feed(action, x, y, contact, now) ?: return
        epoch++ // A press highlight captured while the finger was down is not a new target.
        latest=null
        val filename = before?.let {
            val name = "before-${steps.size}.jpg"
            writes.add(name to it.jpeg)
            name
        }.orEmpty()
        steps += step.copy(before = filename)
        if (step.kind == Kind.TAP) before?.let {
            iconSamples?.keep(steps.lastIndex, witnesses)
            advisor?.tap(steps.lastIndex, step, it, witnesses)
        }
        witnesses = emptyList()
        timeline = FrameTimeline(now, before?.pixels)
        before = null
    }

    @Synchronized
    fun pause() {
        accepting = false
        epoch++
        advisor?.clear(ReviewSource.PAUSE)
        iconSamples?.clearWindow()
        witnesses = emptyList()
        completeAfter()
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
        advisor?.stop()
        iconSamples?.clear()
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
            advisor?.stop()
            iconSamples?.clearWindow()
            witnesses = emptyList()
            gestures.reset()
        }
        try {
            withTimeoutOrNull(3_100) {
                while (synchronized(this@Recorder) { timeline?.readyToFinish() == false && error == null }) delay(60)
            }
        } finally {
            sampler?.cancelAndJoin()
        }
        synchronized(this@Recorder) {
            error?.let { throw it }
            completeAfter()
            latest = null
            before = null
        }
        flush()
        val result = draft.copy(name = name, steps = steps.toList())
        if (steps.isNotEmpty()) store.saveRaw(result)
        val timed = result.withRecordedTimeouts()
        advisor?.selected(timed, store) ?: timed
    }

    private fun flush() {
        while (true) {
            val (name, bytes) = synchronized(this) { writes.pollFirst() } ?: return
            store.snapshot(draft, name, bytes)
        }
    }

    @Synchronized
    private fun acceptFrame(frame: CapturedFrame, generation: Int) {
        if (generation != epoch || (!accepting && !finishing)) return
        if (gestures.touching) return
        val start = timeline?.started
        if (frame.time <= (start ?: 0L)) return
        if (accepting) {
            iconSamples?.let {
                it.offer(frame)
                advisor?.observeSamples(it,frame)
            }
        }
        latest = frame
        timeline?.offer(frame)
        if (accepting && start != null && frame.time - start >= 1_300L)
            advisor?.checkAfter(steps.lastIndex, frame, timeline?.littleFeedback() == true)
    }

    /** Called only while holding the recorder lock. */
    private fun completeAfter() {
        val history = timeline ?: return
        timeline = null
        val frame = history.latest ?: return
        val index = steps.lastIndex
        val earlier = history.earlier().map { sample ->
            val key = "frame-$index-${sample.time - history.started}.jpg"
            writes.add(key to sample.jpeg)
            key
        }
        val name = "after-$index-${frame.time - history.started}.jpg"
        writes.add(name to frame.jpeg)
        steps[index] = steps[index].copy(after = name, frames = earlier)
    }

}
