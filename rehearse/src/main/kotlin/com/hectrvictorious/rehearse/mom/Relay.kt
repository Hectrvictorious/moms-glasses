package com.hectrvictorious.rehearse.mom

import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** ntfy.sh as Josh's Glasses uses it: send to a topic, read one, and fetch a file. */
interface Relay {
    /** ntfy's HTTP status, or -1 when it couldn't be reached. */
    suspend fun send(topic: String, body: String): Int

    /** The messages on [topic] since [since] (a message id, or "12h"), oldest first; null when ntfy couldn't be reached. */
    suspend fun read(topic: String, since: String): List<NtfyEvent>?

    /** Messages on [topic] as they come, from [since] on, until collecting stops or the connection drops. */
    fun stream(topic: String, since: String): Flow<NtfyEvent>

    suspend fun fetch(url: String): ByteArray?
}

/**
 * [Relay] over plain HTTP. An app's request carries no web page's Origin, so ntfy.sh takes its sends; it refuses a web
 * page's since December 2026.
 */
class NtfyRelay(private val base: String = "https://ntfy.sh", private val agent: String = "JoshsGlasses") : Relay {
    override suspend fun send(topic: String, body: String): Int = withContext(Dispatchers.IO) {
        runCatching {
            val c = open("$base/$topic")
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write(body.encodeToByteArray()) }
            try {
                c.responseCode
            } finally {
                c.disconnect()
            }
        }.getOrDefault(-1)
    }

    override suspend fun read(topic: String, since: String): List<NtfyEvent>? = withContext(Dispatchers.IO) {
        runCatching {
            val c = open("$base/$topic/json?poll=1&since=${enc(since)}")
            try {
                if (c.responseCode != 200) return@runCatching null
                c.inputStream.bufferedReader().readLines().mapNotNull(::event)
            } finally {
                c.disconnect()
            }
        }.getOrNull()
    }

    override fun stream(topic: String, since: String): Flow<NtfyEvent> = callbackFlow {
        val c = open("$base/$topic/json?since=${enc(since)}")
        // ntfy sends a keepalive line every 45 seconds: a longer silence is a dead connection.
        c.readTimeout = 100_000
        val reading = launch(Dispatchers.IO) {
            try {
                if (c.responseCode != 200) throw IllegalStateException("ntfy answered ${c.responseCode}")
                val lines = c.inputStream.bufferedReader()
                while (true) {
                    val line = lines.readLine() ?: break
                    event(line)?.let { send(it) }
                }
                close()
            } catch (e: Exception) {
                close(e)
            }
        }
        awaitClose {
            reading.cancel()
            c.disconnect()
        }
    }

    override suspend fun fetch(url: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val c = open(url)
            try {
                if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
            } finally {
                c.disconnect()
            }
        }.getOrNull()
    }

    private fun open(url: String): HttpURLConnection = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
        connectTimeout = 12_000
        readTimeout = 20_000
        useCaches = false
        setRequestProperty("User-Agent", agent)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun event(line: String): NtfyEvent? = NtfyEvent.read(line)?.takeIf { it.event == "message" }
}
