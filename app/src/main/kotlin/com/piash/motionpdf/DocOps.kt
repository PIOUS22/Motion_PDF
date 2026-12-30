package com.piash.motionpdf

import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

// Whole-document tools. Each reads source and writes a new file; source is never changed.

private fun edit(source: File, target: File, password: String = "", change: (PDDocument) -> Unit) {
    PDDocument.load(source, password, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
        check(password.isNotEmpty() || !doc.isEncrypted) { "This PDF is protected. Remove its password first" }
        change(doc)
        doc.save(target)
    }
}

/** "all", or page numbers such as "1-3, 5". Returns page indexes starting at 0. */
fun parsePages(text: String, count: Int): List<Int> {
    val value = text.trim().lowercase()
    if (value.isEmpty() || value == "all") return (0 until count).toList()
    val out = sortedSetOf<Int>()
    value.split(',').forEach { part ->
        val ends = part.split('-').map { it.trim().toIntOrNull() }
        val first = ends.first()
        val last = ends.last()
        require(ends.size <= 2 && first != null && last != null && first in 1..count && last in first..count) {
            "Write pages like 1-3, 5 (this PDF has $count)"
        }
        for (n in first..last) out.add(n - 1)
    }
    return out.toList()
}

/**
 * Puts a picture on the chosen pages. All sizes are in PDF points on the page as it is seen:
 * size gets the page width and height and returns the picture's width and height,
 * centre gets the page size and picture size and returns where its middle goes (from the top left).
 */
fun stampPages(
    source: File, target: File, pages: List<Int>, opacity: Float, degrees: Float,
    image: (PDDocument, Int) -> PDImageXObject,
    size: (PDImageXObject, Float, Float) -> Pair<Float, Float>,
    centre: (Float, Float, Float, Float) -> Pair<Float, Float>
) = edit(source, target) { doc ->
    pages.forEachIndexed { number, index ->
        val page = doc.getPage(index)
        val place = Place(page)
        val picture = image(doc, number)
        val (w, h) = size(picture, place.width, place.height)
        val (cx, cy) = centre(place.width, place.height, w, h)
        val turn = Math.toRadians(degrees.toDouble())
        val c = cos(turn).toFloat()
        val s = sin(turn).toFloat()
        // half of the bottom edge and half of the left edge, on screen (y grows downwards)
        val ax = c * w / 2
        val ay = -s * w / 2
        val ux = -s * h / 2
        val uy = -c * h / 2
        fun at(x: Float, y: Float) = place.at(x / place.width, y / place.height)
        val origin = at(cx - ax - ux, cy - ay - uy)
        val right = at(cx + ax - ux, cy + ay - uy)
        val top = at(cx - ax + ux, cy - ay + uy)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { out ->
            val state = PDExtendedGraphicsState()
            state.nonStrokingAlphaConstant = opacity
            out.setGraphicsStateParameters(state)
            out.drawImage(
                picture, Matrix(
                    right.first - origin.first, right.second - origin.second,
                    top.first - origin.first, top.second - origin.second, origin.first, origin.second
                )
            )
        }
    }
}

/** A colour behind the page. Pages that paint their own white sheet, such as scans, hide it. */
fun colorPages(source: File, target: File, pages: List<Int>, r: Int, g: Int, b: Int) = edit(source, target) { doc ->
    pages.forEach { index ->
        val page = doc.getPage(index)
        val box = page.cropBox
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.PREPEND, true).use { s ->
            s.saveGraphicsState()
            s.setNonStrokingColor(r, g, b)
            s.addRect(box.lowerLeftX, box.lowerLeftY, box.width, box.height)
            s.fill()
            s.restoreGraphicsState()
        }
    }
}

fun borderPages(source: File, target: File, pages: List<Int>) = edit(source, target) { doc ->
    pages.forEach { index ->
        val page = doc.getPage(index)
        val box = page.cropBox
        val inset = 18f
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { s ->
            s.setStrokingColor(15, 23, 42)
            s.setLineWidth(1.5f)
            s.addRect(box.lowerLeftX + inset, box.lowerLeftY + inset, box.width - inset * 2, box.height - inset * 2)
            s.stroke()
        }
    }
}

/** Trims the same share from every side. The trimmed part is hidden, not erased. */
fun cropPages(source: File, target: File, pages: List<Int>, share: Float) = edit(source, target) { doc ->
    pages.forEach { index ->
        val page = doc.getPage(index)
        val box = page.cropBox
        val dx = box.width * share
        val dy = box.height * share
        page.cropBox = PDRectangle(box.lowerLeftX + dx, box.lowerLeftY + dy, box.width - dx * 2, box.height - dy * 2)
    }
}

fun setProperties(source: File, target: File, title: String, author: String, subject: String) = edit(source, target) { doc ->
    val info = doc.documentInformation
    info.title = title
    info.author = author
    info.subject = subject
    // the older description inside the file would otherwise still show the old values
    doc.documentCatalog.metadata = null
}

fun protectPdf(
    source: File, target: File, password: String, owner: String = password, print: Boolean = true, copy: Boolean = true
) = edit(source, target) { doc ->
    val allowed = AccessPermission()
    allowed.setCanPrint(print)
    allowed.setCanExtractContent(copy)
    // the permission password, if it differs, is the one that lifts the limits
    val policy = StandardProtectionPolicy(owner, password, allowed)
    policy.encryptionKeyLength = 256
    doc.protect(policy)
}

/** Needs the current password; a wrong one throws. */
fun unprotectPdf(source: File, target: File, password: String) = edit(source, target, password) { doc ->
    doc.isAllSecurityToBeRemoved = true
}

/** Lets smaller re-encode each large picture; it returns null to keep the original. */
fun compressPdf(source: File, target: File, smaller: (PDDocument, PDImageXObject) -> PDImageXObject?) =
    edit(source, target) { doc ->
        val done = HashMap<Any, PDImageXObject?>() // a picture used on many pages is redone once
        fun visit(resources: PDResources) {
            resources.xObjectNames.toList().forEach { name ->
                val item = resources.getXObject(name)
                // pictures with transparency or one-bit scans would get worse, so they stay
                if (item is PDImageXObject && !item.isStencil && item.bitsPerComponent == 8 &&
                    item.softMask == null && item.mask == null
                ) {
                    val key: Any = item.cosObject
                    if (key !in done) done[key] = smaller(doc, item)
                    done[key]?.let { resources.put(name, it) }
                }
            }
        }
        doc.pages.forEach { page: PDPage -> page.resources?.let(::visit) }
    }

data class PdfInfo(val author: String, val signed: Boolean, val locked: Boolean)

fun pdfInfo(source: File): PdfInfo = try {
    PDDocument.load(source, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
        PdfInfo(
            doc.documentInformation.author.orEmpty(),
            runCatching { doc.signatureDictionaries.isNotEmpty() }.getOrDefault(false),
            doc.isEncrypted
        )
    }
} catch (e: InvalidPasswordException) {
    PdfInfo("", false, true)
}
