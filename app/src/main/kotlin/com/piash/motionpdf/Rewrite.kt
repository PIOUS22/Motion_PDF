package com.piash.motionpdf

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorN
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.hypot

// Real text editing: the old letters are taken out of the page and new ones are written on the same line.

/**
 * color 0 keeps the old colour; scale 1 keeps the old size; null keeps the old weight or slant.
 * family: 0 the PDF's own font, 1 Helvetica, 2 Times, 3 Courier. align: 0 as it was, 1 left, 2 centre, 3 right.
 */
data class EditStyle(
    val color: Int = 0, val scale: Float = 1f, val bold: Boolean? = null, val italic: Boolean? = null,
    val underline: Boolean = false, val strike: Boolean = false, val family: Int = 0, val align: Int = 0
)

/** How the text in a box looks now: size in points, font name and colour. */
data class TextLook(val size: Float, val font: String, val color: Int)

fun heavyName(name: String) = name.lowercase().let { "bold" in it || "black" in it }
fun slantName(name: String) = name.lowercase().let { "italic" in it || "oblique" in it }

/** Text drawn by the phone, for scripts the PDF fonts cannot write. Sizes are for a font size of 1. */
data class Drawn(val image: PDImageXObject, val width: Float, val ascent: Float, val descent: Float)

enum class Rewrite { NothingFound, SameFont, SimilarFont, Picture, Removed }

private class Glyph(
    val op: Int, val font: PDFont, val code: Int, val unicode: String,
    val x: Float, val y: Float, val end: Float, val size: Float, val color: Int
)

private class Show(val font: PDFont, val fontSize: Float, val charSpace: Float, val wordSpace: Float)

/** Walks one page and notes where every letter is and which instruction drew it. */
private class Reader(private val place: Place) : PDFTextStripper() {
    val glyphs = ArrayList<Glyph>()
    val shows = HashMap<Int, Show>()
    private var depth = 0
    private var count = -1

    init { // the text reader ignores colours unless asked
        addOperator(SetNonStrokingColor())
        addOperator(SetNonStrokingColorN())
        addOperator(SetNonStrokingColorSpace())
        addOperator(SetNonStrokingDeviceCMYKColor())
        addOperator(SetNonStrokingDeviceGrayColor())
        addOperator(SetNonStrokingDeviceRGBColor())
    }

    override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
        if (depth == 0) count++ // only the page's own instructions can be changed
        depth++
        try {
            super.processOperator(operator, operands)
        } finally {
            depth--
        }
    }

    // text inside reusable blocks is counted apart, so it is never mistaken for the page's own
    private var forms = 0
    override fun showForm(form: com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject) {
        forms++
        try {
            super.showForm(form)
        } finally {
            forms--
        }
    }

    override fun showGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
        if (forms > 0) return
        val state = graphicsState.textState
        shows.getOrPut(count) { Show(font, state.fontSize, state.characterSpacing, state.wordSpacing) }
        val m = textRenderingMatrix
        val origin = place.screen(m.translateX, m.translateY)
        val advance = displacement.x
        val last = place.screen(m.translateX + m.scaleX * advance, m.translateY + m.shearY * advance)
        val color = runCatching { graphicsState.nonStrokingColor.toRGB() }.getOrDefault(0)
        glyphs.add(
            Glyph(count, font, code, unicode ?: "", origin.first, origin.second, last.first,
                hypot(m.shearX, m.scaleY), color)
        )
    }
}

private fun number(v: Float) = COSFloat(if (v.isFinite()) v else 0f)
private fun op(name: String) = Operator.getOperator(name)

