package com.piash.motionpdf

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.OutputStream

/** Turns fractions of the page as shown on screen into PDF coordinates, for any page rotation. */
internal class Place(page: PDPage) {
    private val box = page.cropBox
    private val turn = ((page.rotation % 360) + 360) % 360
    val width = if (turn % 180 == 0) box.width else box.height
    val height = if (turn % 180 == 0) box.height else box.width

    /** The other way round: a PDF point as fractions of the page on screen. */
    fun screen(px: Float, py: Float): Pair<Float, Float> {
        val x = (px - box.lowerLeftX) / box.width
        val y = (py - box.lowerLeftY) / box.height
        return when (turn) {
            90 -> y to x
            180 -> 1 - x to y
            270 -> 1 - y to 1 - x
            else -> x to 1 - y
        }
    }

    fun at(x: Float, y: Float): Pair<Float, Float> {
        val left = box.lowerLeftX
        val bottom = box.lowerLeftY
        val w = box.width
        val h = box.height
        return when (turn) {
            90 -> left + y * w to bottom + x * h
            180 -> left + (1 - x) * w to bottom + y * h
            270 -> left + (1 - y) * w to bottom + (1 - x) * h
            else -> left + x * w to bottom + (1 - y) * h
        }
    }
}

private fun PDPageContentStream.path(points: List<Pair<Float, Float>>) {
    moveTo(points[0].first, points[0].second)
    points.drop(1).forEach { lineTo(it.first, it.second) }
}

/**
 * Writes a copy of the PDF with the marks drawn into it. The source file is not changed.
 * textImage draws typed text as a picture, so any script (including Bangla) comes out right.
 */
fun exportPdf(source: File, marks: List<Mark>, out: OutputStream, textImage: (PDDocument, Mark) -> PDImageXObject?) {
    PDDocument.load(source, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
        check(!doc.isEncrypted) { "This PDF is protected and cannot be exported" }
        marks.groupBy { it.page }.forEach { (index, onPage) ->
            if (index >= doc.numberOfPages) return@forEach
            val page = doc.getPage(index)
            val place = Place(page)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { s ->
                onPage.forEach { m -> s.draw(doc, place, m, textImage) }
            }
            // notes and comments also become PDF comments that other readers can open
            onPage.forEach { m ->
                val words = if (m.type == "sticky") m.text else m.comment
                if (words.isNotEmpty() && m.points.isNotEmpty()) {
                    val (x, y) = place.at(m.points[0].first, m.points[0].second)
                    val note = PDAnnotationText()
                    note.contents = words
                    note.rectangle = PDRectangle(x, y, 18f, 18f)
                    page.annotations.add(note)
                }
            }
        }
        doc.save(out)
    }
}

/** Draws outlines given in points of the page as it appears on screen. */
private fun PDPageContentStream.outlines(place: Place, parts: List<Outline>, width: Float, alpha: Float) {
    setLineWidth(width)
    parts.forEach { part ->
        val points = part.points.map { place.at(it.first / place.width, it.second / place.height) }
        if (part.fill > 0f) {
            saveGraphicsState()
            val state = PDExtendedGraphicsState()
            state.nonStrokingAlphaConstant = alpha * part.fill
            setGraphicsStateParameters(state)
            path(points); closePath(); fill()
            restoreGraphicsState()
        }
        if (part.line) {
            setLineDashPattern(if (part.dashed) floatArrayOf(width * 3, width * 3) else floatArrayOf(), 0f)
            path(points)
            if (part.closed) closePath()
            stroke()
        }
    }
    setLineDashPattern(floatArrayOf(), 0f)
}

