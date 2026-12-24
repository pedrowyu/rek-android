package com.poise.android.rek

import android.graphics.BitmapFactory
import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.filamat.MaterialBuilder
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Real MToon shading for VRM 1.0 (VRMC_materials_mtoon) and VRM 0.x
 * (extensions.VRM.materialProperties with shader "VRM/MToon").
 *
 * This replaces the old KHR_materials_unlit fallback. There is no unlit path
 * anywhere in this file: a material that cannot get a custom MToon material
 * (shader compile failure, undecodable texture, ...) keeps the glTF PBR
 * ubershader material gltfio already created for it, and the failure is
 * logged. PBR is a lit model, never unlit.
 *
 * Architecture
 * ------------
 * 1. [StudioMToonParser.prepare] parses every MToon material into a unified
 *    [MToonSpec] (VRM 0.x values are converted to VRM 1.0 semantics), records
 *    the node/primitive -> material mapping, and rewrites the in-memory glTF
 *    document handed to gltfio: the MToon extension is removed (gltfio does
 *    not know it), standard base/normal/emissive/alpha fields are filled in
 *    so gltfio still generates tangents and a sane PBR fallback, vertex
 *    colors are dropped from MToon primitives (MToon ignores them), and
 *    KHR_materials_unlit is never added.
 * 2. [StudioMToonMaterialCache] compiles custom Filament materials at runtime
 *    with filamat's MaterialBuilder: shading model LIT +
 *    customSurfaceShading(true). Custom surface shading only exists on the
 *    lit model, and it is what makes a true toon ramp possible: the fragment
 *    `surfaceShading()` callback runs per light and mixes shade/lit colors
 *    with a smoothstep ramp over dot(normal, light) + shadingShift, instead
 *    of Filament's PBR BRDF. Rim, matcap, emission and the GI-equalization
 *    ambient approximation are added through postLightingColor with additive
 *    post-lighting blending.
 * 3. [StudioMToonRuntime] binds one MaterialInstance per glTF material and
 *    swaps it onto every renderable primitive that uses that material via
 *    RenderableManager.setMaterialInstanceAt. Non-MToon primitives keep
 *    their ubershader PBR material untouched.
 * 4. Outline is a second gltfio instance of the same asset
 *    (AssetLoader.createInstancedAsset) whose MToon primitives get an
 *    outline material variant: front faces culled, vertices displaced along
 *    the (skinned + morphed) world normal in materialVertex. Primitives
 *    without outline get a hidden material (cull front+back, no color/depth
 *    write). The renderer drives both instances with the same animation,
 *    morph weights and spring transforms, so morph/spring stay in sync.
 *
 * Textures: gltfio does not expose the Texture objects it creates, and the
 * Java MaterialInstance API in Filament 1.56 has no verified texture getter,
 * so the existing ubershader texture bindings cannot be copied into a custom
 * material. The extra MToon maps (shade, rim, matcap, shading shift,
 * outline width, UV-animation mask) are not standard glTF slots either, so
 * gltfio would never load them. Therefore this file decodes the embedded
 * images itself (GLB BIN chunk / data URIs, PNG/JPEG via BitmapFactory) and
 * uploads its own Filament textures. Cost: base/normal/emissive textures of
 * MToon materials exist twice on the GPU (gltfio's copy is still needed for
 * tangent generation and the PBR fallback). KTX2/BasisU images cannot be
 * decoded here; the affected sampler slot is simply left unbound and the
 * factor-only color is used, with a log line.
 *
 * NOT device-validated. See README.md in the patch root for the compile-risk
 * list and the on-device checklist (UV orientation, normal green channel,
 * matcap orientation, light-intensity calibration, outline width).
 */

internal enum class MToonAlphaMode { OPAQUE, MASK, BLEND }
internal enum class MToonOutlineMode { NONE, WORLD, SCREEN }

/** A glTF texture reference: texture index, UV set and KHR_texture_transform. */
internal data class MToonTexRef(
    val index: Int,
    val texCoord: Int = 0,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotation: Float = 0f,
)

/**
 * Unified MToon material, VRM 1.0 semantics. All colors are linear RGB(A);
 * VRM 0.x sRGB colors are converted during parsing. Texture references are
 * glTF texture indices into the original document.
 */
internal data class MToonSpec(
    val materialIndex: Int,
    val baseColor: FloatArray,          // linear RGBA
    val baseTex: MToonTexRef?,
    val shadeColor: FloatArray,         // linear RGB
    val shadeTex: MToonTexRef?,
    val shadingShift: Float,
    val shadingShiftTex: MToonTexRef?,
    val shadingShiftScale: Float,
    val shadingToony: Float,
    val giEqualization: Float,
    val matcapFactor: FloatArray,       // linear RGB
    val matcapTex: MToonTexRef?,
    val rimColor: FloatArray,           // linear RGB
    val rimLift: Float,
    val rimPower: Float,
    val rimTex: MToonTexRef?,
    val rimLightingMix: Float,
    val outlineMode: MToonOutlineMode,
    val outlineWidth: Float,            // meters (WORLD) or screen-height fraction (SCREEN)
    val outlineWidthTex: MToonTexRef?,
    val outlineColor: FloatArray,       // linear RGB
    val outlineLightingMix: Float,
    val alphaMode: MToonAlphaMode,
    val alphaCutoff: Float,
    val doubleSided: Boolean,
    val transparentWithZWrite: Boolean,
    val renderQueueOffset: Int,
    val emissiveFactor: FloatArray,     // linear RGB, emissive strength already applied
    val emissiveTex: MToonTexRef?,
    val normalTex: MToonTexRef?,
    val normalScale: Float,
    val uvAnimMaskTex: MToonTexRef?,
    val uvScrollX: Float,
    val uvScrollY: Float,
    val uvRotation: Float,
) {
    val hasOutline get() = outlineMode != MToonOutlineMode.NONE && outlineWidth > 0f
    val hasUvAnimation get() = uvScrollX != 0f || uvScrollY != 0f || uvRotation != 0f
}

/** One renderable primitive: glTF node index + primitive index -> material. */
internal data class MToonPrimitiveRef(val nodeIndex: Int, val primitiveIndex: Int, val materialIndex: Int)

internal data class MToonModel(
    val specs: Map<Int, MToonSpec>,
    val primitives: List<MToonPrimitiveRef>,
) {
    val hasOutline get() = specs.values.any { it.hasOutline }
    companion object { val EMPTY = MToonModel(emptyMap(), emptyList()) }
}

internal object StudioMToonMath {
    /** Toon ramp shared by the shader and the unit tests. */
    fun ramp(dotNL: Float, shift: Float, toony: Float): Float {
        val width = max(1f - toony.coerceIn(0f, 1f), 0.02f)
        val x = ((dotNL + shift) / width).coerceIn(-1f, 1f) * 0.5f + 0.5f
        return x * x * (3f - 2f * x) // smoothstep(-width, width, dotNL + shift)
    }

    fun srgbToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }
}

/**
 * Parses MToon materials out of a glTF document and rewrites the document
 * for gltfio. Pure JSON work: no Filament calls, unit-testable.
 */
internal object StudioMToonParser {
    private const val MTOON = "VRMC_materials_mtoon"
    private const val UNLIT = "KHR_materials_unlit"
    private const val SPEC_GLOSS = "KHR_materials_pbrSpecularGlossiness"
    private const val EMISSIVE_STRENGTH = "KHR_materials_emissive_strength"
    private const val MAX_MATERIALS = 4096

    /**
     * Parse + rewrite in one step. Returns [MToonModel.EMPTY] and leaves the
     * document untouched when the model has no MToon materials.
     */
    fun prepare(doc: JSONObject): MToonModel {
        val materials = doc.optJSONArray("materials") ?: return MToonModel.EMPTY
        if (materials.length() > MAX_MATERIALS) return MToonModel.EMPTY
        val textureCount = doc.optJSONArray("textures")?.length() ?: 0
        val legacy = doc.optJSONObject("extensions")?.optJSONObject("VRM")?.optJSONArray("materialProperties")
        val specs = linkedMapOf<Int, MToonSpec>()
        for (i in 0 until materials.length()) {
            val mat = materials.optJSONObject(i) ?: continue
            val ext = mat.optJSONObject("extensions")
            val modern = ext?.optJSONObject(MTOON)
            val old = legacy?.optJSONObject(i)?.takeIf { it.optString("shader") == "VRM/MToon" }
            val spec = when {
                modern != null -> parseV1(i, mat, modern, textureCount)
                old != null -> parseV0(i, mat, old, textureCount)
                else -> null
            }
            if (spec != null) specs[i] = spec
        }
        if (specs.isEmpty()) return MToonModel.EMPTY
        rewrite(doc, materials, specs)
        return MToonModel(specs, primitiveRefs(doc))
    }