/** Rebuilds one text instruction, leaving a gap of the same width where letters are removed. */
private fun without(strings: List<COSBase>, show: Show, remove: Set<Int>): COSArray {
    val out = COSArray()
    var n = 0
    var gap = 0f
    val kept = java.io.ByteArrayOutputStream()
    fun flushKept() {
        if (kept.size() > 0) out.add(COSString(kept.toByteArray()))
        kept.reset()
    }
    fun flushGap() {
        if (gap != 0f) out.add(number(gap))
        gap = 0f
    }
    for (item in strings) {
        if (item !is COSString) {
            flushKept()
            flushGap()
            out.add(item)
            continue
        }
        val bytes = item.bytes
        val input = ByteArrayInputStream(bytes)
        while (input.available() > 0) {
            val from = bytes.size - input.available()
            val code = show.font.readCode(input)
            val to = bytes.size - input.available()
            if (n in remove) {
                flushKept()
                val word = if (to - from == 1 && code == 32) show.wordSpace else 0f
                val size = if (show.fontSize == 0f) 1f else show.fontSize
                gap -= show.font.getDisplacement(code).x * 1000 + (show.charSpace + word) * 1000 / size
            } else {
                flushGap()
                kept.write(bytes, from, to - from)
            }
            n++
        }
    }
    flushKept()
    flushGap()
    return out
}

private fun complex(text: String) = text.any { it.code in 0x0590..0x109F || it.code in 0xFB50..0xFEFF }

private fun similar(name: String, heavy: Boolean, slant: Boolean, family: Int): PDType1Font {
    val n = name.lowercase()
    val kind = if (family != 0) family
    else if ("courier" in n || "mono" in n) 3
    else if (("times" in n || "roman" in n || "georgia" in n || "serif" in n || "cambria" in n) && "sans" !in n) 2
    else 1
    val fonts = when (kind) {
        2 -> listOf(PDType1Font.TIMES_ROMAN, PDType1Font.TIMES_BOLD, PDType1Font.TIMES_ITALIC, PDType1Font.TIMES_BOLD_ITALIC)
        3 -> listOf(PDType1Font.COURIER, PDType1Font.COURIER_BOLD, PDType1Font.COURIER_OBLIQUE, PDType1Font.COURIER_BOLD_OBLIQUE)
        else -> listOf(PDType1Font.HELVETICA, PDType1Font.HELVETICA_BOLD, PDType1Font.HELVETICA_OBLIQUE, PDType1Font.HELVETICA_BOLD_OBLIQUE)
    }
    return fonts[(if (heavy) 1 else 0) + (if (slant) 2 else 0)]
}

/** Is the middle of this letter inside one of the boxes? */
private fun within(g: Glyph, lines: List<List<Pair<Float, Float>>>) = lines.any { (a, b) ->
    g.y >= a.second && g.y <= b.second && (g.x + g.end) / 2 >= a.first - 0.003f && (g.x + g.end) / 2 <= b.first + 0.003f
}

/** Null when the box holds no real letters. */
fun styleAt(source: File, pageIndex: Int, boxes: List<Pair<Float, Float>>): TextLook? =
    PDDocument.load(source, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
        if (doc.isEncrypted) return@use null
        val reader = Reader(Place(doc.getPage(pageIndex)))
        reader.startPage = pageIndex + 1
        reader.endPage = pageIndex + 1
        reader.getText(doc)
        val lines = boxes.chunked(2).filter { it.size == 2 }
        reader.glyphs.firstOrNull { within(it, lines) && it.unicode.isNotBlank() }
            ?.let { TextLook(it.size, (it.font.name ?: "").substringAfter('+'), it.color) }
    }

/** Letters to show and how wide they are at font size 1. Null bytes means a space left as a gap. */
private class Line(val font: PDFont, val parts: List<Pair<ByteArray?, Float>>) {
    val width = parts.fold(0f) { sum, p -> sum + p.second }
}

/**
 * Replaces the text inside boxes (two corners per line, as fractions of the page on screen).
 * The new text fills the lines in order. Returns NothingFound, without writing, if the boxes
 * hold no letters that can be changed, for example on a scanned page.
 */
