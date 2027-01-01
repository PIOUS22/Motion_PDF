package com.piash.motionpdf

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/*
 * Typing into Excel and PowerPoint files. As with Word, only the cells and text boxes a person changes
 * are rewritten, so styles, pictures and charts stay in the file.
 */

private fun xmlText(s: String) = buildString {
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

private fun plain(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
    .replace(Regex("&#(x?)([0-9a-fA-F]+);")) { String(Character.toChars(it.groupValues[2].toInt(if (it.groupValues[1] == "x") 16 else 10))) }
    .replace("&amp;", "&")

private fun Xml.all(n: String): List<Xml> = children.flatMap { (if (it.name == n) listOf(it) else emptyList()) + it.all(n) }
private fun Xml.textInside(): String = if (tag == null) plain(raw) else children.joinToString("") { it.textInside() }
private val Xml.prefix get() = tag?.let { if (':' in it) it.substringBefore(':') + ":" else "" }.orEmpty()

private fun node(tag: String, attributes: String = "", vararg inside: Xml) = Xml(tag, attributes).also {
    it.children.addAll(inside)
    it.closed = inside.isEmpty()
}

private fun words(s: String) = Xml(null, raw = xmlText(s))

private fun Xml.setAttribute(attribute: String, value: String?) {
    attributes = attributes.replace(Regex("\\s$attribute=([\"']).*?\\1"), "")
    if (value != null) attributes += " $attribute=\"$value\""
}

/** The parts of an Office file, read when first needed and written back only if changed. */
private class Parts(val file: File) {
    private val opened = mutableMapOf<String, Xml>()
    val changed = mutableSetOf<String>()
    val removed = mutableSetOf<String>()
    private val names: Set<String> = ZipFile(file).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }

    fun has(name: String) = name !in removed && (name in opened || name in names)

    fun get(name: String): Xml = opened.getOrPut(name) {
        ZipFile(file).use { zip ->
            val entry = requireNotNull(zip.getEntry(name)) { "This file is damaged" }
            require(entry.size < 20_000_000L) { "This file is too large to edit" }
            parseXml(zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) })
        }
    }

    fun put(name: String, xml: String) {
        opened[name] = parseXml(xml)
        changed.add(name)
        removed.remove(name)
    }

    fun root(name: String): Xml = get(name).elements().first()

    /** id to full path, for the relationships of a part such as ppt/presentation.xml. */
    fun links(part: String): Map<String, String> {
        val rels = relsOf(part)
        if (!has(rels)) return emptyMap()
        val base = part.substringBeforeLast('/', "")
        return root(rels).elements().associate { it.value("Id") to resolve(base, it.value("Target")) }
    }

    fun relsOf(part: String) = "${part.substringBeforeLast('/')}/_rels/${part.substringAfterLast('/')}.rels"

    private fun resolve(base: String, target: String): String {
        if (target.startsWith("/")) return target.drop(1)
        val path = base.split('/').filter { it.isNotEmpty() }.toMutableList()
        target.split('/').forEach { if (it == "..") path.removeLastOrNull() else if (it != ".") path.add(it) }
        return path.joinToString("/")
    }

    /** Takes a part out of the file, with its entry in the list of types. */
    fun remove(name: String) {
        removed.add(name)
        changed.remove(name)
        val types = root("[Content_Types].xml")
        if (types.children.removeAll { it.name == "Override" && it.value("PartName") == "/$name" }) changed.add("[Content_Types].xml")
    }

    fun addType(name: String, type: String) {
        root("[Content_Types].xml").children.add(node("Override", " PartName=\"/$name\" ContentType=\"$type\""))
        changed.add("[Content_Types].xml")
    }

    fun save(target: File) {
        val temp = File(target.path + ".saving")
        try {
            ZipFile(file).use { zip ->
                ZipOutputStream(temp.outputStream().buffered()).use { out ->
                    zip.entries().asSequence().filter { it.name !in removed && it.name !in changed }.forEach { e ->
                        out.putNextEntry(ZipEntry(e.name))
                        zip.getInputStream(e).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                    changed.forEach {
                        out.putNextEntry(ZipEntry(it))
                        out.write(get(it).toString().toByteArray())
                        out.closeEntry()
                    }
                }
            }
            check(temp.renameTo(target)) { "The file could not be saved" }
        } finally {
            temp.delete()
        }
    }
}

// ---- Excel ----