    // ---- shared helpers -------------------------------------------------

    private fun finite(v: Double, fallback: Float): Float =
        if (v.isFinite()) v.toFloat() else fallback

    private fun num(o: JSONObject?, key: String, fallback: Float, min: Float, max: Float): Float =
        finite(o?.optDouble(key, fallback.toDouble()) ?: fallback.toDouble(), fallback).coerceIn(min, max)

    /** Reads up to [size] floats from a JSON array, padding with [fallback]. */
    private fun vec(a: JSONArray?, size: Int, fallback: FloatArray): FloatArray {
        val out = FloatArray(size) { fallback.getOrElse(it) { 0f } }
        if (a != null) for (i in 0 until min(size, a.length())) {
            out[i] = finite(a.optDouble(i, out[i].toDouble()), out[i])
        }
        return out
    }

    private fun texRef(o: JSONObject?, textureCount: Int): MToonTexRef? {
        if (o == null) return null
        val index = o.optInt("index", -1)
        if (index !in 0 until textureCount) return null
        var texCoord = o.optInt("texCoord", 0).coerceIn(0, 1)
        var offsetX = 0f; var offsetY = 0f; var scaleX = 1f; var scaleY = 1f; var rotation = 0f
        val transform = o.optJSONObject("extensions")?.optJSONObject("KHR_texture_transform")
        if (transform != null) {
            val offset = vec(transform.optJSONArray("offset"), 2, floatArrayOf(0f, 0f))
            val scale = vec(transform.optJSONArray("scale"), 2, floatArrayOf(1f, 1f))
            offsetX = offset[0]; offsetY = offset[1]; scaleX = scale[0]; scaleY = scale[1]
            rotation = finite(transform.optDouble("rotation", 0.0), 0f)
            if (transform.has("texCoord")) texCoord = transform.optInt("texCoord", texCoord).coerceIn(0, 1)
        }
        return MToonTexRef(index, texCoord, offsetX, offsetY, scaleX, scaleY, rotation)
    }

    private fun alphaModeOf(mat: JSONObject): MToonAlphaMode = when (mat.optString("alphaMode", "OPAQUE")) {
        "MASK" -> MToonAlphaMode.MASK
        "BLEND" -> MToonAlphaMode.BLEND
        else -> MToonAlphaMode.OPAQUE
    }

    private fun emissiveStrength(mat: JSONObject): Float =
        num(mat.optJSONObject("extensions")?.optJSONObject(EMISSIVE_STRENGTH), "emissiveStrength", 1f, 0f, 100f)

    // ---- VRM 1.0 ----------------------------------------------------------

    private fun parseV1(index: Int, mat: JSONObject, mtoon: JSONObject, textureCount: Int): MToonSpec {
        val pbr = mat.optJSONObject("pbrMetallicRoughness")
        val baseColor = vec(pbr?.optJSONArray("baseColorFactor"), 4, floatArrayOf(1f, 1f, 1f, 1f))
        val strength = emissiveStrength(mat)
        val emissive = vec(mat.optJSONArray("emissiveFactor"), 3, floatArrayOf(0f, 0f, 0f))
        for (i in emissive.indices) emissive[i] *= strength
        val shiftTex = mtoon.optJSONObject("shadingShiftTexture")
        val outlineMode = when (mtoon.optString("outlineWidthMode", "none")) {
            "worldCoordinates" -> MToonOutlineMode.WORLD
            "screenCoordinates" -> MToonOutlineMode.SCREEN
            else -> MToonOutlineMode.NONE
        }
        return MToonSpec(
            materialIndex = index,
            baseColor = baseColor,
            baseTex = texRef(pbr?.optJSONObject("baseColorTexture"), textureCount),
            shadeColor = vec(mtoon.optJSONArray("shadeColorFactor"), 3, floatArrayOf(0f, 0f, 0f)),
            shadeTex = texRef(mtoon.optJSONObject("shadeMultiplyTexture"), textureCount),
            shadingShift = num(mtoon, "shadingShiftFactor", 0f, -1f, 1f),
            shadingShiftTex = texRef(shiftTex, textureCount),
            shadingShiftScale = num(shiftTex, "scale", 1f, -4f, 4f),
            shadingToony = num(mtoon, "shadingToonyFactor", 0.9f, 0f, 1f),
            giEqualization = num(mtoon, "giEqualizationFactor", 0.9f, 0f, 1f),
            matcapFactor = vec(mtoon.optJSONArray("matcapFactor"), 3, floatArrayOf(1f, 1f, 1f)),
            matcapTex = texRef(mtoon.optJSONObject("matcapTexture"), textureCount),
            rimColor = vec(mtoon.optJSONArray("parametricRimColorFactor"), 3, floatArrayOf(0f, 0f, 0f)),
            rimLift = num(mtoon, "parametricRimLiftFactor", 0f, 0f, 1f),
            rimPower = num(mtoon, "parametricRimFresnelPowerFactor", 5f, 0f, 64f),
            rimTex = texRef(mtoon.optJSONObject("rimMultiplyTexture"), textureCount),
            rimLightingMix = num(mtoon, "rimLightingMixFactor", 1f, 0f, 1f),
            outlineMode = outlineMode,
            outlineWidth = num(mtoon, "outlineWidthFactor", 0f, 0f, 1f),
            outlineWidthTex = texRef(mtoon.optJSONObject("outlineWidthMultiplyTexture"), textureCount),
            outlineColor = vec(mtoon.optJSONArray("outlineColorFactor"), 3, floatArrayOf(0f, 0f, 0f)),
            outlineLightingMix = num(mtoon, "outlineLightingMixFactor", 1f, 0f, 1f),
            alphaMode = alphaModeOf(mat),
            alphaCutoff = num(mat, "alphaCutoff", 0.5f, 0f, 1f),
            doubleSided = mat.optBoolean("doubleSided", false),
            transparentWithZWrite = mtoon.optBoolean("transparentWithZWrite", false),
            renderQueueOffset = mtoon.optInt("renderQueueOffsetNumber", 0).coerceIn(-32, 32),
            emissiveFactor = emissive,
            emissiveTex = texRef(mat.optJSONObject("emissiveTexture"), textureCount),
            normalTex = texRef(mat.optJSONObject("normalTexture"), textureCount),
            normalScale = num(mat.optJSONObject("normalTexture"), "scale", 1f, -4f, 4f),
            uvAnimMaskTex = texRef(mtoon.optJSONObject("uvAnimationMaskTexture"), textureCount),
            uvScrollX = num(mtoon, "uvAnimationScrollXSpeedFactor", 0f, -16f, 16f),
            uvScrollY = num(mtoon, "uvAnimationScrollYSpeedFactor", 0f, -16f, 16f),
            uvRotation = num(mtoon, "uvAnimationRotationSpeedFactor", 0f, -16f, 16f),
        )
    }

    // ---- VRM 0.x ----------------------------------------------------------
    // materialProperties[i] mirrors materials[i]. Colors are sRGB (Unity
    // Color), texture transforms live in vectorProperties "<name>_ST" as
    // [scaleX, scaleY, offsetX, offsetY]. Conversion to VRM 1.0 semantics
    // follows the same rules three-vrm's v0compat uses.

