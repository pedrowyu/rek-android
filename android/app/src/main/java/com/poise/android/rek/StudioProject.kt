package com.poise.android.rek

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

internal fun studioId(): String = UUID.randomUUID().toString()
internal fun validStudioId(value: String): Boolean = value.matches(Regex("[a-f0-9-]{36}")) && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

internal enum class StudioSource {
    TEXT, MEDIA, QR, CAMERA, AVATAR2D, WEB, REMOTE, FRAME, BACKGROUND, AVATAR3D, CHAT;
    val externalKind: LiveEditorSource? get() = when(this) {
        CAMERA -> LiveEditorSource.CAMERA
        AVATAR2D -> LiveEditorSource.AVATAR
        WEB -> LiveEditorSource.WEB
        REMOTE -> LiveEditorSource.REMOTE
        else -> null
    }
    fun label(t: (String,String)->String): String = when(this) {
        TEXT -> t("Texto","Text")
        MEDIA -> t("Mídias","Media")
        QR -> t("Código QR","QR code")
        CAMERA -> "Facecam"
        AVATAR2D -> t("Avatar 2D / PNGTuber","2D avatar / PNGTuber")
        AVATAR3D -> "Avatar 3D"
        CHAT -> "Chat"
        WEB -> "Web"
        REMOTE -> t("Câmera remota","Remote camera")
        FRAME -> t("Moldura","Frame")
        BACKGROUND -> t("Fundo de cor","Color background")
    }
}
internal enum class StudioMediaKind { PHOTO, GIF, VIDEO }
internal data class StudioRect(val x: Float = .2f, val y: Float = .2f, val w: Float = .6f, val h: Float = .4f) {
    fun sanitized(): StudioRect {
        fun finite(n: Float, fallback: Float) = if (n.isFinite()) n else fallback
        val width = finite(w,.6f).coerceIn(.02f,1f)
        val height = finite(h,.4f).coerceIn(.02f,1f)
        return StudioRect(finite(x,.2f).coerceIn(0f,1f-width),finite(y,.2f).coerceIn(0f,1f-height),width,height)
    }
    fun transform(dx: Float, dy: Float, scale: Float): StudioRect {
        val safe = scale.takeIf { it.isFinite() && it > 0f } ?: 1f
        val nw = (w * safe).coerceIn(.02f,1f)
        val nh = (h * safe).coerceIn(.02f,1f)
        return StudioRect(x + dx + (w-nw)/2f,y + dy + (h-nh)/2f,nw,nh).sanitized()
    }
    fun contains(px: Float, py: Float) = px in x..(x+w) && py in y..(y+h)
}

internal data class StudioLayer(val id: String = studioId(), val source: StudioSource,
    val name: String, val value: String = "", val mediaKind: StudioMediaKind? = null,
    val rect: StudioRect = StudioRect(), val opacity: Float = 100f,
    val visible: Boolean = true, val locked: Boolean = false,
    val audioGain: Float = 1f, val audioMuted: Boolean = false,
    val modelYaw: Float = 0f, val modelAnimate: Boolean = true,
    val modelTracking: Boolean = false, val modelMotionStrength: Float = .7f, val chatLines: Int = 5, val chatStyle: StudioChatStyle = StudioChatStyle(), val vrm: StudioVrmSettings = StudioVrmSettings(), val scaleMode: StudioScaleMode = StudioScaleMode.FIT)

internal data class StudioScene(val id: String = studioId(), val name: String,
    val layers: List<StudioLayer> = emptyList(), val unified: Boolean = true,
    val transition: LiveTransition = LiveTransition.CUT, val transitionDuration: Int = 400) {
    // Bottom to top, as rendered; the UI lists in reverse.
    fun move(id: String, delta: Int): StudioScene {
        val from = layers.indexOfFirst { it.id == id }
        if (from < 0 || layers[from].locked) return this
        val to = (from+delta).coerceIn(layers.indices)
        if (to == from) return this
        val result = layers.toMutableList()
        result.add(to,result.removeAt(from))
        return copy(layers = result)
    }
    fun update(id: String, change: (StudioLayer) -> StudioLayer) =
        copy(layers = layers.map { if (it.id == id) change(it) else it })
    fun duplicate() = copy(id = studioId(),layers = layers.map { it.copy(id = studioId()) },
        // Stingers are private per-scene assets; duplicates start with a cut until imported.
        transition=if(transition==LiveTransition.STINGER)LiveTransition.CUT else transition)
    fun hit(x: Float,y: Float) = layers.asReversed().firstOrNull { it.visible && it.rect.contains(x,y) }
}

