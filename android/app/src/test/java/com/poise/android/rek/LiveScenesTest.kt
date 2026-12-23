package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveScenesTest {
    @Test fun imagePlacementPreservesRatioAndStaysOnCanvas() {
        assertArrayEquals(floatArrayOf(480f, 60f, 720f, 300f),
            LiveImagePlacement.bounds(960f, 540f, 400f, 400f, 66.66667f, 20f, 44.444443f), 0.01f)
        assertArrayEquals(floatArrayOf(690f, 270f, 960f, 540f),
            LiveImagePlacement.bounds(960f, 540f, 400f, 400f, 100f, 100f, 50f), .01f)
        assertArrayEquals(floatArrayOf(0f, 150f, 960f, 390f),
            LiveImagePlacement.bounds(960f, 540f, 400f, 100f, 50f, 50f, 100f), .01f)
    }

    @Test fun artworkSettingsAreBounded() {
        val spec = LiveSceneSpec(LiveSceneKind.OVERLAY, imageEnabled = true, imageX = Float.NaN,
            imageY = 120f, imageSize = 0f, imageOpacity = -5f).sanitized()
        assertEquals(50f, spec.imageX, 0f)
        assertEquals(100f, spec.imageY, 0f)
        assertEquals(5f, spec.imageSize, 0f)
        assertEquals(0f, spec.imageOpacity, 0f)
    }
    @Test fun transitionDurationAndFallback() {
        assertEquals(LiveTransition.CUT, LiveTransition.from("unknown"))
        assertEquals(0, LiveTransition.CUT.duration(400))
        assertEquals(200, LiveTransition.FADE.duration(0))
        assertEquals(1500, LiveTransition.SWIPE.duration(5000))
        assertEquals(700, LiveTransition.DIP.duration(700))
    }
    @Test fun sceneIdsAndCoveringAreExplicit() {
        assertEquals(LiveSceneKind.GAMEPLAY, LiveSceneKind.from("unknown"))
        assertFalse(LiveSceneKind.OVERLAY.coversScreen)
        assertTrue(LiveSceneKind.STARTING.coversScreen)
        assertTrue(LiveSceneKind.BREAK.coversScreen)
        assertTrue(LiveSceneKind.ENDING.coversScreen)
    }
    @Test fun sanitizeBoundedEditorValues() {
        val scene = LiveSceneSpec(LiveSceneKind.OVERLAY, "a".repeat(100), "line\nbreak", true, true, "unknown").sanitized()
        assertEquals(48, scene.title.length)
        assertEquals("linebreak", scene.subtitle)
        assertEquals("red", scene.accent)
        assertTrue(scene.frame)
        assertEquals(LiveSceneSpec(LiveSceneKind.GAMEPLAY), scene.copy(kind = LiveSceneKind.GAMEPLAY).sanitized())
    }
    @Test fun textureSizesKeepOrientationAndBoundMemory() {
        assertEquals(960 to 540, LiveSceneRenderer.textureSize(1920, 1080))
        assertEquals(540 to 960, LiveSceneRenderer.textureSize(1080, 1920))
        assertEquals(640 to 360, LiveSceneRenderer.textureSize(640, 360))
    }
}
