package com.piash.motionpdf

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import java.io.File

/** A line read from a page, placed with fractions of the page as it is seen. */
data class OcrLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Writes invisible words over a scanned page so it can be searched and copied. The picture of the
 * page is not touched. fonts are tried in order for each letter.
 */
fun addTextLayer(source: File, target: File, pages: Map<Int, List<OcrLine>>, fonts: List<File>) {
    PDDocument.load(source, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
        check(!doc.isEncrypted) { "This PDF is protected" }
        val loaded = fonts.mapNotNull { file -> runCatching { PDType0Font.load(doc, file) }.getOrNull() }
        check(loaded.isNotEmpty()) { "No font for this language was found on the phone" }
        fun fontFor(letter: String) = loaded.firstOrNull { runCatching { it.encode(letter) }.isSuccess }
        for ((index, lines) in pages) {
            if (index >= doc.numberOfPages) continue
            val place = Place(doc.getPage(index))
            PDPageContentStream(doc, doc.getPage(index), PDPageContentStream.AppendMode.APPEND, true, true).use { s ->
                for (line in lines) {
                    // split into runs that one font can write
                    val runs = mutableListOf<Pair<PDType0Font, StringBuilder>>()
                    var at = 0
                    while (at < line.text.length) {
                        val count = Character.charCount(line.text.codePointAt(at))
                        val letter = line.text.substring(at, at + count)
                        at += count
                        val font = fontFor(letter) ?: continue
                        if (runs.lastOrNull()?.first === font) runs.last().second.append(letter)
                        else runs.add(font to StringBuilder(letter))
                    }
                    if (runs.isEmpty()) continue
                    val (x0, y0) = place.at(line.left, line.bottom)
                    val (x1, y1) = place.at(line.right, line.bottom)
                    val (x2, y2) = place.at(line.left, line.top)
                    val wide = kotlin.math.hypot(x1 - x0, y1 - y0)
                    val size = kotlin.math.hypot(x2 - x0, y2 - y0).coerceAtLeast(1f) * 0.8f
                    val natural = runs.sumOf { (font, run) -> font.getStringWidth(run.toString()).toDouble() }.toFloat() / 1000f * size
                    if (wide <= 0f || natural <= 0f) continue
                    val stretch = wide / natural
                    val ax = (x1 - x0) / wide
                    val ay = (y1 - y0) / wide
                    s.beginText()
                    s.setRenderingMode(RenderingMode.NEITHER)
                    s.setTextMatrix(
                        com.tom_roush.pdfbox.util.Matrix(
                            ax * stretch, ay * stretch, -ay, ax,
                            x0 - ay * size * 0.2f, y0 + ax * size * 0.2f
                        )
                    )
                    runs.forEach { (font, run) ->
                        s.setFont(font, size)
                        s.showText(run.toString())
                    }
                    s.endText()
                }
            }
        }
        doc.save(target)
    }
}
