package com.piash.motionpdf

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset

/**
 * The picture shown while pages are being zoomed. The pages are only stretched and moved, which is cheap;
 * they are laid out and drawn sharp once, when the zoom ends.
 */
class Pinch {
    var scale by mutableFloatStateOf(1f)
        private set
    var x by mutableFloatStateOf(0f)
        private set
    var y by mutableFloatStateOf(0f)
        private set

    /**
     * Zooms by [factor] around [center] and moves by [pan]. [zoom] is the zoom the pages are laid out at,
     * [scrolled] how far they are scrolled sideways, and [width] the width of the visible area.
     */
    fun change(factor: Float, center: Offset, pan: Offset, zoom: Float, scrolled: Int, width: Int) {
        val next = (scale * factor).coerceIn(1f / zoom, 4f / zoom)
        val k = next / scale
        val newX = center.x + pan.x - k * (center.x - x)
        y = center.y + pan.y - k * (center.y - y)
        scale = next
        // never past the left or right edge of the page, so nothing jumps when the fingers lift
        val most = scrolled * next
        val least = most - (width * zoom * next - width).coerceAtLeast(0f)
        x = newX.coerceIn(minOf(least, most), most)
    }

    fun reset() {
        scale = 1f
        x = 0f
        y = 0f
    }
}