    private fun parseV0(index: Int, mat: JSONObject, old: JSONObject, textureCount: Int): MToonSpec {
        val floats = old.optJSONObject("floatProperties")
        val vectors = old.optJSONObject("vectorProperties")
        val textures = old.optJSONObject("textureProperties")
        val keywords = old.optJSONObject("keywordMap")
        fun f(key: String, fallback: Float, min: Float = -16f, max: Float = 16f) =
            num(floats, key, fallback, min, max)
        fun color(key: String, fallback: FloatArray): FloatArray {
            val c = vec(vectors?.optJSONArray(key), 4, fallback)
            // Unity colors are sRGB; alpha stays as-is.
            return floatArrayOf(
                StudioMToonMath.srgbToLinear(c[0]),
                StudioMToonMath.srgbToLinear(c[1]),
                StudioMToonMath.srgbToLinear(c[2]),
                c[3].coerceIn(0f, 1f),
            )
        }
        fun tex(key: String): MToonTexRef? {
            val texIndex = textures?.optInt(key, -1) ?: -1
            if (texIndex !in 0 until textureCount) return null
            val st = vec(vectors?.optJSONArray(key + "_ST"), 4, floatArrayOf(1f, 1f, 0f, 0f))
            return MToonTexRef(texIndex, 0, st[2], st[3], st[0], st[1], 0f)
        }
        // Standard glTF fields win when the exporter filled them in; the
        // legacy properties are the fallback (same rule the old code used).
        val pbr = mat.optJSONObject("pbrMetallicRoughness")
        val baseColor = if (pbr?.has("baseColorFactor") == true) {
            vec(pbr.optJSONArray("baseColorFactor"), 4, floatArrayOf(1f, 1f, 1f, 1f))
        } else color("_Color", floatArrayOf(1f, 1f, 1f, 1f))
        val baseTex = texRef(pbr?.optJSONObject("baseColorTexture"), textureCount) ?: tex("_MainTex")
        val normalTex = texRef(mat.optJSONObject("normalTexture"), textureCount) ?: tex("_BumpMap")
        val normalScale = if (mat.has("normalTexture")) {
            num(mat.optJSONObject("normalTexture"), "scale", 1f, -4f, 4f)
        } else f("_BumpScale", 1f, -4f, 4f)
        val strength = emissiveStrength(mat)
        val emissive = if (mat.has("emissiveFactor")) {
            vec(mat.optJSONArray("emissiveFactor"), 3, floatArrayOf(0f, 0f, 0f))
        } else color("_EmissionColor", floatArrayOf(0f, 0f, 0f, 1f)).copyOf(3)
        for (i in emissive.indices) emissive[i] *= strength
        val emissiveTex = texRef(mat.optJSONObject("emissiveTexture"), textureCount) ?: tex("_EmissionMap")

        val blendMode = f("_BlendMode", 0f, 0f, 3f).toInt()
        val alphaMode = when {
            keywords?.optBoolean("_ALPHABLEND_ON") == true -> MToonAlphaMode.BLEND
            keywords?.optBoolean("_ALPHATEST_ON") == true -> MToonAlphaMode.MASK
            mat.has("alphaMode") -> alphaModeOf(mat)
            blendMode == 1 -> MToonAlphaMode.MASK
            blendMode == 2 || blendMode == 3 -> MToonAlphaMode.BLEND
            else -> MToonAlphaMode.OPAQUE
        }
        val transparentWithZWrite = alphaMode == MToonAlphaMode.BLEND &&
            (blendMode == 3 || f("_ZWrite", 0f, 0f, 1f) >= 0.5f)
        val doubleSided = if (mat.has("doubleSided")) mat.optBoolean("doubleSided")
            else f("_CullMode", 2f, 0f, 2f).toInt() == 0

        // Shade shift/toony conversion (three-vrm v0compat):
        //   toony' = lerp(toony, 1, 0.5 + 0.5 * shift)
        //   shift' = -shift - (1 - toony')
        val rawShift = f("_ShadeShift", 0f, -1f, 1f)
        val rawToony = f("_ShadeToony", 0.9f, 0f, 1f)
        val toony = (rawToony + (1f - rawToony) * (0.5f + 0.5f * rawShift)).coerceIn(0f, 1f)
        val shift = (-rawShift - (1f - toony)).coerceIn(-1f, 1f)
        val indirect = f("_IndirectLightIntensity", 0.1f, 0f, 1f)
        val giEqualization = if (indirect > 0f) (1f - indirect).coerceIn(0f, 1f) else 0.9f

        val outlineMode = when (f("_OutlineWidthMode", 0f, 0f, 2f).toInt()) {
            1 -> MToonOutlineMode.WORLD
            2 -> MToonOutlineMode.SCREEN
            else -> MToonOutlineMode.NONE
        }
        // VRM 0.x outline width is authored ~0.5 for both modes; VRM 1.0
        // world width is meters and screen width is a frame fraction, both
        // ~0.005 for the same look, hence the 0.01 factor. _OutlineScaledMax-
        // Distance has no VRM 1.0 equivalent and is ignored.
        val outlineWidth = f("_OutlineWidth", 0.5f, 0f, 4f) * 0.01f
        val matcapTex = tex("_SphereAdd")
        return MToonSpec(
            materialIndex = index,
            baseColor = baseColor,
            baseTex = baseTex,
            shadeColor = color("_ShadeColor", floatArrayOf(0.97f, 0.81f, 0.86f, 1f)).copyOf(3),
            shadeTex = tex("_ShadeTexture"),
            shadingShift = shift,
            shadingShiftTex = null, // _ShadingGradeTexture is a shadow grade map, not a shift map
            shadingShiftScale = 1f,
            shadingToony = toony,
            giEqualization = giEqualization,
            matcapFactor = floatArrayOf(1f, 1f, 1f),
            matcapTex = matcapTex,
            rimColor = color("_RimColor", floatArrayOf(0f, 0f, 0f, 1f)).copyOf(3),
            rimLift = f("_RimLift", 0f, 0f, 1f),
            rimPower = f("_RimFresnelPower", 1f, 0f, 64f),
            rimTex = tex("_RimTexture"),
            rimLightingMix = f("_RimLightingMix", 0f, 0f, 1f),
            outlineMode = outlineMode,
            outlineWidth = outlineWidth,
            outlineWidthTex = tex("_OutlineWidthTexture"),
            outlineColor = color("_OutlineColor", floatArrayOf(0f, 0f, 0f, 1f)).copyOf(3),
            outlineLightingMix = f("_OutlineLightingMix", 1f, 0f, 1f),
            alphaMode = alphaMode,
            alphaCutoff = if (mat.has("alphaCutoff")) num(mat, "alphaCutoff", 0.5f, 0f, 1f)
                else f("_Cutoff", 0.5f, 0f, 1f),
            doubleSided = doubleSided,
            transparentWithZWrite = transparentWithZWrite,
            renderQueueOffset = old.optInt("renderQueue", 0).let {
                // Unity render queues: opaque 2000, cutout 2450, transparent 3000.
                when {
                    it <= 0 -> 0
                    it < 2450 -> 0
                    it < 3000 -> 0
                    else -> ((it - 3000) / 10).coerceIn(-32, 32)
                }
            },
            emissiveFactor = emissive,
            emissiveTex = emissiveTex,
            normalTex = normalTex,
            normalScale = normalScale,
            uvAnimMaskTex = tex("_UvAnimMaskTexture"),
            uvScrollX = f("_UvAnimScrollX", 0f),
            uvScrollY = f("_UvAnimScrollY", 0f),
            uvRotation = f("_UvAnimRotation", 0f),
        )
        // Ignored VRM 0.x fields, by design: _LightColorAttenuation,
        // _ReceiveShadowRate, _ShadingGradeRate/_ShadingGradeTexture (the
        // renderer has no shadow casters, so there is nothing to attenuate),
        // _OutlineColorMode (fixed-color outlines only), _OutlineScaledMaxDistance.
    }

    // ---- document rewrite for gltfio --------------------------------------

    private fun jsonArray(values: FloatArray): JSONArray {
        val a = JSONArray()
        for (v in values) a.put(v.toDouble())
        return a
    }

    private fun texInfo(ref: MToonTexRef): JSONObject {
        val o = JSONObject().put("index", ref.index)
        if (ref.texCoord != 0) o.put("texCoord", ref.texCoord)
        if (ref.offsetX != 0f || ref.offsetY != 0f || ref.scaleX != 1f || ref.scaleY != 1f || ref.rotation != 0f) {
            val t = JSONObject()
                .put("offset", jsonArray(floatArrayOf(ref.offsetX, ref.offsetY)))
                .put("scale", jsonArray(floatArrayOf(ref.scaleX, ref.scaleY)))
                .put("rotation", ref.rotation.toDouble())
            o.put("extensions", JSONObject().put("KHR_texture_transform", t))
        }
        return o
    }

