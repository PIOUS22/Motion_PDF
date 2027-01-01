package com.piash.motionpdf

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

// Word, Excel and PowerPoint files are zip files of XML. This reads their text and writes simple ones.

/** A paragraph, or a table row when cells is not null. */
data class Block(val text: String, val heading: Boolean = false, val cells: List<String>? = null)
data class Sheet(val name: String, val rows: List<List<String>>)
data class Slide(val title: String, val lines: List<String>)

private const val MOST = 20_000_000L // a part bigger than this is not read, so a bad file cannot fill the memory

private fun ZipFile.xml(name: String): Element? {
    val entry = getEntry(name) ?: return null
    require(entry.size < MOST) { "This file is too large to open" }
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
    return getInputStream(entry).use { factory.newDocumentBuilder().parse(it).documentElement }
}

private fun Element.all(tag: String): List<Element> {
    val found = getElementsByTagNameNS("*", tag)
    return (0 until found.length).map { found.item(it) as Element }
}

private fun Node.children(): List<Element> {
    val list = childNodes
    return (0 until list.length).mapNotNull { list.item(it) as? Element }
}

private fun Element.attr(name: String): String {
    val all = attributes
    for (i in 0 until all.length) {
        val a = all.item(i)
        if (a.nodeName == name || a.localName == name) return a.nodeValue
    }
    return ""
}

private fun paragraph(p: Element): String {
    val out = StringBuilder()
    fun walk(node: Element) {
        when (node.localName) {
            "t" -> out.append(node.textContent)
            "tab" -> out.append("    ")
            "br" -> out.append('\n')
            "pPr", "rPr" -> {}
            else -> node.children().forEach(::walk)
        }
    }
    p.children().forEach(::walk)
    return out.toString()
}

fun readDocx(file: File): List<Block> = ZipFile(file).use { zip ->
    val root = requireNotNull(zip.xml("word/document.xml")) { "This is not a Word file" }
    val out = mutableListOf<Block>()
    fun walk(node: Element) {
        when (node.localName) {
            "p" -> {
                val style = node.all("pStyle").firstOrNull()?.attr("val").orEmpty()
                out += Block(paragraph(node), style.startsWith("Heading", true) || style.equals("Title", true))
            }
            "tbl" -> node.children().filter { it.localName == "tr" }.forEach { row ->
                val cells = row.children().filter { it.localName == "tc" }
                    .map { cell -> cell.all("p").joinToString(" ") { paragraph(it) }.trim() }
                out += Block(cells.joinToString("  |  "), cells = cells)
            }
            else -> node.children().forEach(::walk)
        }
    }
    root.all("body").firstOrNull()?.children()?.forEach(::walk)
    out
}

/** "C7" is column 2. */
private fun column(ref: String): Int = ref.takeWhile { it.isLetter() }.fold(0) { n, c -> n * 26 + (c.uppercaseChar() - 'A' + 1) } - 1

private fun relations(zip: ZipFile, name: String, base: String): Map<String, String> =
    zip.xml(name)?.all("Relationship").orEmpty().associate {
        val target = it.attr("Target")
        it.attr("Id") to if (target.startsWith("/")) target.drop(1) else "$base/$target"
    }

fun readXlsx(file: File): List<Sheet> = ZipFile(file).use { zip ->
    val book = requireNotNull(zip.xml("xl/workbook.xml")) { "This is not an Excel file" }
    val strings = zip.xml("xl/sharedStrings.xml")?.all("si").orEmpty().map { si -> si.all("t").joinToString("") { it.textContent } }
    val targets = relations(zip, "xl/_rels/workbook.xml.rels", "xl")
    book.all("sheet").map { sheet ->
        val rows = mutableListOf<List<String>>()
        targets[sheet.attr("id")]?.let { zip.xml(it) }?.all("row")?.forEach { row ->
            val number = row.attr("r").toIntOrNull() ?: (rows.size + 1)
            if (number > 5000) return@forEach
            while (rows.size < number - 1) rows.add(emptyList())
            val cells = mutableListOf<String>()
            row.children().filter { it.localName == "c" }.forEach cell@{ c ->
                val at = c.attr("r").let { if (it.isEmpty()) cells.size else column(it) }
                if (at > 200) return@cell
                while (cells.size < at) cells.add("")
                // a formula typed here has no result until Excel works it out, so show the formula
                val raw = c.children().firstOrNull { it.localName == "v" }?.textContent
                    ?: c.children().firstOrNull { it.localName == "f" }?.textContent?.takeIf { it.isNotEmpty() }?.let { "=$it" }.orEmpty()
                cells.add(
                    when (c.attr("t")) {
                        "s" -> strings.getOrElse(raw.toIntOrNull() ?: -1) { "" }
                        "inlineStr" -> c.all("t").joinToString("") { it.textContent }
                        "b" -> if (raw == "1") "TRUE" else "FALSE"
                        else -> raw
                    }
                )
            }
            rows.add(cells)
        }
        Sheet(sheet.attr("name"), rows)
    }
}

