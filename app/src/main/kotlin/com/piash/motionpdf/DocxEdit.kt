package com.piash.motionpdf

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/*
 * Editing Word files without losing what this app does not understand. The XML is read into a tree that
 * is written back exactly as it was, and only the paragraphs and cells a person changed are touched.
 */

/** A tag, or a piece of text when tag is null. Text and attributes stay escaped, as in the file. */
class Xml(val tag: String?, var attributes: String = "", var raw: String = "") {
    val children = mutableListOf<Xml>()
    var closed = false // written as <a/>

    val name get() = tag?.substringAfter(':')
    fun child(n: String) = children.firstOrNull { it.name == n }
    fun elements() = children.filter { it.tag != null }
    fun copy(): Xml = Xml(tag, attributes, raw).also { c -> c.closed = closed; children.forEach { c.children.add(it.copy()) } }
    fun value(attribute: String): String =
        Regex("(?:^|\\s)(?:\\w+:)?$attribute=([\"'])(.*?)\\1").find(attributes)?.groupValues?.get(2).orEmpty()

    fun write(out: StringBuilder) {
        if (tag == null) {
            out.append(raw)
            children.forEach { it.write(out) } // the nameless node around a whole file
            return
        }
        out.append('<').append(tag).append(attributes)
        if (children.isEmpty() && closed) out.append("/>")
        else {
            out.append('>')
            children.forEach { it.write(out) }
            out.append("</").append(tag).append('>')
        }
    }

    override fun toString() = StringBuilder().also(::write).toString()
}

/** Returns a nameless node holding everything in the file. */
fun parseXml(source: String): Xml {
    val top = Xml(null)
    val open = ArrayList<Xml>()
    var parent = top
    var i = 0
    while (i < source.length) {
        if (source[i] != '<') {
            val end = source.indexOf('<', i).let { if (it < 0) source.length else it }
            parent.children.add(Xml(null, raw = source.substring(i, end)))
            i = end
            continue
        }
        val special = when {
            source.startsWith("<!--", i) -> "-->"
            source.startsWith("<![CDATA[", i) -> "]]>"
            source.startsWith("<?", i) -> "?>"
            source.startsWith("<!", i) -> ">"
            else -> null
        }
        if (special != null) {
            val end = source.indexOf(special, i)
            require(end >= 0) { "This file is damaged" }
            parent.children.add(Xml(null, raw = source.substring(i, end + special.length)))
            i = end + special.length
            continue
        }
        // the end of the tag; a > inside quotes does not count
        var j = i + 1
        var quote = ' '
        while (j < source.length && (quote != ' ' || source[j] != '>')) {
            if (quote == ' ' && (source[j] == '"' || source[j] == '\'')) quote = source[j]
            else if (source[j] == quote) quote = ' '
            j++
        }
        require(j < source.length) { "This file is damaged" }
        if (source[i + 1] == '/') {
            require(open.isNotEmpty() && source.substring(i + 2, j).trim() == parent.tag) { "This file is damaged" }
            open.removeAt(open.lastIndex)
            parent = open.lastOrNull() ?: top
        } else {
            val closed = source[j - 1] == '/'
            val inside = source.substring(i + 1, if (closed) j - 1 else j)
            val cut = inside.indexOfFirst { it.isWhitespace() }.let { if (it < 0) inside.length else it }
            val node = Xml(inside.substring(0, cut), inside.substring(cut))
            node.closed = closed
            parent.children.add(node)
            if (!closed) {
                open.add(node)
                parent = node
            }
        }
        i = j + 1
    }
    require(open.isEmpty()) { "This file is damaged" }
    return top
}

private fun escape(s: String) = buildString {
    s.forEach {
        when {
            it == '&' -> append("&amp;")
            it == '<' -> append("&lt;")
            it == '>' -> append("&gt;")
            it == '"' -> append("&quot;")
            it < ' ' && it != '\t' && it != '\n' -> {}
            else -> append(it)
        }
    }
}