/** "C" is column 2, and back. */
fun columnName(column: Int): String = if (column < 26) "${'A' + column}" else columnName(column / 26 - 1) + ('A' + column % 26)

private fun columnOf(ref: String) = ref.takeWhile { it.isLetter() }.fold(0) { n, c -> n * 26 + (c.uppercaseChar() - 'A' + 1) } - 1

class Workbook private constructor(private val parts: Parts) {
    private val sheets: List<Pair<String, String>> // name and part
    private val shared: List<String>

    val names get() = sheets.map { it.first }

    init {
        val links = parts.links("xl/workbook.xml")
        sheets = parts.root("xl/workbook.xml").all("sheet").mapNotNull { s ->
            val part = links[s.value("id").takeIf { it.startsWith("rId") } ?: Regex("\\w+:id=\"([^\"]+)\"").find(s.attributes)?.groupValues?.get(1)]
            part?.takeIf { parts.has(it) }?.let { plain(s.value("name")) to it }
        }
        require(sheets.isNotEmpty()) { "No sheet was found in this file" }
        shared = if (parts.has("xl/sharedStrings.xml")) parts.root("xl/sharedStrings.xml").elements().filter { it.name == "si" }
            .map { si -> si.all("t").joinToString("") { it.textInside() } } else emptyList()
    }

    private fun data(sheet: Int): Xml = requireNotNull(parts.root(sheets[sheet].second).child("sheetData")) { "This sheet cannot be edited" }

    private fun rowsOf(data: Xml): List<Pair<Int, Xml>> {
        var last = 0
        return data.elements().filter { it.name == "row" }.map {
            last = it.value("r").toIntOrNull() ?: (last + 1)
            last - 1 to it
        }
    }

    private fun cellsOf(row: Xml): List<Pair<Int, Xml>> {
        var last = -1
        return row.elements().filter { it.name == "c" }.map {
            val r = it.value("r")
            last = if (r.isEmpty()) last + 1 else columnOf(r)
            last to it
        }
    }

    /** What is typed in the cell: a formula starts with =. */
    private fun textOf(c: Xml): String {
        val formula = c.child("f")?.textInside().orEmpty()
        if (formula.isNotEmpty()) return "=$formula"
        val raw = c.child("v")?.textInside().orEmpty()
        return when (c.value("t")) {
            "s" -> shared.getOrElse(raw.toIntOrNull() ?: -1) { "" }
            "inlineStr" -> c.all("t").joinToString("") { it.textInside() }
            "b" -> if (raw == "1") "TRUE" else "FALSE"
            else -> raw
        }
    }

    fun cells(sheet: Int): Map<Pair<Int, Int>, String> {
        val out = mutableMapOf<Pair<Int, Int>, String>()
        rowsOf(data(sheet)).forEach { (r, row) ->
            cellsOf(row).forEach { (c, cell) -> textOf(cell).takeIf { it.isNotEmpty() }?.let { out[r to c] = it } }
        }
        return out
    }

    /** False when the cell's formula belongs to several cells, which cannot be changed safely here. */
    fun canEdit(sheet: Int, row: Int, column: Int): Boolean {
        val found = rowsOf(data(sheet)).firstOrNull { it.first == row } ?: return true
        val f = cellsOf(found.second).firstOrNull { it.first == column }?.second?.child("f") ?: return true
        return f.value("t").let { it != "shared" && it != "array" && it != "dataTable" }
    }

    fun set(sheet: Int, row: Int, column: Int, text: String) {
        if (!canEdit(sheet, row, column)) return
        val data = data(sheet)
        val p = data.prefix
        var rows = rowsOf(data)
        var line = rows.firstOrNull { it.first == row }?.second
        val ref = "${columnName(column)}${row + 1}"
        val before = line?.let { l -> cellsOf(l).firstOrNull { it.first == column }?.second }
        if (before == null && text.isEmpty()) return
        if (before != null && textOf(before) == text) return
        data.closed = false
        if (line == null) {
            line = node("${p}row", " r=\"${row + 1}\"")
            val after = rows.firstOrNull { it.first > row }?.second
            data.children.add(if (after == null) data.children.size else data.children.indexOf(after), line)
        }
        var cell = before
        if (cell == null) {
            cell = node("${p}c", " r=\"$ref\"")
            val after = cellsOf(line).firstOrNull { it.first > column }?.second
            line.closed = false
            line.children.add(if (after == null) line.children.size else line.children.indexOf(after), cell)
            line.setAttribute("spans", null)
        }
        cell.children.clear()
        cell.setAttribute("t", null)
        when {
            text.isEmpty() -> {}
            text.length > 1 && text.startsWith("=") -> cell.children.add(node("${p}f", "", words(text.drop(1))))
            // 007 and long numbers such as phone numbers stay as text
            Regex("-?(0|[1-9]\\d{0,14})(\\.\\d+)?").matches(text) -> cell.children.add(node("${p}v", "", words(text)))
            else -> {
                cell.setAttribute("t", "inlineStr")
                cell.children.add(node("${p}is", "", node("${p}t", " xml:space=\"preserve\"", words(text))))
            }
        }
        cell.closed = cell.children.isEmpty()
        parts.changed.add(sheets[sheet].second)
        recalculate()
    }