fun rewriteText(
    source: File, target: File, pageIndex: Int, boxes: List<Pair<Float, Float>>, text: String, style: EditStyle,
    picture: (PDDocument, String, Int, Boolean, Boolean, Boolean) -> Drawn
): Rewrite = PDDocument.load(source, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
    check(!doc.isEncrypted) { "This PDF is protected. Remove its password first" }
    val page = doc.getPage(pageIndex)
    val place = Place(page)
    val reader = Reader(place)
    reader.startPage = pageIndex + 1
    reader.endPage = pageIndex + 1
    reader.getText(doc)

    val lines = boxes.chunked(2).filter { it.size == 2 }
    val found = reader.glyphs.filter { within(it, lines) }
    // letters sharing a baseline are one line, however the boxes were drawn
    val inside = ArrayList<MutableList<Glyph>>()
    found.sortedBy { it.y }.forEach {
        if (inside.isEmpty() || it.y - inside.last().first().y > 0.004f) inside.add(mutableListOf(it)) else inside.last().add(it)
    }
    val removed = inside.flatten().toHashSet()
    if (removed.isEmpty()) return@use Rewrite.NothingFound

    // take the old letters out
    val byOp = HashMap<Int, MutableSet<Int>>()
    val seen = HashMap<Int, Int>()
    reader.glyphs.forEach { g ->
        val n = seen.getOrDefault(g.op, 0)
        seen[g.op] = n + 1
        if (g in removed) byOp.getOrPut(g.op) { mutableSetOf() }.add(n)
    }
    val parser = PDFStreamParser(page)
    parser.parse()
    val out = ArrayList<Any>()
    out.add(op("q"))
    val operands = ArrayList<Any>()
    var index = -1
    for (token in parser.tokens) {
        if (token !is Operator) {
            operands.add(token)
            continue
        }
        index++
        val remove = byOp[index]
        val show = reader.shows[index]
        if (remove == null || show == null) {
            out.addAll(operands)
            out.add(token)
        } else {
            if (token.name == "\"") {
                out.add(operands[0]); out.add(op("Tw")); out.add(operands[1]); out.add(op("Tc"))
            }
            if (token.name == "\"" || token.name == "'") out.add(op("T*"))
            val last = operands.last() as COSBase
            val strings = if (last is COSArray) (0 until last.size()).map { last.get(it) } else listOf(last)
            out.add(without(strings, show, remove))
            out.add(op("TJ"))
        }
        operands.clear()
    }
    out.addAll(operands)
    out.add(op("Q"))

    var result = Rewrite.Removed
    val pictures = ArrayList<Triple<Drawn, Matrix, Unit>>()
    var words = text.split(' ').filter { it.isNotEmpty() }
    val filled = inside.indices.filter { inside[it].isNotEmpty() }
    filled.forEachIndexed { turn, i ->
        if (words.isEmpty()) return@forEachIndexed
        val old = inside[i].sortedBy { it.x }
        val first = old.first()
        val x = first.x
        val y = first.y
        val size = old.maxOf { it.size } * style.scale
        val color = if (style.color != 0) style.color else first.color
        // the new line may run as far as the next thing on the same line, or the page margin
        val next = reader.glyphs.filter { it !in removed && kotlin.math.abs(it.y - y) < 0.004f && it.x > old.last().x }
            .minOfOrNull { it.x - 0.01f } ?: maxOf(0.95f, old.last().end)
        val room = (next - x) * place.width
        val oldFont = first.font
        val letters = HashMap<String, Pair<ByteArray, Float>>()
        // codes already on the page are certain to exist in the font, even a cut-down one
        reader.glyphs.filter { it.font.cosObject == oldFont.cosObject && it.unicode.length == 1 }.forEach { g ->
            val show = reader.shows[g.op] ?: return@forEach
            if (g.unicode !in letters) {
                val bytes = codeBytes(show.font, g.code)
                if (bytes != null) letters[g.unicode] = bytes to show.font.getDisplacement(g.code).x
            }
        }
        val oldName = oldFont.name ?: ""
        val heavy = style.bold ?: heavyName(oldName)
        val slant = style.italic ?: slantName(oldName)
        val sameLook = style.family == 0 && heavy == heavyName(oldName) && slant == slantName(oldName)
        val substitute = similar(oldName, heavy, slant, style.family)
        fun line(value: String): Line? {
            if (complex(value)) return null
            if (sameLook && value.all { it == ' ' || it.toString() in letters }) {
                val space = letters[" "]?.second ?: 0.28f
                return Line(oldFont, value.map { c -> if (c == ' ') (letters[" "]?.first to space) else letters.getValue(c.toString()).let { it.first to it.second } })
            }
            return runCatching {
                Line(substitute, listOf(substitute.encode(value) to substitute.getStringWidth(value) / 1000f))
            }.getOrNull()
        }
        val drawnCache = HashMap<String, Drawn>()
        fun drawn(value: String) = drawnCache.getOrPut(value) {
            val name = oldName.lowercase()
            val serif = if (style.family == 0) "times" in name || ("serif" in name && "sans" !in name) else style.family == 2
            picture(doc, value, color, heavy, slant, serif)
        }
        fun width(value: String) = (line(value)?.width ?: drawn(value).width) * size

        // the last line takes whatever is left
        var count = words.size
        if (turn < filled.lastIndex) {
            count = 1
            while (count < words.size && width(words.take(count + 1).joinToString(" ")) <= (old.last().end - x) * place.width) count++
        }
        val value = words.take(count).joinToString(" ")
        words = words.drop(count)

        val free = if (style.align == 0) room else 0.84f * place.width
        val squeeze = (free / width(value)).coerceAtMost(1f)
        // aligned text is placed between the page margins
        val share = width(value) * squeeze / place.width
        val start = when (style.align) {
            1 -> 0.08f
            2 -> (1f - share) / 2
            3 -> 0.92f - share
            else -> x
        }
        val o = place.at(start, y)
        val along = place.at(x + 0.01f, y)
        val length = hypot(along.first - o.first, along.second - o.second)
        val ax = (along.first - o.first) / length
        val ay = (along.second - o.second) / length
        val length1 = width(value) * squeeze
        fun rule(offset: Float) {
            fun part(shift: Int) = number((color shr shift and 255) / 255f)
            out.add(op("q"))
            out.add(part(16)); out.add(part(8)); out.add(part(0)); out.add(op("RG"))
            out.add(number(size * 0.06f)); out.add(op("w"))
            val sx = o.first - ay * offset * size
            val sy = o.second + ax * offset * size
            out.add(number(sx)); out.add(number(sy)); out.add(op("m"))
            out.add(number(sx + ax * length1)); out.add(number(sy + ay * length1)); out.add(op("l"))
            out.add(op("S")); out.add(op("Q"))
        }
        if (style.underline) rule(-0.12f)
        if (style.strike) rule(0.3f)
        val fitted = line(value)
        if (fitted != null) {
            val name = page.resources.add(fitted.font)
            out.add(op("q")); out.add(op("BT"))
            out.add(number((color shr 16 and 255) / 255f)); out.add(number((color shr 8 and 255) / 255f))
            out.add(number((color and 255) / 255f)); out.add(op("rg"))
            out.add(name); out.add(number(size)); out.add(op("Tf"))
            listOf(ax * squeeze, ay * squeeze, -ay, ax, o.first, o.second).forEach { out.add(number(it)) }
            out.add(op("Tm"))
            val array = COSArray()
            fitted.parts.forEach { (bytes, advance) ->
                if (bytes == null) array.add(number(-advance * 1000)) else array.add(COSString(bytes))
            }
            out.add(array); out.add(op("TJ"))
            out.add(op("ET")); out.add(op("Q"))
            result = if (fitted.font === oldFont) Rewrite.SameFont else Rewrite.SimilarFont
        } else {
            val art = drawn(value)
            val w = art.width * size * squeeze
            val down = art.descent * size
            val h = (art.ascent + art.descent) * size
            // bottom left corner of the picture sits below the baseline
            val bx = o.first + ay * down
            val by = o.second - ax * down
            pictures.add(Triple(art, Matrix(ax * w, ay * w, -ay * h, ax * h, bx, by), Unit))
            result = Rewrite.Picture
        }
    }

    val stream = PDStream(doc)
    stream.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(out) }
    page.setContents(stream)
    pictures.forEach { (art, matrix, _) ->
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { it.drawImage(art.image, matrix) }
    }
    doc.save(target)
    result
}

