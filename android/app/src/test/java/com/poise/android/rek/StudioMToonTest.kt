package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Parser/conversion/rewrite tests for the MToon implementation.
 * These cover JSON-level behavior only; shader compilation and rendering
 * still need a real device (see patch README).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StudioMToonTest {

    private fun assertVec(expected: FloatArray, actual: FloatArray, delta: Float = 0.001f) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i].toDouble(), actual[i].toDouble(), delta.toDouble())
    }

    @Test fun vrm1FullPropertyParse() {
        val doc = """
        {"asset":{"version":"2.0"},
         "extensionsUsed":["VRMC_vrm","VRMC_materials_mtoon"],
         "extensionsRequired":["VRMC_materials_mtoon"],
         "extensions":{"VRMC_vrm":{"specVersion":"1.0"}},
         "textures":[{"source":0},{"source":0},{"source":0},{"source":0}],
         "images":[{"mimeType":"image/png"}],
         "materials":[{
           "alphaMode":"MASK","alphaCutoff":0.3,"doubleSided":true,
           "pbrMetallicRoughness":{"baseColorFactor":[1,0.5,0.25,0.9],
             "baseColorTexture":{"index":0,"texCoord":1,
               "extensions":{"KHR_texture_transform":{"offset":[0.1,0.2],"scale":[2,3],"rotation":0.5}}}},
           "normalTexture":{"index":1,"scale":0.7},
           "emissiveFactor":[0.1,0.2,0.3],"emissiveTexture":{"index":2},
           "extensions":{
             "KHR_materials_emissive_strength":{"emissiveStrength":2.0},
             "VRMC_materials_mtoon":{
               "specVersion":"1.0",
               "shadeColorFactor":[0.2,0.1,0.4],
               "shadeMultiplyTexture":{"index":3},
               "shadingShiftFactor":-0.2,
               "shadingShiftTexture":{"index":3,"scale":0.5},
               "shadingToonyFactor":0.8,
               "giEqualizationFactor":0.6,
               "matcapFactor":[0.9,0.8,0.7],"matcapTexture":{"index":3},
               "parametricRimColorFactor":[1,0,0],
               "parametricRimLiftFactor":0.1,
               "parametricRimFresnelPowerFactor":3.0,
               "rimMultiplyTexture":{"index":3},
               "rimLightingMixFactor":0.4,
               "outlineWidthMode":"screenCoordinates",
               "outlineWidthFactor":0.006,
               "outlineWidthMultiplyTexture":{"index":3},
               "outlineColorFactor":[0.05,0.05,0.05],
               "outlineLightingMixFactor":0.9,
               "transparentWithZWrite":true,
               "renderQueueOffsetNumber":5,
               "uvAnimationMaskTexture":{"index":3},
               "uvAnimationScrollXSpeedFactor":0.25,
               "uvAnimationScrollYSpeedFactor":-0.5,
               "uvAnimationRotationSpeedFactor":1.5
             }
           }
         }],
         "meshes":[{"primitives":[{"material":0,"attributes":{"POSITION":0,"COLOR_0":1}}]}],
         "nodes":[{"mesh":0}]
        }""".trimIndent()
        val model = StudioVrmModel.prepare(doc.toByteArray())
        val spec = model.mtoon.specs[0] ?: throw AssertionError("MToon spec missing")
        assertVec(floatArrayOf(1f, 0.5f, 0.25f, 0.9f), spec.baseColor)
        assertEquals(0, spec.baseTex!!.index)
        assertEquals(1, spec.baseTex!!.texCoord)
        assertEquals(0.1f, spec.baseTex!!.offsetX, 0.001f)
        assertEquals(2f, spec.baseTex!!.scaleX, 0.001f)
        assertEquals(0.5f, spec.baseTex!!.rotation, 0.001f)
        assertVec(floatArrayOf(0.2f, 0.1f, 0.4f), spec.shadeColor)
        assertEquals(3, spec.shadeTex!!.index)
        assertEquals(-0.2f, spec.shadingShift, 0.001f)
        assertEquals(0.5f, spec.shadingShiftScale, 0.001f)
        assertEquals(0.8f, spec.shadingToony, 0.001f)
        assertEquals(0.6f, spec.giEqualization, 0.001f)
        assertVec(floatArrayOf(0.9f, 0.8f, 0.7f), spec.matcapFactor)
        assertVec(floatArrayOf(1f, 0f, 0f), spec.rimColor)
        assertEquals(0.1f, spec.rimLift, 0.001f)
        assertEquals(3f, spec.rimPower, 0.001f)
        assertEquals(0.4f, spec.rimLightingMix, 0.001f)
        assertEquals(MToonOutlineMode.SCREEN, spec.outlineMode)
        assertEquals(0.006f, spec.outlineWidth, 0.0001f)
        assertTrue(spec.hasOutline)
        assertTrue(model.mtoon.hasOutline)
        assertEquals(MToonAlphaMode.MASK, spec.alphaMode)
        assertEquals(0.3f, spec.alphaCutoff, 0.001f)
        assertTrue(spec.doubleSided)
        assertTrue(spec.transparentWithZWrite)
        assertEquals(5, spec.renderQueueOffset)
        // Emissive strength folded into the factor.
        assertVec(floatArrayOf(0.2f, 0.4f, 0.6f), spec.emissiveFactor)
        assertEquals(0.7f, spec.normalScale, 0.001f)
        assertEquals(0.25f, spec.uvScrollX, 0.001f)
        assertEquals(-0.5f, spec.uvScrollY, 0.001f)
        assertEquals(1.5f, spec.uvRotation, 0.001f)
        assertTrue(spec.hasUvAnimation)
    }

    @Test fun vrm1RewriteRemovesMToonAndNeverAddsUnlit() {
        val doc = """
        {"asset":{"version":"2.0"},
         "extensionsUsed":["VRMC_materials_mtoon","KHR_materials_unlit"],
         "extensionsRequired":["VRMC_materials_mtoon"],
         "extensions":{"VRMC_vrm":{"specVersion":"1.0"}},
         "textures":[{"source":0}],"images":[{"mimeType":"image/png"}],
         "materials":[
           {"pbrMetallicRoughness":{"baseColorTexture":{"index":0}},
            "extensions":{"VRMC_materials_mtoon":{"specVersion":"1.0"},
                          "KHR_materials_unlit":{}}},
           {"pbrMetallicRoughness":{"baseColorFactor":[0,1,0,1]}}
         ],
         "meshes":[{"primitives":[
           {"material":0,"attributes":{"POSITION":0,"COLOR_0":1,"COLOR_1":2}},
           {"material":1,"attributes":{"POSITION":0,"COLOR_0":1}}
         ]}],
         "nodes":[{"mesh":0}]
        }""".trimIndent()
        val model = StudioVrmModel.prepare(doc.toByteArray())
        val out = String(model.bytes)
        assertFalse(out.contains("VRMC_materials_mtoon"))
        assertFalse(out.contains("KHR_materials_unlit"))
        // Vertex colors dropped only from the MToon primitive.
        assertEquals(1, out.split("COLOR_0").size - 1)
        assertFalse(out.contains("COLOR_1"))
        // Node renamed for exact primitive mapping even without expressions.
        assertTrue(out.contains("rek_vrm_node_0"))
        // Primitive mapping covers both primitives.
        assertEquals(
            listOf(MToonPrimitiveRef(0, 0, 0), MToonPrimitiveRef(0, 1, 1)),
            model.mtoon.primitives,
        )
        assertEquals(setOf(0), model.mtoon.specs.keys)
    }

    @Test fun vrm0Conversion() {
        val doc = """
        {"asset":{"version":"2.0"},
         "extensions":{"VRM":{"materialProperties":[{
           "name":"Body","shader":"VRM/MToon","renderQueue":3010,
           "keywordMap":{"_ALPHABLEND_ON":true},
           "floatProperties":{
             "_BlendMode":2,"_ZWrite":1,"_CullMode":0,"_Cutoff":0.4,
             "_ShadeShift":0.0,"_ShadeToony":0.9,"_IndirectLightIntensity":0.1,
             "_RimLightingMix":0.0,"_RimFresnelPower":2.0,"_RimLift":0.05,
             "_OutlineWidthMode":1,"_OutlineWidth":0.5,"_OutlineLightingMix":1.0,
             "_BumpScale":0.8,"_UvAnimScrollX":0.1
           },
           "vectorProperties":{
             "_Color":[1,0,0,1],
             "_ShadeColor":[0.5,0.5,0.5,1],
             "_EmissionColor":[0,0.5,0,1],
             "_RimColor":[0,0,1,1],
             "_OutlineColor":[0,0,0,1],
             "_MainTex_ST":[2,2,0.25,0.5]
           },
           "textureProperties":{"_MainTex":0,"_ShadeTexture":1,"_SphereAdd":1,"_BumpMap":1}
         }]}},
         "textures":[{"source":0},{"source":0}],
         "images":[{"mimeType":"image/png"}],
         "materials":[{}],
         "meshes":[{"primitives":[{"material":0,"attributes":{"POSITION":0}}]}],
         "nodes":[{"mesh":0}]
        }""".trimIndent()
        val model = StudioVrmModel.prepare(doc.toByteArray())
        val spec = model.mtoon.specs[0] ?: throw AssertionError("VRM0 MToon spec missing")
        assertEquals(MToonAlphaMode.BLEND, spec.alphaMode)
        assertTrue(spec.transparentWithZWrite)
        assertTrue(spec.doubleSided)
        assertEquals(0.4f, spec.alphaCutoff, 0.001f)
        // sRGB -> linear: red stays 1, 0.5 -> ~0.214.
        assertVec(floatArrayOf(1f, 0f, 0f, 1f), spec.baseColor)
        assertVec(floatArrayOf(0.214f, 0.214f, 0.214f), spec.shadeColor, 0.002f)
        assertVec(floatArrayOf(0f, 0.214f, 0f), spec.emissiveFactor, 0.002f)
        assertVec(floatArrayOf(0f, 0f, 1f), spec.rimColor)
        // Shift/toony conversion: toony'=lerp(.9,1,.5)=.95, shift'=-0-(1-.95)=-.05
        assertEquals(0.95f, spec.shadingToony, 0.001f)
        assertEquals(-0.05f, spec.shadingShift, 0.001f)
        assertEquals(0.9f, spec.giEqualization, 0.001f)
        assertEquals(1, spec.matcapTex!!.index)
        assertVec(floatArrayOf(1f, 1f, 1f), spec.matcapFactor)
        assertEquals(MToonOutlineMode.WORLD, spec.outlineMode)
        assertEquals(0.005f, spec.outlineWidth, 0.0001f)
        assertEquals(0.8f, spec.normalScale, 0.001f)
        assertEquals(1, spec.renderQueueOffset)
        // _MainTex_ST = [scaleX, scaleY, offsetX, offsetY]
        assertEquals(0, spec.baseTex!!.index)
        assertEquals(2f, spec.baseTex!!.scaleX, 0.001f)
        assertEquals(0.25f, spec.baseTex!!.offsetX, 0.001f)
        assertEquals(0.5f, spec.baseTex!!.offsetY, 0.001f)
        // Rewrite fills standard fields for gltfio from legacy properties.
        val out = String(model.bytes)
        assertTrue(out.contains("baseColorTexture"))
        assertTrue(out.contains("normalTexture"))
        assertTrue(out.contains("\"alphaMode\":\"BLEND\""))
        assertFalse(out.contains("KHR_materials_unlit"))
    }

    @Test fun vrm0AlphaTestAndDefaults() {
        val doc = """
        {"asset":{"version":"2.0"},
         "extensions":{"VRM":{"materialProperties":[{
           "shader":"VRM/MToon",
           "keywordMap":{"_ALPHATEST_ON":true},
           "floatProperties":{"_BlendMode":1,"_CullMode":2},
           "vectorProperties":{},
           "textureProperties":{}
         }]}},
         "materials":[{}],
         "meshes":[{"primitives":[{"material":0,"attributes":{"POSITION":0}}]}],
         "nodes":[{"mesh":0}]
        }""".trimIndent()
        val spec = StudioVrmModel.prepare(doc.toByteArray()).mtoon.specs[0]
            ?: throw AssertionError("spec missing")
        assertEquals(MToonAlphaMode.MASK, spec.alphaMode)
        assertEquals(0.5f, spec.alphaCutoff, 0.001f)
        assertFalse(spec.doubleSided)
        assertFalse(spec.transparentWithZWrite)
        assertEquals(MToonOutlineMode.NONE, spec.outlineMode)
        assertFalse(spec.hasOutline)
        assertVec(floatArrayOf(1f, 1f, 1f, 1f), spec.baseColor)
    }

    @Test fun nonMToonModelUntouched() {
        val doc = """
        {"asset":{"version":"2.0"},
         "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[1,0,0,1]}}],
         "meshes":[{"primitives":[{"material":0,"attributes":{"POSITION":0}}]}],
         "nodes":[{"mesh":0}]
        }""".trimIndent()
        val bytes = doc.toByteArray()
        val model = StudioVrmModel.prepare(bytes)
        assertTrue(model.mtoon.specs.isEmpty())
        assertFalse(model.mtoon.hasOutline)
        assertArrayEquals(bytes, model.bytes)
    }

    @Test fun primitiveMappingSharedMesh() {
        val doc = """
        {"asset":{"version":"2.0"},
         "extensions":{"VRMC_vrm":{"specVersion":"1.0"}},
         "materials":[
           {"extensions":{"VRMC_materials_mtoon":{"specVersion":"1.0"}}},
           {"pbrMetallicRoughness":{}}
         ],
         "meshes":[{"primitives":[
           {"material":0,"attributes":{"POSITION":0}},
           {"material":1,"attributes":{"POSITION":0}},
           {"attributes":{"POSITION":0}}
         ]}],
         "nodes":[{"mesh":0},{"mesh":0},{"name":"bone"}]
        }""".trimIndent()
        val model = StudioVrmModel.prepare(doc.toByteArray())
        assertEquals(
            listOf(
                MToonPrimitiveRef(0, 0, 0), MToonPrimitiveRef(0, 1, 1),
                MToonPrimitiveRef(1, 0, 0), MToonPrimitiveRef(1, 1, 1),
            ),
            model.mtoon.primitives,
        )
    }

    @Test fun invalidValuesAreClamped() {
        val doc = """
        {"asset":{"version":"2.0"},
         "extensions":{"VRMC_vrm":{"specVersion":"1.0"}},
         "materials":[{
           "alphaMode":"MASK","alphaCutoff":7,
           "extensions":{"VRMC_materials_mtoon":{
             "specVersion":"1.0",
             "shadingShiftFactor":99,
             "shadingToonyFactor":-3,
             "giEqualizationFactor":2,
             "parametricRimFresnelPowerFactor":10000,
             "outlineWidthMode":"worldCoordinates",
             "outlineWidthFactor":50,
             "renderQueueOffsetNumber":9999,
             "shadeMultiplyTexture":{"index":42}
           }}
         }],
         "meshes":[{"primitives":[{"material":0,"attributes":{"POSITION":0}}]}],
         "nodes":[{"mesh":0}]
        }""".trimIndent()
        val spec = StudioVrmModel.prepare(doc.toByteArray()).mtoon.specs[0]
            ?: throw AssertionError("spec missing")
        assertEquals(1f, spec.alphaCutoff, 0.001f)
        assertEquals(1f, spec.shadingShift, 0.001f)
        assertEquals(0f, spec.shadingToony, 0.001f)
        assertEquals(1f, spec.giEqualization, 0.001f)
        assertEquals(64f, spec.rimPower, 0.001f)
        assertEquals(1f, spec.outlineWidth, 0.001f)
        assertEquals(32, spec.renderQueueOffset)
        assertNull(spec.shadeTex) // texture index out of range
    }

    @Test fun rampMath() {
        assertEquals(0f, StudioMToonMath.ramp(-1f, 0f, 0.9f), 0.001f)
        assertEquals(1f, StudioMToonMath.ramp(1f, 0f, 0.9f), 0.001f)
        assertEquals(0.5f, StudioMToonMath.ramp(0f, 0f, 0.9f), 0.001f)
        // Positive shift moves the terminator toward the shade side.
        assertTrue(StudioMToonMath.ramp(-0.3f, 0.5f, 0.9f) > 0.9f)
        assertTrue(StudioMToonMath.ramp(0.3f, -0.5f, 0.9f) < 0.1f)
        // Lower toony = softer transition.
        assertTrue(StudioMToonMath.ramp(0.2f, 0f, 0f) < StudioMToonMath.ramp(0.2f, 0f, 1f))
        assertEquals(0.214f, StudioMToonMath.srgbToLinear(0.5f), 0.002f)
        assertEquals(1f, StudioMToonMath.srgbToLinear(1f), 0.001f)
        assertEquals(0f, StudioMToonMath.srgbToLinear(0f), 0.001f)
    }
}
