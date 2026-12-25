package com.konpaku.autoapp.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.ImageMarker
import com.konpaku.autoapp.data.ImageGroup
import com.konpaku.autoapp.data.Outcome
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.branchSide
import com.konpaku.autoapp.data.Store
import com.konpaku.autoapp.vision.Label
import com.konpaku.autoapp.vision.TemplateEvidence
import com.konpaku.autoapp.vision.Vision
import com.konpaku.autoapp.vision.LineCache
import kotlin.math.abs

internal data class Hit(val x: Int, val y: Int, val positive: Boolean = true, val approval: Boolean = false,
                        val page: Int? = null, val manualArrival:Boolean=false,
                        val reading: com.konpaku.autoapp.data.NumberReading? = null)
internal class ManualScreen(val maintenance: Boolean = false, update: Boolean = false) :
    IllegalStateException(when {
        maintenance -> "游戏维护中"
        update -> "检测到更新或资源下载，请手动处理"
        else -> "检测到登录、验证或付费提示，请手动处理"
    })

/** Matches a single screenshot. A null result means wait, never a negative assertion. */
internal class FrameMatcher(
    private val script: Script,
    private val store: Store,
    private val vision: Vision,
    private val lines: LineCache? = null,
    private val drafts: Map<String,ByteArray> = emptyMap(),
    private val inspectModel: Boolean = false,
    // Scoped to the first child of one confirmed task. Helpers and siblings cannot inherit it.
    internal val completionParent: Step? = null,
    private val verifyingTarget: Boolean = false,
    // Only explicit script steps (including editor previews) select this mode.
    // Recovery, automatic suggestions and global popup helpers retain their own checks.
    val scripted: Boolean = false,
) {
    internal val numbers = mutableMapOf<String, Int>()
    private val visual = VisualCheck(vision)
    internal var similarity: com.konpaku.autoapp.vision.IconSimilarity? = null
        private set
    internal var vetoed = false
        private set
    private var uncertainAbsence = false
    internal var evidence: Label? = null
        private set
    internal var matchCount = 0
        private set
    internal var testedImage: Label? = null
        private set

    private fun resetEvidence() {
        similarity = null
        vetoed = false
        uncertainAbsence = false
        evidence = null
        matchCount = 0
        testedImage = null
    }
    fun read(bitmap: Bitmap): List<Label> {
        val game = script.game
        check(bitmap.width == game.width && bitmap.height == game.height) { "分辨率与录制时不同" }
        val labels = vision.readFrame(bitmap, lines)
        if (scripted) return labels
        val words = labels.map { it.text }
        if (Safety.screenWarning(words)) throw ManualScreen(Safety.maintenanceOnly(words),Safety.requiresUpdate(words))
        return labels
    }

    fun find(step: Step, bitmap: Bitmap, labels: List<Label> = read(bitmap)): Hit? {
        resetEvidence()
        if (!scripted) step.kind.guardObservation { labels.any { Safety.approval(it.text) } }
        step.numberRule?.let { rule ->
            val raw = if (rule.source.isEmpty()) vision.quantity(bitmap, requireNotNull(step.region), rule.part)
                else numbers[rule.source]
            val reading = raw?.let(rule::evaluate) ?: return null
            return Hit(0, 0, positive = reading.yes, reading = reading)
        }
        step.completionGuard?.let { guard ->
            val active = step.observeCompletion(labels.statusWords()) ?: return null
            val seen = if (active) guard.action else guard.done
            return Hit(seen.x, seen.y, positive = active)
        }
        val region = (step.listSearch?.area ?: step.region)?.let { Rect(it.left, it.top, it.right, it.bottom) }
        if (step.modeChange()) {
            val after = requireNotNull(step.outcome)
            val both = labels.filter { region!!.contains(it.box.centerX(),it.box.centerY()) &&
                (matchesText(it.text,step.text) || matchesText(it.text,after.text)) }
            val mode = both.singleOrNull()?.takeIf { it.score >= .86f } ?: return null
            if (!scripted) check(labels.none { Safety.approval(it.text) }) { "出现了未录制的确认弹窗，请手动处理" }
            if (matchesText(mode.text,after.text)) {
                evidence = mode
                return Hit(mode.box.centerX(),mode.box.centerY(),positive=false)
            }
        }
        val target = when (step.kind) {
            Kind.IF -> {
                if (step.pageRoutes.isNotEmpty()) {
                    var disputed = false
                    val page = step.uniquePage {
                        val found = find(it, bitmap, labels)
                        disputed = disputed || vetoed
                        found != null
                    }
                    if (disputed) vetoed = true
                    if (page == null || disputed) return null
                    return Hit(0, 0, page = page)
                }
                val yes = findTarget(step, step.text, step.image, bitmap, labels, region)
                if (vetoed) return null
                val second = if (step.secondCondition == null) step else step.branchSide(true)
                val otherArea = second.region?.let { Rect(it.left, it.top, it.right, it.bottom) }
                val no = findTarget(second, step.otherwiseText, step.otherwiseImage, bitmap, labels, otherArea)
                    ?: step.alternate?.let { matchAlternate(it, bitmap) }
                    ?: step.variants.firstNotNullOfOrNull { matchAlternate(it, bitmap) }
                if (vetoed) return null
                check(yes == null || no == null) { "两个分支同时匹配，请核对画面" }
                return yes ?: no?.copy(positive = false)
            }
            Kind.WAIT_IMAGE -> findTarget(step, "", step.image, bitmap, labels, region)
                ?: if (vetoed || step.imageGroup?.requiresPrimary() == true) null else
                    step.alternate?.let { matchAlternate(it, bitmap) }
                        ?: step.variants.firstNotNullOfOrNull { matchAlternate(it, bitmap) }
            Kind.TAP_IMAGE -> findTarget(step, "", step.image, bitmap, labels, region)
            Kind.WAIT_TEXT -> findTarget(step, step.text, step.image, bitmap, labels, region)
                ?: if (vetoed || step.imageGroup?.requiresPrimary() == true) null else
                    step.variants.firstNotNullOfOrNull { matchAlternate(it, bitmap) }
            Kind.TAP_TEXT -> findTarget(step, step.text, step.image, bitmap, labels, region)
            else -> {
                if (scripted && step.kind == Kind.TAP) return Hit(step.x, step.y)
                // Recorded gestures also depend on the placement of their original target.
                check(step.before.isNotBlank()) { "缺少操作前画面，请在预览稳定后重新录制" }
                val reference = BitmapFactory.decodeFile(store.file(script, step.before).path)
                    ?: error("缺少录制画面")
                try {
                    if (!consistent(reference, bitmap) || !sameTarget(reference, bitmap, Hit(step.x, step.y))) return null
                } finally {
                    reference.recycle()
                }
                Hit(step.x, step.y)
            }
        } ?: run {
            if (!scripted) check(labels.none { Safety.approval(it.text) }) { "出现了未录制的确认弹窗，请手动处理" }
            // An entry button can disappear between observing it and dispatching a tap.
            // A known destination on the same frame is positive evidence to skip this tap.
            if (step.kind == Kind.TAP_IMAGE || step.kind == Kind.TAP_TEXT) {
                if (vetoed) return null
                return findTarget(step, step.otherwiseText, step.otherwiseImage, bitmap, labels, null)
                    ?.copy(positive = false)
            }
            return null
        }
        step.listSearch?.let { search ->
            val item = evidence?.box ?: return null
            val button = search.destination(item.centerX(),item.centerY(),labels.filter { it.score >= .76f }
                .map { ListWord(it.text,it.box.centerX(),it.box.centerY()) })
            if (button == null) vetoed = true // Do not scroll away from an item whose button is still loading.
            return button
        }
        if (!scripted && step.kind != Kind.WAIT_IMAGE && step.kind != Kind.WAIT_TEXT) {
            val near = Rect(target.x - 48, target.y - 24, target.x + 48, target.y + 24)
            check(!Safety.blocked(step.text) && !Safety.blockedDescription(step.name)) { "受限操作，请手动处理" }
            check(labels.none { Rect.intersects(it.box, near) && Safety.blocked(it.text) }) {
                "目标附近检测到敏感操作，请手动处理"
            }
            val approvals = labels.filter { Safety.approval(it.text) }
            if (approvals.isNotEmpty() || step.text.split('|').any(Safety::approval)) {
                val button = approvals.singleOrNull { Rect.intersects(it.box, near) }
                check(button != null && step.before.isNotBlank()) { "出现了未录制的确认弹窗，请手动处理" }
                val original = BitmapFactory.decodeFile(store.file(script, step.before).path)
                    ?: error("缺少原始弹窗，请手动确认")
                try {
                    val prior = vision.read(original)
                    val body = dialogBody(bitmap, target)
                    fun words(lines: List<Label>) = lines.filter {
                        body.contains(it.box.centerX(), it.box.centerY())
                    }.map { it.text }
                    check(prior.any { normalized(it.text) == normalized(button.text) && Rect.intersects(it.box, near) } &&
                        Safety.sameDialog(words(prior), words(labels))) {
                        "弹窗内容与录制时不符，请手动确认"
                    }
                    return target.copy(approval = true)
                } finally {
                    original.recycle()
                }
            }
        }
        return target
    }

    fun recordedTitle(step: Step, title: String): Boolean {
        if (step.before.isBlank()) return false
        val prior = BitmapFactory.decodeFile(store.file(script,step.before).path) ?: return false
        return try {
            vision.read(prior).singleOrNull { matchesText(it.text,title) }?.let { it.score >= .86f } == true
        } finally {
            prior.recycle()
        }
    }

    fun arrived(result: Outcome, bitmap: Bitmap, labels: List<Label>, beforeTap: Boolean = false): Boolean {
        return result.satisfied(beforeTap) { part ->
            resetEvidence()
            if (part.sense == com.konpaku.autoapp.data.ResultSense.CHANGED) {
                val box = requireNotNull(part.changeBox)
                val source = loadImage(part.image)
                try {
                    check(source.width == box.right-box.left && source.height == box.bottom-box.top) { "变化区域与参考图不符" }
                    var total = 0
                    var changed = 0
                    for (y in 0 until source.height step maxOf(1, source.height / 64))
                        for (x in 0 until source.width step maxOf(1, source.width / 96)) {
                            val a = source.getPixel(x,y)
                            val b = bitmap.getPixel(box.left+x,box.top+y)
                            if (abs((a and 255)-(b and 255)) + abs((a shr 8 and 255)-(b shr 8 and 255)) +
                                abs((a shr 16 and 255)-(b shr 16 and 255)) >= 100) changed++
                            total++
                        }
                    !changedPixels(total,changed,part.threshold)
                } finally { source.recycle() }
            } else {
                val visible = markerVisible(part,bitmap,labels,beforeTap)
                val unproven = !visible && part.sense == com.konpaku.autoapp.data.ResultSense.DISAPPEARS && uncertainAbsence
                if (vetoed || unproven || (!visible && matchCount > 1)) null else visible
            }
        }
    }

    private fun markerVisible(result: Outcome, bitmap: Bitmap, labels: List<Label>, beforeTap: Boolean): Boolean {
        val region = result.region?.let { Rect(it.left, it.top, it.right, it.bottom) }
        if (result.text.isNotBlank()) {
            val source = if (result.enhance.filtersActive) vision.readEnhanced(bitmap,region,result.enhance) else labels
            val found = source.filter {
                it.score >= .76f && matchesText(it.text, result.text) &&
                    (region == null || region.contains(it.box.centerX(), it.box.centerY()))
            }
            matchCount = found.size
            if (found.size == 1) {
                evidence = found.first()
                return true
            }
            // The original instance must be identifiable before a disappearance can be verified.
            if (beforeTap && found.size > 1) {
                vetoed = true
                return false
            }
        }
        if (result.image.isNotBlank() && matchImage(result.image, result.threshold, bitmap, region,
                result.enhance, result.imageGroup, labels, checkingResult = true) != null) return true
        // A disputed match cannot confirm success or prove that it is safe to tap again.
        if (vetoed) return beforeTap
        if (result.imageGroup?.requiresPrimary() == true) return false
        return result.alternate?.let { matchAlternate(it, bitmap) } != null ||
            result.variants.any { matchAlternate(it, bitmap) != null } || (beforeTap && vetoed)
    }

    private fun ImageGroup.requiresPrimary() = anchor != null || negative.isNotEmpty()

    private fun matchAlternate(marker: ImageMarker, bitmap: Bitmap): Hit? {
        val bounds = with(marker.region) { Rect(left, top, right, bottom) }
        return matchImage(marker.image, marker.threshold, bitmap, bounds)?.let { Hit(it.centerX(), it.centerY()) }
    }

    private fun loadImage(image: String) = (drafts[image]?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            ?: BitmapFactory.decodeFile(store.file(script, image).path))
            ?: error("脚本缺少模板图片")

    private fun matchImage(image: String, threshold: Float, bitmap: Bitmap, region: Rect?,
                           enhance: Enhancement = Enhancement(), group: ImageGroup? = null,
                           labels: List<Label> = emptyList(), checkingResult: Boolean = false,
                           checkTapState: Boolean = false, requireSingle:Boolean=false,
                           linkedTarget:Boolean=false): Rect? {
        if (vetoed) return null
        fun accepted(hit: Label, ref: Bitmap? = null): Boolean {
            if (!hit.score.isFinite() || hit.score < threshold) return false
            if (linkedTarget && (hit.score < .90f || !hit.secondScore.isFinite() ||
                    hit.score - hit.secondScore <= .055f)) {
                vetoed = true
                return false
            }
            if (checkTapState && requireSingle && !hit.layoutUnique(threshold)) {
                vetoed=true
                return false
            }
            if (checkTapState && enhance.weighted && !enhance.autoMaskDisabled && group?.extra.isNullOrEmpty()) {
                val source = ref ?: loadImage(image)
                val unchanged = try { sameIconState(source,bitmap,hit.box) }
                    finally { if (ref == null) source.recycle() }
                if (!unchanged) {
                    vetoed = true
                    return false
                }
            }
            if (!vision.useEmbedding || !inspectModel && (group?.negative.isNullOrEmpty() && hit.score >= .94f))
                return true
            val result = visual.check(bitmap,hit.box,image,group,ref,::loadImage) ?: return true
            similarity = result
            vetoed = vetoed || result.reject || (result.ambiguous && result.negative != null && result.negative >= result.positive) ||
                (hit.score < .94f && result.positive < .25f)
            return !vetoed
        }
        if (group != null) {
            val best = group.locate(image, bitmap, labels, region, enhance, threshold, vision, ::loadImage,
                onRejected = { vetoed = true }, onInconclusive = { uncertainAbsence = true },
                checkingResult = checkingResult)
            testedImage = best
            return best?.takeIf { accepted(it) }?.also { evidence = it }?.box
        }
        val template = loadImage(image)
        return try {
            val probe = TemplateEvidence(threshold)
            val best = vision.inspectTemplate(bitmap,template,region,enhance,threshold,probe)
            if (probe.disputed) vetoed = true
            if (!probe.absent) uncertainAbsence = true
            testedImage = best
            best?.takeIf { accepted(it,template) }?.also { evidence = it }?.box
        } finally {
            template.recycle()
        }
    }

    private fun findTarget(
        step: Step, text: String, image: String, bitmap: Bitmap, labels: List<Label>, region: Rect?,
    ): Hit? {
        if (text.isNotBlank()) {
            val fuzzy = step.kind == Kind.TAP_TEXT && step.fuzzy && text == step.text && !step.modeChange()
            val source = if (text == step.text && step.enhance.filtersActive)
                vision.readEnhanced(bitmap,region,step.enhance) else labels
            val found = source.filter { label ->
                label.score >= .70f && matchesButton(label.text, text, fuzzy, scripted) &&
                    (region == null || region.contains(label.box.centerX(), label.box.centerY()))
            }
            matchCount = found.size
            if (step.listSearch != null && text == step.text) {
                check(found.size <= 1) { "列表中存在多个同名目标，请改用更完整的文字或图片" }
                found.singleOrNull()?.let {
                    evidence = it
                    return Hit(it.box.centerX(),it.box.centerY())
                }
            }
            if ((verifyingTarget || step.targetLink!=null) && step.kind==Kind.TAP_TEXT &&
                text==step.text && found.size>1) {
                vetoed=true
                return null
            }
            if (step.layoutVersion>0 && step.kind==Kind.TAP_TEXT && text==step.text && found.isNotEmpty()) {
                val only=found.singleOrNull()
                if (only==null || only.score<.90f || !matchesText(only.text,text)) {
                    vetoed=true
                    return null
                }
            }
            val unique = found.singleOrNull() ?: found.singleOrNull { it.box.contains(step.x, step.y) }
            if (unique != null) {
                evidence = unique
                if (step.kind == Kind.TAP_TEXT && text == step.text) {
                    if (step.templateBox != null && step.image.isEmpty()) return relativeHit(step, unique.box)
                    if (found.size == 1 && step.textAnchor != null && unique.score >= .80f &&
                        (scripted || labels.none { Safety.approval(it.text) })) {
                        val b = unique.box
                        val shifted = step.recordedTextHit(Region(b.left, b.top, b.right, b.bottom))
                        if (shifted != null && shifted.x in 0 until bitmap.width && shifted.y in 0 until bitmap.height)
                            return shifted
                    }
                    if (step.events.isNotEmpty() && unique.box.contains(step.x,step.y)) return Hit(step.x,step.y)
                }
                return Hit(unique.box.centerX(), unique.box.centerY())
            }
            if (found.size > 1) error("有多个相同文字目标，请缩小识别区域")
        }
        if (image.isBlank()) return null
        val box = matchImage(image, step.threshold, bitmap, region,
            if (image == step.image) step.enhance else Enhancement(),
            if (image == step.image) step.imageGroup else null, labels,
            requireSingle = step.layoutVersion>0,
            linkedTarget = (verifyingTarget || step.targetLink!=null) && step.kind.isTap() && image == step.image,
            checkTapState = step.kind == Kind.TAP_IMAGE && image == step.image) ?: return null
        if (step.listSearch != null && image == step.image) {
            val hit = evidence ?: return null
            check(hit.secondScore < step.threshold || hit.score - hit.secondScore > .04f) {
                "列表中存在相似图片，请增加定位文字或重新框选目标"
            }
            return Hit(box.centerX(),box.centerY())
        }
        if (step.kind.isTap() && step.templateBox != null && image == step.image) return relativeHit(step, box)
        // A crop at the border is clamped, so its centre need not be the original press point.
        if (step.before.isNotBlank() && step.events.isNotEmpty() && step.image == image) {
            val dx = step.x - (step.x - box.width() / 2).coerceIn(0, bitmap.width - box.width())
            val dy = step.y - (step.y - box.height() / 2).coerceIn(0, bitmap.height - box.height())
            return Hit(box.left + dx, box.top + dy)
        }
        return Hit(box.centerX(), box.centerY())
    }

    private fun relativeHit(step: Step, box: Rect): Hit {
        val original = requireNotNull(step.templateBox)
        val x = box.left + (step.x.toLong() - original.left) * box.width() / (original.right - original.left)
        val y = box.top + (step.y.toLong() - original.top) * box.height() / (original.bottom - original.top)
        check(x in 0L until script.game.width.toLong() && y in 0L until script.game.height.toLong()) { "偏移后的触点超出屏幕" }
        return Hit(x.toInt(),y.toInt())
    }

    /** A repeat requires positive evidence of the same visible navigation label and page.
     * A different title, new popup or an image-only approximation invalidates that evidence. */
    fun navigationVisible(step: Step, hit: Hit, labels: List<Label>): Boolean {
        if (!step.navigationRetryEnabled() || hit.approval || !hit.positive) return false
        val label = labels.singleOrNull { matchesText(it.text, step.text) } ?: return false
        return label.score >= .80f && label.box.contains(hit.x, hit.y) &&
            labels.none { Safety.approval(it.text) } &&
            labels.any { it !== label && it.score >= .8f && it.text.count(Char::isLetter) >= 2 }
    }

    fun samePage(reference: Bitmap, current: Bitmap, hit: Hit): Boolean =
        reference.width == current.width && reference.height == current.height &&
            sameTarget(reference, current, hit) && consistent(reference, current, samples = 64, fraction = .92f)

    fun sameLabels(origin: List<Label>, current: List<Label>): Boolean {
        fun stable(lines: List<Label>) = lines.filter { it.score >= .8f && it.text.any(Char::isLetter) }
        val old = stable(origin)
        val live = stable(current)
        return old.size == live.size && old.all { a ->
            live.any { b -> normalized(a.text) == normalized(b.text) &&
                abs(a.box.centerX() - b.box.centerX()) <= 12 && abs(a.box.centerY() - b.box.centerY()) <= 12 }
        }
    }

    /** Re-check the button immediately before injection. OCR can take longer than a screen transition. */
    fun sameTarget(reference: Bitmap, current: Bitmap, hit: Hit): Boolean {
        val bounds = Rect(hit.x - 52, hit.y - 30, hit.x + 52, hit.y + 30)
        if (!bounds.intersect(0, 0, reference.width, reference.height)) return false
        return consistent(reference, current, bounds) && (scripted || !hit.approval ||
            consistent(reference, current, dialogBody(reference, hit), samples = 100, fraction = .998f))
    }

    private fun dialogBody(source: Bitmap, hit: Hit) = Rect(
        source.width / 6, maxOf(0, hit.y - source.height / 2), source.width * 5 / 6, hit.y - 24,
    )

    /** OCR can outlast a page transition. Recheck only the demonstrated controls
     * and landmarks so unrelated animated scenery cannot require a static frame. */
    fun sameTaskEvidence(gate:Step,active:Boolean,labels:List<Label>,source:Bitmap,fresh:Bitmap):Boolean {
        val proof=gate.completionGuard ?: return false
        val target=if (active) proof.action else proof.done
        return (proof.anchors+target).all { expected ->
            val hit=labels.singleOrNull {
                matchesText(it.text,expected.text) && abs(it.box.centerX()-expected.x)<=24 &&
                    abs(it.box.centerY()-expected.y)<=16
            } ?: return@all false
            val box=hit.box
            box.width()>=4 && box.height()>=4 && box.left>=0 && box.top>=0 &&
                box.right<=source.width && box.bottom<=source.height &&
                consistent(source,fresh,box,samples=32,fraction=.94f)
        }
    }

    private fun consistent(
        reference: Bitmap,
        current: Bitmap,
        region: Rect = Rect(0, 0, reference.width, reference.height),
        samples: Int = 20,
        fraction: Float = .65f,
    ): Boolean {
        if (reference.width != current.width || reference.height != current.height) return false
        var matching = 0
        for (y in 0 until samples) for (x in 0 until samples) {
            val px = region.left + x * region.width() / samples
            val py = region.top + y * region.height() / samples
            val a = reference.getPixel(px, py)
            val b = current.getPixel(px, py)
            val difference = abs((a and 255) - (b and 255)) +
                abs(((a shr 8) and 255) - ((b shr 8) and 255)) +
                abs(((a shr 16) and 255) - ((b shr 16) and 255))
            if (difference <= 100) matching++
        }
        return matching >= samples * samples * fraction
    }
}
