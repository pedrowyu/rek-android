package com.poise.android.rek

/** p means the short edge, keeping the display aspect ratio in either orientation. */
object VideoResolution {
    fun dimensions(width: Int, height: Int, requested: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val shortEdge = if (requested in listOf(480, 720, 1080, 1440)) requested else 1080
        val scale = shortEdge.toDouble() / minOf(width, height)
        fun even(value: Int): Int = ((value * scale / 2).toInt() * 2).coerceAtLeast(2)
        return if (width <= height) shortEdge to even(height) else even(width) to shortEdge
    }
}
