package com.konpaku.autoapp.data

/** Cropping a button changes its visual template but cannot move the recorded touch. */
internal fun Region.aroundTap(step: Step, game: Game): Region? {
    if (step.x !in left until right || step.y !in top until bottom) return null
    val w = minOf(game.width, maxOf(step.x - left, right - step.x) * 2)
    val h = minOf(game.height, maxOf(step.y - top, bottom - step.y) * 2)
    val x = (step.x - w / 2).coerceIn(0, game.width - w)
    val y = (step.y - h / 2).coerceIn(0, game.height - h)
    return Region(x, y, x + w, y + h)
}

internal fun Region.padded(game: Game) = Region(
    (left - 32).coerceAtLeast(0), (top - 32).coerceAtLeast(0),
    (right + 32).coerceAtMost(game.width), (bottom + 32).coerceAtMost(game.height)
)