internal object StudioProjects {
    private fun storage(context: Context) = AtomicFile(File(context.noBackupFilesDir,"studio-projects.json"))
    @Synchronized fun load(context: Context): List<StudioScene> {
        val data = try { storage(context).openRead().use { it.readBytes().toString(Charsets.UTF_8) } }
        catch (_: FileNotFoundException) { return emptyList() }
        val array = JSONArray(data)
        return List(array.length()) { i ->
            val scene = array.getJSONObject(i)
            val ls = scene.getJSONArray("layers")
            StudioScene(scene.getString("id").also { require(validStudioId(it)) },scene.getString("name"),
                List(ls.length()) { j ->
                    val l = ls.getJSONObject(j)
                    val r = l.getJSONArray("rect")
                    StudioLayer(l.getString("id").also { require(validStudioId(it)) },StudioSource.valueOf(l.getString("source")),
                        l.getString("name"),l.optString("value"),l.optString("mediaKind").takeIf { it.isNotEmpty() }?.let { StudioMediaKind.valueOf(it) },
                        StudioRect(r.getDouble(0).toFloat(),r.getDouble(1).toFloat(),r.getDouble(2).toFloat(),r.getDouble(3).toFloat()).sanitized(),
                        l.optDouble("opacity",100.0).toFloat().let { if (it.isFinite()) it.coerceIn(0f,100f) else 100f },
                        l.optBoolean("visible",true),l.optBoolean("locked",false),
                        l.optDouble("audioGain",1.0).toFloat().let { if (it.isFinite()) it.coerceIn(0f,1.5f) else 1f },l.optBoolean("audioMuted",false),
                        l.optDouble("modelYaw",0.0).toFloat().let { if(it.isFinite()) it.coerceIn(-180f,180f) else 0f },l.optBoolean("modelAnimate",true),l.optBoolean("modelTracking",false),
                        l.optDouble("modelMotionStrength",.7).toFloat().let { if(it.isFinite()) it.coerceIn(0f,1f) else .7f },l.optInt("chatLines",5).coerceIn(1,12),StudioChatStyle.read(l.optJSONObject("chatStyle")),StudioVrmSettings.read(l.optJSONObject("vrm")),StudioScaleMode.from(l.optString("scaleMode")))
                },scene.optBoolean("unified",false),LiveTransition.from(scene.optString("transition","CUT")),
                scene.optInt("transitionDuration",400).coerceIn(200,1200))
        }
    }
    @Synchronized fun save(context: Context, scenes: List<StudioScene>) {
        val array = JSONArray()
        for (scene in scenes) {
            val ls = JSONArray()
            for (l in scene.layers) {
                val r = l.rect.sanitized()
                ls.put(JSONObject().put("id",l.id).put("source",l.source.name).put("name",l.name)
                    .put("value",l.value).put("mediaKind",l.mediaKind?.name ?: "")
                    .put("rect",JSONArray().put(r.x.toDouble()).put(r.y.toDouble()).put(r.w.toDouble()).put(r.h.toDouble()))
                    .put("opacity",l.opacity.toDouble()).put("visible",l.visible).put("locked",l.locked)
                    .put("audioGain",l.audioGain.toDouble()).put("audioMuted",l.audioMuted)
                    .put("modelYaw",l.modelYaw.toDouble()).put("modelAnimate",l.modelAnimate)
                    .put("modelTracking",l.modelTracking).put("modelMotionStrength",l.modelMotionStrength.toDouble()).put("chatLines",l.chatLines).put("chatStyle",l.chatStyle.json()).put("vrm",l.vrm.json()).put("scaleMode",l.scaleMode.name))
            }
            array.put(JSONObject().put("id",scene.id).put("name",scene.name).put("layers",ls).put("unified",scene.unified)
                .put("transition",scene.transition.name).put("transitionDuration",scene.transitionDuration.coerceIn(200,1200)))
        }
        val f = storage(context)
        val out = f.startWrite()
        try {
            out.write(array.toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: Exception) { f.failWrite(out); throw e }
    }
    fun modelAsset(context: Context,id: String): File {
        require(validStudioId(id))
        return File(File(context.noBackupFilesDir,"studio-models").also { it.mkdirs() },id+".model")
    }
    fun asset(context: Context, id: String, kind: StudioMediaKind): File {
        require(validStudioId(id))
        val ext = when(kind) { StudioMediaKind.PHOTO -> "png"; StudioMediaKind.GIF -> "gif"; StudioMediaKind.VIDEO -> "video" }
        return File(File(context.noBackupFilesDir,"studio-media").also { it.mkdirs() },"$id.$ext")
    }
}