private fun PDPageContentStream.draw(
    doc: PDDocument, place: Place, m: Mark, textImage: (PDDocument, Mark) -> PDImageXObject?
) {
    if (m.points.isEmpty()) return
    val r = m.color shr 16 and 255
    val g = m.color shr 8 and 255
    val b = m.color and 255
    val alpha = if (m.type == "highlight") 0.4f else (m.color ushr 24) / 255f
    saveGraphicsState()
    val state = PDExtendedGraphicsState()
    state.nonStrokingAlphaConstant = alpha
    state.strokingAlphaConstant = alpha
    setGraphicsStateParameters(state)
    setNonStrokingColor(r, g, b)
    setStrokingColor(r, g, b)
    setLineCapStyle(1)
    setLineJoinStyle(1)
    val lines = m.points.chunked(2).filter { it.size == 2 }
    fun corners(a: Pair<Float, Float>, c: Pair<Float, Float>) = listOf(
        place.at(a.first, a.second), place.at(c.first, a.second), place.at(c.first, c.second), place.at(a.first, c.second)
    )
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
        path(listOf(place.at(x1, y1), place.at(x2, y2)))
        stroke()
    }
    when (m.type) {
        "highlight" -> lines.forEach { (a, c) -> path(corners(a, c)); closePath(); fill() }
        "underline" -> {
            setLineWidth(place.width / 200f)
            lines.forEach { (a, c) -> line(a.first, c.second, c.first, c.second) }
        }
        "strike" -> {
            setLineWidth(place.width / 200f)
            lines.forEach { (a, c) -> line(a.first, (a.second + c.second) / 2, c.first, (a.second + c.second) / 2) }
        }
        "shape" -> lines.firstOrNull()?.let { (a, c) ->
            val w = place.width
            val h = place.height
            outlines(place, shapeOutlines(m.text, a.first * w, a.second * h, c.first * w, c.second * h), m.width * w, alpha)
        }
        "arrow" -> if (m.points.size > 1) {
            val w = place.width
            val h = place.height
            val width = m.width * w
            val (a, c) = m.points[0] to m.points[1]
            outlines(place, arrowOutlines(m.text, a.first * w, a.second * h, c.first * w, c.second * h, w / 40f + width), width, alpha)
        }
        "image", "box", "table" -> lines.firstOrNull()?.let { (a, c) ->
            textImage(doc, m)?.let { image ->
                val left = minOf(a.first, c.first)
                val right = maxOf(a.first, c.first)
                val top = minOf(a.second, c.second)
                val bottom = maxOf(a.second, c.second)
                val (ox, oy) = place.at(left, bottom)
                val (rx, ry) = place.at(right, bottom)
                val (ux, uy) = place.at(left, top)
                drawImage(image, Matrix(rx - ox, ry - oy, ux - ox, uy - oy, ox, oy))
            }
        }
        "pen" -> if (m.points.size > 1) {
            setLineWidth(m.width * place.width)
            path(m.points.map { place.at(it.first, it.second) })
            stroke()
        }
        "sticky" -> {
            val (x, y) = m.points[0]
            val dx = 0.025f
            val dy = dx * place.width / place.height
            path(corners(x - dx / 2 to y - dy / 2, x + dx / 2 to y + dy / 2)); closePath(); fill()
        }
        "replace" -> {
            val image = textImage(doc, m)
            val box = bounds(m)
            if (image != null && box != null) {
                val (from, to) = box
                val (ox, oy) = place.at(from.first, to.second)
                val (rx, ry) = place.at(to.first, to.second)
                val (ux, uy) = place.at(from.first, from.second)
                drawImage(image, Matrix(rx - ox, ry - oy, ux - ox, uy - oy, ox, oy))
            }
        }
        "stamp" -> lines.firstOrNull()?.let { (a, c) ->
            val w = place.width
            val h = place.height
            outlines(
                place, stampOutlines((-m.width).toInt() - 1, a.first * w, a.second * h, c.first * w, c.second * h, w / 130f),
                w / 220f, alpha
            )
            textImage(doc, m)?.let { image ->
                // the words keep their shape, centred inside the border
                val boxWide = (c.first - a.first) * w
                val boxHigh = (c.second - a.second) * h
                val fit = minOf(boxWide * 0.84f / image.width, boxHigh * 0.7f / image.height)
                val halfX = image.width * fit / w / 2
                val halfY = image.height * fit / h / 2
                val midX = (a.first + c.first) / 2
                val midY = (a.second + c.second) / 2
                val (ox, oy) = place.at(midX - halfX, midY + halfY)
                val (rx, ry) = place.at(midX + halfX, midY + halfY)
                val (ux, uy) = place.at(midX - halfX, midY - halfY)
                drawImage(image, Matrix(rx - ox, ry - oy, ux - ox, uy - oy, ox, oy))
            }
        }
        "measure" -> if (m.points.size > 1) {
            setLineWidth(place.width / 350f)
            val (a, c) = m.points[0] to m.points[1]
            line(a.first, a.second, c.first, c.second)
            val (x1, y1) = place.at(a.first, a.second)
            val (x2, y2) = place.at(c.first, c.second)
            val length = kotlin.math.hypot(x2 - x1, y2 - y1).coerceAtLeast(0.01f)
            val tx = -(y2 - y1) / length * place.width / 100f
            val ty = (x2 - x1) / length * place.width / 100f
            listOf(x1 to y1, x2 to y2).forEach { (x, y) ->
                path(listOf(x - tx to y - ty, x + tx to y + ty)); stroke()
            }
            textImage(doc, m)?.let { image ->
                val w = image.width * 0.025f / 48f
                val h = image.height * 0.025f / 48f * place.width / place.height
                val x = (a.first + c.first) / 2
                val y = (a.second + c.second) / 2
                val (ox, oy) = place.at(x, y)
                val (rx, ry) = place.at(x + w, y)
                val (ux, uy) = place.at(x, y - h)
                drawImage(image, Matrix(rx - ox, ry - oy, ux - ox, uy - oy, ox, oy))
            }
        }
        "text" -> {
            val image = textImage(doc, m)
            if (image != null) {
                val (x, y) = m.points[0]
                // the picture is drawn with 48 px text; width holds the chosen size, below zero for bold
                val scale = 0.035f / 48f * (if (m.width == 0f) 1f else kotlin.math.abs(m.width))
                val w = image.width * scale
                val h = image.height * scale * place.width / place.height
                val (ox, oy) = place.at(x, y + h)
                val (rx, ry) = place.at(x + w, y + h)
                val (ux, uy) = place.at(x, y)
                drawImage(image, Matrix(rx - ox, ry - oy, ux - ox, uy - oy, ox, oy))
            }
        }
    }
    restoreGraphicsState()
}

