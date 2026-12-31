package com.piash.motionpdf

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/*
 * Copying, moving, deleting and zipping real files. These change the person's own files, so nothing
 * here overwrites: a name that is taken gets a number, and a source is only removed after its copy is complete.
 */

const val TRASH = ".MotionTrash"
private const val ORIGIN = ".origin"

/** Asked between steps; returns false when the person pressed Cancel. name is the file being worked on. */
typealias Step = (name: String) -> Boolean

private val always: Step = { true }

class Cancelled : IOException("Cancelled")

private fun check(step: Step, name: String) {
    if (!step(name)) throw Cancelled()
}

fun isLink(f: File): Boolean = java.nio.file.Files.isSymbolicLink(f.toPath())

/** Whether inner is folder itself or somewhere in it. */
fun isInside(inner: File, folder: File): Boolean {
    val a = inner.canonicalPath
    val b = folder.canonicalPath
    return a == b || a.startsWith(b.trimEnd('/') + "/")
}

/** name in folder, or "name (1)" and so on when it is taken. */
fun freeName(folder: File, name: String): File {
    var target = File(folder, name)
    val dot = name.lastIndexOf('.').takeIf { it > 0 && !File(folder, name).isDirectory } ?: name.length
    var n = 1
    while (target.exists() || isLink(target)) target = File(folder, "${name.substring(0, dot)} (${n++})${name.substring(dot)}")
    return target
}

/** A name a person may give a file, or null when it cannot be used. */
fun goodName(typed: String): String? = typed.trim().takeIf { name ->
    name.isNotEmpty() && name != "." && name != ".." && name.length <= 200 && name.none { it in "/\\:*?\"<>|" || it < ' ' }
}

private fun copyOne(from: File, to: File, step: Step) {
    check(step, from.name)
    if (from.isDirectory) {
        if (!to.mkdir()) throw IOException("Could not make the folder ${to.name}")
        val children = from.listFiles() ?: throw IOException("Could not read ${from.name}")
        children.filterNot(::isLink).forEach { copyOne(it, File(to, it.name), step) }
    } else {
        try {
            from.inputStream().use { input ->
                to.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        check(step, from.name)
                    }
                }
            }
        } catch (e: Exception) {
            to.delete() // never leave half a file
            throw e
        }
        to.setLastModified(from.lastModified())
    }
}

/** Copies a file or folder into folder and returns the copy. A copy that does not finish is removed. */
fun copyInto(source: File, folder: File, step: Step = always): File {
    if (source.isDirectory && isInside(folder, source)) throw IOException("A folder cannot be copied into itself")
    val target = freeName(folder, source.name)
    try {
        copyOne(source, target, step)
    } catch (e: Exception) {
        deleteTree(target)
        throw e
    }
    return target
}

fun moveInto(source: File, folder: File, step: Step = always): File {
    if (source.parentFile?.canonicalPath == folder.canonicalPath) return source
    if (source.isDirectory && isInside(folder, source)) throw IOException("A folder cannot be moved into itself")
    val target = freeName(folder, source.name)
    check(step, source.name)
    if (source.renameTo(target)) return target
    // another storage card: copy everything first, and only then remove the original
    val copy = copyInto(source, folder, step)
    if (!deleteTree(source)) throw IOException("Moved, but ${source.name} could not be removed from the old place")
    return copy
}

/** Removes a file or folder for good. A link is removed itself, never what it points to. */
fun deleteTree(f: File, step: Step = always): Boolean {
    check(step, f.name)
    if (f.isDirectory && !isLink(f)) f.listFiles()?.forEach { deleteTree(it, step) }
    return f.delete() || !(f.exists() || isLink(f))
}

/** A deleted item waiting in the trash. */
class Trashed(val slot: File, val item: File, val origin: String, val time: Long)

