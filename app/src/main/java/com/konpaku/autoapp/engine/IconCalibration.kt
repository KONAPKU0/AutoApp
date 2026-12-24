package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.vision.*
import kotlin.math.abs

/** A failed lookup may change how an existing icon is weighed, never what the step does. */
internal fun Step.canCalibrateIcon(): Boolean {
    val anchor = templateBox ?: return false
    return kind == Kind.TAP_IMAGE && imageGroup == null && image.isNotBlank() && before.isNotBlank() && region != null &&
        verifyResult && outcome != null && otherwiseText.isEmpty() && otherwiseImage.isEmpty() &&
        reviewHint == null && !enhance.autoMaskDisabled && (enhance.mask.isEmpty() || enhance.weighted) &&
        x in anchor.left until anchor.right && y in anchor.top until anchor.bottom &&
        !Safety.blocked(name) && !Safety.blocked(text) && !Safety.approval(text) &&
        !consequential.containsMatchIn(normalized(text + name))
}

/** An explicit negative remains an active veto, never a source for live auto-repair. */
internal fun Step.canCollectIcon(): Boolean {
    val group = imageGroup ?: return canCalibrateIcon()
    return group.box == templateBox && group.extra.isEmpty() && group.anchor == null &&
        group.negative.isNotEmpty() && copy(imageGroup = null).canCalibrateIcon()
}

private val attendanceIntro = Regex("^(累计|累計|连续|連續)登[录錄入陆陸](?=[0-9]{1,3}天)")

/** An attendance caption elsewhere on an event banner is context, never a tap target.
 * Retain any suffix (including payment, login or verification prompts) and check the
 * unmodified page first. Does not change the filters for cloud requests or actions. */
internal fun iconContext(raw:String):String {
    val label=normalized(raw)
    return when (label) {
        "登录即领", "登錄即領", "登入即領" -> "活动奖励"
        else -> attendanceIntro.replaceFirst(label,"累计出勤")
    }
}

internal fun safeIconPage(labels: List<Label>, x: Int, y: Int): Boolean {
    val near = Rect(x - 56, y - 32, x + 56, y + 32)
    val words=labels.map { it.text }
    if (Safety.screenWarning(words)) return false
    val context=labels.map { if (Rect.intersects(near,it.box)) it.text else iconContext(it.text) }
    return !Suggestions.privateScreen(context) && context.none(Safety::blocked) &&
        labels.none { isLoadingLabel(it.text) || Safety.approval(it.text) ||
            (Rect.intersects(near, it.box) && consequential.containsMatchIn(normalized(it.text))) }
}

private fun difference(a: Int, b: Int) = maxOf(abs((a and 255) - (b and 255)),
    abs(((a ushr 8) and 255) - ((b ushr 8) and 255)), abs(((a ushr 16) and 255) - ((b ushr 16) and 255)))

/** The stored mask might suppress a changing badge. Check the original, unfiltered
 * centre before accepting even a perfect weighted match. Never supply coordinates. */
internal fun sameIconState(template: Bitmap, frame: Bitmap, box: Rect): Boolean {
    if (box.left < 0 || box.top < 0 || box.right > frame.width || box.bottom > frame.height || box.isEmpty)
        return false
    val state = IconStateEvidence()
    for (i in 8..16) for (j in 8..16) {
        val a = template.getPixel(template.width * i / 24,template.height * j / 24)
        val b = frame.getPixel(box.left + box.width() * i / 24,box.top + box.height() * j / 24)
        state.observe(a,b)
    }
    return state.preserved()
}

/** An unfamiliar static badge inside an unchanged border is not evidence of animation.
 * Check the centre and press area in the original pixels, including those a new mask hides. */
internal fun Step.sameCore(source: Bitmap, live: Bitmap, dx: Int, dy: Int, mask: MaskGrid): Boolean {
    val box = requireNotNull(templateBox)
    val w = box.right - box.left
    val h = box.bottom - box.top
    if (box.left + dx < 0 || box.top + dy < 0 || box.right + dx > live.width || box.bottom + dy > live.height)
        return false
    fun stable(cx: Int, cy: Int): Boolean {
        var kept = 0
        var similar = 0
        val state = IconStateEvidence()
        for (i in -4..4) for (j in -4..4) {
            val col = (cx + i * w / 24).coerceIn(box.left, box.right - 1)
            val row = (cy + j * h / 24).coerceIn(box.top, box.bottom - 1)
            val index = ((row - box.top) * MaskGrid.HEIGHT / h) * MaskGrid.WIDTH +
                (col - box.left) * MaskGrid.WIDTH / w
            if (!mask.masked(index)) kept++
            val before = source.getPixel(col,row)
            val now = live.getPixel(col + dx,row + dy)
            state.observe(before, now)
            if (difference(before, now) <= 42) similar++
        }
        return kept >= 41 && similar >= 70 && state.preserved()
    }
    return stable(box.left + w / 2, box.top + h / 2) && stable(x,y)
}

internal fun movingBackground(first: Bitmap, frame: Bitmap, a: Rect, b: Rect, mask: MaskGrid): Boolean {
    var moving = 0
    for (row in 0 until 16) for (col in 0 until 24) {
        val x = (2 * col + 1) * a.width() / 48
        val y = (2 * row + 1) * a.height() / 32
        val cell = (y * MaskGrid.HEIGHT / a.height()) * MaskGrid.WIDTH + x * MaskGrid.WIDTH / a.width()
        if (mask.masked(cell) && difference(first.getPixel(a.left + x, a.top + y),
                frame.getPixel(b.left + x, b.top + y)) >= 25 && ++moving >= 12) return true
    }
    return false
}

