package com.poise.android.rek

/** IDs describe real compositor inputs, not an independent UI-only layer model. */
internal enum class LiveEditorSource(val pt: String, val en: String, val external: Boolean = false) {
    SCREEN("Captura de tela","Screen capture"),
    BACKGROUND("Fundo da cena","Scene background"),
    TEXT("Texto","Text"),
    IMAGE("Imagem","Image"),
    FRAME("Moldura","Frame"),
    AVATAR("Avatar 2D / PNGTuber","2D avatar / PNGTuber",true),
    CAMERA("Facecam","Facecam",true),
    REMOTE("Câmera remota","Remote camera",true),
    WEB("Web","Web",true);

    fun label(t: (String,String) -> String) = t(pt,en)
}

internal val liveEditorCatalog = listOf(LiveEditorSource.TEXT, LiveEditorSource.IMAGE, LiveEditorSource.WEB,
    LiveEditorSource.CAMERA, LiveEditorSource.AVATAR, LiveEditorSource.REMOTE, LiveEditorSource.FRAME)

/** Topmost first. GL filters and the existing artwork renderer own this order. */
internal fun liveEditorLayers(spec: LiveSceneSpec, external: Set<LiveEditorSource>): List<LiveEditorSource> = buildList {
    for (source in listOf(LiveEditorSource.WEB, LiveEditorSource.REMOTE, LiveEditorSource.CAMERA, LiveEditorSource.AVATAR))
        if (source in external) add(source)
    if (spec.kind != LiveSceneKind.GAMEPLAY) {
        if (spec.title.isNotBlank() || spec.subtitle.isNotBlank()) add(LiveEditorSource.TEXT)
        if (spec.kind == LiveSceneKind.OVERLAY && spec.frame) add(LiveEditorSource.FRAME)
        if (spec.imageEnabled) add(LiveEditorSource.IMAGE)
        if (spec.kind.coversScreen) add(LiveEditorSource.BACKGROUND)
    }
    add(LiveEditorSource.SCREEN)
}
