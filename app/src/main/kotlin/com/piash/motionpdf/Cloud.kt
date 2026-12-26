package com.piash.motionpdf

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class CloudError(val status: Int, message: String) : Exception(message)

data class Session(
    val access: String, val refresh: String, val expires: Long, val user: String, val email: String, val google: Boolean
)

/** The Supabase server, used over its web API. Every function blocks: call it off the main thread. */
object Cloud {
    val url = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val key = BuildConfig.SUPABASE_KEY
    val configured = url.isNotEmpty() && key.isNotEmpty()
    const val RETURN = "motionpdf://auth"

    private lateinit var prefs: SharedPreferences
    var session by mutableStateOf<Session?>(null)
        private set
    private var remember = true

    fun init(context: Context) {
        prefs = context.getSharedPreferences("secret", 0) // never backed up
        val refresh = prefs.getString("refresh", "")!!
        if (refresh.isNotEmpty()) session = Session(
            prefs.getString("access", "")!!, refresh, prefs.getLong("expires", 0), prefs.getString("user", "")!!,
            prefs.getString("email", "")!!, prefs.getBoolean("google", false)
        )
    }

    val deviceId: String
        get() = prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device", it).apply() }

    private fun store(s: Session?) {
        session = s
        val e = prefs.edit()
        if (s != null && remember) e.putString("access", s.access).putString("refresh", s.refresh).putLong("expires", s.expires)
            .putString("user", s.user).putString("email", s.email).putBoolean("google", s.google)
        else listOf("access", "refresh", "expires", "user", "email", "google").forEach { e.remove(it) }
        e.apply()
    }

    /** Turns a sign-in reply from the server into a Session without saving it. */
    fun parse(reply: JSONObject): Session {
        val user = reply.getJSONObject("user")
        return Session(
            reply.getString("access_token"), reply.getString("refresh_token"),
            System.currentTimeMillis() + reply.optLong("expires_in", 3600) * 1000, user.getString("id"),
            user.optString("email"), user.optJSONObject("app_metadata")?.optString("provider") == "google"
        )
    }

    fun use(s: Session, rememberMe: Boolean = true) {
        remember = rememberMe
        store(s)
    }

    fun forget() = store(null)

