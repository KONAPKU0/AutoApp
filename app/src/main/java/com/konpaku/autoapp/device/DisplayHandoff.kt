package com.konpaku.autoapp.device

/** Owned by the synchronized device service. Never consider a timeout a release. */
internal class DisplayHandoff {
    private var retired = -1

    fun releasing(id: Int) {
        if (id > 0) retired = id
    }

    fun awaitRelease(visible: (Int) -> Boolean, wait: (Long) -> Unit): Boolean {
        if (retired <= 0) return true
        repeat(41) { attempt ->
            if (!visible(retired)) {
                retired = -1
                return true
            }
            if (attempt < 40) wait(50)
        }
        return false
    }
}