private fun unescape(s: String) = Regex("&(#x[0-9a-fA-F]+|#\\d+|\\w+);").replace(s) {
    val v = it.groupValues[1]
    when {
        v.startsWith("#x") -> String(Character.toChars(v.drop(2).toInt(16)))
        v.startsWith("#") -> String(Character.toChars(v.drop(1).toInt()))
        v == "amp" -> "&"
        v == "lt" -> "<"
        v == "gt" -> ">"
        v == "quot" -> "\""
        v == "apos" -> "'"
        else -> it.value
    }
}

/** How a paragraph looks. size is in points, 0 for the document's own. */
data class DocLook(
    val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
    val size: Int = 0, val align: String = "", val style: String = ""
)

sealed class DocPart {
    /** The XML this came from, or null for something new. */
    abstract val source: Xml?
}

data class DocPara(val text: String, val look: DocLook = DocLook(), override val source: Xml? = null) : DocPart()
data class DocCell(val text: String, val source: Xml? = null)
data class DocRow(val cells: List<DocCell>, val source: Xml? = null)
data class DocTable(val rows: List<DocRow>, override val source: Xml? = null) : DocPart()

private class Piece(val node: Xml, val run: Xml, val text: String)

private fun runs(node: Xml, out: MutableList<Xml>) {
    node.elements().forEach {
        when (it.name) {
            "r" -> out.add(it)
            "pPr", "del", "moveFrom" -> {} // deleted words are not shown
            else -> runs(it, out)
        }
    }
}

private fun runsOf(p: Xml) = mutableListOf<Xml>().also { runs(p, it) }

private fun pieces(p: Xml): List<Piece> = runsOf(p).flatMap { run ->
    run.elements().mapNotNull {
        when (it.name) {
            "t" -> Piece(it, run, unescape(it.children.joinToString("") { c -> c.raw }))
            "tab" -> Piece(it, run, "\t")
            "br" -> Piece(it, run, "\n")
            else -> null
        }
    }
}

fun textOf(p: Xml) = pieces(p).joinToString("") { it.text }

private fun flag(run: Xml, name: String): Boolean {
    val e = run.child("rPr")?.child(name) ?: return false
    return e.value("val") !in listOf("0", "false", "none")
}

private fun lookOf(p: Xml): DocLook {
    val pr = p.child("pPr")
    val written = pieces(p).filter { it.text.isNotBlank() }.map { it.run }
    val all = written.ifEmpty { runsOf(p) }
    fun every(name: String) = all.isNotEmpty() && all.all { flag(it, name) }
    return DocLook(
        every("b"), every("i"), every("u"),
        (all.firstOrNull()?.child("rPr")?.child("sz")?.value("val")?.toIntOrNull() ?: 0) / 2,
        pr?.child("jc")?.value("val").orEmpty().let { if (it == "start") "left" else if (it == "end") "right" else it },
        pr?.child("pStyle")?.value("val").orEmpty()
    )
}

private val paragraphOrder = listOf(
    "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl", "numPr", "suppressLineNumbers",
    "pBdr", "shd", "tabs", "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct", "topLinePunct", "autoSpaceDE",
    "autoSpaceDN", "bidi", "adjustRightInd", "snapToGrid", "spacing", "ind", "contextualSpacing", "mirrorIndents",
    "suppressOverlap", "jc", "textDirection", "textAlignment", "textboxTightWrap", "outlineLvl", "divId", "cnfStyle",
    "rPr", "sectPr", "pPrChange"
)
private val runOrder = listOf(
    "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss",
    "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
    "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout",
    "specVanish", "oMath"
)

/** Puts, changes or removes (value null) one setting, keeping the order Word insists on. */
private fun set(holder: Xml, w: String, order: List<String>, name: String, attributes: String?) {
    holder.children.removeAll { it.name == name }
    if (attributes == null) return
    val node = Xml("$w$name", attributes).also { it.closed = true }
    val rank = order.indexOf(name)
    val at = holder.children.indexOfFirst { it.tag != null && order.indexOf(it.name) > rank }
    holder.children.add(if (at < 0) holder.children.size else at, node)
}

/** The pPr or rPr of an element, made if it is missing. */
private fun settings(node: Xml, tag: String): Xml {
    node.child(tag.substringAfter(':'))?.let { return it }
    node.closed = false
    return Xml(tag).also { node.children.add(0, it) }
}

