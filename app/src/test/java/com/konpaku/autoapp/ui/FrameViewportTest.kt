package com.konpaku.autoapp.ui

import org.junit.Assert.*
import org.junit.Test

class FrameViewportTest {
    @Test fun pinchingAwayFromCenterPreservesThePixelUnderTheFingers() {
        val original = FrameViewport()
        val zoomed = original.adjust(640, 360, 3f, 0f, 0f, 205f, 94f)
        assertEquals(original.x(205f, 640, 1280), zoomed.x(205f, 640, 1280))
        assertEquals(original.y(94f, 360, 720), zoomed.y(94f, 360, 720))
        val moved = zoomed.adjust(640, 360, 1f, 40f, -30f)
        assertEquals(410, moved.x(245f, 640, 1280))
        assertEquals(188, moved.y(64f, 360, 720))
    }

    @Test fun zoomAndPanAreBoundedAndReturningToFitResetsTheTransform() {
        val moved = FrameViewport().adjust(360, 640, 20f, -10000f, 10000f)
        assertEquals(8f, moved.scale)
        assertEquals(720, moved.x(360f, 360, 720))
        assertEquals(0, moved.y(0f, 640, 1280))
        val reset = moved.adjust(360, 640, .05f, 0f, 0f)
        assertEquals(1f, reset.scale)
        assertEquals(360, reset.x(180f, 360, 720))
        assertEquals(640, reset.y(320f, 640, 1280))
    }
}
