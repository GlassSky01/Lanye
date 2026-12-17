package app.lanye.editor.core

import kotlin.math.roundToInt

/**
 * Pixel units. [space] excludes borders, gaps and any fixed row-number column.
 * Keep short values intact. Long columns share the cost of wrapping in proportion
 * to the amount they can give up without dropping below a readable line length.
 */
object TableWidths {
    fun allocate(space: Int, minimum: IntArray, preferred: IntArray, scrollCap: Int): IntArray {
        require(minimum.size == preferred.size && minimum.isNotEmpty())
        val available = space.coerceAtLeast(1)
        if (minimum.size == 1) return intArrayOf(available)
        val needed = minimum.sum()
        if (needed > available) {
            val cap = minOf(scrollCap, available * 4 / 5)
            return IntArray(minimum.size) { preferred[it].coerceAtMost(maxOf(minimum[it], cap)) }
        }

        val natural = preferred.sum()
        val spare = available >= natural
        val base = if (spare) preferred else minimum
        var weight = if (spare) base.size else natural - needed
        var left = available - base.sum()
        return IntArray(base.size) { col ->
            val share = if (spare) 1 else preferred[col] - minimum[col]
            val extra = if (weight == 0) 0 else (left.toLong() * share / weight).toInt()
            weight -= share
            left -= extra
            base[col] + extra
        }
    }
}

/** Shared geometry for thumb rendering, taps and dragging, including very wide sheets. */
class ScrollTrack(private val minThumb: Int) {
    var range = 0
        private set
    var thumb = 0
        private set
    private var travel = 0

    fun size(viewport: Int, content: Int, length: Int) {
        range = maxOf(0, content - viewport)
        thumb = if (range == 0) length else
            (length.toFloat() * viewport / content).roundToInt().coerceIn(minOf(minThumb, length / 2), length)
        travel = length - thumb
    }

    fun left(scroll: Int) = if (range == 0) 0f else travel * (scroll.coerceIn(0, range).toFloat() / range)
    fun offset(left: Float) = if (travel == 0) 0 else (left / travel * range).roundToInt().coerceIn(0, range)
}