fun readPptx(file: File): List<Slide> = ZipFile(file).use { zip ->
    val show = requireNotNull(zip.xml("ppt/presentation.xml")) { "This is not a PowerPoint file" }
    val targets = relations(zip, "ppt/_rels/presentation.xml.rels", "ppt")
    show.all("sldId").mapIndexed { index, id ->
        // the plain id attribute and r:id share a local name, so ask for the full name
        val slide = targets[id.getAttribute("r:id")]?.let { zip.xml(it) }
        val lines = slide?.all("p").orEmpty().map { paragraph(it) }.filter { it.isNotBlank() }
        Slide(lines.firstOrNull() ?: "Slide ${index + 1}", lines.drop(1))
    }
}

// ---- writing ----

private fun esc(s: String) = buildString {
    s.forEach {
        when {
            it == '&' -> append("&amp;")
            it == '<' -> append("&lt;")
            it == '>' -> append("&gt;")
            it == '"' -> append("&quot;")
            it < ' ' && it != '\t' && it != '\n' -> {} // not allowed in XML
            else -> append(it)
        }
    }
}

private const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val MIME = "application/vnd.openxmlformats-officedocument"

private fun ZipOutputStream.add(name: String, bytes: ByteArray) {
    putNextEntry(ZipEntry(name))
    write(bytes)
    closeEntry()
}

private fun ZipOutputStream.text(name: String, xml: String) = add(name, (HEAD + xml).toByteArray())

private fun rels(vararg items: Triple<String, String, String>) =
    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        items.joinToString("") { (id, type, target) -> "<Relationship Id=\"$id\" Type=\"$REL/$type\" Target=\"$target\"/>" } +
        "</Relationships>"

private fun types(vararg parts: Pair<String, String>) =
    "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/><Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>" +
        parts.joinToString("") { (name, type) -> "<Override PartName=\"$name\" ContentType=\"$MIME.$type+xml\"/>" } +
        "</Types>"

/** One block of text per PDF page, with a page break between them. */
fun writeDocx(out: OutputStream, pages: List<String>) = ZipOutputStream(out).use { zip ->
    zip.text("[Content_Types].xml", types("/word/document.xml" to "wordprocessingml.document.main"))
    zip.text("_rels/.rels", rels(Triple("rId1", "officeDocument", "word/document.xml")))
    val body = pages.mapIndexed { i, page ->
        val breakBefore = if (i == 0) "" else "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"
        breakBefore + page.trimEnd().lines().joinToString("") { "<w:p><w:r><w:t xml:space=\"preserve\">${esc(it)}</w:t></w:r></w:p>" }
    }.joinToString("")
    zip.text(
        "word/document.xml",
        "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body</w:body></w:document>"
    )
}

fun writeXlsx(out: OutputStream, sheets: List<Sheet>) = ZipOutputStream(out).use { zip ->
    val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    val parts = mutableListOf("/xl/workbook.xml" to "spreadsheetml.sheet.main")
    sheets.indices.forEach { parts += "/xl/worksheets/sheet${it + 1}.xml" to "spreadsheetml.worksheet" }
    zip.text("[Content_Types].xml", types(*parts.toTypedArray()))
    zip.text("_rels/.rels", rels(Triple("rId1", "officeDocument", "xl/workbook.xml")))
    val list = sheets.mapIndexed { i, s -> "<sheet name=\"${esc(s.name.take(31))}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" }
    zip.text("xl/workbook.xml", "<workbook xmlns=\"$main\" xmlns:r=\"$REL\"><sheets>${list.joinToString("")}</sheets></workbook>")
    zip.text(
        "xl/_rels/workbook.xml.rels",
        rels(*sheets.indices.map { Triple("rId${it + 1}", "worksheet", "worksheets/sheet${it + 1}.xml") }.toTypedArray())
    )
    sheets.forEachIndexed { i, sheet ->
        val rows = sheet.rows.mapIndexed { r, cells ->
            val row = cells.joinToString("") {
                // plain numbers stay numbers, so they can be added up
                if (it.matches(Regex("-?(0|[1-9]\\d{0,14})(\\.\\d+)?"))) "<c><v>$it</v></c>"
                else "<c t=\"inlineStr\"><is><t xml:space=\"preserve\">${esc(it)}</t></is></c>"
            }
            "<row r=\"${r + 1}\">$row</row>"
        }.joinToString("")
        zip.text("xl/worksheets/sheet${i + 1}.xml", "<worksheet xmlns=\"$main\"><sheetData>$rows</sheetData></worksheet>")
    }
}

private const val NS =
    "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"$REL\" " +
        "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""
private const val TREE =
    "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>"

