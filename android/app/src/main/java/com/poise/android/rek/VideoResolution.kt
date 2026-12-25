package com.poise.android.rek

/** p means the short edge, keeping the display aspect ratio in either orientation. */
object VideoResolution {
    /** Explicit encoded canvas. Auto retains the original device-aspect behavior.
     * 480p uses the nearest even long edge; 720p and 1080p are exact 16:9.
     */
    fun liveDimensions(width: Int, height: Int, requested: Int, format: String): Pair<Int, Int> {
        if (format !in setOf("LANDSCAPE", "PORTRAIT","SQUARE")) return dimensions(width, height, requested)
        val short = requested.takeIf { it in setOf(480,720,1080) } ?: 720
        if(format=="SQUARE")return short to short
        val long = kotlin.math.round(short * 16.0 / 18.0).toInt() * 2
        return if (format == "PORTRAIT") short to long else long to short
    }

    fun liveFormat(value: String?): String = value?.takeIf { it in setOf("AUTO","LANDSCAPE","PORTRAIT","SQUARE") } ?: "AUTO"

    fun dimensions(width: Int, height: Int, requested: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val shortEdge = if (requested in listOf(480, 720, 1080, 1440)) requested else 1080
        val scale = shortEdge.toDouble() / minOf(width, height)
        fun even(value: Int): Int = ((value * scale / 2).toInt() * 2).coerceAtLeast(2)
        return if (width <= height) shortEdge to even(height) else even(width) to shortEdge
    }
}