    private fun rewrite(doc: JSONObject, materials: JSONArray, specs: Map<Int, MToonSpec>) {
        for ((i, spec) in specs) {
            val mat = materials.optJSONObject(i) ?: continue
            // Standard fields: gltfio needs them for tangent generation and
            // for the PBR fallback if the custom material fails to compile.
            val pbr = mat.optJSONObject("pbrMetallicRoughness") ?: JSONObject()
            pbr.put("baseColorFactor", jsonArray(spec.baseColor))
            if (spec.baseTex != null) pbr.put("baseColorTexture", texInfo(spec.baseTex))
            pbr.put("metallicFactor", 0.0).put("roughnessFactor", 1.0)
            mat.put("pbrMetallicRoughness", pbr)
            if (spec.normalTex != null) {
                mat.put("normalTexture", texInfo(spec.normalTex).put("scale", spec.normalScale.toDouble()))
            }
            mat.put("emissiveFactor", jsonArray(spec.emissiveFactor))
            if (spec.emissiveTex != null) mat.put("emissiveTexture", texInfo(spec.emissiveTex))
            mat.put("alphaMode", spec.alphaMode.name)
            if (spec.alphaMode == MToonAlphaMode.MASK) mat.put("alphaCutoff", spec.alphaCutoff.toDouble())
            mat.put("doubleSided", spec.doubleSided)
            val ext = mat.optJSONObject("extensions")
            if (ext != null) {
                ext.remove(MTOON)
                ext.remove(UNLIT)          // never unlit, even if the exporter added it
                ext.remove(SPEC_GLOSS)      // mutually exclusive with the PBR fallback
                ext.remove(EMISSIVE_STRENGTH) // already folded into emissiveFactor
                if (ext.length() == 0) mat.remove("extensions")
            }
        }
        // MToon ignores vertex colors; drop them so neither the custom
        // material nor the PBR fallback gets tinted by COLOR_0/COLOR_1.
        val meshes = doc.optJSONArray("meshes")
        if (meshes != null) for (i in 0 until meshes.length()) {
            val primitives = meshes.optJSONObject(i)?.optJSONArray("primitives") ?: continue
            for (j in 0 until primitives.length()) {
                val p = primitives.optJSONObject(j) ?: continue
                if (p.optInt("material", -1) in specs) {
                    p.optJSONObject("attributes")?.let { it.remove("COLOR_0"); it.remove("COLOR_1") }
                }
            }
        }
        // Clean extension lists. KHR_materials_unlit is only removed when no
        // remaining material actually uses it.
        var unlitStillUsed = false
        for (i in 0 until materials.length()) {
            if (i in specs) continue
            if (materials.optJSONObject(i)?.optJSONObject("extensions")?.has(UNLIT) == true) unlitStillUsed = true
        }
        for (key in listOf("extensionsUsed", "extensionsRequired")) {
            val old = doc.optJSONArray(key) ?: continue
            val next = JSONArray()
            for (i in 0 until old.length()) {
                val e = old.optString(i)
                if (e.isBlank() || e == MTOON || e == EMISSIVE_STRENGTH) continue
                if (e == UNLIT && !unlitStillUsed) continue
                next.put(e)
            }
            doc.put(key, next)
        }
    }

    /** Node/primitive -> material for every primitive that has a material. */
    private fun primitiveRefs(doc: JSONObject): List<MToonPrimitiveRef> {
        val nodes = doc.optJSONArray("nodes") ?: return emptyList()
        val meshes = doc.optJSONArray("meshes") ?: return emptyList()
        val out = ArrayList<MToonPrimitiveRef>()
        for (n in 0 until nodes.length()) {
            val meshIndex = nodes.optJSONObject(n)?.optInt("mesh", -1) ?: -1
            if (meshIndex !in 0 until meshes.length()) continue
            val primitives = meshes.optJSONObject(meshIndex)?.optJSONArray("primitives") ?: continue
            for (p in 0 until primitives.length()) {
                val material = primitives.optJSONObject(p)?.optInt("material", -1) ?: -1
                if (material >= 0) out.add(MToonPrimitiveRef(n, p, material))
            }
        }
        return out
    }
}

/** Sampler slots of the custom MToon material, in shader-declaration order. */
internal enum class MToonSlot(val uniform: String, val srgb: Boolean) {
    BASE("baseMap", true),
    SHADE("shadeMap", true),
    NORMAL("normalMap", false),
    EMISSIVE("emissiveMap", true),
    RIM("rimMap", true),
    MATCAP("matcapMap", true),
    SHIFT("shiftMap", false),
    OUTLINE_WIDTH("outlineWidthMap", false),
    UV_MASK("uvMaskMap", false),
}

internal fun MToonSpec.texFor(slot: MToonSlot): MToonTexRef? = when (slot) {
    MToonSlot.BASE -> baseTex
    MToonSlot.SHADE -> shadeTex
    MToonSlot.NORMAL -> normalTex
    MToonSlot.EMISSIVE -> emissiveTex
    MToonSlot.RIM -> rimTex
    MToonSlot.MATCAP -> matcapTex
    MToonSlot.SHIFT -> shadingShiftTex
    MToonSlot.OUTLINE_WIDTH -> outlineWidthTex
    MToonSlot.UV_MASK -> uvAnimMaskTex
}

/**
 * Decodes embedded glTF images and uploads them as Filament textures.
 * Only self-contained models reach this code (StudioModelImport already
 * rejected external resources): GLB BIN chunk bufferViews and base64 data
 * URIs. PNG/JPEG only; KTX2/BasisU returns null and the caller leaves that
 * sampler slot unbound.
 */
internal class StudioMToonTextures(
    private val engine: Engine,
    originalBytes: ByteArray,
    private val doc: JSONObject,
) : AutoCloseable {
    private val binChunk: ByteArray? = extractBinChunk(originalBytes)
    private val cache = mutableMapOf<Pair<Int, Boolean>, Texture?>()
    private val owned = mutableListOf<Texture>()

    /** Texture for a glTF texture index, or null when undecodable. Cached. */
    fun texture(textureIndex: Int, srgb: Boolean): Texture? {
        val key = textureIndex to srgb
        if (key in cache) return cache[key]
        val result = runCatching { load(textureIndex, srgb) }
            .onFailure { Log.w(TAG, "MToon texture $textureIndex failed: ${it.message}") }
            .getOrNull()
        cache[key] = result
        if (result != null) owned.add(result)
        return result
    }

    fun sampler(textureIndex: Int): TextureSampler {
        val samplerIndex = doc.optJSONArray("textures")?.optJSONObject(textureIndex)
            ?.optInt("sampler", -1) ?: -1
        val def = if (samplerIndex >= 0) doc.optJSONArray("samplers")?.optJSONObject(samplerIndex) else null
        val mag = when (def?.optInt("magFilter", 9729)) {
            9728 -> TextureSampler.MagFilter.NEAREST
            else -> TextureSampler.MagFilter.LINEAR
        }
        val min = when (def?.optInt("minFilter", 9987)) {
            9728 -> TextureSampler.MinFilter.NEAREST
            9729 -> TextureSampler.MinFilter.LINEAR
            9984 -> TextureSampler.MinFilter.NEAREST_MIPMAP_NEAREST
            9985 -> TextureSampler.MinFilter.LINEAR_MIPMAP_NEAREST
            9986 -> TextureSampler.MinFilter.NEAREST_MIPMAP_LINEAR
            else -> TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR
        }
        fun wrap(v: Int) = when (v) {
            33071 -> TextureSampler.WrapMode.CLAMP_TO_EDGE
            33648 -> TextureSampler.WrapMode.MIRRORED_REPEAT
            else -> TextureSampler.WrapMode.REPEAT
        }
        return TextureSampler(min, mag, wrap(def?.optInt("wrapS", 10497) ?: 10497),
            wrap(def?.optInt("wrapT", 10497) ?: 10497), TextureSampler.WrapMode.CLAMP_TO_EDGE)
    }

    private fun load(textureIndex: Int, srgb: Boolean): Texture? {
        val textures = doc.optJSONArray("textures") ?: return null
        val texture = textures.optJSONObject(textureIndex) ?: return null
        // KHR_texture_basisu points at a KTX2 image BitmapFactory cannot read.
        if (texture.optJSONObject("extensions")?.has("KHR_texture_basisu") == true) {
            Log.w(TAG, "MToon texture $textureIndex is KTX2/BasisU; slot left unbound")
            return null
        }
        val source = texture.optInt("source", -1)
        val image = doc.optJSONArray("images")?.optJSONObject(source) ?: return null
        val mime = image.optString("mimeType")
        if (mime.isNotEmpty() && mime != "image/png" && mime != "image/jpeg") {
            Log.w(TAG, "MToon image $source has unsupported mimeType $mime; slot left unbound")
            return null
        }
        val encoded = imageBytes(image) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_DIMENSION || bounds.outHeight / sample > MAX_DIMENSION) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPremultiplied = false // straight alpha; the shader premultiplies
            inScaled = false
        }
        val bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options) ?: return null
        try {
            val width = bitmap.width; val height = bitmap.height
            val argb = IntArray(width * height)
            bitmap.getPixels(argb, 0, width, 0, 0, width, height)
            val rgba = ByteBuffer.allocateDirect(width * height * 4)
            for (pixel in argb) {
                rgba.put((pixel shr 16).toByte()) // R
                rgba.put((pixel shr 8).toByte())  // G
                rgba.put(pixel.toByte())          // B
                rgba.put((pixel shr 24).toByte()) // A
            }
            rgba.flip()
            var levels = 1
            var size = max(width, height)
            while (size > 1) { size /= 2; levels++ }
            val filamentTexture = Texture.Builder()
                .width(width).height(height).levels(levels)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(if (srgb) Texture.InternalFormat.SRGB8_ALPHA8 else Texture.InternalFormat.RGBA8)
                .build(engine)
            // Rows are uploaded top-first and the material uses flipUV(false),
            // so glTF UV (0,0) = top-left of the image, as authored.
            filamentTexture.setImage(engine, 0,
                Texture.PixelBufferDescriptor(rgba, Texture.Format.RGBA, Texture.Type.UBYTE))
            filamentTexture.generateMipmaps(engine)
            return filamentTexture
        } finally {
            bitmap.recycle()
        }
    }

    private fun imageBytes(image: JSONObject): ByteArray? {
        val uri = image.optString("uri")
        if (uri.isNotEmpty()) return decodeDataUri(uri)
        val viewIndex = image.optInt("bufferView", -1)
        val view = doc.optJSONArray("bufferViews")?.optJSONObject(viewIndex) ?: return null
        val buffer = bufferBytes(view.optInt("buffer", 0)) ?: return null
        val offset = view.optInt("byteOffset", 0)
        val length = view.optInt("byteLength", 0)
        if (offset < 0 || length <= 0 || offset + length > buffer.size) return null
        return buffer.copyOfRange(offset, offset + length)
    }

    private fun bufferBytes(index: Int): ByteArray? {
        val buffer = doc.optJSONArray("buffers")?.optJSONObject(index) ?: return null
        val uri = buffer.optString("uri")
        if (uri.isNotEmpty()) return decodeDataUri(uri)
        return if (index == 0) binChunk else null // GLB BIN chunk is buffer 0
    }

    private fun decodeDataUri(uri: String): ByteArray? {
        if (!uri.startsWith("data:") || !uri.substringBefore(',').endsWith(";base64")) return null
        return runCatching { java.util.Base64.getDecoder().decode(uri.substringAfter(',')) }.getOrNull()
    }

    override fun close() {
        for (texture in owned) runCatching { engine.destroyTexture(texture) }
        owned.clear(); cache.clear()
    }

    companion object {
        private const val TAG = "REK-MToon"
        private const val MAX_DIMENSION = 4096

        private fun extractBinChunk(bytes: ByteArray): ByteArray? {
            if (bytes.size < 20) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (b.getInt(0) != 0x46546c67 || b.getInt(16) != 0x4e4f534a) return null
            val jsonEnd = 20 + b.getInt(12)
            if (jsonEnd + 8 > bytes.size) return null
            val length = b.getInt(jsonEnd)
            if (b.getInt(jsonEnd + 4) != 0x004e4942 || length < 0 || jsonEnd + 8 + length > bytes.size) return null
            return bytes.copyOfRange(jsonEnd + 8, jsonEnd + 8 + length)
        }
    }
}

