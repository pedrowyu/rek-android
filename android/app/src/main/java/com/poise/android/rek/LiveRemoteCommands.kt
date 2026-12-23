package com.poise.android.rek

import android.content.Context
import android.content.Intent

/** Fixed capabilities, never arbitrary intent, path, text or credentials from a peer. */
internal object LiveRemoteCommands {
    val ALL = setOf("mute","unmute") + LiveSceneKind.values().map { "scene:"+it.name }
    fun scene(command: String): LiveSceneKind? =
        LiveSceneKind.values().firstOrNull { command == "scene:"+it.name }
    fun savedSceneIntent(context: Context,kind: LiveSceneKind): Intent {
        val prefs = context.getSharedPreferences("rek_live_scenes",0)
        val k = kind.name
        val pt = java.util.Locale.getDefault().language == "pt"
        return Intent(context,RekLiveService::class.java).setAction(RekLiveService.SCENE)
            .putExtra("scene",k).putExtra("sceneTitle",prefs.getString(k+"_title",kind.defaultTitle(pt)))
            .putExtra("sceneSubtitle",prefs.getString(k+"_subtitle",kind.defaultSubtitle(pt)))
            .putExtra("sceneTop",prefs.getBoolean(k+"_top",false)).putExtra("sceneFrame",prefs.getBoolean(k+"_frame",kind == LiveSceneKind.OVERLAY))
            .putExtra("sceneAccent",prefs.getString(k+"_accent","red"))
            .putExtra("sceneTransition",prefs.getString(k+"_transition","CUT")).putExtra("sceneDuration",prefs.getInt(k+"_duration",400))
            .putExtra("sceneImage",prefs.getBoolean(k+"_image",false))
            .putExtra("sceneImageX",prefs.getFloat(k+"_imageX",50f)).putExtra("sceneImageY",prefs.getFloat(k+"_imageY",50f))
            .putExtra("sceneImageSize",prefs.getFloat(k+"_imageSize",40f)).putExtra("sceneImageOpacity",prefs.getFloat(k+"_imageOpacity",100f))
    }
}