private fun dress(p: Xml, w: String, old: DocLook, new: DocLook) {
    if (old.align != new.align || old.style != new.style) {
        val pr = settings(p, "${w}pPr")
        if (old.style != new.style) set(pr, w, paragraphOrder, "pStyle", new.style.ifEmpty { null }?.let { " ${w}val=\"${escape(it)}\"" })
        if (old.align != new.align) set(pr, w, paragraphOrder, "jc", new.align.ifEmpty { null }?.let { " ${w}val=\"$it\"" })
    }
    if (old.copy(align = "", style = "") == new.copy(align = "", style = "")) return
    runsOf(p).forEach { run ->
        val pr = settings(run, "${w}rPr")
        fun toggle(name: String, was: Boolean, now: Boolean, on: String, off: String) {
            if (was != now) set(pr, w, runOrder, name, if (now) on else off)
        }
        toggle("b", old.bold, new.bold, "", " ${w}val=\"0\"")
        toggle("i", old.italic, new.italic, "", " ${w}val=\"0\"")
        toggle("u", old.underline, new.underline, " ${w}val=\"single\"", " ${w}val=\"none\"")
        if (old.size != new.size) {
            val half = if (new.size == 0) null else " ${w}val=\"${new.size * 2}\""
            set(pr, w, runOrder, "sz", half)
            set(pr, w, runOrder, "szCs", half)
        }
    }
}

private fun textNode(w: String, text: String) = Xml("${w}t", " xml:space=\"preserve\"").also {
    it.children.add(Xml(null, raw = escape(text)))
}

/** Changes only the part of the paragraph that differs, so the other words keep their own look. */
private fun retype(p: Xml, w: String, new: String) {
    val pieces = pieces(p)
    val old = pieces.joinToString("") { it.text }
    if (old == new) return
    var head = 0
    while (head < minOf(old.length, new.length) && old[head] == new[head]) head++
    var tail = 0
    while (tail < minOf(old.length, new.length) - head && old[old.length - 1 - tail] == new[new.length - 1 - tail]) tail++
    val cutTo = old.length - tail
    val middle = new.substring(head, new.length - tail)

    // the new words go into the piece where the change starts
    var at = 0
    var home: Piece? = null
    var homeStart = 0
    for (piece in pieces) {
        if (piece.node.name == "t" && at <= head && head <= at + piece.text.length) {
            home = piece
            homeStart = at
            if (head < at + piece.text.length) break
        }
        at += piece.text.length
    }
    if (home == null) {
        // no text to join: make a run where the change is
        p.closed = false
        val run = Xml("${w}r")
        runsOf(p).firstOrNull()?.child("rPr")?.let { run.children.add(it.copy()) }
        val node = textNode(w, "")
        run.children.add(node)
        var end = 0
        val before = pieces.firstOrNull { end += it.text.length; end > head }
        if (before == null) p.children.add(run) else {
            val at2 = before.run.children.indexOf(before.node)
            before.run.children.add(at2, node)
            run.children.clear()
        }
        home = Piece(node, before?.run ?: run, "")
        homeStart = head
    }
    at = 0
    for (piece in pieces) {
        val from = at
        val to = at + piece.text.length
        at = to
        if (piece.node === home.node) continue
        if (to <= head || from >= cutTo) continue
        if (piece.node.name == "t") {
            val keep = piece.text.substring(0, (head - from).coerceIn(0, piece.text.length)) +
                piece.text.substring((cutTo - from).coerceIn(0, piece.text.length))
            write(piece.node, keep)
        } else piece.run.children.remove(piece.node)
    }
    val own = home.text
    val merged = own.substring(0, (head - homeStart).coerceIn(0, own.length)) + middle +
        own.substring((cutTo - homeStart).coerceIn(0, own.length))
    // line breaks and tabs need their own tags
    val made = mutableListOf<Xml>()
    Regex("[^\n\t]+|\n|\t").findAll(merged).forEach {
        made.add(
            when (it.value) {
                "\n" -> Xml("${w}br").also { b -> b.closed = true }
                "\t" -> Xml("${w}tab").also { b -> b.closed = true }
                else -> textNode(w, it.value)
            }
        )
    }
    val spot = home.run.children.indexOf(home.node)
    home.run.children.removeAt(spot)
    home.run.children.addAll(spot, made)
}