/**
 * Compiles and caches custom MToon Filament materials with filamat.
 *
 * One compiled Material per raster-state/sampler signature; instances are
 * per glTF material. Samplers are only declared for slots that actually have
 * a decoded texture: lit materials are limited to 9 samplers on feature
 * level 1/2, and a typical MToon material needs 4-6. A material using all
 * nine maps at once may fail to compile on some devices; the caller then
 * keeps the PBR ubershader material for it (logged, never unlit).
 *
 * Compilation happens lazily on the render thread when a model with MToon
 * materials loads. MaterialBuilder is initialized once here and shut down
 * when the cache closes, after every compiled material is destroyed.
 */
internal class StudioMToonMaterialCache(private val engine: Engine) : AutoCloseable {
    internal data class Key(
        val alphaMode: MToonAlphaMode,
        val doubleSided: Boolean,
        val outlinePass: Boolean,
        val hidden: Boolean,
        val transparentWithZWrite: Boolean,
        val cutoffBits: Int,
        val samplerMask: Int,
        val hasUv1: Boolean,
        val outlineMode: MToonOutlineMode,
        val outlineWidthBits: Int,
    )

    private val cache = mutableMapOf<Key, Material?>()
    private var closed = false

    init { MaterialBuilder.init() }

    /** Compiled material for [key], or null when filamat rejected it. */
    fun material(key: Key): Material? {
        check(!closed) { "MToon material cache is closed" }
        if (key in cache) return cache[key]
        val result = runCatching { compile(key) }
            .onFailure { Log.w(TAG, "MToon material compile failed: ${it.message}") }
            .getOrNull()
        cache[key] = result
        return result
    }

    fun keyFor(spec: MToonSpec, outlinePass: Boolean, samplerMask: Int, hasUv1: Boolean) = Key(
        alphaMode = spec.alphaMode,
        doubleSided = spec.doubleSided,
        outlinePass = outlinePass,
        hidden = false,
        transparentWithZWrite = spec.transparentWithZWrite,
        cutoffBits = if (spec.alphaMode == MToonAlphaMode.MASK) spec.alphaCutoff.toRawBits() else 0,
        samplerMask = samplerMask,
        hasUv1 = hasUv1,
        outlineMode = if (outlinePass) spec.outlineMode else MToonOutlineMode.NONE,
        outlineWidthBits = if (outlinePass) spec.outlineWidth.toRawBits() else 0,
    )

    fun hiddenKey() = Key(
        MToonAlphaMode.OPAQUE, false, outlinePass = true, hidden = true,
        transparentWithZWrite = false, cutoffBits = 0, samplerMask = 0,
        hasUv1 = false, outlineMode = MToonOutlineMode.NONE, outlineWidthBits = 0,
    )

    private fun compile(key: Key): Material? {
        val builder = MaterialBuilder()
            .name(if (key.hidden) "REK MToon hidden" else if (key.outlinePass) "REK MToon outline" else "REK MToon")
            .shading(MaterialBuilder.Shading.LIT) // customSurfaceShading requires lit
            .customSurfaceShading(true)
            .postLightingBlending(MaterialBuilder.BlendingMode.ADD)
            .blending(when (key.alphaMode) {
                MToonAlphaMode.OPAQUE -> MaterialBuilder.BlendingMode.OPAQUE
                MToonAlphaMode.MASK -> MaterialBuilder.BlendingMode.MASKED
                MToonAlphaMode.BLEND -> MaterialBuilder.BlendingMode.TRANSPARENT
            })
            .culling(when {
                key.hidden -> MaterialBuilder.CullingMode.FRONT_AND_BACK
                key.outlinePass -> MaterialBuilder.CullingMode.FRONT // inverted hull: back faces only
                key.doubleSided -> MaterialBuilder.CullingMode.NONE
                else -> MaterialBuilder.CullingMode.BACK
            })
            .doubleSided(!key.outlinePass && key.doubleSided)
            .depthWrite(when {
                key.hidden -> false
                key.alphaMode == MToonAlphaMode.BLEND -> key.transparentWithZWrite
                else -> true
            })
            .depthCulling(true)
            .colorWrite(!key.hidden)
            .flipUV(false) // raw glTF UVs; textures uploaded top-first
            .platform(MaterialBuilder.Platform.MOBILE)
            .targetApi(MaterialBuilder.TargetApi.OPENGL) // renderer uses Engine.Backend.OPENGL
        if (key.alphaMode == MToonAlphaMode.MASK) {
            builder.maskThreshold(Float.fromBits(key.cutoffBits))
        }
        builder.require(MaterialBuilder.VertexAttribute.UV0)
        if (key.hasUv1) builder.require(MaterialBuilder.VertexAttribute.UV1)
        if (!key.outlinePass && key.samplerMask and (1 shl MToonSlot.NORMAL.ordinal) != 0) {
            builder.require(MaterialBuilder.VertexAttribute.TANGENTS)
        }
        for (name in FLOAT4_UNIFORMS) builder.uniformParameter(MaterialBuilder.UniformType.FLOAT4, name)
        for (name in FLOAT3_UNIFORMS) builder.uniformParameter(MaterialBuilder.UniformType.FLOAT3, name)
        for (slot in MToonSlot.values()) {
            if (key.samplerMask and (1 shl slot.ordinal) != 0) {
                builder.samplerParameter(
                    MaterialBuilder.SamplerType.SAMPLER_2D,
                    MaterialBuilder.SamplerFormat.FLOAT,
                    MaterialBuilder.ParameterPrecision.DEFAULT,
                    slot.uniform,
                )
            }
        }
        builder.material(fragmentShader(key))
        if (key.outlinePass && !key.hidden) builder.materialVertex(vertexShader(key))
        // Passing the Engine as job-system provider is required when filamat
        // and Filament are used together on the same thread.
        val pkg = builder.build(engine)
        if (!pkg.isValid) {
            Log.w(TAG, "filamat rejected MToon material variant $key")
            return null
        }
        val buffer = pkg.buffer
        return Material.Builder().payload(buffer, buffer.remaining()).build(engine)
    }

