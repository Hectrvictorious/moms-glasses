package com.macedonga.visor.phone

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.SAXParserFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Why there is no episode to play, in words for the model. */
internal class NoPodcast(message: String) : Exception(message)

/** An episode as its show's feed gives it; [audio] is the address of the sound itself. */
internal data class Episode(val show: String, val title: String, val published: Instant?, val audio: String, val art: String = "")

/**
 * Finds a podcast's episode: the show in Apple's public podcast directory (free, no key), the episode in the show's own
 * feed, which has a new one first. No music app is asked. [read] opens an address and hands over what it sends.
 */
internal class Podcasts(private val read: (String, (InputStream) -> Unit) -> Unit = ::fetch) {
    /** For the test phone: another directory. */
    @Volatile var directory = DIRECTORY

    /** [show]'s newest episode, or the newest one about [about]. Throws [NoPodcast]. */
    suspend fun find(show: String, about: String = ""): Episode = withContext(Dispatchers.IO) {
        val found = search(show)
        val wanted = words(about)
        val items = items(found, if (wanted.isEmpty()) ENOUGH else ENOUGH_TO_SEARCH)
        val item = if (wanted.isEmpty()) items.first() else items
            .map { it to score(wanted, it) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            ?: throw NoPodcast("no episode of ${found.collectionName} about \"$about\" turned up; its newest is \"${items.first().title}\"")
        Episode(found.collectionName, item.title.trim(), item.published, item.audio, found.artworkUrl600.orEmpty())
    }

    private fun search(show: String): Show {
        var text = ""
        reading("the podcast directory") {
            read("$directory?media=podcast&country=US&limit=10&term=${URLEncoder.encode(show, "UTF-8")}") { text = it.readBytes().decodeToString() }
        }
        val shows = runCatching { json.decodeFromString(Found.serializer(), text).results }
            .getOrElse { throw NoPodcast("the podcast directory's answer could not be read") }
            .filter { !it.feedUrl.isNullOrBlank() }
        val want = words(show)
        // The directory's own order decides between shows that fit as well.
        return shows.firstOrNull { words(it.collectionName) == want }
            ?: shows.firstOrNull { s -> words(s.collectionName).containsAll(want) }
            ?: shows.firstOrNull()
            ?: throw NoPodcast("the podcast directory has no show called \"$show\"")
    }

    /** The feed's episodes, newest first. */
    private fun items(show: Show, enough: Int): List<Item> {
        val feed = Feed(enough)
        reading("${show.collectionName}'s feed") {
            read(show.feedUrl!!) {
                try {
                    SAXParserFactory.newInstance().newSAXParser().parse(it, feed)
                } catch (_: Enough) {
                } catch (e: SAXException) {
                    // A feed broken further down still has its newest episodes.
                    if (feed.items.isEmpty()) throw NoPodcast("${show.collectionName}'s feed could not be read")
                }
            }
        }
        // Undated ones keep the feed's order, after the dated.
        return feed.items.sortedByDescending { it.published ?: Instant.MIN }
            .ifEmpty { throw NoPodcast("${show.collectionName}'s feed has no episodes to play") }
    }

    private fun reading(what: String, work: () -> Unit) = try {
        work()
    } catch (e: IOException) {
        throw NoPodcast("the phone could not reach $what")
    }

    /** All of [wanted] in the title or the description, the title counting more; else nothing. */
    private fun score(wanted: List<String>, item: Item): Int {
        val title = words(item.title)
        val about = words(item.about)
        return if (wanted.all { it in title || it in about }) 1 + wanted.count { it in title } else 0
    }

    private class Item(val title: String, val about: String, val published: Instant?, val audio: String)

    private class Enough : SAXException()

    /** Reads the feed's items, and stops once it has [enough] of a feed that goes from new to old: some hold years. */
    private class Feed(private val enough: Int) : DefaultHandler() {
        val items = mutableListOf<Item>()
        private val fields = HashMap<String, String>()
        private val text = StringBuilder()
        private var inItem = false
        private var audio = ""

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            text.setLength(0)
            when (name(localName, qName)) {
                "item" -> {
                    inItem = true
                    audio = ""
                    fields.clear()
                }
                "enclosure" -> if (inItem && !attributes.getValue("type").orEmpty().startsWith("video")) audio = attributes.getValue("url").orEmpty().trim()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inItem && text.length < MAX_TEXT) text.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = name(localName, qName)
            if (name != "item") {
                if (inItem) fields[name] = text.toString()
                return
            }
            inItem = false
            if (audio.isEmpty() || fields["itunes:episodeType"]?.trim() == "trailer") return
            items += Item(fields["title"].orEmpty(), fields["description"].orEmpty(), date(fields["pubDate"].orEmpty()), audio)
            if (items.size >= enough && newestFirst()) throw Enough()
        }

        private fun newestFirst() = items.zipWithNext().all { (a, b) -> a.published != null && b.published != null && a.published >= b.published } &&
            items.first().published!! > items.last().published!!

        private fun name(local: String?, qualified: String?) = qualified?.ifEmpty { null } ?: local.orEmpty()
    }

    @Serializable
    private data class Found(val results: List<Show> = emptyList())

    @Serializable
    private data class Show(val collectionName: String = "", val feedUrl: String? = null, val artworkUrl600: String? = null)

    companion object {
        const val DIRECTORY = "https://itunes.apple.com/search"
        private const val ENOUGH = 5
        private const val ENOUGH_TO_SEARCH = 200
        private const val MAX_TEXT = 4_000
        private const val TIMEOUT_MS = 6_000
        private const val MAX_HOPS = 6
        private val json = Json { ignoreUnknownKeys = true }
        private val SMALL_WORDS = setOf("the", "a", "an", "podcast", "and", "with", "about", "of", "on", "episode")
        private val ZONES = mapOf("EST" to "-0500", "EDT" to "-0400", "CST" to "-0600", "CDT" to "-0500", "MST" to "-0700", "MDT" to "-0600", "PST" to "-0800", "PDT" to "-0700", "UTC" to "GMT", "Z" to "GMT")

        internal fun words(text: String): List<String> = text.lowercase().replace("'", "").replace("’", "")
            .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in SMALL_WORDS }

        /** A feed's date, such as "Wed, 23 Dec 2026 11:00:00 +0000"; the weekday is left out, since some feeds get it wrong. */
        internal fun date(text: String): Instant? = runCatching {
            val plain = text.substringAfter(',').trim()
            val zone = plain.substringAfterLast(' ')
            ZonedDateTime.parse(plain.removeSuffix(zone) + (ZONES[zone] ?: zone), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        }.getOrNull()

        private fun fetch(url: String, take: (InputStream) -> Unit) {
            var at = URL(url)
            // HttpURLConnection doesn't follow a feed that moved from http to https.
            repeat(MAX_HOPS) {
                val http = at.openConnection() as HttpURLConnection
                try {
                    http.connectTimeout = TIMEOUT_MS
                    http.readTimeout = TIMEOUT_MS
                    http.instanceFollowRedirects = false
                    http.setRequestProperty("User-Agent", "PodcastPlayer/1.0 (Android)")
                    val code = http.responseCode
                    if (code in 300..399) {
                        at = URL(at, http.getHeaderField("Location") ?: throw IOException("moved nowhere"))
                        return@repeat
                    }
                    if (code != 200) throw IOException("answered $code")
                    return http.inputStream.use(take)
                } finally {
                    http.disconnect()
                }
            }
            throw IOException("moved too often")
        }
    }
}
