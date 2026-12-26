package com.piash.motionpdf

import android.graphics.RectF
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.PDFTextStripperByArea
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File

private fun <T> open(file: File, block: (PDDocument) -> T): T =
    PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use(block)

fun pageTexts(file: File): List<String> = open(file) { doc ->
    val stripper = PDFTextStripper()
    (1..doc.numberOfPages).map {
        stripper.startPage = it
        stripper.endPage = it
        stripper.getText(doc)
    }
}

/** Text of pages first..last (0-based, inclusive). */
fun textOfPages(file: File, first: Int, last: Int): String = open(file) { doc ->
    val stripper = PDFTextStripper()
    stripper.startPage = first + 1
    stripper.endPage = last + 1
    stripper.getText(doc).trim()
}

/** A word and its box, as fractions of the page. */
data class Word(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Keeps the document open while reading, so selecting text on a long book stays quick. */
class PageWords(private val file: File) {
    private var doc: PDDocument? = null
    private var closed = false
    private val cache = HashMap<Int, List<Word>>()

    @Synchronized
    fun words(page: Int): List<Word> {
        if (closed) return emptyList()
        return cache.getOrPut(page) {
            val d = doc ?: PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).also { doc = it }
            val found = mutableListOf<Word>()
            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                    val a = textPositions.firstOrNull() ?: return
                    val b = textPositions.last()
                    val w = a.pageWidth
                    val h = a.pageHeight
                    val height = textPositions.maxOf { it.heightDir }
                    found += Word(
                        text, a.xDirAdj / w, (a.yDirAdj - height * 1.4f) / h,
                        (b.xDirAdj + b.widthDirAdj) / w, (a.yDirAdj + height * 0.45f) / h
                    )
                }
            }
            stripper.sortByPosition = true
            stripper.startPage = page + 1
            stripper.endPage = page + 1
            stripper.getText(d)
            found
        }
    }

    @Synchronized
    fun close() {
        closed = true
        doc?.close()
        doc = null
    }
}

/** The words under a highlight rectangle. Empty for scanned pages. */
fun textIn(file: File, page: Int, left: Float, top: Float, right: Float, bottom: Float): String = open(file) { doc ->
    val p = doc.getPage(page)
    val box = p.cropBox
    val turned = p.rotation % 180 != 0
    val w = if (turned) box.height else box.width
    val h = if (turned) box.width else box.height
    val stripper = PDFTextStripperByArea()
    stripper.sortByPosition = true
    stripper.addRegion("a", RectF(left * w, top * h, right * w, bottom * h))
    stripper.extractRegions(p)
    stripper.getTextForRegion("a").trim().replace(Regex("\\s+"), " ")
}

/** Table of contents as (title, page index). */
fun outline(file: File): List<Pair<String, Int>> = open(file) { doc ->
    val result = mutableListOf<Pair<String, Int>>()
    fun walk(node: PDOutlineNode, depth: Int) {
        var item = node.firstChild
        while (item != null && result.size < 500) {
            val page = item.findDestinationPage(doc)
            if (page != null) result += ("    ".repeat(depth) + item.title.orEmpty()) to doc.pages.indexOf(page)
            if (depth < 3) walk(item, depth + 1)
            item = item.nextSibling
        }
    }
    doc.documentCatalog.documentOutline?.let { walk(it, 0) }
    result
}