    // ---- shader generation --------------------------------------------------
    // Uniform layout (all variants declare the same uniforms so instance
    // binding code is shared):
    //   baseColorFactor  linear RGBA
    //   shadeColorFactor / emissiveFactor / rimColorFactor / matcapFactor /
    //   outlineColorFactor / mainLightDirection   linear RGB / unit vector
    //   params1  shadingShift, shadingToony, giEqualization, rimLightingMix
    //   params2  rimLift, rimPower, outlineLightingMix, normalScale
    //   params3  uvScrollX, uvScrollY, uvRotation, timeSeconds
    //   params4  shadingShiftScale, outlinePass(0/1), lightScale, unused
    //   <slot>UvXform    offset.xy, scale.xy   (KHR_texture_transform / _ST)
    //   uvRots1/2        texture-transform rotations per slot
    //   texCoords1/2     UV set (0/1) per slot

    private fun has(key: Key, slot: MToonSlot) = key.samplerMask and (1 shl slot.ordinal) != 0

    private fun uvExpr(key: Key, slot: MToonSlot, animated: Boolean): String {
        val (tc, rot) = when (slot) {
            MToonSlot.BASE -> "texCoords1.x" to "uvRots1.x"
            MToonSlot.SHADE -> "texCoords1.y" to "uvRots1.y"
            MToonSlot.NORMAL -> "texCoords1.z" to "uvRots1.z"
            MToonSlot.EMISSIVE -> "texCoords1.w" to "uvRots1.w"
            MToonSlot.RIM -> "texCoords2.x" to "uvRots2.x"
            MToonSlot.SHIFT -> "texCoords2.y" to "uvRots2.y"
            MToonSlot.OUTLINE_WIDTH -> "texCoords2.z" to "uvRots2.z"
            MToonSlot.UV_MASK -> "texCoords2.w" to "uvRots2.w"
            MToonSlot.MATCAP -> "0.0" to "0.0"
        }
        val xform = when (slot) {
            MToonSlot.BASE -> "baseUvXform"
            MToonSlot.SHADE -> "shadeUvXform"
            MToonSlot.NORMAL -> "normalUvXform"
            MToonSlot.EMISSIVE -> "emissiveUvXform"
            MToonSlot.RIM -> "rimUvXform"
            MToonSlot.SHIFT -> "shiftUvXform"
            MToonSlot.OUTLINE_WIDTH -> "outlineUvXform"
            MToonSlot.UV_MASK -> "maskUvXform"
            MToonSlot.MATCAP -> "baseUvXform"
        }
        val uv1 = if (key.hasUv1) "uv1v" else "uv0v"
        val picked = "mtoonPickUv(materialParams.$tc, uv0v, $uv1)"
        val raw = if (animated) "mtoonAnimUv($picked, animMask)" else picked
        return "xformUv($raw, materialParams.$xform, materialParams.$rot)"
    }

    private fun sample(key: Key, slot: MToonSlot, animated: Boolean): String =
        "texture(materialParams_${slot.uniform}, ${uvExpr(key, slot, animated)})"

    private fun fragmentShader(key: Key): String {
        if (key.hidden) return """
            void material(inout MaterialInputs material) {
                prepareMaterial(material);
                material.baseColor = vec4(0.0);
            }
            vec3 surfaceShading(const MaterialInputs materialInputs,
                    const ShadingData shadingData, const LightData lightData) {
                return vec3(0.0);
            }
        """.trimIndent()
        val sb = StringBuilder()
        sb.appendLine("""
            float mtoonRamp(float dotNL, float shift, float toony) {
                float width = max(1.0 - clamp(toony, 0.0, 1.0), 0.02);
                return smoothstep(-width, width, dotNL + shift);
            }
            vec2 xformUv(vec2 uv, vec4 xf, float rot) {
                vec2 s = uv * xf.zw;
                float c = cos(rot); float sn = sin(rot);
                return xf.xy + vec2(c * s.x - sn * s.y, sn * s.x + c * s.y);
            }
            vec2 mtoonPickUv(float tc, vec2 uv0v, vec2 uv1v) {
                return tc > 0.5 ? uv1v : uv0v;
            }
            vec2 mtoonAnimUv(vec2 uv, float mask) {
                float t = materialParams.params3.w;
                float r = materialParams.params3.z * t;
                vec2 c = uv - vec2(0.5);
                vec2 rotated = vec2(cos(r) * c.x - sin(r) * c.y,
                                    sin(r) * c.x + cos(r) * c.y) + vec2(0.5);
                return mix(uv, rotated + materialParams.params3.xy * t, mask);
            }
        """.trimIndent())
        sb.appendLine("void material(inout MaterialInputs material) {")
        sb.appendLine("    vec2 uv0v = getUV0();")
        if (key.hasUv1) sb.appendLine("    vec2 uv1v = getUV1();")
        // Local aliases used by the generated sample expressions below.
        sb.appendLine("    float animMask = 1.0;")
        if (has(key, MToonSlot.UV_MASK)) {
            sb.appendLine("    animMask = ${sample(key, MToonSlot.UV_MASK, animated = false)}.a;")
        }
        if (key.outlinePass) {
            sb.appendLine("    vec4 baseSample = vec4(1.0);")
            if (has(key, MToonSlot.BASE)) {
                sb.appendLine("    baseSample = ${sample(key, MToonSlot.BASE, animated = true)};")
            }
            sb.appendLine("""
                float alpha = materialParams.baseColorFactor.a * baseSample.a;
                vec3 outline = materialParams.outlineColorFactor;
                material.baseColor = vec4(outline * alpha, alpha);
                material.sheenColor = outline * alpha;
                material.ambientOcclusion = 0.5;
                material.roughness = 1.0;
                material.metallic = 0.0;
                material.reflectance = 0.0;
                material.clearCoat = 0.0;
                prepareMaterial(material);
                material.postLightingColor = vec4(0.0);
            """.trimIndent())
        } else {
            sb.appendLine("    vec4 baseSample = vec4(1.0);")
            if (has(key, MToonSlot.BASE)) {
                sb.appendLine("    baseSample = ${sample(key, MToonSlot.BASE, animated = true)};")
            }
            sb.appendLine("    vec4 lit4 = materialParams.baseColorFactor * baseSample;")
            sb.appendLine("    float alpha = lit4.a;")
            if (has(key, MToonSlot.SHADE)) {
                sb.appendLine("    vec3 shade = materialParams.shadeColorFactor * ${sample(key, MToonSlot.SHADE, animated = true)}.rgb;")
            } else {
                sb.appendLine("    vec3 shade = materialParams.shadeColorFactor;")
            }
            sb.appendLine("    float shiftSample = 0.5;")
            if (has(key, MToonSlot.SHIFT)) {
                sb.appendLine("    shiftSample = ${sample(key, MToonSlot.SHIFT, animated = true)}.r;")
            }
            if (has(key, MToonSlot.NORMAL)) {
                sb.appendLine("""
                    vec3 tangentNormal = ${sample(key, MToonSlot.NORMAL, animated = false)}.xyz * 2.0 - 1.0;
                    tangentNormal.xy *= materialParams.params2.w;
                    material.normal = normalize(tangentNormal);
                """.trimIndent())
            }
            sb.appendLine("""
                // Lit color rides in baseColor, shade color in sheenColor and
                // the shading-shift texture value in ambientOcclusion, so
                // surfaceShading() can read them without resampling. The
                // scene has no IBL, so sheen/AO have no other effect; if IBL
                // is added later this stash must move to custom variables.
                material.baseColor = vec4(lit4.rgb * alpha, alpha);
                material.sheenColor = shade * alpha;
                material.ambientOcclusion = shiftSample;
                material.roughness = 1.0;
                material.metallic = 0.0;
                material.reflectance = 0.0;
                material.clearCoat = 0.0;
                material.sheenRoughness = 1.0;
                prepareMaterial(material);
                vec3 N = getWorldNormalVector();
                float shiftTotal = materialParams.params1.x
                    + (shiftSample - 0.5) * 2.0 * materialParams.params4.x;
                float rampApprox = mtoonRamp(dot(N, materialParams.mainLightDirection),
                    shiftTotal, materialParams.params1.y);
            """.trimIndent())
            if (has(key, MToonSlot.EMISSIVE)) {
                sb.appendLine("    vec3 emissive = materialParams.emissiveFactor * ${sample(key, MToonSlot.EMISSIVE, animated = true)}.rgb;")
            } else {
                sb.appendLine("    vec3 emissive = materialParams.emissiveFactor;")
            }
            val rimTex = if (has(key, MToonSlot.RIM)) "${sample(key, MToonSlot.RIM, animated = true)}.rgb" else "vec3(1.0)"
            sb.appendLine("""
                float rimFactor = pow(clamp(1.0 - getNdotV() + materialParams.params2.x, 0.0, 1.0),
                    max(materialParams.params2.y, 0.0));
                vec3 rim = materialParams.rimColorFactor * rimFactor * $rimTex
                    * mix(1.0, rampApprox, materialParams.params1.w);
            """.trimIndent())
            sb.appendLine("    vec3 matcap = vec3(0.0);")
            if (has(key, MToonSlot.MATCAP)) {
                sb.appendLine("""
                    vec3 viewNormal = normalize((getViewFromWorldMatrix() * vec4(N, 0.0)).xyz);
                    matcap = materialParams.matcapFactor
                        * texture(materialParams_matcapMap, viewNormal.xy * 0.5 + 0.5).rgb;
                """.trimIndent())
            }
            sb.appendLine("""
                // No IBL in this scene, so giEqualizationFactor has no indirect
                // light to equalize; approximate it as a small ambient lift
                // toward the lit/shade average. Higher equalization = flatter.
                vec3 giAmbient = mix(shade, lit4.rgb, 0.5)
                    * (0.10 * (1.0 - materialParams.params1.z) + 0.03);
                material.postLightingColor = vec4((emissive + rim + matcap + giAmbient) * alpha, 0.0);
            """.trimIndent())
        }
        sb.appendLine("}")
        sb.appendLine("""
            vec3 surfaceShading(const MaterialInputs materialInputs,
                    const ShadingData shadingData, const LightData lightData) {
                float shift = materialParams.params1.x
                    + (materialInputs.ambientOcclusion - 0.5) * 2.0 * materialParams.params4.x;
                float dotNL = dot(getWorldNormalVector(), lightData.l);
                float ramp = mtoonRamp(dotNL, shift, materialParams.params1.y);
                vec3 col = mix(materialInputs.sheenColor, materialInputs.baseColor.rgb, ramp);
                // Outline pass: lit == shade == outline color, and
                // outlineLightingMix fades it on the shade side.
                col *= mix(1.0, mix(1.0, ramp, materialParams.params2.z), materialParams.params4.y);
                vec3 light = lightData.colorIntensity.rgb * lightData.colorIntensity.w;
                return col * light * lightData.visibility * lightData.attenuation
                    * materialParams.params4.z;
            }
        """.trimIndent())
        return sb.toString()
    }

