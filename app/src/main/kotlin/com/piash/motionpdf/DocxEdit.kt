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
    val size: Int = 0, val align: String = "", val style: String = "",
    val font: String = "", val color: String = "", val highlight: String = "", // color is RRGGBB, highlight a Word colour name
    val list: String = "", val indent: Int = 0, // list is "bullet" or "number"; indent counts half inches
    val line: Int = 0, val breakBefore: Boolean = false // line spacing in percent, 0 for the document's own
)

/** A note beside a paragraph. */
data class DocComment(val id: Int, val text: String)

sealed class DocPart {
    /** The XML this came from, or null for something new. */
    abstract val source: Xml?
}

data class DocPara(
    val text: String, val look: DocLook = DocLook(), override val source: Xml? = null,
    val comments: List<DocComment> = emptyList()
) : DocPart()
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

/** lists tells which list numbers are bullets and which count. */
private fun lookOf(p: Xml, lists: Map<String, String> = emptyMap()): DocLook {
    val pr = p.child("pPr")
    val written = pieces(p).filter { it.text.isNotBlank() }.map { it.run }
    val all = written.ifEmpty { runsOf(p) }
    fun every(name: String) = all.isNotEmpty() && all.all { flag(it, name) }
    val first = all.firstOrNull()?.child("rPr")
    val line = pr?.child("spacing")?.takeIf { it.value("lineRule").let { rule -> rule.isEmpty() || rule == "auto" } }?.value("line")?.toIntOrNull()
    return DocLook(
        every("b"), every("i"), every("u"),
        (first?.child("sz")?.value("val")?.toIntOrNull() ?: 0) / 2,
        pr?.child("jc")?.value("val").orEmpty().let { if (it == "start") "left" else if (it == "end") "right" else it },
        pr?.child("pStyle")?.value("val").orEmpty(),
        first?.child("rFonts")?.value("ascii").orEmpty(),
        first?.child("color")?.value("val").orEmpty().takeIf { it.length == 6 }.orEmpty(),
        first?.child("highlight")?.value("val").orEmpty().takeIf { it != "none" }.orEmpty(),
        pr?.child("numPr")?.child("numId")?.value("val")?.let { lists[it] }.orEmpty(),
        (pr?.child("ind")?.let { it.value("left").ifEmpty { it.value("start") } }?.toIntOrNull() ?: 0) / 720,
        line?.let { it * 100 / 240 } ?: 0,
        pr?.child("pageBreakBefore")?.let { it.value("val") !in listOf("0", "false") } ?: false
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

/** Sets one attribute of an element and keeps its others. */
private fun attribute(node: Xml, name: String, value: String) {
    node.attributes = node.attributes.replace(Regex("\\s$name=([\"']).*?\\1"), "") + " $name=\"$value\""
}

private fun dress(p: Xml, w: String, old: DocLook, new: DocLook, numbers: Map<String, String> = emptyMap()) {
    val sameParagraph = old.align == new.align && old.style == new.style && old.list == new.list &&
        old.indent == new.indent && old.line == new.line && old.breakBefore == new.breakBefore
    if (!sameParagraph) {
        val pr = settings(p, "${w}pPr")
        if (old.style != new.style) set(pr, w, paragraphOrder, "pStyle", new.style.ifEmpty { null }?.let { " ${w}val=\"${escape(it)}\"" })
        if (old.align != new.align) set(pr, w, paragraphOrder, "jc", new.align.ifEmpty { null }?.let { " ${w}val=\"$it\"" })
        if (old.breakBefore != new.breakBefore) set(pr, w, paragraphOrder, "pageBreakBefore", if (new.breakBefore) "" else null)
        if (old.list != new.list) {
            set(pr, w, paragraphOrder, "numPr", numbers[new.list]?.let { "" })
            numbers[new.list]?.let { number ->
                val numPr = pr.child("numPr")!!
                numPr.closed = false
                numPr.children.add(Xml("${w}ilvl", " ${w}val=\"0\"").also { it.closed = true })
                numPr.children.add(Xml("${w}numId", " ${w}val=\"$number\"").also { it.closed = true })
            }
        }
        if (old.indent != new.indent) {
            val ind = pr.child("ind")
            if (ind == null) set(pr, w, paragraphOrder, "ind", " ${w}left=\"${new.indent * 720}\"")
            else {
                ind.attributes = ind.attributes.replace(Regex("\\s${w}start=([\"']).*?\\1"), "")
                attribute(ind, "${w}left", "${new.indent * 720}")
            }
        }
        if (old.line != new.line) {
            val spacing = pr.child("spacing") ?: run {
                set(pr, w, paragraphOrder, "spacing", "")
                pr.child("spacing")!!
            }
            attribute(spacing, "${w}line", "${(if (new.line == 0) 100 else new.line) * 240 / 100}")
            attribute(spacing, "${w}lineRule", "auto")
        }
        pr.closed = pr.children.isEmpty()
    }
    val sameRuns = old.bold == new.bold && old.italic == new.italic && old.underline == new.underline && old.size == new.size &&
        old.font == new.font && old.color == new.color && old.highlight == new.highlight
    if (sameRuns) return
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
        if (old.font != new.font) set(pr, w, runOrder, "rFonts", new.font.ifEmpty { null }?.let { escape(it) }?.let {
            " ${w}ascii=\"$it\" ${w}hAnsi=\"$it\" ${w}cs=\"$it\""
        })
        if (old.color != new.color) set(pr, w, runOrder, "color", new.color.ifEmpty { null }?.let { " ${w}val=\"$it\"" })
        if (old.highlight != new.highlight) set(pr, w, runOrder, "highlight", new.highlight.ifEmpty { null }?.let { " ${w}val=\"$it\"" })
        pr.closed = pr.children.isEmpty()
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

private fun paragraph(part: DocPara, w: String, lists: Map<String, String>, numbers: Map<String, String>): Xml {
    val p = part.source?.copy() ?: Xml("${w}p")
    val old = part.source?.let { lookOf(it, lists) } ?: DocLook()
    retype(p, w, part.text)
    dress(p, w, old, part.look, numbers)
    // comments that were not there before go around the whole paragraph
    val had = part.source?.let(::commentIds).orEmpty()
    part.comments.filter { it.id !in had }.forEach { comment ->
        p.closed = false
        val at = p.children.indexOfFirst { it.name == "pPr" } + 1
        p.children.add(at, Xml("${w}commentRangeStart", " ${w}id=\"${comment.id}\"").also { it.closed = true })
        p.children.add(Xml("${w}commentRangeEnd", " ${w}id=\"${comment.id}\"").also { it.closed = true })
        val run = Xml("${w}r")
        run.children.add(Xml("${w}commentReference", " ${w}id=\"${comment.id}\"").also { it.closed = true })
        p.children.add(run)
    }
    return p
}

private fun commentIds(node: Xml): List<Int> = node.children.flatMap {
    (if (it.name == "commentReference") listOfNotNull(it.value("id").toIntOrNull()) else emptyList()) + commentIds(it)
}

/** Takes the marks of deleted comments out of the document. */
private fun unmark(node: Xml, gone: Set<Int>) {
    node.children.removeAll {
        (it.name == "commentRangeStart" || it.name == "commentRangeEnd" || it.name == "commentReference") && it.value("id").toIntOrNull() in gone
    }
    node.children.forEach { unmark(it, gone) }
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
class WordFile private constructor(
    private val file: File, private val tree: Xml, private val w: String, val parts: List<DocPart>,
    /** The other files of the document that may need adding to, as they were when it was opened. */
    private val extras: Map<String, String>, private val lists: Map<String, String>
) {
    private val body get() = tree.elements().first().child("body")!!

    /** A number no comment of this file uses. */
    val nextComment: Int
        get() = (Regex("w:id=\"(\\d+)\"").findAll(extras[COMMENTS].orEmpty()).map { it.groupValues[1].toInt() }.maxOrNull() ?: -1) + 1

    /** Writes the document with these parts to target. Everything else is copied as it was. */
    fun save(parts: List<DocPart>, target: File) {
        val changed = mutableMapOf<String, String>()
        val numbers = numbering(parts, changed)
        val before = this.parts.filterIsInstance<DocPara>().flatMap { it.comments }.map { it.id }.toSet()
        val now = parts.filterIsInstance<DocPara>().flatMap { it.comments }
        val gone = before - now.map { it.id }.toSet()
        comments(now.filter { it.id !in before }, gone, changed)
        val kept = parts.map { part ->
            when (part) {
                is DocPara -> {
                    val source = part.source
                    val same = source != null && textOf(source) == part.text && lookOf(source, lists) == part.look &&
                        part.comments.all { it.id in commentIds(source) }
                    if (same) source!! else paragraph(part, w, lists, numbers)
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
        if (gone.isNotEmpty()) unmark(newBody, gone)
        changed["word/document.xml"] = whole.toString()
        val temp = File(target.path + ".tmp")
        ZipFile(file).use { zip ->
            ZipOutputStream(temp.outputStream()).use { out ->
                zip.entries().asSequence().filter { it.name !in changed }.forEach { entry ->
                    // an earlier save in this session may have added this, and it is not wanted any more
                    if ((entry.name == COMMENTS || entry.name == NUMBERING) && entry.name !in extras) return@forEach
                    out.putNextEntry(ZipEntry(entry.name))
                    // as opened, in case an earlier save changed it
                    val original = extras[entry.name]
                    if (original != null) out.write(original.toByteArray()) else zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
                changed.forEach { (name, xml) ->
                    out.putNextEntry(ZipEntry(name))
                    out.write(xml.toByteArray())
                    out.closeEntry()
                }
            }
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    /** Adds the part to the list of types and the document's links, if it is new. */
    private fun declare(name: String, type: String, relation: String, changed: MutableMap<String, String>) {
        if (name in extras) return
        val types = changed[TYPES] ?: extras.getValue(TYPES)
        changed[TYPES] = types.replace(
            "</Types>",
            "<Override PartName=\"/$name\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.$type+xml\"/></Types>"
        )
        var rels = changed[RELS] ?: extras[RELS]
            ?: "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"></Relationships>"
        rels = rels.replace(Regex("<Relationships([^>]*)/>"), "<Relationships$1></Relationships>")
        var n = 1
        while (rels.contains("\"rId$n\"")) n++
        changed[RELS] = rels.replace(
            "</Relationships>",
            "<Relationship Id=\"rId$n\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/$relation\" " +
                "Target=\"${name.removePrefix("word/")}\"/></Relationships>"
        )
    }

    private fun blank(root: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:$root xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"></w:$root>"

    /** Which list number to use for bullets and for counting, adding our own lists if needed. */
    private fun numbering(parts: List<DocPart>, changed: MutableMap<String, String>): Map<String, String> {
        val wanted = parts.filterIsInstance<DocPara>().map { it.look.list }.filter { it.isNotEmpty() }.toSet()
        val have = wanted.associateWith { kind -> lists.entries.firstOrNull { it.value == kind }?.key }
        val numbers = mutableMapOf<String, String>()
        have.forEach { (kind, number) -> if (number != null) numbers[kind] = number }
        val missing = have.filterValues { it == null }.keys
        if (missing.isEmpty()) return numbers
        var xml = (extras[NUMBERING] ?: blank("numbering")).replace(Regex("<w:numbering([^>]*)/>"), "<w:numbering$1></w:numbering>")
        fun highest(name: String) = Regex("w:$name=\"(\\d+)\"").findAll(xml).map { it.groupValues[1].toInt() }.maxOrNull() ?: 0
        missing.forEach { kind ->
            val shape = highest("abstractNumId") + 1
            val number = highest("numId") + 1
            val level = if (kind == "bullet") "<w:numFmt w:val=\"bullet\"/><w:lvlText w:val=\"\u2022\"/>"
            else "<w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/>"
            val abstract = "<w:abstractNum w:abstractNumId=\"$shape\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/>$level" +
                "<w:pPr><w:ind w:left=\"720\" w:hanging=\"360\"/></w:pPr></w:lvl></w:abstractNum>"
            // Word wants every abstractNum before the first num
            val first = Regex("<w:num[ >]").find(xml)?.range?.first ?: xml.lastIndexOf("</w:numbering>")
            xml = xml.substring(0, first) + abstract + xml.substring(first)
            xml = xml.replace("</w:numbering>", "<w:num w:numId=\"$number\"><w:abstractNumId w:val=\"$shape\"/></w:num></w:numbering>")
            numbers[kind] = "$number"
        }
        changed[NUMBERING] = xml
        declare(NUMBERING, "numbering", "numbering", changed)
        return numbers
    }

    private fun comments(added: List<DocComment>, gone: Set<Int>, changed: MutableMap<String, String>) {
        if (added.isEmpty() && gone.isEmpty()) return
        var xml = (extras[COMMENTS] ?: blank("comments")).replace(Regex("<w:comments([^>]*)/>"), "<w:comments$1></w:comments>")
        gone.forEach { id -> xml = xml.replace(Regex("<w:comment\\b[^>]*\\sw:id=\"$id\"[^>]*>.*?</w:comment>", RegexOption.DOT_MATCHES_ALL), "") }
        val made = added.joinToString("") { comment ->
            "<w:comment w:id=\"${comment.id}\" w:author=\"Me\" w:initials=\"Me\">" + comment.text.split("\n").joinToString("") {
                "<w:p><w:r><w:t xml:space=\"preserve\">${escape(it)}</w:t></w:r></w:p>"
            } + "</w:comment>"
        }
        changed[COMMENTS] = xml.replace("</w:comments>", "$made</w:comments>")
        declare(COMMENTS, "comments", "comments", changed)
    }

    companion object {
        private const val TYPES = "[Content_Types].xml"
        private const val RELS = "word/_rels/document.xml.rels"
        private const val COMMENTS = "word/comments.xml"
        private const val NUMBERING = "word/numbering.xml"

        private fun find(node: Xml, name: String): List<Xml> =
            node.children.flatMap { (if (it.name == name) listOf(it) else emptyList()) + find(it, name) }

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
            val extras = ZipFile(file).use { zip ->
                listOf(TYPES, RELS, COMMENTS, NUMBERING).mapNotNull { name ->
                    zip.getEntry(name)?.let { e ->
                        require(e.size < 8_000_000) { "This file is too large to edit" }
                        name to zip.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8)
                    }
                }.toMap()
            }
            val numbering = extras[NUMBERING]?.let { parseXml(it.removePrefix("\uFEFF")) }
            val shapes = numbering?.let { n ->
                find(n, "abstractNum").associate { a -> a.value("abstractNumId") to find(a, "numFmt").firstOrNull()?.value("val") }
            }.orEmpty()
            val lists = numbering?.let { n ->
                find(n, "num").associate {
                    it.value("numId") to if (shapes[it.child("abstractNumId")?.value("val")] == "bullet") "bullet" else "number"
                }
            }.orEmpty()
            val notes = extras[COMMENTS]?.let { x ->
                find(parseXml(x.removePrefix("\uFEFF")), "comment").associate {
                    (it.value("id").toIntOrNull() ?: -1) to find(it, "p").joinToString("\n") { p -> textOf(p) }
                }
            }.orEmpty()
            val parts = body.elements().mapNotNull {
                when (it.name) {
                    "p" -> DocPara(textOf(it), lookOf(it, lists), it, commentIds(it).mapNotNull { id -> notes[id]?.let { text -> DocComment(id, text) } })
                    "tbl" -> tableOf(it).takeIf { t -> t.rows.isNotEmpty() }
                    else -> null
                }
            }
            return WordFile(file, tree, w, parts, extras, lists)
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
