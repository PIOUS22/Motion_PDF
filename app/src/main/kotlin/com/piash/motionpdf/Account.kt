package com.piash.motionpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Profile photos are kept small (256 px) and stored as text with the profile. */
fun decodePhoto(photo: String): ImageBitmap? = if (photo.isEmpty()) null else runCatching {
    val bytes = Base64.decode(photo, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
}.getOrNull()

fun encodePhoto(context: Context, uri: Uri): String {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    val options = BitmapFactory.Options().apply { inSampleSize = (minOf(bounds.outWidth, bounds.outHeight) / 256).coerceAtLeast(1) }
    val full = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) }!!
    val side = minOf(full.width, full.height)
    val square = Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side)
    val small = Bitmap.createScaledBitmap(square, 256, 256, true)
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.JPEG, 80, out)
    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}

/** The profile as last seen, so the screens also work offline. */
fun cachedProfile(context: Context): JSONObject {
    val prefs = context.getSharedPreferences("prefs", 0)
    return runCatching { JSONObject(prefs.getString("profile", "{}")!!) }.getOrDefault(JSONObject())
}

fun cacheProfile(context: Context, profile: JSONObject) {
    val edit = context.getSharedPreferences("prefs", 0).edit().putString("profile", profile.toString())
    edit.putString("name", profile.optString("full_name").ifEmpty { "Student name" }).apply()
}

/** Counts feature use; sent only if the person allows analytics. */
fun track(context: Context, feature: String) {
    val prefs = context.getSharedPreferences("prefs", 0)
    if (!Cloud.configured || !prefs.getBoolean("analytics", false)) return
    val counts = JSONObject(prefs.getString("counts", "{}")!!)
    counts.put(feature, counts.optInt(feature) + 1)
    prefs.edit().putString("counts", counts.toString()).apply()
}

fun ping(context: Context) {
    val prefs = context.getSharedPreferences("prefs", 0)
    val counts = if (prefs.getBoolean("analytics", false)) JSONObject(prefs.getString("counts", "{}")!!) else JSONObject()
    Cloud.rpc("ping", JSONObject().put("counts", counts))
    prefs.edit().remove("counts").apply()
}

/** Signs out and removes this account's traces from memory; the library stays on the phone. */
fun signOut(context: Context) {
    runCatching {
        Cloud.setRevoked(Cloud.deviceId, true)
        Cloud.logout("local")
    }
    Cloud.forget()
    context.getSharedPreferences("prefs", 0).edit().remove("profile").remove("synced").apply()
}

/**
 * Checks done when the app opens and in the background: the session is still wanted,
 * new sign-ins and announcements are reported, and data is synced.
 */
fun cloudCheck(context: Context, db: Db, tablet: Boolean) {
    if (Cloud.session == null || !isOnline(context)) return
    val prefs = context.getSharedPreferences("prefs", 0)
    if (Cloud.isRevoked()) {
        Cloud.forget()
        return
    }
    val profile = Cloud.profile()
    if (profile.optBoolean("suspended")) {
        Cloud.forget()
        notify(context, 5, "Account suspended", "Contact support for help")
        return
    }
    cacheProfile(context, profile)
    Cloud.registerDevice(tablet)
    ping(context)

    val known = prefs.getStringSet("knownDevices", emptySet())!!
    val devices = Cloud.devices()
    val fresh = devices.filter { it.getString("device_id") != Cloud.deviceId && it.getString("device_id") !in known }
    if (known.isNotEmpty() && fresh.isNotEmpty())
        notify(context, 4, "New sign-in", "${fresh[0].optString("name")} signed in to your account", "n_security")
    prefs.edit().putStringSet("knownDevices", devices.map { it.getString("device_id") }.toSet()).apply()

    val news = Cloud.rows("/rest/v1/announcements?select=*&published=eq.true&order=id.desc&limit=1").objects().firstOrNull()
    if (news != null && news.getLong("id") > prefs.getLong("seenNews", 0)) {
        notify(context, 6, news.getString("title"), news.optString("message"), "n_news")
        prefs.edit().putLong("seenNews", news.getLong("id")).apply()
    }

    val crash = java.io.File(context.filesDir, "crash.txt")
    if (crash.exists()) {
        if (prefs.getBoolean("diagnostics", false)) Cloud.feedback("crash", "Crash report", crash.readText())
        crash.delete()
    }

    if (prefs.getBoolean("autoSync", true)) {
        if (runCatching { Sync.run(context, db) }.isFailure)
            notify(context, 7, "Cloud sync failed", "Open Cloud sync to try again", "n_sync")
    }
}
