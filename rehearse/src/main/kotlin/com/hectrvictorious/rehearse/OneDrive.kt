package com.hectrvictorious.rehearse

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

/**
 * His OneDrive's Sermons folder, read straight from Microsoft (Graph), with no copy on the phone in between.
 * He signs in once with a code on Microsoft's own page; the app keeps only the refresh token, sealed by the phone's
 * keystore. Read-only: Files.Read.
 */
class OneDrive(context: Context) {
    private val prefs = context.getSharedPreferences("onedrive", Context.MODE_PRIVATE)
    private val keeper = KeyKeeper(File(context.filesDir, "onedrive/token.sealed"), "onedrive")
    @Volatile private var access: Pair<String, Long>? = null

    /** The app's registration with Microsoft; blank until there is one, and then OneDrive isn't offered. */
    val offered: Boolean get() = CLIENT_ID.isNotBlank()

    val connected: Boolean get() = prefs.getBoolean(ON, false)

    /** The folder's path below his OneDrive, "Sermons". */
    val folder: String get() = prefs.getString(FOLDER, null) ?: "Sermons"

    /** What he types on Microsoft's page, and where. */
    class Code(val user: String, val page: String, internal val device: String, internal val every: Long, internal val until: Long)

    /** Step one of signing in: a code for him to type at [Code.page]. */
    fun start(): Code {
        val r = post(AUTH + "devicecode", "client_id" to CLIENT_ID, "scope" to SCOPE)
        val j = JSONObject(r.body)
        if (r.code != 200) error(j.optString("error_description").ifBlank { "Microsoft said no (${r.code})." }.lineSequence().first())
        val now = System.currentTimeMillis()
        return Code(j.getString("user_code"), j.getString("verification_uri"), j.getString("device_code"), j.optLong("interval", 5) * 1000, now + j.optLong("expires_in", 900) * 1000)
    }

    /** Step two: waits while he signs in; true once he has, false when the code ran out or he said no. */
    fun finish(code: Code, cancelled: () -> Boolean = { false }): Boolean {
        var every = code.every
        while (System.currentTimeMillis() < code.until && !cancelled()) {
            Thread.sleep(every)
            val r = post(AUTH + "token", "grant_type" to DEVICE_GRANT, "client_id" to CLIENT_ID, "device_code" to code.device)
            val j = JSONObject(r.body)
            if (r.code == 200) {
                keep(j)
                prefs.edit().putBoolean(ON, true).apply()
                return true
            }
            when (j.optString("error")) {
                "authorization_pending" -> Unit
                "slow_down" -> every += 5_000
                else -> return false
            }
        }
        return false
    }

    fun disconnect() {
        keeper.delete()
        access = null
        prefs.edit().clear().apply()
    }

    /** One file in the folder. */
    class Item(val id: String, val name: String, val modified: String, val size: Long, val download: String?)

    /** What's in the folder now (files only). */
    fun list(): List<Item> {
        val path = folder.split('/').joinToString("/") { enc(it).replace("+", "%20") }
        var url: String? = "$GRAPH/me/drive/root:/$path:/children?\$top=200"
        val out = mutableListOf<Item>()
        while (url != null) {
            val r = get(url, token())
            if (r.code == 404) error("There's no $folder folder in your OneDrive.")
            if (r.code != 200) error("OneDrive answered ${r.code}.")
            val j = JSONObject(r.body)
            val items = j.optJSONArray("value")
            for (i in 0 until (items?.length() ?: 0)) {
                val o = items!!.getJSONObject(i)
                if (!o.has("file")) continue
                out += Item(o.getString("id"), o.getString("name"), o.optString("lastModifiedDateTime"), o.optLong("size"), o.optString("@microsoft.graph.downloadUrl").ifBlank { null })
            }
            url = j.optString("@odata.nextLink").ifBlank { null }
        }
        return out
    }

    /** [item]'s bytes, or null when they couldn't be fetched or are more than [max]. */
    fun bytes(item: Item, max: Int): ByteArray? {
        if (item.size > max) return null
        // The listing's download link needs no sign-in; without one, Graph's content address does.
        val r = if (item.download != null) fetch(item.download, null) else fetch("$GRAPH/me/drive/items/${enc(item.id)}/content", token())
        return r?.takeIf { it.size <= max }
    }

    private fun token(): String {
        access?.let { (t, until) -> if (System.currentTimeMillis() < until) return t }
        val refresh = keeper.read() ?: run {
            prefs.edit().putBoolean(ON, false).apply()
            error("Sign in to OneDrive again.")
        }
        val r = post(AUTH + "token", "grant_type" to "refresh_token", "client_id" to CLIENT_ID, "refresh_token" to refresh, "scope" to SCOPE)
        val j = JSONObject(r.body)
        if (r.code != 200) {
            if (j.optString("error") == "invalid_grant") {
                keeper.delete()
                prefs.edit().putBoolean(ON, false).apply()
                error("Sign in to OneDrive again.")
            }
            error("Microsoft answered ${r.code}.")
        }
        return keep(j)
    }

    private fun keep(j: JSONObject): String {
        val t = j.getString("access_token")
        access = t to System.currentTimeMillis() + (j.optLong("expires_in", 3600) - 120) * 1000
        j.optString("refresh_token").takeIf { it.isNotBlank() }?.let(keeper::write)
        return t
    }

    private class Answer(val code: Int, val body: String)

    private fun post(url: String, vararg form: Pair<String, String>): Answer {
        val c = open(url)
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { o -> o.write(form.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray()) }
        return answer(c)
    }

    private fun get(url: String, token: String): Answer {
        val c = open(url)
        c.setRequestProperty("Authorization", "Bearer $token")
        return answer(c)
    }

    private fun fetch(url: String, token: String?): ByteArray? = runCatching {
        val c = open(url)
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        try {
            if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    private fun answer(c: HttpURLConnection): Answer = try {
        val code = c.responseCode
        Answer(code, (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty().ifBlank { "{}" })
    } finally {
        c.disconnect()
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 12_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", "JoshsGlasses")
    }

    private companion object {
        /** The Application (client) ID of the app registration Josh made, for personal Microsoft accounts. Not a secret. */
        const val CLIENT_ID = ""
        const val AUTH = "https://login.microsoftonline.com/consumers/oauth2/v2.0/"
        const val GRAPH = "https://graph.microsoft.com/v1.0"
        const val SCOPE = "Files.Read offline_access"
        const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
        const val ON = "on"
        const val FOLDER = "folder"

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    }
}
