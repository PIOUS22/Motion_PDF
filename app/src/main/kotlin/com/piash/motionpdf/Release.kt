package com.piash.motionpdf

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(val code: Int, val name: String, val url: String, val size: Long)

private fun connect(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 15000
    readTimeout = 30000
    setRequestProperty("User-Agent", "MotionPdf")
}

/** Returns the latest GitHub release if it is newer than the installed build, else null. Throws if unreachable. */
fun newerRelease(repo: String, installed: Int): Release? {
    if (repo.isEmpty()) return null
    val c = connect("https://api.github.com/repos/$repo/releases/latest")
    try {
        if (c.responseCode == 404) return null // no release yet
        check(c.responseCode == 200) { "GitHub replied ${c.responseCode}" }
        val json = JSONObject(c.inputStream.bufferedReader().readText())
        val tag = json.getString("tag_name")
        val code = tag.substringAfterLast('.').toIntOrNull() ?: return null
        if (code <= installed) return null
        val assets = json.getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.getString("name").endsWith(".apk"))
                return Release(code, tag.removePrefix("v"), a.getString("browser_download_url"), a.getLong("size"))
        }
        return null
    } finally {
        c.disconnect()
    }
}

fun download(release: Release, target: File, progress: (Float) -> Unit) {
    val c = connect(release.url)
    val part = File(target.path + ".part")
    try {
        check(c.responseCode == 200) { "Download failed (${c.responseCode})" }
        c.inputStream.use { input ->
            part.outputStream().use { out ->
                val buffer = ByteArray(65536)
                var done = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    progress(done.toFloat() / release.size)
                }
            }
        }
        check(part.length() == release.size) { "Download was incomplete" }
        check(part.renameTo(target)) { "Could not save the update" }
    } finally {
        part.delete()
        c.disconnect()
    }
}
