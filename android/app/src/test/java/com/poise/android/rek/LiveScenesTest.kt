package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class LiveScenesTest {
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
