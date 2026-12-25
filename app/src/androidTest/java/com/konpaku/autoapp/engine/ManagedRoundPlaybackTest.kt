package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.device.SimulatedFrameDevice
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Managed playback through the real matcher, gesture loop and task ledger, in an isolated cache. */
class ManagedRoundPlaybackTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
    private val root = File(app.cacheDir, "managed-" + UUID.randomUUID())
    private val store = Store(root)
    private val day = LocalDate.of(2026, 6, 1)
    private val noon = day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()
    private val game = Game("example.rounds", "Demo", 520, 320)
    private val area = Region(40, 40, 144, 144)
    private val receipt = Outcome(image = "done.png", region = area)
    private val submit = Step("Submit", Kind.TAP_IMAGE, image = "ready.png", region = area, outcome = receipt)
    private val optional = Step("Optional", Kind.TAP_IMAGE, image = "absent.png", region = Region(360, 40, 464, 144),
        timeoutMs = 1_500, onTimeout = TimeoutAction.SKIP_STEP)
    private val gate = Step("Check", Kind.IF, region = area, image = "ready.png", otherwiseImage = "done.png",
        yes = listOf(Step("Ready", Kind.WAIT_IMAGE, image = "ready.png", region = area)),
        noExit = BranchExit(BranchAction.DELAY, 15))

    @After fun cleanup() { root.deleteRecursively() }

    private fun png(key: String, full: Boolean): ByteArray {
        val bitmap = Bitmap.createBitmap(if (full) game.width else 64, if (full) game.height else 64,
            Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(24, 28, 40))
            if (full) canvas.translate(60f, 60f)
            val paint = Paint().apply { color = Color.WHITE }
            val random = Random(key.hashCode())
            repeat(64) { i ->
                val x = (i % 8) * 8f
                val y = (i / 8) * 8f
                if (random.nextBoolean()) canvas.drawRect(x, y, x + 8, y + 8, paint)
            }
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private inner class Device : SimulatedFrameDevice() {
        private val ready = png("ready", true)
        private val done = png("done", true)
        var down = 0
        var up = 0
        var onUp: () -> Unit = {}
        var onReceipt: () -> Unit = {}
        override fun valid(pkg: String) = pkg == game.pkg
        override fun start(pkg: String, width: Int, height: Int, dpi: Int) = 2
        override fun stop() = Unit
        override fun preview(surface: Surface?) = Unit
        override fun destroy() = Unit
        override fun localFrame(pkg: String) = frame()
        override fun frame() = if (up == 0) ready else done.also { onReceipt() }
        override fun touch(action: Int, x: Int, y: Int, contact: Int): Boolean {
            if (action == 3) return true
            check(x in 60..123 && y in 60..123 && contact == 0)
            when (action) {
                0 -> check(++down == 1)
                1 -> { check(down == 1 && ++up == 1); onUp() }
                else -> error("Unexpected action $action")
            }
            return true
        }
    }

    private inner class Queue(steps: List<Step>, rounds: Int = 1, onStep: (String) -> Unit = {}) {
        val device = Device()
        val verified = mutableListOf<Int>()
        val ledger = DailyLedger(root) { noon }
        val record get() = ledger.snapshot.value.records.single()
        private val script = Script(game, "Test", steps)
        private val part = FlowPart(script.id, repeatCount = rounds)
        private val plan = FlowPlan(game, "Plan", parts = listOf(part))
        private val batch = BatchRun(plan, day, listOf(BatchItem(part, script, rounds)), mode = BatchMode.REMAINING)
        private val progress = BatchProgress(ledger, batch)
        val player: Player

        init {
            for (key in listOf("ready", "done", "absent")) store.snapshot(script, "$key.png", png(key, false))
            store.save(script)
            player = Player(device, app.vision, store, onProgress = { _, step, name ->
                progress.step(step)
                onStep(name)
            }, onPause = { error("Unexpected pause: $it") }, shouldRun = progress::mayBegin, onResult = ::end)
            player.batchGuard.managed = true
            player.onVerifiedRound = {
                verified += it
                ledger.verifiedRound(batch, progress.current, it)
            }
        }

        private fun end(index: Int, confirmed: Boolean, failure: String, step: Int, file: String, acted: Boolean) =
            progress.end(index, confirmed, failure, step, file, acted, player.skippedByRule,
                optionalSteps = player.optionalSteps, branch = player.branchReport)

        suspend fun play() = player.playQueue(batch.queue, progress::begin)
    }

    @Test fun optionalMissThenVerifiedRoundSurvivesDelayAtNextRoundEntry() = runBlocking {
        withTimeout(60_000) {
            val queue = Queue(listOf(gate, optional, submit), rounds = 3)
            queue.play()
            assertEquals(1, queue.player.optionalSteps)
            assertEquals(listOf(1), queue.verified)
            assertEquals(1, queue.device.down)
            assertEquals(1, queue.device.up)
            assertEquals(TaskState.SKIPPED, queue.record.state)
            assertEquals(1, queue.record.completedRounds)
            assertEquals(BranchAction.DELAY, queue.record.branchAction)
            assertEquals(noon.plusSeconds(900).toEpochMilli(), queue.record.retryAt)
        }
    }

    @Test fun delayedBranchAfterSubmissionRequiresReviewInsteadOfReplayingPrefix() = runBlocking {
        withTimeout(60_000) {
            val queue = Queue(listOf(submit, gate), rounds = 3)
            val result = queue.play()
            assertTrue(result, result.contains("核实"))
            assertEquals(1, queue.device.down)
            assertEquals(1, queue.device.up)
            assertTrue(queue.verified.isEmpty())
            assertNull(queue.player.branchReport)
            assertEquals(TaskState.REVIEW, queue.record.state)
            assertEquals(0, queue.record.completedRounds)
            assertEquals(0L, queue.record.retryAt)
        }
    }

    @Test fun pauseFromProgressBeforeLookup() = pauseAt(Pause.PROGRESS)
    @Test fun pauseAtDispatchBeforeDown() = pauseAt(Pause.BEFORE_DOWN)
    @Test fun pauseAfterUpResumesWithReceiptOnly() = pauseAt(Pause.AFTER_UP)

    @Test fun pauseOnFirstReceiptDoesNotRepeatSubmission() = pauseAt(Pause.CHECKING)
    @Test fun pauseAfterVerificationContinuesAtFollowingStep() = pauseAt(Pause.VERIFIED)

    private enum class Pause { PROGRESS, BEFORE_DOWN, AFTER_UP, CHECKING, VERIFIED }

    private fun pauseAt(point: Pause) = runBlocking {
        withTimeout(60_000) {
            val requested = CompletableDeferred<Unit>()
            lateinit var queue: Queue
            fun request(at: Pause) {
                if (point == at && !requested.isCompleted) {
                    queue.player.pause()
                    requested.complete(Unit)
                }
            }
            val after = Step("Following", Kind.WAIT_IMAGE, image="done.png",region=area)
            queue = Queue(if(point==Pause.VERIFIED) listOf(submit,after) else listOf(submit)) {
                if (it == submit.name) request(Pause.PROGRESS)
                if (it == after.name) request(Pause.VERIFIED)
            }
            queue.device.onReceipt = { request(Pause.CHECKING) }
            queue.player.batchGuard.currentGameDay = { request(Pause.BEFORE_DOWN); true }
            queue.device.onUp = { request(Pause.AFTER_UP) }
            val job = async { queue.play() }
            requested.await()
            queue.player.awaitPaused()
            assertFalse(job.isCompleted)
            val sent = point in setOf(Pause.AFTER_UP, Pause.CHECKING, Pause.VERIFIED)
            assertEquals(if (sent) 1 else 0, queue.device.down)
            assertEquals(if (sent) 1 else 0, queue.device.up)
            assertEquals(sent, queue.player.batchGuard.attemptedInput)
            queue.player.resume()
            assertEquals("已完成 1 段", job.await())
            assertEquals(TaskState.VERIFIED, queue.record.state)
            assertEquals(1, queue.device.down)
            assertEquals(1, queue.device.up)
        }
    }
}