private fun write(t: Xml, text: String) {
    t.attributes = " xml:space=\"preserve\""
    t.closed = false
    t.children.clear()
    t.children.add(Xml(null, raw = escape(text)))
}

private fun paragraph(part: DocPara, w: String): Xml {
    val p = part.source?.copy() ?: Xml("${w}p")
    val old = part.source?.let(::lookOf) ?: DocLook()
    retype(p, w, part.text)
    dress(p, w, old, part.look)
    return p
}

private fun cellText(cell: Xml) = cell.elements().filter { it.name == "p" }.joinToString("\n") { textOf(it) }

private fun cell(part: DocCell, w: String): Xml {
    val tc = part.source?.copy() ?: parseXml("<${w}tc><${w}p/></${w}tc>").children[0]
    if (part.source != null && cellText(tc) == part.text) return tc
    val paragraphs = tc.elements().filter { it.name == "p" }
    if (paragraphs.isEmpty()) tc.children.add(Xml("${w}p"))
    val first = tc.elements().first { it.name == "p" }
    tc.children.removeAll { it.name == "p" && it !== first }
    retype(first, w, part.text)
    return tc
}

private fun tableXml(part: DocTable, w: String): Xml {
    val columns = part.rows.maxOf { it.cells.size }
    val source = part.source
    if (source == null) {
        val border = listOf("top", "left", "bottom", "right", "insideH", "insideV")
            .joinToString("") { "<$w$it ${w}val=\"single\" ${w}sz=\"4\" ${w}space=\"0\" ${w}color=\"auto\"/>" }
        val grid = "<${w}gridCol ${w}w=\"${9000 / columns}\"/>".repeat(columns)
        val made = parseXml(
            "<${w}tbl><${w}tblPr><${w}tblW ${w}w=\"5000\" ${w}type=\"pct\"/><${w}tblBorders>$border</${w}tblBorders></${w}tblPr>" +
                "<${w}tblGrid>$grid</${w}tblGrid></${w}tbl>"
        ).children[0]
        part.rows.forEach { row ->
            val tr = Xml("${w}tr")
            row.cells.forEach { tr.children.add(cell(it, w)) }
            made.children.add(tr)
        }
        return made
    }
    val table = source.copy()
    val first = table.children.indexOfFirst { it.name == "tr" }.let { if (it < 0) table.children.size else it }
    table.children.removeAll { it.name == "tr" }
    table.children.addAll(first, part.rows.map { row ->
        val tr = row.source?.copy() ?: Xml("${w}tr")
        val cells = row.cells.map { cell(it, w) }
        val at = tr.children.indexOfFirst { it.name == "tc" }.let { if (it < 0) tr.children.size else it }
        tr.children.removeAll { it.name == "tc" }
        tr.children.addAll(at, cells)
        tr
    })
    // a different number of columns: share the same width between them, so the table stays on the page
    table.child("tblGrid")?.let { grid ->
        val old = grid.elements().filter { it.name == "gridCol" }
        if (old.isEmpty() || old.size == columns) return@let
        val total = old.sumOf { it.value("w").toIntOrNull() ?: 0 }.let { if (it > 0) it else 9000 }
        grid.children.removeAll { it.name == "gridCol" }
        grid.closed = false
        repeat(columns) { grid.children.add(Xml("${w}gridCol", " ${w}w=\"${total / columns}\"").also { c -> c.closed = true }) }
        table.elements().filter { it.name == "tr" }.forEach { tr ->
            tr.elements().filter { it.name == "tc" }.forEach { tc -> tc.child("tcPr")?.children?.removeAll { it.name == "tcW" } }
        }
    }
    return table
}

/** An open Word file. parts are its paragraphs and tables, in order. */
class WordFile private constructor(private val file: File, private val tree: Xml, private val w: String, val parts: List<DocPart>) {
    private val body get() = tree.elements().first().child("body")!!

