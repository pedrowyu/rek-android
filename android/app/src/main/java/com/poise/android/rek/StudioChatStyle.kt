package com.poise.android.rek
import org.json.JSONObject

internal enum class StudioChatPreset(val pt:String,val en:String,val bg:String,val fg:String,val accent:String,val radius:Float,val scale:Float) {
    CLASSIC("Clássico","Classic","#101014","#FFFFFF","#FF5260",.035f,1f),
    MINIMAL("Minimalista","Minimal","#000000","#FFFFFF","#E5E7EB",0f,.95f),
    BUBBLE("Balões","Bubbles","#252837","#FFFFFF","#A78BFA",.07f,1f),
    NEON("Neon","Neon","#101521","#FFFFFF","#5EEAD4",.02f,1f),
    CLEAN("Claro","Light","#F4F4F5","#171717","#6840C4",.035f,1f),
    ESPORTS("Esports","Esports","#181B24","#F8FAFC","#F87171",0f,1.1f)
}
internal data class StudioChatStyle(
    val preset:StudioChatPreset=StudioChatPreset.CLASSIC,val background:String="#101014",val foreground:String="#FFFFFF",
    val accent:String="#FF5260",val backgroundOpacity:Float=64f,val fontScale:Float=1f,val showPlatform:Boolean=true,
    val filter:String="ALL",val showAuthor:Boolean=true
) {
    fun json()=JSONObject().put("preset",preset.name).put("background",background).put("foreground",foreground)
        .put("accent",accent).put("backgroundOpacity",backgroundOpacity.toDouble()).put("fontScale",fontScale.toDouble())
        .put("showPlatform",showPlatform).put("filter",filter).put("showAuthor",showAuthor)
    companion object {
        fun fromPreset(p:StudioChatPreset)=StudioChatStyle(p,p.bg,p.fg,p.accent,if(p==StudioChatPreset.MINIMAL)0f else 78f,p.scale)
        fun read(o:JSONObject?):StudioChatStyle {
            if(o==null)return StudioChatStyle()
            val b=fromPreset(runCatching{StudioChatPreset.valueOf(o.optString("preset"))}.getOrDefault(StudioChatPreset.CLASSIC))
            fun color(k:String,d:String)=o.optString(k).takeIf{it.matches(Regex("#[0-9a-fA-F]{6}"))}?:d
            fun num(k:String,d:Float,min:Float,max:Float)=o.optDouble(k,d.toDouble()).toFloat().let{if(it.isFinite())it.coerceIn(min,max)else d}
            return b.copy(background=color("background",b.background),foreground=color("foreground",b.foreground),accent=color("accent",b.accent),
                backgroundOpacity=num("backgroundOpacity",b.backgroundOpacity,0f,100f),fontScale=num("fontScale",b.fontScale,.65f,1.6f),
                showPlatform=o.optBoolean("showPlatform",true),showAuthor=o.optBoolean("showAuthor",true),
                filter=o.optString("filter","ALL").takeIf{it in setOf("ALL","YouTube","Twitch","Kick")}?: "ALL")
        }
    }
}