/** One page of a new PDF: which file and page it comes from, and how far to turn it. */
data class PagePlan(val file: File, val page: Int, val turn: Int = 0)

/** Builds a new PDF from the plan. Used to rotate, reorder, delete, extract and merge pages. */
fun buildPdf(plan: List<PagePlan>, target: File) {
    require(plan.isNotEmpty()) { "A PDF needs at least one page" }
    val open = HashMap<File, PDDocument>()
    try {
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { out ->
            var size = PDRectangle.A4
            plan.forEach { item ->
                if (item.page < 0) { // a blank page, the same size as the one before it
                    val blank = PDPage(size)
                    blank.rotation = item.turn
                    blank.resources = com.tom_roush.pdfbox.pdmodel.PDResources()
                    out.addPage(blank)
                    return@forEach
                }
                val source = open.getOrPut(item.file) {
                    PDDocument.load(item.file, MemoryUsageSetting.setupTempFileOnly()).also {
                        check(!it.isEncrypted) { "A protected PDF cannot be edited" }
                    }
                }
                val from = source.getPage(item.page)
                val page = out.importPage(from)
                // these can be inherited from the parent, so copy them onto the page itself
                page.mediaBox = from.mediaBox
                page.cropBox = from.cropBox
                page.resources = from.resources
                page.rotation = (from.rotation + item.turn) % 360
                size = if (page.rotation % 180 == 0) PDRectangle(from.cropBox.width, from.cropBox.height)
                else PDRectangle(from.cropBox.height, from.cropBox.width)
            }
            out.save(target)
        }
    } finally {
        open.values.forEach { it.close() }
    }
}

/** Moves a mark along with a page that was turned clockwise. */
fun turned(m: Mark, turn: Int): Mark {
    var points = m.points
    repeat((turn / 90) % 4) { points = points.map { (x, y) -> 1 - y to x } }
    if (m.type == "highlight" || m.type == "underline" || m.type == "strike" || m.type == "shape" || m.type == "replace" || m.type == "stamp" || m.type == "box" || m.type == "table") {
        points = points.chunked(2).flatMap { pair ->
            val a = pair.first()
            val b = pair.last()
            listOf(
                minOf(a.first, b.first) to minOf(a.second, b.second),
                maxOf(a.first, b.first) to maxOf(a.second, b.second)
            )
        }
    }
    return m.copy(points = points)
}
