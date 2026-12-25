package com.konpaku.autoapp.recorder

import com.konpaku.autoapp.data.Enhancement
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script

/** Pixel bounds belong to the indicated full-size screenshot, not a resized preview. */
internal data class OutcomeCandidate(
    val text: String, val box: Region, val reason: String, val automatic: Boolean,
    val enhancement: Enhancement = Enhancement(),
    val corroborated: Boolean = false, val textOnly: Boolean = false, val seenEarly: Boolean = false,
)

internal data class OutcomeReview(
    val file: String,
    val reason: String,
    val candidates: List<OutcomeCandidate> = emptyList(),
    val changes: List<DeltaEvidence> = emptyList(),
)

private val frameTime = Regex("""(?:after|frame)-[0-9]+-([0-9]+)\.jpg""")
internal fun manualResult(file: String) = file.startsWith("frame-") && !frameTime.matches(file)
private fun elapsed(file: String): String =
    frameTime.matchEntire(file)?.groupValues?.get(1)?.let { " · +$it ms" }.orEmpty()

/** Best evidence first. Pauses, edits and deletions must not borrow unrelated screenshots. */
internal fun resultFrames(script: Script, index: Int): List<Pair<String, String>> {
    val step = script.steps.getOrNull(index) ?: return emptyList()
    val next = script.steps.getOrNull(index + 1)?.takeIf { OutcomeExtractor.follows(step, it) }
    return buildList {
        if (manualResult(step.after)) add(step.after to "补拍画面")
        if (next != null) add(next.before to "下一步前")
        if (step.after.isNotBlank()) add(step.after to "操作后${elapsed(step.after)}")
        for (i in step.frames.indices.reversed()) {
            val file = step.frames[i]
            if (file.isNotBlank()) add(file to "关键帧 ${i + 1}${elapsed(file)}")
        }
    }.distinctBy { it.first }
}
