package com.konpaku.autoapp.engine

/** Only the recording and older verified frames enter this contest. The latest frame
 * is evaluated once against the winner and cannot be used to tune the ranking. */
internal data class IconTrial(
    val scores: List<Float>,
    val lead: Float,
    val negatives: List<Float>,
    val color: Boolean,
) {
    fun rejected(old: List<Float>, threshold: Float): String? = when {
        threshold !in 0f..1f || old.size !in 2..3 || scores.size != old.size ||
            old.any { !it.isFinite() } || scores.any { !it.isFinite() } -> "样本不足"
        scores.any { it < maxOf(.92f, threshold) } -> "匹配分不足"
        !lead.isFinite() || lead <= .055f -> "存在相似目标"
        negatives.any { !it.isFinite() || it >= threshold - .04f } -> "反例未排除"
        scores.indices.any { scores[it] < old[it] - .01f } -> "部分样本退步"
        else -> null
    }

    // One extra point of positive similarity should not outweigh a dangerously close
    // runner-up. Cap both margins so large differences between easy cases don't dominate.
    fun quality(threshold: Float): Float {
        val safety = negatives.maxOrNull()?.let { threshold - it } ?: .20f
        return scores.min() + .12f * lead.coerceAtMost(.20f) +
            .15f * safety.coerceAtMost(.20f) + if (color) .003f else 0f
    }
}

internal fun List<IconTrial>.winner(old: List<Float>, threshold: Float): Int? =
    indices.filter { this[it].rejected(old, threshold) == null }
        .maxByOrNull { this[it].quality(threshold) }

/** Check unfiltered pixels including masked cells. A low-contrast "disabled" variant
 * can have high edge similarity even when no single channel changes by more than 42. */
internal class IconStateEvidence {
    private var colored = 0
    private var faded = 0
    private var bright = 0
    private var darkened = 0
    private fun high(pixel: Int) = maxOf(pixel and 255, pixel ushr 8 and 255, pixel ushr 16 and 255)
    private fun low(pixel: Int) = minOf(pixel and 255, pixel ushr 8 and 255, pixel ushr 16 and 255)

    fun observe(before: Int, now: Int) {
        val a = high(before)
        val b = high(now)
        if (a - low(before) >= 45) {
            colored++
            if (b - low(now) <= 12) faded++
        }
        if (a >= 95) {
            bright++
            if (a - b >= 30 && b * 100 <= a * 82) darkened++
        }
    }

    fun preserved(): Boolean = !(colored >= 8 && faded * 4 >= colored * 3) &&
        !(bright >= 18 && darkened * 5 >= bright * 4)
}