    /** Asks Excel to work the formulas out again, and drops its old list of them. */
    private fun recalculate() {
        val book = parts.root("xl/workbook.xml")
        val p = book.prefix
        val calc = book.child("calcPr") ?: node("${p}calcPr").also { made ->
            val after = book.children.indexOfLast { it.name == "definedNames" || it.name == "sheets" }
            book.children.add(after + 1, made)
        }
        calc.setAttribute("fullCalcOnLoad", "1")
        parts.changed.add("xl/workbook.xml")
        if (parts.has("xl/calcChain.xml")) {
            parts.remove("xl/calcChain.xml")
            val rels = parts.relsOf("xl/workbook.xml")
            if (parts.root(rels).children.removeAll { it.value("Target").endsWith("calcChain.xml") }) parts.changed.add(rels)
        }
    }

    fun save(target: File) = parts.save(target)

    companion object {
        fun open(file: File) = Workbook(Parts(file))
    }
}

// ---- PowerPoint ----

/** One text box of a slide. */
class SlideText(val title: Boolean, val text: String)

private const val SHOW = "ppt/presentation.xml"
private const val SLIDE_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.slide+xml"
private const val LINK = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

class Deck private constructor(private val parts: Parts) {
    private fun list(): Xml = requireNotNull(parts.root(SHOW).child("sldIdLst")) { "No slides were found in this file" }
    private fun relation(id: Xml) = Regex("r:id=\"([^\"]+)\"").find(id.attributes)?.groupValues?.get(1).orEmpty()

    private fun paths(): List<String> {
        val links = parts.links(SHOW)
        return list().elements().mapNotNull { links[relation(it)] }
    }

    val size get() = paths().size

    private fun bodies(slide: Int): List<Pair<Boolean, Xml>> = parts.root(paths()[slide]).all("sp").mapNotNull { sp ->
        val body = sp.child("txBody") ?: return@mapNotNull null
        (sp.all("ph").firstOrNull()?.value("type")?.contains("itle") == true) to body
    }

    private fun lineOf(p: Xml) = p.elements().joinToString("") {
        when (it.name) {
            "r", "fld" -> it.child("t")?.textInside().orEmpty()
            "br" -> "\n"
            else -> ""
        }
    }

    private fun textOf(body: Xml) = body.elements().filter { it.name == "p" }.joinToString("\n") { lineOf(it) }

    fun texts(slide: Int): List<SlideText> = bodies(slide).map { SlideText(it.first, textOf(it.second)) }

    /** Rewrites one text box. Each new line takes the look of the line that was in that place. */
    fun setText(slide: Int, box: Int, text: String) {
        val body = bodies(slide)[box].second
        if (textOf(body) == text) return
        val old = body.elements().filter { it.name == "p" }
        val a = old.firstOrNull()?.prefix ?: "a:"
        val made = text.split("\n").mapIndexed { i, line ->
            val like = old.getOrNull(i) ?: old.lastOrNull()
            val p = node("${a}p")
            like?.child("pPr")?.let { p.children.add(it.copy()) }
            val look = like?.elements()?.firstOrNull { it.name == "r" }?.child("rPr") ?: like?.child("endParaRPr")
            if (line.isNotEmpty()) {
                val run = node("${a}r")
                look?.let { run.children.add(Xml("${a}rPr", it.attributes).also { c -> c.closed = it.closed; it.children.forEach { k -> c.children.add(k.copy()) } }) }
                run.children.add(node("${a}t", "", words(line)))
                run.closed = false
                p.children.add(run)
            } else look?.let { p.children.add(Xml("${a}endParaRPr", it.attributes).also { c -> c.closed = it.closed; it.children.forEach { k -> c.children.add(k.copy()) } }) }
            p.closed = p.children.isEmpty()
            p
        }
        val at = body.children.indexOfFirst { it.name == "p" }.let { if (it < 0) body.children.size else it }
        body.children.removeAll { it.name == "p" }
        body.children.addAll(at.coerceAtMost(body.children.size), made)
        parts.changed.add(paths()[slide])
    }

