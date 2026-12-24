package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test

class StudioProjectTest {
    @Test fun reorderChangesRenderedOrderAndHitTest() {
        val a=StudioLayer(source=StudioSource.TEXT,name="A")
        val b=StudioLayer(source=StudioSource.QR,name="B")
        val scene=StudioScene(name="Test",layers=listOf(a,b))
        assertEquals(b.id,scene.hit(.4f,.4f)?.id)
        val moved=scene.move(a.id,1)
        assertEquals(listOf(b,a),moved.layers)
        assertEquals(a.id,moved.hit(.4f,.4f)?.id)
    }
    @Test fun transformedRectStaysOnCanvas() {
        val r=StudioRect().transform(3f,-3f,2f)
        assertTrue(r.x>=0f && r.y>=0f && r.x+r.w<=1.0001f && r.y+r.h<=1.0001f)
    }
    @Test fun noArtificialSceneOrLayerCountAndDuplicationHasNewIds() {
        val layers=List(250){StudioLayer(source=StudioSource.TEXT,name="Layer "+it)}
        val scene=StudioScene(name="Test",layers=layers)
        val copy=scene.duplicate()
        assertEquals(250,copy.layers.size)
        assertNotEquals(scene.id,copy.id)
        assertEquals(250,copy.layers.map{it.id}.toSet().size)
        assertTrue(copy.layers.none{l->layers.any{it.id==l.id}})
    }
    @Test fun lockedLayerCannotBeReordered() {
        val a=StudioLayer(source=StudioSource.TEXT,name="A",locked=true)
        val b=StudioLayer(source=StudioSource.TEXT,name="B")
        val scene=StudioScene(name="Test",layers=listOf(a,b))
        assertEquals(scene,scene.move(a.id,1))
    }
}
