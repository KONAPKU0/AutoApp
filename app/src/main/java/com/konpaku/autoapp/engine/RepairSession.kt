package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.executionKey
import com.konpaku.autoapp.data.Recovery
import com.konpaku.autoapp.data.Script

/** The player retains the original step identities for gesture state and resume.
 * Only successful, persisted edits advance the source for the next repair. */
internal class RepairSession(source: Script? = null) {
    private val committed = mutableMapOf<String, Script>()
    init { if (source != null) committed[source.executionKey] = source }

    fun baseline(running: Script): Script = committed[running.executionKey] ?: running

    fun saved(expected: Script, revised: Script) {
        check(baseline(expected) == expected && revised.id == expected.id && revised.game == expected.game)
        committed[expected.executionKey] = revised
    }
}

/** Never persist execution-only changes to earlier steps or error recovery. */
internal fun Script.startingAt(index: Int): Script {
    require(steps.getOrNull(index)?.enabled == true)
    return copy(
        steps = steps.mapIndexed { i, s -> if (i < index) s.copy(enabled = false) else s },
        recovery = Recovery(keepFailure = recovery.keepFailure, maxMinutes = recovery.maxMinutes)
    )
}
