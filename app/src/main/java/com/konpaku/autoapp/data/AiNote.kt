package com.konpaku.autoapp.data

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only the validated, human-readable hint. No service credentials, payloads or model replies. */
@Serializable
data class AiNote(val text: String, val evidence: String)

// Describe the actual target and destination the note refers to, without duplicating the
// capture or tying it to a script ID, position, display name, schedule or timeout policy.
private fun Step.adviceKey(): String {
    val rule = Step(
        name = "", kind = kind, x = x, y = y, text = text, image = image,
        region = region, templateBox = templateBox, fuzzy = fuzzy, threshold = threshold,
        enhance = enhance, before = before, after = after, frames = frames,
        outcome = outcome, verifyResult = verifyResult, imageGroup = imageGroup,
        otherwiseText = otherwiseText, otherwiseImage = otherwiseImage, secondCondition = secondCondition,
    )
    return MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(rule).toByteArray())
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal fun Script.withAdvice(notes: Map<Int, String>): Script {
    if (notes.isEmpty()) return this
    return copy(steps = steps.mapIndexed { i, step ->
        val text = notes[i]?.takeIf { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) }
        if (text == null) step else step.copy(aiNote = AiNote(text, step.adviceKey()))
    })
}

internal fun Step.storedAdvice(): String {
    val note = aiNote ?: return ""
    if (note.text.isBlank() || note.text.length > 256 || note.text.any(Char::isISOControl)) return ""
    return if (note.evidence == adviceKey()) note.text
        else "已过期，目标或完成条件已改变 · ${note.text}"
}

/** Copies and restores may rename the same image. Never revive an already stale hint. */
internal fun Step.rebindCopiedAdvice(original: Step): Step {
    val note = original.aiNote ?: return this
    return if (note.evidence == original.adviceKey()) copy(aiNote = note.copy(evidence = adviceKey())) else this
}
