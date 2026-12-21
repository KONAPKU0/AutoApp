package com.konpaku.autoapp.vision

import android.graphics.Bitmap
import com.konpaku.autoapp.data.MaskGrid
import com.konpaku.autoapp.data.Region
import kotlin.math.min

internal data class IconTarget(val box: Region, val search: Region, val profile: IconProfile)

/** Every crop contains the demonstrated point, including off-centre and screen-edge presses. */
internal fun iconBoxes(width: Int, height: Int, x: Int, y: Int): List<Region> {
    if (x !in 0 until width || y !in 0 until height || min(width, height) < 24) return emptyList()
    return listOf(112 to 64, 64 to 64, 144 to 92, 44 to 44).map { (w, h) ->
        val cw = min(w, width)
        val ch = min(h, height)
        val left = (x - cw / 2).coerceIn(0, width - cw)
        val top = (y - ch / 2).coerceIn(0, height - ch)
        Region(left, top, left + cw, top + ch)
    }.distinct()
}

/** Prefer strong worst-case scores on multiple observations over a perfect self-match. */
internal fun Vision.bestIcon(
    frame: Bitmap, x: Int, y: Int, samples: List<Bitmap>, threshold: Float = .90f,
): IconTarget? {
    val observations = samples.filter { it.width == frame.width && it.height == frame.height }.take(4)
    var best: IconTarget? = null
    var quality = Float.NEGATIVE_INFINITY
    for (box in iconBoxes(frame.width, frame.height, x, y)) {
        val search = Region(maxOf(0, box.left - 48), maxOf(0, box.top - 40),
            minOf(frame.width, box.right + 48), minOf(frame.height, box.bottom + 40))
        val profile = optimizeIcon(frame, box, observations, search, threshold = threshold) ?: continue
        if (!profile.unique || profile.scores.isEmpty()) continue
        val weakest = profile.scores.min()
        if (!weakest.isFinite() || weakest < threshold) continue
        val coverage = MaskGrid.decode(profile.settings.mask).percent
        val score = weakest + .08f * (profile.scores.size - 1) - .0005f * coverage
        if (score > quality) {
            best = IconTarget(box, search, profile)
            quality = score
        }
        if (observations.size >= 2 && profile.scores.size > observations.size && weakest >= .975f &&
            coverage in 1..48) break
    }
    val chosen = best ?: return null
    // No brute-force race on a first-try success. Consider backups only when some of
    // the independent observations couldn't be aligned, e.g. a breathing icon.
    if (observations.size >= 2 && chosen.profile.scores.size <= observations.size) {
        val box = chosen.box
        val search = chosen.search
        val crop = Bitmap.createBitmap(frame,box.left,box.top,box.right-box.left,box.bottom-box.top)
        try {
            val result = compareMethods(frame,crop,android.graphics.Rect(box.left,box.top,box.right,box.bottom),
                android.graphics.Rect(search.left,search.top,search.right,search.bottom),observations,
                chosen.profile.settings,threshold,exhaustive = false)
            if (result != null) return chosen.copy(profile = result)
        } finally { if (crop !== frame) crop.recycle() }
    }
    return chosen
}
