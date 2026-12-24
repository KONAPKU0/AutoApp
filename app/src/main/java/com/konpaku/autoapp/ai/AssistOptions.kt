package com.konpaku.autoapp.ai

import kotlinx.serialization.Serializable

/** Cloud access is independent of having a stored key. Local recording never needs one. */
@Serializable
internal data class AssistOptions(
    val realtime: Boolean = true,
    val eachTap: Boolean = false,
    val review: Boolean = true,
    val enhance: Boolean = true,
    val mask: Boolean = true,
    val adaptIcons: Boolean = true,
    val cloud: Boolean = false,
    val titles: Boolean = true,
    val translation: Boolean = true,
    val matching: Boolean = true,
    val results: Boolean = true,
    val diagnose: Boolean = false, // Legacy preference, never permits network access.
    val sequence: Boolean = true,
    val skipSimple: Boolean = true,
    val reuse: Boolean = true,
    val dailyRequests: Int = 12,
    val words: Boolean = true,
    val crops: Boolean = true,
    val full: Boolean = false,
    val collectMissed: Boolean = false,
    val captureHints: Boolean = true,
) {
    val allowPost get() = cloud && (words || crops || full) && (titles || translation || matching || (results && words))
    val allowSequence get() = cloud && matching && words && sequence
    val allowDiagnosis get() = false
}