    /** Writes the document with these parts to target. Everything else is copied as it was. */
    fun save(parts: List<DocPart>, target: File) {
        val kept = parts.map { part ->
            when (part) {
                is DocPara -> {
                    val source = part.source
                    if (source != null && textOf(source) == part.text && lookOf(source) == part.look) source else paragraph(part, w)
                }
                is DocTable -> {
                    val source = part.source
                    if (source != null && tableOf(source) == part) source else tableXml(part, w)
                }
            }
        }
        val whole = parseXml(tree.toString()) // a copy, so that this file can be saved again
        val newBody = whole.elements().first().child("body")!!
        // section settings and anything this app does not show stay where they were
        val result = mutableListOf<Xml>()
        val old = body.children
        val shown = this.parts.mapNotNull { it.source }
        var next = 0
        old.forEachIndexed { i, node ->
            if (node.name == "sectPr") return@forEachIndexed
            if (shown.none { it === node }) result.add(newBody.children[i])
            else {
                // what stood here is replaced by the parts up to the one that came from it
                val index = kept.indices.firstOrNull { it >= next && parts[it].source === node }
                if (index != null) {
                    result.addAll(kept.subList(next, index + 1))
                    next = index + 1
                }
            }
        }
        result.addAll(kept.subList(next, kept.size))
        result.addAll(newBody.children.filter { it.name == "sectPr" })
        newBody.children.clear()
        newBody.children.addAll(result)
        newBody.closed = false
        val temp = File(target.path + ".tmp")
        ZipFile(file).use { zip ->
            ZipOutputStream(temp.outputStream()).use { out ->
                zip.entries().asSequence().forEach { entry ->
                    out.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == "word/document.xml") out.write(whole.toString().toByteArray())
                    else zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    companion object {
        private fun tableOf(node: Xml) = DocTable(
            node.elements().filter { it.name == "tr" }.map { tr ->
                DocRow(tr.elements().filter { it.name == "tc" }.map { DocCell(cellText(it), it) }, tr)
            }, node
        )

        fun open(file: File): WordFile {
            val source = ZipFile(file).use { zip ->
                val entry = requireNotNull(zip.getEntry("word/document.xml")) { "This is not a Word file" }
                require(entry.size < 8_000_000) { "This file is too large to edit" }
                zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            }
            val tree = parseXml(source)
            val root = requireNotNull(tree.elements().firstOrNull()) { "This is not a Word file" }
            val w = if (root.tag!!.contains(':')) root.tag.substringBefore(':') + ":" else ""
            val body = requireNotNull(root.child("body")) { "This is not a Word file" }
            val parts = body.elements().mapNotNull {
                when (it.name) {
                    "p" -> DocPara(textOf(it), lookOf(it), it)
                    "tbl" -> tableOf(it).takeIf { t -> t.rows.isNotEmpty() }
                    else -> null
                }
            }
            return WordFile(file, tree, w, parts)
        }
    }
}

/** A blank Word file with heading styles. */
fun newDocx(target: File) {
    val main = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    val head = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
    val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    val kind = "application/vnd.openxmlformats-officedocument.wordprocessingml"
    fun style(id: String, name: String, size: Int) =
        "<w:style w:type=\"paragraph\" w:styleId=\"$id\"><w:name w:val=\"$name\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/>" +
            "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"120\"/></w:pPr>" +
            "<w:rPr><w:b/><w:bCs/><w:sz w:val=\"${size * 2}\"/><w:szCs w:val=\"${size * 2}\"/></w:rPr></w:style>"
    val files = listOf(
        "[Content_Types].xml" to "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"$kind.document.main+xml\"/>" +
            "<Override PartName=\"/word/styles.xml\" ContentType=\"$kind.styles+xml\"/></Types>",
        "_rels/.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"$rel/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
        "word/_rels/document.xml.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"$rel/styles\" Target=\"styles.xml\"/></Relationships>",
        "word/styles.xml" to "<w:styles xmlns:w=\"$main\"><w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/>" +
            "</w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after=\"120\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>" +
            style("Title", "Title", 26) + style("Heading1", "heading 1", 18) + style("Heading2", "heading 2", 14) + "</w:styles>",
        "word/document.xml" to "<w:document xmlns:w=\"$main\"><w:body><w:p/><w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
            "<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
            "</w:sectPr></w:body></w:document>"
    )
    ZipOutputStream(target.outputStream()).use { out ->
        files.forEach { (name, xml) ->
            out.putNextEntry(ZipEntry(name))
            out.write((head + xml).toByteArray())
            out.closeEntry()
        }
    }
}