/** Moves source to the trash of its storage. root is the top of that storage. */
fun trash(source: File, root: File) {
    val bin = File(root, TRASH)
    if (isInside(source, bin) || isInside(root, source)) throw IOException("This cannot be moved to the trash")
    bin.mkdirs()
    File(bin, ".nomedia").createNewFile() // keeps deleted pictures out of the gallery
    var slot = File(bin, System.currentTimeMillis().toString())
    var n = 1
    while (!slot.mkdir()) {
        if (!slot.exists()) throw IOException("Could not use the trash")
        slot = File(bin, "${System.currentTimeMillis()}-${n++}")
    }
    File(slot, ORIGIN).writeText(source.absolutePath)
    if (!source.renameTo(File(slot, source.name))) {
        deleteTree(slot)
        throw IOException("${source.name} could not be moved to the trash")
    }
}

fun trashed(root: File): List<Trashed> = File(root, TRASH).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { slot ->
    val origin = runCatching { File(slot, ORIGIN).readText() }.getOrNull() ?: return@mapNotNull null
    val item = File(slot, File(origin).name).takeIf { it.exists() } ?: return@mapNotNull null
    Trashed(slot, item, origin, slot.name.substringBefore('-').toLongOrNull() ?: 0)
}.sortedByDescending { it.time }

/** Puts a trashed item back where it was, without overwriting anything. */
fun restore(t: Trashed): File {
    val folder = File(t.origin).parentFile ?: throw IOException("The old place is unknown")
    if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The old folder could not be made again")
    val target = freeName(folder, t.item.name)
    if (!t.item.renameTo(target)) throw IOException("${t.item.name} could not be restored")
    deleteTree(t.slot)
    return target
}

/** Total bytes and number of files. */
fun measure(f: File, step: Step = always): Pair<Long, Int> {
    check(step, f.name)
    if (isLink(f)) return 0L to 0
    if (!f.isDirectory) return f.length() to 1
    var size = 0L
    var count = 0
    f.listFiles()?.forEach {
        val (s, c) = measure(it, step)
        size += s
        count += c
    }
    return size to count
}

fun zip(sources: List<File>, target: File, step: Step = always) {
    try {
        ZipOutputStream(target.outputStream().buffered()).use { out ->
            fun add(f: File, path: String) {
                check(step, f.name)
                if (isLink(f) || f.canonicalPath == target.canonicalPath) return
                if (f.isDirectory) {
                    val children = f.listFiles() ?: throw IOException("Could not read ${f.name}")
                    if (children.isEmpty()) {
                        out.putNextEntry(ZipEntry("$path/"))
                        out.closeEntry()
                    } else children.forEach { add(it, "$path/${it.name}") }
                } else {
                    out.putNextEntry(ZipEntry(path).apply { time = f.lastModified() })
                    f.inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            sources.forEach { add(it, it.name) }
        }
    } catch (e: Exception) {
        target.delete()
        throw e
    }
}

/** Unpacks into a new folder beside the ZIP, named after it. */
fun unzip(source: File, step: Step = always): File {
    val folder = freeName(source.parentFile!!, source.name.substringBeforeLast('.').ifEmpty { "Extracted" })
    if (!folder.mkdir()) throw IOException("Could not make a folder here")
    try {
        ZipFile(source).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                check(step, entry.name.substringAfterLast('/'))
                val out = File(folder, entry.name)
                // a name such as ../../x would write outside the folder
                if (!isInside(out, folder)) throw IOException("This ZIP is not safe to open")
                if (entry.isDirectory) out.mkdirs()
                else {
                    out.parentFile!!.mkdirs()
                    zip.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } }
                }
            }
        }
    } catch (e: Exception) {
        deleteTree(folder)
        throw e
    }
    return folder
}

/** Files and folders under folder whose name holds query. */
fun search(folder: File, query: String, hidden: Boolean, limit: Int = 300, step: Step = always): List<File> {
    val found = mutableListOf<File>()
    val waiting = ArrayDeque<File>()
    waiting.add(folder)
    while (waiting.isNotEmpty() && found.size < limit) {
        val at = waiting.removeFirst()
        check(step, at.name)
        at.listFiles()?.forEach {
            if (!hidden && it.name.startsWith(".")) return@forEach
            if (it.name.contains(query, ignoreCase = true) && found.size < limit) found.add(it)
            if (it.isDirectory && !isLink(it)) waiting.add(it)
        }
    }
    return found
}
