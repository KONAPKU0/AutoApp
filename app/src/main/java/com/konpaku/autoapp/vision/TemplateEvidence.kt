package com.konpaku.autoapp.vision

/**
 * Evidence from one search, across all scales and fallbacks. A null location can mean a
 * weak response, a rejected colour/state, an unusable template or two competing peaks.
 * Only a measured, weak response can count as absence.
 */
internal class TemplateEvidence(private val threshold: Float) {
    private var measured = false
    private var candidate = false
    var disputed = false
        private set

    val absent get() = measured && !candidate && !disputed

    fun observe(score: Double, rival: Double, margin: Double) {
        if (!score.isFinite() || !rival.isFinite()) {
            conflict()
            return
        }
        measured = true
        if (score < threshold) return
        candidate = true
        if (rival >= .50 && score - rival <= margin) conflict()
    }

    fun conflict() { disputed = true }
}