    /** A new slide with a title and a text box, after the given one. */
    fun add(after: Int) {
        val paths = paths()
        // the layout called Title and Content, or else the one the neighbouring slide uses
        val layouts = parts.links("ppt/slideMasters/slideMaster1.xml").values.filter { "slideLayout" in it && parts.has(it) }
        val layout = layouts.firstOrNull { parts.root(it).child("cSld")?.value("name") == "Title and Content" }
            ?: parts.links(paths[after]).values.first { "slideLayout" in it }
        var n = 1
        while (parts.has("ppt/slides/slide$n.xml")) n++
        val path = "ppt/slides/slide$n.xml"
        fun box(id: Int, name: String, holder: String) =
            "<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"$name\"/><p:cNvSpPr/><p:nvPr><p:ph $holder/></p:nvPr></p:nvSpPr>" +
                "<p:spPr/><p:txBody><a:bodyPr/><a:lstStyle/><a:p/></p:txBody></p:sp>"
        parts.put(
            path,
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<p:sld xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"$LINK\" " +
                "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\"><p:cSld><p:spTree>" +
                "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>" +
                box(2, "Title 1", "type=\"title\"") + box(3, "Content 2", "idx=\"1\"") +
                "</p:spTree></p:cSld></p:sld>"
        )
        parts.put(
            parts.relsOf(path),
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
                "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rId1\" Type=\"$LINK/slideLayout\" Target=\"/$layout\"/></Relationships>"
        )
        parts.addType(path, SLIDE_TYPE)
        val rels = parts.relsOf(SHOW)
        val used = parts.root(rels).elements().map { it.value("Id") }
        var r = 1
        while ("rId$r" in used) r++
        parts.root(rels).children.add(node("Relationship", " Id=\"rId$r\" Type=\"$LINK/slide\" Target=\"/$path\""))
        parts.changed.add(rels)
        val list = list()
        val id = maxOf(255L, list.elements().maxOfOrNull { it.value("id").toLongOrNull() ?: Regex("(?:^|\\s)id=\"(\\d+)\"").find(it.attributes)?.groupValues?.get(1)?.toLong() ?: 0 } ?: 0) + 1
        val entry = node("${list.prefix}sldId", " id=\"$id\" r:id=\"rId$r\"")
        val next = list.elements().getOrNull(after + 1)
        list.closed = false
        list.children.add(if (next == null) list.children.size else list.children.indexOf(next), entry)
        parts.changed.add(SHOW)
    }

    fun delete(slide: Int) {
        if (size <= 1) return
        val path = paths()[slide]
        val list = list()
        val entry = list.elements()[slide]
        val relation = relation(entry)
        val id = Regex("(?:^|\\s)id=\"(\\d+)\"").find(entry.attributes)?.groupValues?.get(1)
        list.children.remove(entry)
        // sections name slides by number as well
        fun forget(x: Xml) {
            x.children.removeAll { it.name == "sldId" && Regex("(?:^|\\s)id=\"$id\"").containsMatchIn(it.attributes) }
            x.children.forEach(::forget)
        }
        if (id != null) forget(parts.root(SHOW))
        parts.changed.add(SHOW)
        val rels = parts.relsOf(SHOW)
        parts.root(rels).children.removeAll { it.value("Id") == relation }
        parts.changed.add(rels)
        // another slide may jump to this one; then the part has to stay
        if (paths().none { path in parts.links(it).values }) {
            val notes = parts.links(path).values.filter { "notesSlide" in it }
            notes.forEach {
                parts.remove(it)
                parts.remove(parts.relsOf(it))
            }
            parts.remove(parts.relsOf(path))
            parts.remove(path)
        }
    }

    fun save(target: File) = parts.save(target)

    companion object {
        fun open(file: File) = Deck(Parts(file))
    }
}
