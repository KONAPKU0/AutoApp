package com.konpaku.autoapp.engine

import android.graphics.Rect
import com.konpaku.autoapp.ai.Suggestions
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.vision.Label
import kotlin.math.abs

/** Both frames already passed FrameMatcher's normal tap checks. Expand the protected area
 * around the button for motion. Screen-wide sensitive prompts remain an absolute veto.
 * This does not authorize saving a calibration sample or retrying a tap. */
internal fun motionAllowed(labels: List<Label>, hit: Hit): Boolean {
    val near = Rect(hit.x-96,hit.y-64,hit.x+96,hit.y+64)
    return !Suggestions.privateScreen(labels.map { it.text }) && labels.none {
        Safety.approval(it.text) || isLoadingLabel(it.text) ||
            (Rect.intersects(near,it.box) && (Safety.blocked(it.text) || consequential.containsMatchIn(normalized(it.text))))
    }
}

/** A narrow region that cannot fit two separate copies of the full template. */
internal fun Step.localIcon(): Boolean {
    val box = templateBox ?: return false
    val roi = region ?: return false
    val w = box.right - box.left
    val h = box.bottom - box.top
    // A nonempty navigation label could authorize a retry. Only image-only actions
    // can use motion tolerance, never confirmation steps or unresolved jumps.
    return kind == Kind.TAP_IMAGE && text.isEmpty() && !Safety.approval(name) && !lostJump &&
        imageGroup == null && !enhance.imageActive &&
        w in 24..192 && h in 24..192 &&
        roi.right - roi.left in w until w * 2 && roi.bottom - roi.top in h until h * 2 &&
        roi.left <= box.left && roi.top <= box.top && roi.right >= box.right && roi.bottom >= box.bottom
}

/** Retain the original touch only if it is safely inside BOTH matches. Never follow a moving target. */
internal fun Step.sameMovingIcon(first: Hit, second: Hit?, old: Label?, fresh: Label?): Boolean {
    if (!localIcon() || !canCalibrateIcon() || !first.positive || first.approval ||
        second == null || !second.positive || second.approval || first == second) return false
    val box = requireNotNull(templateBox)
    val w = box.right - box.left
    val h = box.bottom - box.top
    val limit = minOf(8, w / 8, h / 8)
    fun close(a: Hit, b: Hit) = abs(a.x - b.x) <= limit && abs(a.y - b.y) <= limit
    val anchor = Hit(x,y)
    if (!close(first, second) || !close(anchor, first) || !close(anchor, second)) return false
    fun strong(label: Label?): Boolean {
        if (label == null || label.text.isNotEmpty() || !label.score.isFinite() ||
            label.score < maxOf(.94f, threshold) || !label.secondScore.isFinite() ||
            label.score - label.secondScore < .055f) return false
        val r = label.box
        return r.width() == w && r.height() == h &&
            first.x in (r.left+w/4) until (r.right-w/4) && first.y in (r.top+h/4) until (r.bottom-h/4)
    }
    return strong(old) && strong(fresh)
}
