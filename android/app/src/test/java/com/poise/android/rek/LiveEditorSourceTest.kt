package com.poise.android.rek

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveEditorSourceTest {
    @Test fun baseSceneHasOnlyLockedScreen() {
        assertEquals(listOf(LiveEditorSource.SCREEN), liveEditorLayers(LiveSceneSpec(LiveSceneKind.GAMEPLAY), emptySet()))
    }
    @Test fun listMatchesActualCompositorOrder() {
        val scene = LiveSceneSpec(LiveSceneKind.OVERLAY, title = "Overlay", frame = true, imageEnabled = true)
        val sources = setOf(LiveEditorSource.CAMERA, LiveEditorSource.WEB, LiveEditorSource.AVATAR, LiveEditorSource.REMOTE)
        assertEquals(listOf(LiveEditorSource.WEB, LiveEditorSource.REMOTE, LiveEditorSource.CAMERA, LiveEditorSource.AVATAR,
            LiveEditorSource.TEXT, LiveEditorSource.FRAME, LiveEditorSource.IMAGE, LiveEditorSource.SCREEN), liveEditorLayers(scene,sources))
    }
    @Test fun coverSceneRetainsCaptureAndBackground() {
        assertEquals(listOf(LiveEditorSource.BACKGROUND, LiveEditorSource.SCREEN),
            liveEditorLayers(LiveSceneSpec(LiveSceneKind.BREAK), emptySet()))
    }
}
