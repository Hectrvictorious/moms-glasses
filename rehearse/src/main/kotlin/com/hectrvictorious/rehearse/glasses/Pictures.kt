package com.hectrvictorious.rehearse.glasses

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

// Pictures for Claude to put on the Display. With words to look for: Wikipedia's own picture of each article that fits,
// then Wikimedia Commons, then Openverse when those have few. With a web page's address, as Claude's web search gives
// it: the picture that page offers for sharing. None of them needs an account or a key.

/** A picture on the web, and what its source calls it. */
data class Picture(val url: String, val title: String, val source: String)

/** What came back for an address: [type] is its content type, [at] where it was in the end. */
class Fetched(val bytes: ByteArray, val type: String, val at: String)

/** Reads the web for pictures; null when it doesn't answer, answers with an error or sends more than [most] bytes. */
fun interface PictureNet {
    suspend fun get(url: String, most: Int): Fetched?
}

/** Where pictures are looked for. */
data class PictureEnds(val wikipedia: String, val commons: String, val openverse: String) {
    companion object {
        val LIVE = PictureEnds("https://en.wikipedia.org/w/api.php", "https://commons.wikimedia.org/w/api.php", "https://api.openverse.org/v1/images/")
    }
}

class Pictures(
    private val net: PictureNet,
    /** Where a slow source carries on when Claude can't wait for it. */
    private val scope: CoroutineScope,
    private val ends: () -> PictureEnds = { PictureEnds.LIVE },
) {
    /** Pictures of [search], best first, the one on the web page [page] before them. */
    suspend fun find(search: String, page: String): List<Picture> {
        val e = ends()
        val words = search.trim()
        val fromPage = scope.async { if (page.isBlank()) emptyList() else listOfNotNull(ofPage(page.trim())) }
        val wikipedia = scope.async { if (words.isEmpty()) emptyList() else wikipedia(e.wikipedia, words) }
        val commons = scope.async { if (words.isEmpty()) emptyList() else commons(e.commons, words) }
        // All three look at once and share the time; one that is late is left out.
        val end = System.nanoTime() + LOOK_MS * 1_000_000
        val found = listOf(fromPage, wikipedia, commons)
            .flatMap { withTimeoutOrNull(((end - System.nanoTime()) / 1_000_000).coerceAtLeast(50)) { it.await() }.orEmpty() }.distinctBy { it.url }
        if (found.size >= FEW || words.isEmpty()) return found.take(MOST)
        val more = scope.async { openverse(e.openverse, words) }
        return (found + withTimeoutOrNull(LOOK_MS) { more.await() }.orEmpty()).distinctBy { it.url }.take(MOST)
    }

    /** The picture's own bytes. */
    suspend fun bytes(picture: Picture): ByteArray? {
        val job = scope.async { net.get(picture.url, PICTURE_BYTES)?.bytes }
        return withTimeoutOrNull(LOOK_MS) { job.await() }
    }

    private suspend fun ofPage(page: String): Picture? {
        val got = net.get(page, PAGE_BYTES) ?: return null
        val site = runCatching { URI(got.at).host.removePrefix("www.") }.getOrNull() ?: return null
        if (got.type.startsWith("image/")) return Picture(got.at, "", site)
        val html = got.bytes.decodeToString()
        val tags = META.findAll(html).map { attributes(it.value) }.toList()
        fun meta(vararg names: String) = names.firstNotNullOfOrNull { n ->
            tags.firstOrNull { (it["property"] ?: it["name"])?.lowercase() == n }?.get("content")?.trim()?.ifEmpty { null }
        }
        val image = meta("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src") ?: return null
        val url = runCatching { URI(got.at).resolve(image.replace(" ", "%20")).toString() }.getOrNull() ?: return null
        return Picture(if (got.at.startsWith("https:")) url.replaceFirst(Regex("^http:"), "https:") else url, meta("og:title", "twitter:title").orEmpty(), site)
    }

    // 500 pixels: Wikimedia serves pictures only at its own steps, and the Display is 600 across.
    private suspend fun wikipedia(end: String, words: String): List<Picture> {
        val pages = json("$end?action=query&format=json&formatversion=2&generator=search&gsrlimit=3&gsrsearch=${q(words)}&prop=pageimages&piprop=thumbnail&pithumbsize=500&pilimit=3")
            .part("query").list("pages")
        return pages.sortedBy { it.number("index") }.mapNotNull { p ->
            p.part("thumbnail").text("source")?.let { Picture(it, p.text("title").orEmpty(), "Wikipedia") }
        }
    }

    private suspend fun commons(end: String, words: String): List<Picture> {
        val pages = json("$end?action=query&format=json&formatversion=2&generator=search&gsrnamespace=6&gsrlimit=5&gsrsearch=${q("$words filetype:bitmap")}&prop=imageinfo&iiprop=url&iiurlwidth=500")
            .part("query").list("pages")
        return pages.sortedBy { it.number("index") }.mapNotNull { p ->
            val url = p.list("imageinfo").firstOrNull()?.text("thumburl") ?: return@mapNotNull null
            Picture(url, p.text("title").orEmpty().removePrefix("File:").substringBeforeLast('.').replace('_', ' '), "Wikimedia Commons")
        }
    }

    private suspend fun openverse(end: String, words: String): List<Picture> =
        json("$end?q=${q(words)}&page_size=5").list("results").mapNotNull { r ->
            r.text("url")?.takeIf { it.startsWith("http") }?.let { Picture(it.replaceFirst(Regex("^http:"), "https:"), r.text("title").orEmpty(), "Openverse") }
        }

    private suspend fun json(url: String): JsonObject? =
        net.get(url, ANSWER_BYTES)?.let { runCatching { Json.parseToJsonElement(it.bytes.decodeToString()) as? JsonObject }.getOrNull() }

    private fun JsonObject?.part(name: String) = this?.get(name) as? JsonObject

    private fun JsonObject?.list(name: String) = (this?.get(name) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    private fun JsonObject?.text(name: String) = (this?.get(name) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.number(name: String) = (this[name] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE

    private fun q(words: String) = URLEncoder.encode(words, "UTF-8")

    private fun attributes(tag: String): Map<String, String> = ATTRIBUTE.findAll(tag).associate { m ->
        m.groupValues[1].lowercase() to plain(m.groupValues[2].ifEmpty { m.groupValues[3] })
    }

    private fun plain(text: String): String = text.replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&#38;", "&").replace("&amp;", "&")

    companion object {
        /** The most pictures he can swipe through. */
        const val MOST = 6

        private const val FEW = 2
        private const val LOOK_MS = 3_500L
        private const val ANSWER_BYTES = 1_000_000
        private const val PAGE_BYTES = 3_000_000
        private const val PICTURE_BYTES = 12_000_000
        private val META = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val ATTRIBUTE = Regex("([\\w:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    }
}

/**
 * [PictureNet] over the phone's own connection. The addresses come from the web by way of Claude, so it goes only to
 * https sites out on the internet, never to something on Josh's own network, and looks again at each redirect.
 */
class WebPictures(private val allowed: (URI) -> Boolean = ::onTheInternet) : PictureNet {
    override suspend fun get(url: String, most: Int): Fetched? = withContext(Dispatchers.IO) { runCatching { read(url, most) }.getOrNull() }

    private fun read(url: String, most: Int): Fetched? {
        var at = URI(url)
        repeat(HOPS) {
            if (!allowed(at)) return null
            val c = URL(at.toString()).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 3_000
                c.readTimeout = 5_000
                c.setRequestProperty("User-Agent", AGENT)
                val code = c.responseCode
                if (code in 300..399) {
                    at = at.resolve(c.getHeaderField("Location") ?: return null)
                    return@repeat
                }
                if (code != 200) return null
                val bytes = c.inputStream.use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val part = ByteArray(16_384)
                    while (true) {
                        val n = stream.read(part)
                        if (n < 0) break
                        if (out.size() + n > most) return null
                        out.write(part, 0, n)
                    }
                    out.toByteArray()
                }
                return Fetched(bytes, c.contentType.orEmpty().lowercase(), at.toString())
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    companion object {
        private const val HOPS = 5
        private const val AGENT = "GlassesPictures/1.0 (Android; a personal glasses app)"

        /** An https site whose every address is out on the internet. */
        fun onTheInternet(at: URI): Boolean {
            val host = at.host ?: return false
            if (at.scheme != "https" || at.port !in setOf(-1, 443) || at.userInfo != null) return false
            return InetAddress.getAllByName(host).all(::public)
        }

        internal fun public(a: InetAddress): Boolean {
            if (a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
            val b = a.address
            // Private IPv6 (fc00::/7) and the carriers' shared IPv4 (100.64.0.0/10) aren't "site local" to Java.
            return if (b.size == 16) b[0].toInt() and 0xFE != 0xFC else !(b[0].toInt() == 100 && b[1].toInt() and 0xC0 == 64)
        }
    }
}
