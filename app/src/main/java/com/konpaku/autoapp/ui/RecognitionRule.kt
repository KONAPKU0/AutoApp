package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.*
import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.engine.isTap

internal enum class MatchMode(val title: String, val words: Boolean, val pixels: Boolean) {
    ORIGINAL("原触点", false, false), TEXT("文字", true, false),
    IMAGE("图片", false, true), FALLBACK("文字优先", true, true)
}

/** A working copy. Switching mode retains the unused settings until the user saves. */
internal data class RecognitionRule(
    val mode: MatchMode,
    val text: String,
    val image: String,
    val region: Region?,
    val threshold: Float,
    val fuzzy: Boolean = false,
    val x: Int = 0,
    val y: Int = 0,
    val imageBox: Region? = null,
    val textBox: Region? = null,
    val crop: Replacement? = null,
    val originalText: String = text,
    val enhance: Enhancement = Enhancement(),
    // Source-image scores belong to this draft only. A step stores only the chosen settings.
    val maskReport: MaskReport? = null,
    val group: ImageGroup? = null,
    val extras: List<Replacement> = emptyList(),
) {
    val activeText get() = if (mode.words) text.trim() else ""
    val activeImage get() = if (mode.pixels) image else ""
    val draftImages get() = (extras + listOfNotNull(crop)).associate { it.name to it.bytes }
    private val activeGroup get() = group?.takeIf { mode == MatchMode.IMAGE }

    fun withGroup(images: List<String>, anchor: WordAnchor?, negative: List<String> = group?.negative.orEmpty()) = copy(
        group = if (images.isEmpty() && negative.isEmpty() && anchor == null) null else ImageGroup(requireNotNull(imageBox), images, anchor, negative),
        extras = extras.filter { it.name in images || it.name in negative }
    )

    fun error(result: Boolean): String? = when {
        mode.pixels && image.isEmpty() -> "请先框选模板"
        activeGroup != null && region != null && imageBox != null &&
            (region.right - region.left < imageBox.right - imageBox.left ||
                region.bottom - region.top < imageBox.bottom - imageBox.top) -> "搜索范围小于模板"
        !mode.words || (result && mode == MatchMode.TEXT && activeText.isBlank()) -> null
        activeText.split('|').any { it.isBlank() } -> "请选取或填写匹配文字"
        result && activeText.split('|').any { isLoadingLabel(it) || Safety.approval(it) || Safety.blocked(it) } ->
            "请选择页面标题或完成状态，避开加载、确认和付费提示"
        else -> null
    }

    private fun combined(first: Region, other: Region?) = if (other == null) first else Region(
        minOf(first.left,other.left),minOf(first.top,other.top),
        maxOf(first.right,other.right),maxOf(first.bottom,other.bottom))

    fun switchMode(next: MatchMode): RecognitionRule {
        var bounds = region
        if (next == MatchMode.FALLBACK && bounds != null) {
            bounds = combined(combined(bounds,imageBox),textBox)
        }
        return copy(mode = next,region = bounds)
    }

    fun withImage(replacement: Replacement, box: Region) = copy(
        mode = if (mode == MatchMode.FALLBACK) mode else MatchMode.IMAGE,
        enhance = if (enhance.manualMask && imageBox == box) enhance else enhance.withoutAutoMask(),
        maskReport = null, group = null, extras = emptyList(), imageBox = box, image = replacement.name, region = if (mode == MatchMode.FALLBACK && text.isNotBlank())
            combined(replacement.region, textBox ?: region) else replacement.region, crop = replacement
    )

    fun withText(value: String, box: Region, game: Game) = copy(
        mode = if (mode == MatchMode.FALLBACK) mode else MatchMode.TEXT, textBox = box,
        text = value, originalText = value, region = if (mode == MatchMode.FALLBACK && image.isNotBlank())
            combined(box.padded(game), crop?.region ?: imageBox ?: region) else box.padded(game)
    )

    fun applyTarget(base: Step): Step {
        val tap = base.kind.isTap()
        val kind = when {
            mode == MatchMode.ORIGINAL -> Kind.TAP
            tap -> if (mode.words) Kind.TAP_TEXT else Kind.TAP_IMAGE
            else -> if (mode.words) Kind.WAIT_TEXT else Kind.WAIT_IMAGE
        }
        val anchor = when {
            kind == Kind.WAIT_IMAGE -> imageBox
            !tap || mode == MatchMode.ORIGINAL -> null
            mode.pixels -> imageBox
            else -> textBox
        }
        // A recorded image action can carry an independent semantic label for safety checks.
        val label = if (kind == Kind.TAP_IMAGE && base.kind == kind && base.image == activeImage) base.text
            else activeText
        return base.copy(kind = kind, text = label, image = activeImage, threshold = threshold,
            imageGroup = activeGroup,
            textAnchor = textBox.takeIf { kind == Kind.TAP_TEXT && mode.pixels },
            enhance = activeEnhancement(), fuzzy = fuzzy, region = region, templateBox = anchor, x = x, y = y,
            alternate = base.alternate.takeIf { kind == Kind.WAIT_IMAGE })
    }

    private fun activeEnhancement() = when {
        mode == MatchMode.ORIGINAL -> Enhancement()
        activeImage.isEmpty() -> enhance.withoutAutoMask().copy(autoMaskDisabled = false)
        else -> enhance
    }

    fun applyResult(previous: Outcome?): Outcome? {
        if (activeText.isBlank() && activeImage.isBlank()) return null
        return (previous ?: Outcome()).copy(text = activeText, image = activeImage,
            region = region, threshold = threshold, enhance = activeEnhancement(), imageGroup = activeGroup)
    }

    companion object {
        private fun mode(text: String, image: String) = when {
            image.isBlank() -> MatchMode.TEXT
            text.isBlank() -> MatchMode.IMAGE
            else -> MatchMode.FALLBACK
        }

        fun target(step: Step) = RecognitionRule(
            when (step.kind) {
                Kind.TAP -> MatchMode.ORIGINAL
                Kind.TAP_IMAGE, Kind.WAIT_IMAGE -> MatchMode.IMAGE
                else -> mode(step.text, step.image)
            }, step.text, step.image, step.region, step.threshold, step.fuzzy, step.x, step.y,
            enhance = step.enhance, group = step.imageGroup,
            imageBox = step.imageGroup?.box ?: step.templateBox.takeIf { step.image.isNotBlank() },
            textBox = step.templateBox.takeIf { step.image.isBlank() } ?: step.textAnchor
        )

        fun result(marker: Outcome?) = RecognitionRule(
            mode(marker?.text.orEmpty(), marker?.image.orEmpty()), marker?.text.orEmpty(),
            marker?.image.orEmpty(), marker?.region, marker?.threshold ?: .9f, enhance = marker?.enhance ?: Enhancement(),
            group = marker?.imageGroup, imageBox = marker?.imageGroup?.box
        )
    }
}
