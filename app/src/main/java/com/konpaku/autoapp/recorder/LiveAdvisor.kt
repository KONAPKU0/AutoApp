package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.ai.AssistOptions
import com.konpaku.autoapp.ai.LiveChoice
import com.konpaku.autoapp.ai.LiveHint
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.ai.compactLabel
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.vision.recommendOcr
import com.konpaku.autoapp.vision.suggestMask
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Isolated local analysis. At most one queued request. No network, disk writes or injected input. */
internal class LiveAdvisor(
    private val game: Game, private val vision: Vision, private val options: AssistOptions
) {
    private class Check(
        val epoch: Long, val index: Int, val step: Step?, val frame: CapturedFrame,
        val earlier: CapturedFrame? = null,
    )
    private val requests = Channel<Check>(Channel.CONFLATED)
    private val generation = AtomicLong()
    private val answers = mutableMapOf<Int, LiveChoice>()
    private val deferred = mutableMapOf<Int, Pair<LiveHint, ReviewSource>>()
    private val pending = MutableStateFlow<LiveHint?>(null)
    val prompt = pending.asStateFlow()
    private var awaiting = -1
    private var answered = -1
    private val worker = CoroutineScope(Dispatchers.Default).launch {
        for (request in requests) {
            if (request.epoch != generation.get()) continue
            try {
                val frame = decode(request.frame) ?: continue
                try {
                    val hint = if (request.step == null) checkLoading(request.index, frame)
                        else inspect(request, request.step, frame)
                    if (hint != null) publish(request.epoch, hint)
                } finally { frame.recycle() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Optional advice may fail without interrupting recording.
            }
        }
    }

    @Synchronized private fun publish(epoch: Long, hint: LiveHint) {
        if (epoch == generation.get() && answered != hint.index && pending.value == null)
            pending.value = hint
    }

    @Synchronized fun clear(source: ReviewSource = ReviewSource.NEXT_ACTION) {
        generation.incrementAndGet()
        pending.value?.let { dismiss(it, source) }
        awaiting = -1
    }

    @Synchronized fun tap(index: Int, step: Step, frame: CapturedFrame, prior: CapturedFrame?) {
        if (step.kind != Kind.TAP) return
        awaiting = index
        requests.trySend(Check(generation.get(), index, step, frame, prior))
    }

    @Synchronized fun checkAfter(index: Int, frame: CapturedFrame) {
        if (awaiting != index) return
        awaiting = -1
        if (pending.value == null && answered != index)
            requests.trySend(Check(generation.get(), index, null, frame))
    }

    @Synchronized fun choose(hint: LiveHint, choice: LiveChoice?) {
        if (pending.value !== hint) return
        if (choice != null && choice in hint.choices) answers[hint.index] = choice
        pending.value = null
        answered = hint.index
    }

    fun autoCollects(hint: LiveHint) = options.collectMissed && hint.needsReview

    fun defer(hint: LiveHint) = dismiss(hint, ReviewSource.MANUAL)

    fun expire(hint: LiveHint) = dismiss(hint, ReviewSource.TIMEOUT)

    // Explicit choices, including "ignore", bypass this path. A late timer must never
    // collect a prompt that has since been answered or replaced.
    @Synchronized private fun dismiss(hint: LiveHint, source: ReviewSource): Boolean {
        if (pending.value !== hint) return false
        if (source == ReviewSource.MANUAL || autoCollects(hint))
            deferred[hint.index] = hint to source
        choose(hint, null)
        return true
    }

    fun stop() {
        clear(ReviewSource.RECORDING_END)
        requests.cancel()
        worker.cancel()
    }

    /** Preserve the raw recording on disk. Apply explicit choices only to the working script. */
    fun selected(raw: Script, store: Store): Script = raw.copy(steps = raw.steps.mapIndexed { i, step ->
        deferred[i]?.let { (hint, source) ->
            return@mapIndexed step.copy(reviewHint = hint.persist(raw, store, source))
        }
        val choice = answers[i] ?: return@mapIndexed step
        val image = choice.template?.let {
            val name = "chosen-$i.png"
            store.snapshot(raw,name,it)
            name
        }
        step.copy(
            name = if (image == null) "点击「${choice.text}」" else "点击图标 ${i + 1}",
            kind = if (image == null) Kind.TAP_TEXT else Kind.TAP_IMAGE,
            text = choice.text, image = image.orEmpty(), region = choice.area, templateBox = choice.box,
            threshold = .90f, fuzzy = choice.fuzzy, enhance = choice.enhance,
            delayMs = minOf(step.delayMs, 300L),
            timeoutMs = maxOf(step.timeoutMs, if (i == 0) 120_000L else 15_000L, step.delayMs * 2).coerceAtMost(3_600_000L),
            manual = true, allowRetry = false,
        )
    })

    private fun decode(frame: CapturedFrame): Bitmap? {
        val image = BitmapFactory.decodeByteArray(frame.jpeg,0,frame.jpeg.size) ?: return null
        if (image.width == game.width && image.height == game.height) return image
        image.recycle()
        return null
    }

    private fun checkLoading(index: Int, frame: Bitmap): LiveHint? {
        val labels = vision.read(frame).map { it.text }
        return if (labels.any(::isLoadingLabel))
            LiveHint(index, "仍在加载，建议等页面就绪再操作。录完可在检查页切换画面。", needsReview = true)
        else null
    }

    private suspend fun inspect(request: Check, step: Step, frame: Bitmap): LiveHint? {
        val x = step.x
        val y = step.y
        val bounds = Rect(maxOf(0,x-108),maxOf(0,y-52),minOf(game.width,x+108),minOf(game.height,y+52))
        if (bounds.width() < 16 || bounds.height() < 10) return null
        val labels = vision.read(frame)
        if (request.epoch != generation.get() || Suggestions.privateScreen(labels.map { it.text })) return null
        if (labels.any { isLoadingLabel(it.text) })
            return LiveHint(request.index, "点击时页面仍在加载，请在录完后核对这一步的实际结果。", needsReview = true)
        val area = Region(bounds.left,bounds.top,bounds.right,bounds.bottom)
        val focus = Rect(x-16,y-12,x+16,y+12)
        fun read(config: Enhancement) =
            (if (config.filtersActive) vision.readEnhanced(frame,bounds,config) else labels)
            .filter { Rect.intersects(it.box,focus) }.minByOrNull {
                abs(it.box.centerX()-x)+abs(it.box.centerY()-y)
            }
        var settings = Enhancement()
        var hit = read(settings)
        if (request.epoch != generation.get()) return null
        if (options.enhance && (hit?.score ?: 0f) < .80f) {
            val crop = Bitmap.createBitmap(frame,bounds.left,bounds.top,bounds.width(),bounds.height())
            try {
                val improved = vision.recommendOcr(crop, quick=true)?.second
                if (improved != null && request.epoch == generation.get()) {
                    val alternative = read(improved)
                    if ((alternative?.score ?: 0f) > (hit?.score ?: 0f)) {
                        settings = improved
                        hit = alternative
                    }
                }
            } finally { if (crop !== frame) crop.recycle() }
        }
        val label = hit?.text.orEmpty()
        if (request.epoch != generation.get() || Suggestions.privateScreen(listOf(label)) ||
            Safety.blocked(label) || Safety.approval(label) || isLoadingLabel(label)) return null
        val words = Suggestions.gameLabel(label)
        val compact = compactLabel(words)?.takeUnless { isLoadingLabel(it) || Safety.approval(it) ||
            Safety.screenWarning(listOf(it)) }
        val choices = mutableListOf<LiveChoice>()
        if (words.isNotEmpty() && (hit?.score ?: 0f) >= .70f) {
            if (compact != null) choices += LiveChoice("包含「$compact」",area,settings,text=compact,fuzzy=true)
            choices += LiveChoice(if (settings.filtersActive) "增强文字" else "保留全文",area,settings,text=words)
        }
        val uncertain = (hit?.score ?: 0f) < .80f || choices.isEmpty()
        val image = if (uncertain || compact != null || options.eachTap || options.mask)
            imageOption(request, step, frame) else null
        if (image != null) choices += image
        val reason = when {
            compact != null -> "识别到「$words」，可以仅匹配固定文字"
            settings.filtersActive && words.isNotEmpty() -> "局部增强读到「$words」"
            image?.enhance?.mask?.isNotEmpty() == true -> "按钮局部在变化，可遮住动态区域"
            uncertain -> "文字识别不清，可在录完后核对原图"
            options.eachTap -> "已读到「$words」"
            else -> return null
        }
        return LiveHint(request.index, reason, choices, needsReview = uncertain)
    }

    private fun imageOption(request: Check, step: Step, frame: Bitmap): LiveChoice? {
        val icon = vision.cropTarget(frame, step.x, step.y)
        try {
            val x = (step.x-icon.width/2).coerceIn(0,frame.width-icon.width)
            val y = (step.y-icon.height/2).coerceIn(0,frame.height-icon.height)
            val box = Region(x,y,x+icon.width,y+icon.height)
            val area = box.padded(game)
            val bounds = Rect(area.left,area.top,area.right,area.bottom)
            var settings = Enhancement()
            val past = request.earlier
            // Only two pre-touch samples on a visually consistent page may suggest a mask.
            if (options.mask && past != null && compatibleSamples(past,request.frame)) {
                val old = decode(past)
                if (old != null) try {
                    val tile = vision.cropTarget(old, step.x, step.y)
                    try {
                        val mask = runCatching { suggestMask(icon,listOf(tile)) }.getOrDefault("")
                        if (mask.isNotEmpty()) settings = Enhancement(mask=mask)
                    } finally { tile.recycle() }
                } finally { old.recycle() }
            }
            val result = vision.matchEnhanced(frame,icon,bounds,settings) ?: return null
            if (result.score < .90f || abs(result.box.left-x)>4 || abs(result.box.top-y)>4) return null
            val out = ByteArrayOutputStream()
            if (!icon.compress(Bitmap.CompressFormat.PNG,100,out)) return null
            return LiveChoice(if (settings.mask.isBlank()) "改用图片" else "用遮罩图片",
                area,settings,box=box,template=out.toByteArray())
        } finally { icon.recycle() }
    }
}

/** Write PNGs only when finalizing, alongside the other working script assets. */
internal fun LiveHint.persist(script: Script, store: Store, source: ReviewSource = ReviewSource.MANUAL): ReviewHint =
    ReviewHint(detail, choices.map { choice ->
        val image = choice.template?.let { bytes ->
            "review-${UUID.randomUUID()}.png".also { store.snapshot(script, it, bytes) }
        }
        ReviewChoice(
            caption = choice.caption, area = choice.area, enhance = choice.enhance, text = choice.text,
            box = choice.box, image = image.orEmpty(), fuzzy = choice.fuzzy,
        )
    }, source)

internal fun compatibleSamples(old: CapturedFrame, current: CapturedFrame): Boolean {
    if (current.time - old.time !in 80L..650L || old.pixels.size != current.pixels.size ||
        old.pixels.isEmpty()) return false
    val different = old.pixels.indices.count {
        val a = old.pixels[it]
        val b = current.pixels[it]
        abs((a and 255) - (b and 255)) +
            abs((a ushr 8 and 255) - (b ushr 8 and 255)) +
            abs((a ushr 16 and 255) - (b ushr 16 and 255)) > 66
    }
    return different * 20 <= old.pixels.size
}