/** Require recognizable structure away from the icon, spread over several screen regions.
 * Flat fill and letterboxing do not count as landmarks. */
internal fun sameIconPage(before: Bitmap, frame: Bitmap, exclude: Region): Boolean {
    if (before.width != frame.width || before.height != frame.height) return false
    val width = before.width
    val height = before.height
    if (width < 96 || height < 64) return false
    var anchors = 0
    var matches = 0
    var quadrants = 0
    fun distance(a: Int, b: Int) = abs((a and 255) - (b and 255)) +
        abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) +
        abs(((a ushr 16) and 255) - ((b ushr 16) and 255))
    for (j in 0 until 8) for (i in 0 until 12) {
        val x = (2 * i + 1) * width / 24
        val y = (2 * j + 1) * height / 16
        if (x in exclude.left - 8..exclude.right + 8 && y in exclude.top - 8..exclude.bottom + 8) continue
        val center = before.getPixel(x, y)
        var texture = 0
        var similar = 0
        for (oy in -3..3 step 3) for (ox in -3..3 step 3) {
            val pixel = before.getPixel(x + ox, y + oy)
            if (distance(center, pixel) > 95) texture++
            if (distance(pixel, frame.getPixel(x + ox, y + oy)) <= 68) similar++
        }
        if (texture < 2) continue
        anchors++
        if (similar >= 8) {
            matches++
            quadrants = quadrants or (1 shl (i / 6 + 2 * (j / 4)))
        }
    }
    return matches >= 5 && quadrants.countOneBits() >= 2 && matches * 5 >= anchors * 3
}

/** Lifetime is a single lookup. Only the first missed observation is retained in memory. */
internal class IconCalibration(
    private val script: Script, private val step: Step, private val store: Store, private val vision: Vision,
    private val prepared: Enhancement? = null,
) {
    private var prior: ByteArray? = null
    private var attempts = 0
    private val remembered by lazy { store.recalledIcon(script, step) }
    private var candidate: Enhancement? = null

    fun confirms(frame: Bitmap, hit: Hit, settings: Enhancement): Boolean {
        val before = BitmapFactory.decodeFile(store.file(script, step.before).path) ?: return false
        return try {
            sameIconPage(before, frame, requireNotNull(step.templateBox)) &&
                step.sameCore(before, frame, hit.x - step.x, hit.y - step.y, MaskGrid.decode(settings.mask))
        } finally { before.recycle() }
    }

    fun propose(frame: Bitmap, bytes: ByteArray, labels: List<Label>): Step? {
        if (prepared == null && !step.canCalibrateIcon() || prepared != null && !step.eligibleForOptimization() ||
            !safeIconPage(labels, step.x, step.y)) return null
        val old = prior
        prior = bytes
        if (old == null || attempts >= 2) return null
        val box = requireNotNull(step.templateBox)
        val search = requireNotNull(step.region)
        val before = BitmapFactory.decodeFile(store.file(script, step.before).path) ?: return null
        val samples = mutableListOf<Bitmap>()
        try {
            if (!sameIconPage(before, frame, box)) return null
            val first = BitmapFactory.decodeByteArray(old, 0, old.size) ?: return null
            samples += first
            if (!sameIconPage(before, first, box)) return null
            // Transitions shouldn't use up either attempt before the target page has appeared.
            attempts++
            val minimum = maxOf(.92f, step.threshold)
            // A manually supplied image may have no correspondence to the stored screenshot.
            val template = BitmapFactory.decodeFile(store.file(script, step.image).path) ?: return null
            try {
                if (template.width != box.right - box.left || template.height != box.bottom - box.top) return null
                val roi = Rect(search.left, search.top, search.right, search.bottom)
                val original = vision.match(before, template, roi) ?: return null
                if (original.score < .96f || original.box.left != box.left || original.box.top != box.top) return null
                fun fits(settings: Enhancement, requireMotion: Boolean = false): Boolean {
                    val mask = MaskGrid.decode(settings.mask)
                    var firstBox: Rect? = null
                    for (image in samples + frame) {
                        val match = vision.matchEnhanced(image, template, roi, settings) ?: return false
                        val dx = match.box.left - box.left
                        val dy = match.box.top - box.top
                        if (!match.score.isFinite() || match.score < minimum ||
                            match.secondScore >= match.score - .055f ||
                            abs(dx) > 6 || abs(dy) > 6 || !step.sameCore(before, image, dx, dy, mask)) return false
                        if (image === first) firstBox = match.box
                        if (image === frame && requireMotion &&
                            !movingBackground(first, frame, requireNotNull(firstBox), match.box, mask)) return false
                    }
                    return true
                }
                // An opted-in optimization may only use the exact mask validated offline.
                // It cannot generate a different mask from the current live scene.
                val saved = prepared ?: candidate ?: remembered
                val profile = if (saved != null && fits(saved)) saved else {
                    if (prepared != null) return null
                    for (file in store.iconSamples(script, step)) {
                        val sample = BitmapFactory.decodeFile(file.path) ?: continue
                        if (sameIconPage(before, sample, box)) samples += sample else sample.recycle()
                    }
                    val generated = vision.optimizeIcon(before, box, samples + frame, search, step.enhance, minimum)
                        ?: return null
                    if (!generated.unique || generated.scores.size != samples.size + 2 ||
                        !fits(generated.settings, requireMotion = true)) return null
                    generated.settings
                }
                candidate = profile
                return step.copy(enhance = profile, threshold = minimum, allowRetry = false)
            } finally { template.recycle() }
        } finally {
            samples.forEach { it.recycle() }
            before.recycle()
        }
    }
}