    private fun vertexShader(key: Key): String {
        // Width/mode are baked as constants: Java MaterialBuilder parameters
        // are fragment-stage, so the vertex block cannot read uniforms.
        // Screen-space mode scales by the ortho frame height, passed per
        // frame through View material global 0 (see renderer).
        val width = Float.fromBits(key.outlineWidthBits)
        val sb = StringBuilder()
        sb.appendLine("void materialVertex(inout MaterialVertexInputs material) {")
        sb.appendLine("    float width = ${glslFloat(width)};")
        if (key.outlineMode == MToonOutlineMode.SCREEN) {
            sb.appendLine("    width *= getMaterialGlobal0().x;")
        }
        if (has(key, MToonSlot.OUTLINE_WIDTH)) {
            // Vertex texture fetch: the sampler parameter is declared by
            // filamat; if this variant fails to compile the runtime retries
            // the outline without the width texture (uniform width only).
            sb.appendLine("    width *= textureLod(materialParams_outlineWidthMap, material.uv0, 0.0).r;")
        }
        sb.appendLine("    material.worldPosition.xyz += normalize(material.worldNormal) * width;")
        sb.appendLine("}")
        return sb.toString()
    }

    private fun glslFloat(v: Float): String {
        val s = String.format(java.util.Locale.US, "%.8g", v)
        return if (s.contains('.') || s.contains('e') || s.contains("inf") || s.contains("nan")) s else "$s.0"
    }

    override fun close() {
        if (closed) return
        closed = true
        for (material in cache.values) {
            if (material != null) runCatching { engine.destroyMaterial(material) }
        }
        cache.clear()
        MaterialBuilder.shutdown()
    }

    companion object {
        private const val TAG = "REK-MToon"
        private val FLOAT4_UNIFORMS = listOf(
            "baseColorFactor", "params1", "params2", "params3", "params4",
            "baseUvXform", "shadeUvXform", "normalUvXform", "emissiveUvXform",
            "rimUvXform", "shiftUvXform", "outlineUvXform", "maskUvXform",
            "uvRots1", "uvRots2", "texCoords1", "texCoords2",
        )
        private val FLOAT3_UNIFORMS = listOf(
            "shadeColorFactor", "emissiveFactor", "rimColorFactor",
            "matcapFactor", "outlineColorFactor", "mainLightDirection",
        )
    }
}

/**
 * Per-model MToon runtime: owns the MaterialInstances and decoded textures
 * for one loaded asset, swaps them onto the asset's renderable primitives,
 * and drives the outline instance. Compiled Materials belong to
 * [StudioMToonMaterialCache] and outlive individual models.
 *
 * Morph targets and skinning are untouched by the material swap: Filament's
 * skinning/morphing variants apply to custom materials too, and standard
 * morphing runs before materialVertex, so outline displacement follows the
 * morphed/skinned surface. Spring bones move node transforms; the renderer
 * applies the same animation/morph/spring state to both instances.
 */
