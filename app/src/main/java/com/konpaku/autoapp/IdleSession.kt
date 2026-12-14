package com.konpaku.autoapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Foreground window only. Bind to the whole playback instead of a particular player or
 * display: both can disappear briefly while a managed batch switches games.
 */
internal class IdleSession {
    private enum class Owner { PREVIEW, PLAYBACK }
    private var owner by mutableStateOf<Owner?>(null)
    private var resumed = false

    fun foreground(value: Boolean) {
        resumed = value
        if (!value) dismiss()
    }

    fun enter(playing: Boolean, hasGame: Boolean, recording: Boolean, paused: Boolean) {
        if (!resumed || paused || recording || (!playing && !hasGame)) return
        owner = if (playing) Owner.PLAYBACK else Owner.PREVIEW
    }

    fun visible(playing: Boolean, hasGame: Boolean, recording: Boolean, paused: Boolean): Boolean {
        if (paused || recording) return false
        return when (owner) {
            Owner.PLAYBACK -> playing
            Owner.PREVIEW -> hasGame && !playing
            null -> false
        }
    }

    fun dismiss() { owner = null }
}

internal const val IDLE_AUTO = "idleAutoBatch"
internal const val IDLE_BLACK = "idlePureBlack"