/** The lines of a page as (left, right, baseline, words). Columns are kept apart. */
private fun textLines(source: File, pageIndex: Int): List<Pair<List<Pair<Float, Float>>, String>> =
    PDDocument.load(source, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
        val place = Place(doc.getPage(pageIndex))
        val reader = Reader(place)
        reader.startPage = pageIndex + 1
        reader.endPage = pageIndex + 1
        reader.getText(doc)
        val rows = ArrayList<MutableList<Glyph>>()
        reader.glyphs.sortedBy { it.y }.forEach {
            if (rows.isEmpty() || it.y - rows.last().first().y > 0.004f) rows.add(mutableListOf(it)) else rows.last().add(it)
        }
        rows.flatMap { row ->
            val parts = ArrayList<MutableList<Glyph>>()
            row.sortedBy { it.x }.forEach {
                if (parts.isEmpty() || (it.x - parts.last().last().end) * place.width > it.size * 2) parts.add(mutableListOf(it))
                else parts.last().add(it)
            }
            parts.map { part ->
                val words = StringBuilder()
                var end = part.first().x
                part.forEach { g ->
                    if ((g.x - end) * place.width > g.size * 0.2f && !words.endsWith(" ")) words.append(' ')
                    words.append(g.unicode)
                    end = g.end
                }
                val y = part.first().y
                listOf(part.first().x to y - 0.001f, part.maxOf { it.end } to y + 0.001f) to words.toString()
            }
        }
    }

