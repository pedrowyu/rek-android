package com.poise.android.rek

/** p means the short edge, keeping the display aspect ratio in either orientation. */
object VideoResolution {
    /** Explicit encoded canvas. Auto retains the original device-aspect behavior.
     * 480p uses the nearest even long edge; 720p and 1080p are exact 16:9.
     */
    fun liveDimensions(width: Int, height: Int, requested: Int, format: String): Pair<Int, Int> {
        if (format !in setOf("LANDSCAPE", "PORTRAIT")) return dimensions(width, height, requested)
        val short = requested.takeIf { it in setOf(480,720,1080) } ?: 720
        val long = kotlin.math.round(short * 16.0 / 18.0).toInt() * 2
        return if (format == "PORTRAIT") short to long else long to short
    }

    fun liveFormat(value: String?): String = value?.takeIf { it in setOf("AUTO","LANDSCAPE","PORTRAIT") } ?: "AUTO"

    /** START preserves the old rotation-off intent: use the initial screen orientation. */
    fun recordingFormat(value: String?, legacyAuto: Boolean = true, fallbackFixed: String = "START"): String =
        value?.takeIf { it in setOf("AUTO", "PORTRAIT", "LANDSCAPE") }
            ?: if (legacyAuto) "AUTO" else fallbackFixed

    /** Fixed canvas preserves the device aspect ratio and requested short edge.
     * It does not rotate or stretch the captured application itself. */
    fun recordingDimensions(width: Int, height: Int, requested: Int, format: String): Pair<Int, Int> {
        val (w, h) = dimensions(width, height, requested)
        return when (format) {
            "PORTRAIT" -> minOf(w, h) to maxOf(w, h)
            "LANDSCAPE" -> maxOf(w, h) to minOf(w, h)
            else -> w to h
        }
    }

    fun dimensions(width: Int, height: Int, requested: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val shortEdge = if (requested in listOf(480, 720, 1080, 1440)) requested else 1080
        val scale = shortEdge.toDouble() / minOf(width, height)
        fun even(value: Int): Int = ((value * scale / 2).toInt() * 2).coerceAtLeast(2)
        return if (width <= height) shortEdge to even(height) else even(width) to shortEdge
    }
}
