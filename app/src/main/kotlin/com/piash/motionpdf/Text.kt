package com.piash.motionpdf

import android.graphics.RectF
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.PDFTextStripperByArea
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