/**
 * Replaces words in every line that holds them and writes the result to target.
 * Returns how many lines changed; with none, target is not written.
 */
fun replaceAll(
    source: File, target: File, find: String, with: String,
    picture: (PDDocument, String, Int, Boolean, Boolean, Boolean) -> Drawn
): Int {
    if (find.isEmpty()) return 0
    val pages = PDDocument.load(source, MemoryUsageSetting.setupTempFileOnly()).use {
        check(!it.isEncrypted) { "This PDF is protected. Remove its password first" }
        it.numberOfPages
    }
    var current = source
    var count = 0
    val step = File(target.path + ".step")
    try {
        for (page in 0 until pages) {
            for ((box, words) in textLines(current, page)) {
                if (count >= 200 || !words.contains(find, ignoreCase = true)) continue
                val changed = words.replace(find, with, ignoreCase = true)
                if (rewriteText(current, step, page, box, changed, EditStyle(), picture) == Rewrite.NothingFound) continue
                step.copyTo(target, overwrite = true)
                current = target
                count++
            }
        }
    } finally {
        step.delete()
    }
    return count
}

/** A character code as the bytes that stood for it in the page. */
private fun codeBytes(font: PDFont, code: Int): ByteArray? {
    for (length in 1..4) {
        if (length < 4 && code ushr (8 * length) != 0) continue
        val bytes = ByteArray(length) { (code ushr (8 * (length - 1 - it))).toByte() }
        val input = ByteArrayInputStream(bytes + ByteArray(4))
        if (font.readCode(input) == code && input.available() == 4) return bytes
    }
    // two-byte fonts store small codes with a leading zero
    for (length in 2..4) {
        val bytes = ByteArray(length) { (code.toLong() ushr (8 * (length - 1 - it))).toByte() }
        val input = ByteArrayInputStream(bytes + ByteArray(4))
        if (font.readCode(input) == code && input.available() == 4) return bytes
    }
    return null
}
