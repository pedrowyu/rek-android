package com.poise.android.rek
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class StudioVrmExpressionsTest{
    @Test fun vrm1NodeAndVrm0MeshBindings(){
        val modern="""{"asset":{"version":"2.0"},"meshes":[{}],"nodes":[{"mesh":0}],"extensions":{"VRMC_vrm":{"expressions":{"preset":{"happy":{"morphTargetBinds":[{"node":0,"index":2,"weight":0.8}]}}}}}}"""
        val legacy="""{"asset":{"version":"2.0"},"meshes":[{}],"nodes":[{"mesh":0},{"mesh":0}],"extensions":{"VRM":{"blendShapeMaster":{"blendShapeGroups":[{"presetName":"joy","binds":[{"mesh":0,"index":2,"weight":80}]}]}}}}"""
        val a=StudioVrmModel.prepare(modern.toByteArray())
        assertEquals(listOf(VrmMorph(0,2,.8f)),a.expressions["happy"]!!.binds)
        val b=StudioVrmModel.prepare(legacy.toByteArray())
        assertEquals(listOf(VrmMorph(0,2,.8f),VrmMorph(1,2,.8f)),b.expressions["happy"]!!.binds)
        assertTrue(String(a.bytes).contains("rek_vrm_node_0"))
    }
    @Test fun mouthBlinkAndBinaryOverride(){
        val b=VrmMorph(0,0,1f);val m=VrmMorph(0,1,1f)
        val expressions=mapOf("happy" to VrmExpression(listOf(b),true,mouthOverride="block"),"aa" to VrmExpression(listOf(m)))
        assertEquals(0f,StudioVrmMotion.mouth(null,1f),0f)
        assertEquals(1f,StudioVrmMotion.blink(3900),0f)
        val value=StudioVrmMotion.weights(expressions,StudioVrmSettings("happy",1f,lips=true),0,-12f)
        assertEquals(1f,value[b]!!,0f)
        assertEquals(0f,value[m]!!,0f)
    }
}