private fun theme(): String {
    val colors = listOf(
        "dk1" to "000000", "lt1" to "FFFFFF", "dk2" to "1F2937", "lt2" to "F3F4F6", "accent1" to "00696F",
        "accent2" to "C81E1E", "accent3" to "15724A", "accent4" to "B4490A", "accent5" to "1D5FBF",
        "accent6" to "8A6300", "hlink" to "1D5FBF", "folHlink" to "6B21A8"
    ).joinToString("") { (n, c) -> "<a:$n><a:srgbClr val=\"$c\"/></a:$n>" }
    val font = "<a:latin typeface=\"Arial\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/>"
    fun three(x: String) = x + x + x
    val fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
    return "<a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" name=\"Plain\"><a:themeElements>" +
        "<a:clrScheme name=\"Plain\">$colors</a:clrScheme>" +
        "<a:fontScheme name=\"Plain\"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme>" +
        "<a:fmtScheme name=\"Plain\"><a:fillStyleLst>${three(fill)}</a:fillStyleLst>" +
        "<a:lnStyleLst>${three("<a:ln w=\"9525\">$fill</a:ln>")}</a:lnStyleLst>" +
        "<a:effectStyleLst>${three("<a:effectStyle><a:effectLst/></a:effectStyle>")}</a:effectStyleLst>" +
        "<a:bgFillStyleLst>${three(fill)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"
}

/** One picture per slide. width and height are the page size in points. */
fun writePptx(out: OutputStream, count: Int, width: Float, height: Float, image: (Int) -> ByteArray) = ZipOutputStream(out).use { zip ->
    // PowerPoint allows slides from 1 to 56 inches
    var w = (width * 12700).toLong()
    var h = (height * 12700).toLong()
    val most = 51_206_400L
    if (maxOf(w, h) > most) {
        val k = most.toDouble() / maxOf(w, h)
        w = (w * k).toLong()
        h = (h * k).toLong()
    }
    w = w.coerceAtLeast(914400)
    h = h.coerceAtLeast(914400)
    val parts = mutableListOf(
        "/ppt/presentation.xml" to "presentationml.presentation.main",
        "/ppt/slideMasters/slideMaster1.xml" to "presentationml.slideMaster",
        "/ppt/slideLayouts/slideLayout1.xml" to "presentationml.slideLayout",
        "/ppt/theme/theme1.xml" to "theme"
    )
    repeat(count) { parts += "/ppt/slides/slide${it + 1}.xml" to "presentationml.slide" }
    zip.text("[Content_Types].xml", types(*parts.toTypedArray()))
    zip.text("_rels/.rels", rels(Triple("rId1", "officeDocument", "ppt/presentation.xml")))
    val ids = (0 until count).joinToString("") { "<p:sldId id=\"${256 + it}\" r:id=\"rId${it + 3}\"/>" }
    zip.text(
        "ppt/presentation.xml",
        "<p:presentation $NS><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst>" +
            "<p:sldIdLst>$ids</p:sldIdLst><p:sldSz cx=\"$w\" cy=\"$h\"/><p:notesSz cx=\"6858000\" cy=\"9144000\"/></p:presentation>"
    )
    val links = mutableListOf(
        Triple("rId1", "slideMaster", "slideMasters/slideMaster1.xml"), Triple("rId2", "theme", "theme/theme1.xml")
    )
    repeat(count) { links += Triple("rId${it + 3}", "slide", "slides/slide${it + 1}.xml") }
    zip.text("ppt/_rels/presentation.xml.rels", rels(*links.toTypedArray()))
    zip.text("ppt/theme/theme1.xml", theme())
    val map = "bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" " +
        "accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\""
    zip.text(
        "ppt/slideMasters/slideMaster1.xml",
        "<p:sldMaster $NS><p:cSld><p:spTree>$TREE</p:spTree></p:cSld><p:clrMap $map/>" +
            "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>"
    )
    zip.text(
        "ppt/slideMasters/_rels/slideMaster1.xml.rels",
        rels(Triple("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml"), Triple("rId2", "theme", "../theme/theme1.xml"))
    )
    zip.text("ppt/slideLayouts/slideLayout1.xml", "<p:sldLayout $NS type=\"blank\"><p:cSld><p:spTree>$TREE</p:spTree></p:cSld></p:sldLayout>")
    zip.text("ppt/slideLayouts/_rels/slideLayout1.xml.rels", rels(Triple("rId1", "slideMaster", "../slideMasters/slideMaster1.xml")))
    repeat(count) { i ->
        zip.add("ppt/media/image${i + 1}.jpg", image(i))
        zip.text(
            "ppt/slides/slide${i + 1}.xml",
            "<p:sld $NS><p:cSld><p:spTree>$TREE<p:pic><p:nvPicPr><p:cNvPr id=\"2\" name=\"Page ${i + 1}\"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>" +
                "<p:blipFill><a:blip r:embed=\"rId2\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>" +
                "<p:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$w\" cy=\"$h\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr>" +
                "</p:pic></p:spTree></p:cSld></p:sld>"
        )
        zip.text(
            "ppt/slides/_rels/slide${i + 1}.xml.rels",
            rels(Triple("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml"), Triple("rId2", "image", "../media/image${i + 1}.jpg"))
        )
    }
}
