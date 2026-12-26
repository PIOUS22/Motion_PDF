package com.piash.motionpdf

import org.json.JSONObject

/**
 * Records are keyed by a permanent id. Each has "t", the time it last changed, and "del" if it
 * was deleted. The newer one wins; on a tie the server's copy is kept. Records only one side
 * knows about are always kept, so a phone that lacks a PDF never erases its highlights.
 */
fun merge(local: JSONObject, server: JSONObject): JSONObject {
    val result = JSONObject()
    server.keys().forEach { result.put(it, server.getJSONObject(it)) }
    local.keys().forEach { id ->
        val mine = local.getJSONObject(id)
        val theirs = server.optJSONObject(id)
        val newer = theirs == null || mine.optLong("t") > theirs.optLong("t") ||
            // study minutes only grow
            mine.optLong("seconds") > theirs.optLong("seconds")
        if (newer) result.put(id, mine)
    }
    return result
}
