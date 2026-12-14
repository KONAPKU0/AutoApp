package com.konpaku.autoapp.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** The player thread acknowledges a pause only after all prior touch operations have returned. */
internal class PlaybackGate {
    enum class State { RUNNING, PAUSING, PAUSED, STOPPED }
    private data class Snapshot(val active: Boolean, val state: State)
    private val signal = MutableStateFlow(Snapshot(false, State.RUNNING))
    val state: State get() = signal.value.state

    fun begin() = signal.update {
        check(!it.active) { "脚本已在运行" }
        it.copy(active = true)
    }

    fun end() = signal.update {
        it.copy(active = false, state = if (it.state == State.PAUSING) State.PAUSED else it.state)
    }

    fun stop() = signal.update { it.copy(state = State.STOPPED) }

    fun pause() = signal.update {
        if (it.state != State.RUNNING) it
        else it.copy(state = if (it.active) State.PAUSING else State.PAUSED)
    }

    /** Only call from the playback coroutine after it has finished releasing its contacts. */
    fun acknowledged(from: State): Boolean =
        signal.compareAndSet(Snapshot(true, from), Snapshot(true, State.PAUSED))

    fun resume() = signal.update { if (it.state == State.PAUSED) it.copy(state = State.RUNNING) else it }

    suspend fun awaitPaused() {
        signal.first { !it.active || it.state == State.PAUSED || it.state == State.RUNNING }
    }

    suspend fun awaitCommand(): State = signal.first { it.state != State.PAUSED }.state
}
