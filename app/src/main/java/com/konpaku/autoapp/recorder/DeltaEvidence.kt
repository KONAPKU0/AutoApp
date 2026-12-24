package com.konpaku.autoapp.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.vision.Vision
import java.io.ByteArrayOutputStream

internal data class DeltaEvidence(
    val change: LocalDelta, val before: ByteArray, val after: ByteArray, val matchDestination: Boolean
)

private fun Bitmap.samplePixels(): IntArray {
    val row = IntArray(width)
    val out = IntArray(width / 2 * (height / 2))
    for (v in 0 until height / 2) {
        getPixels(row,0,width,0,2*v,width,1)
        for (u in 0 until width / 2) out[v*(width/2)+u] = row[2*u]
    }
    return out
}

private fun Bitmap.png(): ByteArray = ByteArrayOutputStream().use {
    check(compress(Bitmap.CompressFormat.PNG,100,it))
    it.toByteArray()
}

internal fun deltaEvidence(step: Step, vision: Vision, before: Bitmap, after: Bitmap, witness: Bitmap,
                          preTouch: ByteArray?, previews: Boolean): List<DeltaEvidence> {
    val w = before.width
    val h = before.height
    if (after.width != w || after.height != h || witness.width != w || witness.height != h) return emptyList()
    val prior = preTouch?.let { bytes ->
        val sample = BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return@let null
        try { if (sample.width == w && sample.height == h) sample.samplePixels() else null }
        finally { sample.recycle() }
    }
    val changes = stableDeltas(w,h,step.x,step.y,before.samplePixels(),after.samplePixels(),witness.samplePixels(),prior)
    return changes.mapNotNull { change ->
        val area = change.box
        val cols = area.right - area.left
        val rows = area.bottom - area.top
        val rect = Rect(area.left,area.top,area.right,area.bottom)
        val source = Bitmap.createBitmap(before,area.left,area.top,cols,rows)
        val result = Bitmap.createBitmap(after,area.left,area.top,cols,rows)
        try {
            // Recheck on exactly the grid used by FrameMatcher, even for a wide slider.
            var n = 0
            var stable = 0
            for (v in 0 until rows step maxOf(1,rows/64)) for (u in 0 until cols step maxOf(1,cols/96)) {
                n++
                val original = source.getPixel(u,v)
                val end = result.getPixel(u,v)
                val seen = witness.getPixel(area.left+u,area.top+v)
                if (deltaDistance(original,end) >= 100 && deltaDistance(original,seen) >= 100 &&
                    deltaDistance(end,seen) <= 54) stable++
            }
            if (stable * 100 < n * 12) return@mapNotNull null
            if (!previews) return@mapNotNull DeltaEvidence(change,byteArrayOf(),byteArrayOf(),false)
            // Prefer a positive visual reference where possible. A colour-only change
            // can correlate with the original button, so keep the pixel test as fallback.
            val exact = (vision.match(after,result,rect)?.score ?: 0f) >= .95f &&
                (vision.match(witness,result,rect)?.score ?: 0f) >= .92f &&
                (vision.match(before,result,rect)?.score ?: 1f) < .65f
            DeltaEvidence(change, source.png(),result.png(),exact)
        } finally {
            source.recycle()
            result.recycle()
        }
    }
}
