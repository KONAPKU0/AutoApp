package com.konpaku.autoapp

import android.os.PowerManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.Description
import org.junit.runner.Result
import org.junit.runner.notification.RunListener

/** Opt-in for device suites with real-time playback deadlines. Keeps only the CPU awake.
 * Does not change display, keyguard or power settings. Mirrors the production run service. */
class PlaybackTestListener : RunListener() {
    private var wake: PowerManager.WakeLock? = null

    override fun testRunStarted(description: Description) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        wake = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoApp:deviceTests")
            .apply { acquire(10 * 60_000L) }
    }

    override fun testRunFinished(result: Result) {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }
}