    fun send(
        method: String, path: String, body: ByteArray? = null, token: String? = null,
        headers: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        val c = URL(url + path).openConnection() as HttpURLConnection
        if (method == "PATCH") {
            c.requestMethod = "POST"
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        } else c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.setRequestProperty("apikey", key)
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            if ("Content-Type" !in headers) c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body) }
        }
        return c
    }

    private fun read(c: HttpURLConnection): String {
        try {
            val ok = c.responseCode in 200..299
            val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (!ok) {
                val json = runCatching { JSONObject(text) }.getOrNull()
                val message = listOf("msg", "message", "error_description", "error")
                    .firstNotNullOfOrNull { json?.optString(it)?.ifEmpty { null } }
                throw CloudError(c.responseCode, message ?: "Server error ${c.responseCode}")
            }
            return text
        } finally {
            c.disconnect()
        }
    }

    /** A request without a signed-in user: sign up, sign in, reset. */
    fun open(path: String, body: JSONObject, token: String? = null): JSONObject =
        JSONObject(read(send("POST", path, body.toString().toByteArray(), token)).ifEmpty { "{}" })

    /** The current access token, renewed if it has run out. */
    @Synchronized
    fun token(): String {
        val s = session ?: throw CloudError(401, "Please sign in")
        if (System.currentTimeMillis() < s.expires - 60_000) return s.access
        return try {
            val next = parse(open("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", s.refresh)))
            store(next)
            next.access
        } catch (e: CloudError) {
            if (e.status == 400 || e.status == 401 || e.status == 403) store(null) // signed out elsewhere
            throw e
        }
    }

    /** A request as the signed-in user. */
    fun call(method: String, path: String, body: Any? = null, headers: Map<String, String> = emptyMap()): String =
        read(send(method, path, body?.toString()?.toByteArray(), token(), headers))

    fun rows(path: String) = JSONArray(call("GET", path))
    fun rpc(name: String, args: JSONObject = JSONObject()): String = call("POST", "/rest/v1/rpc/$name", args)

    private val me get() = session?.user ?: throw CloudError(401, "Please sign in")

    fun profile(): JSONObject = rows("/rest/v1/profiles?id=eq.$me&select=*").getJSONObject(0)
    fun saveProfile(values: JSONObject) {
        call("PATCH", "/rest/v1/profiles?id=eq.$me", values)
    }

    // ---- auth ----

    fun signUp(name: String, email: String, password: String): JSONObject = open(
        "/auth/v1/signup?redirect_to=${Uri.encode(RETURN)}",
        JSONObject().put("email", email).put("password", password).put("data", JSONObject().put("full_name", name))
    )

    fun verifyEmail(email: String, code: String) =
        parse(open("/auth/v1/verify", JSONObject().put("type", "signup").put("email", email).put("token", code)))

    fun resend(email: String) {
        open("/auth/v1/resend", JSONObject().put("type", "signup").put("email", email))
    }

    fun recover(email: String) {
        open("/auth/v1/recover?redirect_to=${Uri.encode(RETURN)}", JSONObject().put("email", email))
    }

    fun passwordSignIn(email: String, password: String): JSONObject =
        open("/auth/v1/token?grant_type=password", JSONObject().put("email", email).put("password", password))

    val googleUrl get() = "$url/auth/v1/authorize?provider=google&redirect_to=${Uri.encode(RETURN)}"

    fun user(token: String): JSONObject = JSONObject(read(send("GET", "/auth/v1/user", token = token)))

    /** The id of the person's authenticator app, if two-step verification is on. */
    fun totpFactor(user: JSONObject): String? {
        val factors = user.optJSONArray("factors") ?: return null
        return (0 until factors.length()).map { factors.getJSONObject(it) }
            .firstOrNull { it.optString("status") == "verified" && it.optString("factor_type") == "totp" }?.getString("id")
    }

    /** Checks an authenticator code and returns the upgraded session. */
    fun checkCode(factor: String, code: String, token: String): Session {
        val challenge = open("/auth/v1/factors/$factor/challenge", JSONObject(), token).getString("id")
        return parse(open("/auth/v1/factors/$factor/verify", JSONObject().put("challenge_id", challenge).put("code", code), token))
    }

    /** Starts two-step setup. Returns the factor id and the secret to type into an authenticator app. */
    fun startTotp(): Triple<String, String, String> {
        // remove half-finished attempts, which would block a new one
        val old = user(token()).optJSONArray("factors") ?: JSONArray()
        (0 until old.length()).map { old.getJSONObject(it) }.filter { it.optString("status") != "verified" }
            .forEach { call("DELETE", "/auth/v1/factors/${it.getString("id")}") }
        val reply = JSONObject(call("POST", "/auth/v1/factors", JSONObject().put("factor_type", "totp").put("friendly_name", "Motion Pdf")))
        val totp = reply.getJSONObject("totp")
        return Triple(reply.getString("id"), totp.getString("secret"), totp.getString("uri"))
    }

    fun removeTotp(factor: String) {
        call("DELETE", "/auth/v1/factors/$factor")
    }

    fun changePassword(password: String) {
        call("PUT", "/auth/v1/user", JSONObject().put("password", password))
    }

    fun changeEmail(email: String) {
        call("PUT", "/auth/v1/user?redirect_to=${Uri.encode(RETURN)}", JSONObject().put("email", email))
    }

    /** scope is "local" for this phone or "others" for every other one. */
    fun logout(scope: String) {
        call("POST", "/auth/v1/logout?scope=$scope", JSONObject())
    }

    // ---- devices ----

    /** justSignedIn lets a phone that was signed out earlier back in. */
    fun registerDevice(tablet: Boolean, justSignedIn: Boolean = false) {
        val name = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        val device = JSONObject().put("device_id", deviceId).put("name", name).put("kind", if (tablet) "Tablet" else "Phone")
            .put("last_seen", java.time.Instant.now().toString())
        if (justSignedIn) device.put("revoked", false)
        call("POST", "/rest/v1/devices?on_conflict=user_id,device_id", device, mapOf("Prefer" to "resolution=merge-duplicates"))
    }

    fun devices(): List<JSONObject> = rows("/rest/v1/devices?select=*&revoked=eq.false&order=last_seen.desc").objects()

    fun setRevoked(device: String, revoked: Boolean) {
        call("PATCH", "/rest/v1/devices?device_id=eq.$device", JSONObject().put("revoked", revoked))
    }

    fun isRevoked(): Boolean =
        rows("/rest/v1/devices?select=revoked&device_id=eq.$deviceId").objects().any { it.optBoolean("revoked") }

    // ---- sync data and files ----

    fun loadData(kind: String): JSONObject =
        rows("/rest/v1/user_data?select=data&kind=eq.$kind").objects().firstOrNull()?.optJSONObject("data") ?: JSONObject()

    fun saveData(kind: String, data: JSONObject) {
        call(
            "POST", "/rest/v1/user_data?on_conflict=user_id,kind",
            JSONObject().put("kind", kind).put("data", data).put("updated_at", java.time.Instant.now().toString()),
            mapOf("Prefer" to "resolution=merge-duplicates")
        )
    }

    /** Uploaded PDFs as name to size. */
    fun files(): Map<String, Long> {
        val body = JSONObject().put("prefix", me).put("limit", 1000)
        return JSONArray(call("POST", "/storage/v1/object/list/pdfs", body)).objects()
            .associate { it.getString("name") to (it.optJSONObject("metadata")?.optLong("size") ?: 0L) }
    }

    fun upload(name: String, file: File) {
        val c = URL("$url/storage/v1/object/pdfs/$me/$name").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setFixedLengthStreamingMode(file.length())
        c.setRequestProperty("apikey", key)
        c.setRequestProperty("Authorization", "Bearer ${token()}")
        c.setRequestProperty("Content-Type", "application/pdf")
        c.setRequestProperty("x-upsert", "true")
        file.inputStream().use { input -> c.outputStream.use { input.copyTo(it) } }
        read(c)
    }

    fun download(name: String, target: File) {
        val c = send("GET", "/storage/v1/object/authenticated/pdfs/$me/$name", token = token())
        try {
            if (c.responseCode !in 200..299) throw CloudError(c.responseCode, "Download failed")
            val part = File(target.path + ".part")
            c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            part.renameTo(target)
        } finally {
            c.disconnect()
        }
    }

    fun deleteAccount() {
        val names = files().keys
        if (names.isNotEmpty()) call(
            "DELETE", "/storage/v1/object/pdfs", JSONObject().put("prefixes", JSONArray(names.map { "$me/$it" }))
        )
        rpc("delete_me")
        forget()
    }

    fun feedback(kind: String, title: String, message: String) {
        call("POST", "/rest/v1/feedback", JSONObject().put("kind", kind).put("title", title.take(120)).put("message", message.take(4000)))
    }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
