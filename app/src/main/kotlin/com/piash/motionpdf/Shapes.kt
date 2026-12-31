package com.piash.motionpdf

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The geometry of shapes, arrows and stamp borders, in any flat unit. The screen and the saved PDF
 * both draw from this, so they always match. fill is how solid the inside is, 0 for none.
 */
class Outline(
    val points: List<Pair<Float, Float>>, val closed: Boolean = false, val fill: Float = 0f,
    val dashed: Boolean = false, val line: Boolean = true
)

val shapeKinds = listOf("rectangle", "rounded", "ellipse", "triangle", "diamond", "pentagon", "hexagon", "star")
val arrowKinds = listOf("open", "solid", "double", "dashed", "dot", "curved", "line")
val stampShapes = listOf("Box", "Rounded", "Double", "Oval")

private fun oval(cx: Float, cy: Float, rx: Float, ry: Float, sides: Int = 48, from: Double = 0.0): List<Pair<Float, Float>> =
    (0 until sides).map {
        val a = from + 2 * PI * it / sides
        cx + rx * cos(a).toFloat() to cy + ry * sin(a).toFloat()
    }

private fun rounded(l: Float, t: Float, r: Float, b: Float): List<Pair<Float, Float>> {
    val c = minOf(r - l, b - t) * 0.22f
    fun corner(cx: Float, cy: Float, start: Int) = (0..8).map {
        val a = (start + it * 90 / 8.0) * PI / 180
        cx + c * cos(a).toFloat() to cy + c * sin(a).toFloat()
    }
    return corner(r - c, t + c, 270) + corner(r - c, b - c, 0) + corner(l + c, b - c, 90) + corner(l + c, t + c, 180)
}

/** kind is one of shapeKinds, with " fill" added for a filled one. Empty means a rectangle. */
fun shapeOutlines(kind: String, x1: Float, y1: Float, x2: Float, y2: Float): List<Outline> {
    val l = minOf(x1, x2)
    val r = maxOf(x1, x2)
    val t = minOf(y1, y2)
    val b = maxOf(y1, y2)
    val cx = (l + r) / 2
    val cy = (t + b) / 2
    val w = r - l
    val h = b - t
    val points = when (kind.substringBefore(' ')) {
        "rounded" -> rounded(l, t, r, b)
        "ellipse" -> oval(cx, cy, w / 2, h / 2)
        "triangle" -> listOf(cx to t, r to b, l to b)
        "diamond" -> listOf(cx to t, r to cy, cx to b, l to cy)
        "pentagon" -> oval(cx, cy, w / 2, h / 2, 5, -PI / 2)
        "hexagon" -> listOf(l + w / 4 to t, r - w / 4 to t, r to cy, r - w / 4 to b, l + w / 4 to b, l to cy)
        "star" -> (0 until 10).map {
            val a = -PI / 2 + PI * it / 5
            val out = if (it % 2 == 0) 1f else 0.42f
            cx + w / 2 * out * cos(a).toFloat() to cy + h / 2 * out * sin(a).toFloat()
        }
        else -> listOf(l to t, r to t, r to b, l to b)
    }
    return listOf(Outline(points, closed = true, fill = if (kind.endsWith(" fill")) 0.35f else 0f))
}

/** kind is one of arrowKinds; empty means an open head. The arrow points from the first end to the second. */
fun arrowOutlines(kind: String, x1: Float, y1: Float, x2: Float, y2: Float, head: Float): List<Outline> {
    val length = hypot(x2 - x1, y2 - y1).coerceAtLeast(0.01f)
    val ax = (x2 - x1) / length
    val ay = (y2 - y1) / length
    // the two barbs of a head at (x, y) pointing along (dx, dy)
    fun barbs(x: Float, y: Float, dx: Float, dy: Float) = listOf(
        x - dx * head - dy * head / 2 to y - dy * head + dx * head / 2, x to y,
        x - dx * head + dy * head / 2 to y - dy * head - dx * head / 2
    )
    val shaft = Outline(listOf(x1 to y1, x2 to y2), dashed = kind == "dashed")
    return when (kind) {
        "line" -> listOf(shaft)
        "solid" -> listOf(
            Outline(listOf(x1 to y1, x2 - ax * head * 0.8f to y2 - ay * head * 0.8f)),
            Outline(barbs(x2, y2, ax, ay), closed = true, fill = 1f)
        )
        "double" -> listOf(shaft, Outline(barbs(x2, y2, ax, ay)), Outline(barbs(x1, y1, -ax, -ay)))
        "dot" -> listOf(shaft, Outline(barbs(x2, y2, ax, ay)), Outline(oval(x1, y1, head / 3, head / 3, 24), closed = true, fill = 1f))
        "curved" -> {
            val mx = (x1 + x2) / 2 + ay * length / 4
            val my = (y1 + y2) / 2 - ax * length / 4
            val curve = (0..24).map {
                val s = it / 24f
                val u = 1 - s
                u * u * x1 + 2 * u * s * mx + s * s * x2 to u * u * y1 + 2 * u * s * my + s * s * y2
            }
            val end = hypot(x2 - mx, y2 - my).coerceAtLeast(0.01f)
            listOf(Outline(curve), Outline(barbs(x2, y2, (x2 - mx) / end, (y2 - my) / end)))
        }
        else -> listOf(shaft, Outline(barbs(x2, y2, ax, ay)))
    }
}

/** The border of a stamp. shape is a position in stampShapes; gap separates the lines of a double one. */
fun stampOutlines(shape: Int, x1: Float, y1: Float, x2: Float, y2: Float, gap: Float): List<Outline> {
    fun box(d: Float) = Outline(listOf(x1 + d to y1 + d, x2 - d to y1 + d, x2 - d to y2 - d, x1 + d to y2 - d), closed = true)
    return when (shape) {
        1 -> listOf(Outline(rounded(x1, y1, x2, y2), closed = true))
        2 -> listOf(box(0f), box(gap))
        3 -> listOf(Outline(oval((x1 + x2) / 2, (y1 + y2) / 2, (x2 - x1) / 2, (y2 - y1) / 2), closed = true))
        else -> listOf(box(0f))
    }
}
