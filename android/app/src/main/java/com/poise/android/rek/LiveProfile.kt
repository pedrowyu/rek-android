package com.poise.android.rek

/** Initial mobile profiles, not guarantees of account eligibility or encoder compatibility.
 * URLs/keys are always provided by the user's own platform dashboard. */
internal enum class LiveProfile(val label: String, val resolution: Int, val bitrate: Int, val maxBitrate: Int, val portrait: Boolean = false) {
    YOUTUBE("YouTube", 720, 8, 8),
    TWITCH("Twitch", 720, 3, 6),
    KICK("Kick", 720, 4, 8),
    TIKTOK("TikTok Live", 720, 3, 6, true),
    FACEBOOK("Facebook Live", 720, 4, 6),
    INSTAGRAM("Instagram Live", 720, 3, 6, true),
    CUSTOM("RTMP / RTMPS", 720, 4, 8);

    fun bitrateFor(resolution: Int): Int = when (this) {
        YOUTUBE -> if (resolution == 480) 4 else 8
        TWITCH -> when (resolution) { 480 -> 2; 1080 -> 5; else -> 3 }
        KICK -> when (resolution) { 480 -> 2; 1080 -> 5; else -> 4 }
        else -> when (resolution) { 480 -> 2; 1080 -> 5.coerceAtMost(maxBitrate); else -> bitrate }
    }
}
