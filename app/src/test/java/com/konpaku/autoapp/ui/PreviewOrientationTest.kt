package com.konpaku.autoapp.ui

import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER
import com.konpaku.autoapp.data.Game
import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewOrientationTest {
    private val wide = Game("game", "测试", 1280, 720)
    private val tall = wide.copy(width = 720, height = 1280)

    @Test fun defaultLandscapeOverridesPortraitHome() {
        assertEquals(SCREEN_ORIENTATION_LANDSCAPE, windowOrientation(wide, null, portrait = true))
        assertEquals(SCREEN_ORIENTATION_LANDSCAPE, windowOrientation(wide, null, portrait = false))
    }

    @Test fun tallGamesStillOpenUpright() {
        assertEquals(SCREEN_ORIENTATION_PORTRAIT, windowOrientation(tall, null, portrait = false))
    }

    @Test fun manualRotationOverridesOnlyThePreview() {
        assertEquals(SCREEN_ORIENTATION_PORTRAIT, windowOrientation(wide, false, portrait = true))
        assertEquals(SCREEN_ORIENTATION_LANDSCAPE, windowOrientation(tall, true, portrait = true))
        assertEquals(SCREEN_ORIENTATION_PORTRAIT, windowOrientation(null, true, portrait = true))
        assertEquals(SCREEN_ORIENTATION_USER, windowOrientation(null, false, portrait = false))
    }
}
