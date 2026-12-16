package com.konpaku.autoapp.ai

import androidx.test.platform.app.InstrumentationRegistry
import com.konpaku.autoapp.AutoApp
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit opt-in only. Uses the same synthetic input as Settings, never a recording. */
class CloudProbeTest {
    @Test fun syntheticButton() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("cloudProbe") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AutoApp
        val assistant = app.assistant
        assistant.testConnection()
        val status = assistant.checkStatus.value as CheckState.Done
        assertTrue(status.display, status.success)
    }
}
