package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class StudioUnifiedSourcesTest {
    @Test fun externalSourcesParticipateInSameLayerOrder() {
        val cam=StudioLayer(source=StudioSource.CAMERA,name="Camera")
        val text=StudioLayer(source=StudioSource.TEXT,name="Text")
        val web=StudioLayer(source=StudioSource.WEB,name="Web")
        val scene=StudioScene(name="Test",layers=listOf(cam,text,web))
        assertTrue(scene.unified)
        assertEquals(listOf(text,web,cam),scene.move(cam.id,2).layers)
        assertEquals(LiveEditorSource.CAMERA,cam.source.externalKind)
        assertNull(text.source.externalKind)
        assertNotEquals(cam.id,scene.duplicate().layers.first().id)
    }
}