internal class StudioMToonRuntime private constructor(
    private val engine: Engine,
    private val textures: StudioMToonTextures,
    private val instances: List<MaterialInstance>,
    private val animated: List<Pair<MaterialInstance, MToonSpec>>,
    /** Outline-instance entity for a glTF node index, 0 when unavailable. */
    val outlineEntityForNode: (Int) -> Int,
) : AutoCloseable {

    /** Per-frame uniforms: UV-animation time. Screen-space outline extent is
     *  passed through View material global 0 by the renderer. */
    fun frame(elapsedMs: Long) {
        if (animated.isEmpty()) return
        val seconds = (elapsedMs.coerceAtLeast(0L) % 3_600_000L) / 1000f
        for ((instance, spec) in animated) {
            instance.setParameter("params3", spec.uvScrollX, spec.uvScrollY, spec.uvRotation, seconds)
        }
    }

    override fun close() {
        for (instance in instances) runCatching { engine.destroyMaterialInstance(instance) }
        textures.close()
    }

    companion object {
        private const val TAG = "REK-MToon"
        /**
         * Calibration for the 3-directional-light rig + camera exposure in
         * StudioAvatar3DRenderer (100k/35k/25k, f/16, 1/125, ISO 100, post
         * processing off). Filament's diffuse BRDF divides by pi; MToon
         * shade/lit colors are final colors, so the ramp output is scaled
         * by ~1/(pi * 1.6) to keep the sum of the three lights near 1.0.
         * MUST be checked on device against a known-good VRM render.
         */
        private const val LIGHT_SCALE = 0.21f
        // Direction TO the main light (renderer light travels (-0.4,-0.7,-1)).
        private val MAIN_LIGHT_DIR = floatArrayOf(0.312f, 0.546f, 0.780f)

        /**
         * Creates instances and applies them to [asset] (and [outlineInstance]
         * when present). Returns null when the model has no MToon materials.
         * Materials whose custom shader fails to compile keep their PBR
         * ubershader material; that is logged, never silently unlit.
         */
        fun create(
            engine: Engine,
            cache: StudioMToonMaterialCache,
            originalBytes: ByteArray,
            model: MToonModel,
            asset: FilamentAsset,
            outlineInstance: FilamentInstance?,
        ): StudioMToonRuntime? {
            if (model.specs.isEmpty()) return null
            val doc = StudioModelImport.document(originalBytes)
            val textures = StudioMToonTextures(engine, originalBytes, doc)
            val instances = mutableListOf<MaterialInstance>()
            val animated = mutableListOf<Pair<MaterialInstance, MToonSpec>>()
            try {
                val mainByMaterial = mutableMapOf<Int, MaterialInstance>()
                val outlineByMaterial = mutableMapOf<Int, MaterialInstance>()
                for ((materialIndex, spec) in model.specs) {
                    createInstance(engine, cache, textures, spec, outlinePass = false)?.let {
                        mainByMaterial[materialIndex] = it
                        instances.add(it)
                        if (spec.hasUvAnimation) animated.add(it to spec)
                    } ?: Log.w(TAG, "MToon material $materialIndex keeps PBR fallback (compile failed)")
                    if (spec.hasOutline && outlineInstance != null) {
                        createInstance(engine, cache, textures, spec, outlinePass = true)?.let {
                            outlineByMaterial[materialIndex] = it
                            instances.add(it)
                            if (spec.hasUvAnimation) animated.add(it to spec)
                        } ?: Log.w(TAG, "MToon material $materialIndex outline unavailable (compile failed)")
                    }
                }
                val rm = engine.renderableManager
                // Main instance: swap MToon primitives, keep everything else.
                for (prim in model.primitives) {
                    val instance = mainByMaterial[prim.materialIndex] ?: continue
                    val entity = asset.getFirstEntityByName(StudioVrmModel.nodeName(prim.nodeIndex))
                    if (entity == 0) continue
                    val renderable = rm.getInstance(entity)
                    if (renderable == 0 || prim.primitiveIndex >= rm.getPrimitiveCount(renderable)) continue
                    rm.setMaterialInstanceAt(renderable, prim.primitiveIndex, instance)
                    rm.setBlendOrderAt(renderable, prim.primitiveIndex, blendOrder(model.specs[prim.materialIndex]))
                }
                // Outline instance: hide every primitive first (layer mask is
                // per-renderable, so hiding must be per-primitive material),
                // then assign outline materials where they belong.
                var outlineEntityForNode: (Int) -> Int = { 0 }
                if (outlineInstance != null) {
                    val hiddenMaterial = cache.material(cache.hiddenKey())
                    val hiddenInstance = hiddenMaterial?.createInstance()?.also { instances.add(it) }
                    if (hiddenInstance != null) {
                        for (entity in outlineInstance.entities) {
                            val renderable = rm.getInstance(entity)
                            if (renderable == 0) continue
                            for (p in 0 until rm.getPrimitiveCount(renderable)) {
                                rm.setMaterialInstanceAt(renderable, p, hiddenInstance)
                            }
                        }
                    }
                    // Instances share entity layout order in gltfio; map by index.
                    val mainEntities = asset.entities
                    val outlineEntities = outlineInstance.entities
                    outlineEntityForNode = { node ->
                        val main = asset.getFirstEntityByName(StudioVrmModel.nodeName(node))
                        val index = if (main == 0) -1 else mainEntities.indexOf(main)
                        if (index in outlineEntities.indices) outlineEntities[index] else 0
                    }
                    for (prim in model.primitives) {
                        val instance = outlineByMaterial[prim.materialIndex] ?: continue
                        val entity = outlineEntityForNode(prim.nodeIndex)
                        if (entity == 0) continue
                        val renderable = rm.getInstance(entity)
                        if (renderable == 0 || prim.primitiveIndex >= rm.getPrimitiveCount(renderable)) continue
                        rm.setMaterialInstanceAt(renderable, prim.primitiveIndex, instance)
                        rm.setBlendOrderAt(renderable, prim.primitiveIndex,
                            (blendOrder(model.specs[prim.materialIndex]) - 1).coerceAtLeast(0))
                    }
                }
                return StudioMToonRuntime(engine, textures, instances, animated, outlineEntityForNode)
            } catch (e: Throwable) {
                for (instance in instances) runCatching { engine.destroyMaterialInstance(instance) }
                textures.close()
                throw e
            }
        }

        private fun blendOrder(spec: MToonSpec?): Int =
            (16 + (spec?.renderQueueOffset ?: 0)).coerceIn(1, 63)

        private fun createInstance(
            engine: Engine,
            cache: StudioMToonMaterialCache,
            textures: StudioMToonTextures,
            spec: MToonSpec,
            outlinePass: Boolean,
        ): MaterialInstance? {
            // Resolve which sampler slots can actually be bound.
            val bound = mutableMapOf<MToonSlot, Pair<Texture, MToonTexRef>>()
            val slots = if (outlinePass) {
                listOf(MToonSlot.BASE, MToonSlot.UV_MASK, MToonSlot.OUTLINE_WIDTH)
            } else MToonSlot.values().toList()
            for (slot in slots) {
                val ref = spec.texFor(slot) ?: continue
                val texture = textures.texture(ref.index, slot.srgb) ?: continue
                bound[slot] = texture to ref
            }
            fun maskOf(map: Map<MToonSlot, Pair<Texture, MToonTexRef>>) =
                map.keys.fold(0) { acc, slot -> acc or (1 shl slot.ordinal) }
            fun uv1Of(map: Map<MToonSlot, Pair<Texture, MToonTexRef>>) =
                map.values.any { it.second.texCoord == 1 }
            var material = cache.material(cache.keyFor(spec, outlinePass, maskOf(bound), uv1Of(bound)))
            if (material == null && outlinePass && MToonSlot.OUTLINE_WIDTH in bound) {
                // Vertex texture fetch may be rejected; retry with uniform width.
                bound.remove(MToonSlot.OUTLINE_WIDTH)
                material = cache.material(cache.keyFor(spec, outlinePass, maskOf(bound), uv1Of(bound)))
            }
            if (material == null) return null
            val instance = material.createInstance()
            bind(instance, spec, outlinePass, bound, textures)
            return instance
        }

        private fun bind(
            instance: MaterialInstance,
            spec: MToonSpec,
            outlinePass: Boolean,
            bound: Map<MToonSlot, Pair<Texture, MToonTexRef>>,
            textures: StudioMToonTextures,
        ) {
            fun f4(name: String, a: Float, b: Float, c: Float, d: Float) =
                instance.setParameter(name, a, b, c, d)
            fun f3(name: String, v: FloatArray) = instance.setParameter(name, v[0], v[1], v[2])
            f4("baseColorFactor", spec.baseColor[0], spec.baseColor[1], spec.baseColor[2], spec.baseColor[3])
            f3("shadeColorFactor", spec.shadeColor)
            f3("emissiveFactor", spec.emissiveFactor)
            f3("rimColorFactor", spec.rimColor)
            f3("matcapFactor", spec.matcapFactor)
            f3("outlineColorFactor", spec.outlineColor)
            f3("mainLightDirection", MAIN_LIGHT_DIR)
            f4("params1", spec.shadingShift, spec.shadingToony, spec.giEqualization, spec.rimLightingMix)
            f4("params2", spec.rimLift, spec.rimPower, spec.outlineLightingMix, spec.normalScale)
            f4("params3", spec.uvScrollX, spec.uvScrollY, spec.uvRotation, 0f)
            f4("params4", spec.shadingShiftScale, if (outlinePass) 1f else 0f, LIGHT_SCALE, 0f)
            fun xform(name: String, slot: MToonSlot) {
                val ref = spec.texFor(slot)
                if (ref == null) f4(name, 0f, 0f, 1f, 1f)
                else f4(name, ref.offsetX, ref.offsetY, ref.scaleX, ref.scaleY)
            }
            xform("baseUvXform", MToonSlot.BASE)
            xform("shadeUvXform", MToonSlot.SHADE)
            xform("normalUvXform", MToonSlot.NORMAL)
            xform("emissiveUvXform", MToonSlot.EMISSIVE)
            xform("rimUvXform", MToonSlot.RIM)
            xform("shiftUvXform", MToonSlot.SHIFT)
            xform("outlineUvXform", MToonSlot.OUTLINE_WIDTH)
            xform("maskUvXform", MToonSlot.UV_MASK)
            fun rot(slot: MToonSlot) = spec.texFor(slot)?.rotation ?: 0f
            fun tc(slot: MToonSlot) = (spec.texFor(slot)?.texCoord ?: 0).toFloat()
            f4("uvRots1", rot(MToonSlot.BASE), rot(MToonSlot.SHADE), rot(MToonSlot.NORMAL), rot(MToonSlot.EMISSIVE))
            f4("uvRots2", rot(MToonSlot.RIM), rot(MToonSlot.SHIFT), rot(MToonSlot.OUTLINE_WIDTH), rot(MToonSlot.UV_MASK))
            f4("texCoords1", tc(MToonSlot.BASE), tc(MToonSlot.SHADE), tc(MToonSlot.NORMAL), tc(MToonSlot.EMISSIVE))
            f4("texCoords2", tc(MToonSlot.RIM), tc(MToonSlot.SHIFT), tc(MToonSlot.OUTLINE_WIDTH), tc(MToonSlot.UV_MASK))
            for ((slot, pair) in bound) {
                instance.setParameter(slot.uniform, pair.first, textures.sampler(pair.second.index))
            }
        }
    }
}
