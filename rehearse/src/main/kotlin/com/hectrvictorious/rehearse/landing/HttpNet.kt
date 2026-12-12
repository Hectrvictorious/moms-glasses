package com.hectrvictorious.rehearse.landing

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [Net] over the phone's plain HTTP, with the phone app's time limits. */
class HttpNet(private val agent: String = "JoshsGlasses") : Net {
    override suspend fun get(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val c = open(url)
            // An edition must be the newest GitHub has, not one a cache kept.
            c.useCaches = false
            c.setRequestProperty("Cache-Control", "no-cache")
            try {
                if (c.responseCode == 200) c.inputStream.use { it.readBytes().decodeToString() } else null
            } finally {
                c.disconnect()
            }
        }.getOrNull()
    }

    override suspend fun post(url: String, body: String): Int = withContext(Dispatchers.IO) {
        runCatching {
            val c = open(url)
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

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 12_000
        readTimeout = 15_000
        setRequestProperty("User-Agent", agent)
    }
}
