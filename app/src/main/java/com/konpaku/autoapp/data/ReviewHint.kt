package com.konpaku.autoapp.data

import com.konpaku.autoapp.engine.Safety
import com.konpaku.autoapp.engine.isLoadingLabel
import com.konpaku.autoapp.engine.isTap
import kotlinx.serialization.Serializable

@Serializable
enum class ReviewSource(val label: String) {
    MANUAL("稍后处理"),
    TIMEOUT("自动收集 · 提示超时"),
    NEXT_ACTION("自动收集 · 继续操作"),
    PAUSE("自动收集 · 暂停录制"),
    RECORDING_END("自动收集 · 录制结束"),
}

/** An observation may be useful even when no alternative target was reliable enough. */
@Serializable
data class ReviewHint(
    val detail: String,
    val choices: List<ReviewChoice> = emptyList(),
    val source: ReviewSource = ReviewSource.MANUAL,
    val pendingResult: Boolean = false,
)

/** Same local OCR or template choices that were offered at the recorded touch. */
@Serializable
data class ReviewChoice(
    val caption: String,
    val area: Region,
    val enhance: Enhancement = Enhancement(),
    val text: String = "",
    val box: Region? = null,
    val image: String = "",
    val fuzzy: Boolean = false,
) {
    internal fun validate(step: Step) {
        fun Region.containsTap() = step.x in left until right && step.y in top until bottom
        require(step.kind.isTap() && caption.isNotBlank() && caption.length <= 100 &&
            area.left >= 0 && area.top >= 0 && area.containsTap()) { "录制建议与原触点不匹配" }
        if (image.isEmpty()) {
            require(box == null && enhance.mask.isEmpty() && text.isNotBlank() && text.length <= 64 &&
                '|' !in text && text.none(Char::isISOControl) && !isLoadingLabel(text) &&
                !Safety.blocked(text) && !Safety.approval(text) && !Safety.screenWarning(listOf(text))) {
                "无效的录制文字建议"
            }
        } else {
            require(text.isEmpty() && image.matches(Regex("[a-zA-Z0-9_-]{1,150}[.]png")) &&
                !image.startsWith("failure", ignoreCase = true) && box != null && box.containsTap() &&
                box.left >= area.left && box.top >= area.top && box.right <= area.right && box.bottom <= area.bottom) {
                "无效的录制图片建议"
            }
        }
    }

    /** Keep timing, completion evidence and timeout policy, even after other edits. */
    fun applyTo(step: Step): Step {
        require(this in step.reviewHint?.choices.orEmpty()) { "录制建议已失效，请重新检查" }
        validate(step)
        return step.copy(
            kind = if (image.isEmpty()) Kind.TAP_TEXT else Kind.TAP_IMAGE,
            text = text, image = image, region = area, templateBox = box, imageGroup = null,
            threshold = .90f, fuzzy = fuzzy, enhance = enhance,
            manual = true, allowRetry = false, reviewHint = null,
        )
    }
}
