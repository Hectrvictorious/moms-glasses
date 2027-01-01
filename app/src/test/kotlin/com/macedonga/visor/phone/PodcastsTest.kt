package com.macedonga.visor.phone

import java.io.IOException
import java.io.InputStream
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Made-up shows, in the shape Apple's directory and podcast feeds have. */
class PodcastsTest {
    private val found = """{"resultCount":3,"results":[
        {"collectionName":"Holy Post en Español","feedUrl":"https://es/feed"},
        {"collectionName":"No Feed"},
        {"collectionName":"The Holy Post","feedUrl":"https://hp/feed","artworkUrl600":"https://hp/art.jpg","trackCount":9}]}"""

    private fun item(title: String, date: String, extra: String = "", about: String = "") =
        "<item><title>$title</title><itunes:title>Not this</itunes:title><pubDate>$date</pubDate><description><![CDATA[<p>$about</p>]]></description>" +
            "$extra<enclosure url=\"https://hp/${title.take(3)}.mp3?a=1&amp;b=2\" length=\"1\" type=\"audio/mpeg\"/></item>"

    private fun feed(vararg items: String) = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><rss xmlns:itunes=\"http://www.itunes.com/dtds/podcast-1.0.dtd\"><channel>" +
        "<title>The Holy Post</title><image><title>Art</title></image>${items.joinToString("")}"

    private val newFirst = arrayOf(
        item("800: A trailer", "Thu, 24 Dec 2026 11:00:00 +0000", "<itunes:episodeType>trailer</itunes:episodeType>"),
        item("752: Regret &amp; Santa", "Wed, 23 Dec 2026 11:00:00 +0000", about = "Hannah Miller King"),
        item("751: Islamophobia", "Wed, 16 Dec 2026 11:00:00 GMT", about = "Walter Kim on regret"),
        item("750: Democracy", "Wed, 9 Dec 2026 11:00:00 EST"),
        item("749: Children", "Wed, 02 Dec 2026 11:00:00 +0000"),
        item("748: Tyrants", "Wed, 25 Nov 2026 11:00:00 +0000"),
    )

    private fun podcasts(feed: String, asked: MutableList<String> = mutableListOf()) = Podcasts { url, take: (InputStream) -> Unit ->
        asked += url
        take((if ("https://hp/feed" == url) feed else if (url.startsWith("https://itunes")) found else throw IOException()).byteInputStream())
    }

    private fun why(podcasts: Podcasts, show: String = "The Holy Post", about: String = ""): String = runBlocking {
        try {
            podcasts.find(show, about)
            fail("no reason given")
            ""
        } catch (e: NoPodcast) {
            e.message.orEmpty()
        }
    }

    /** The feed here breaks off after its sixth item: a long one is read no further than it must be. */
    @Test
    fun theNewestEpisode() = runBlocking {
        val asked = mutableListOf<String>()
        val e = podcasts(feed(*newFirst) + "<item><broken", asked).find("Holy Post podcast")
        assertEquals("The Holy Post", e.show)
        assertEquals("752: Regret & Santa", e.title)
        assertEquals("https://hp/752.mp3?a=1&b=2", e.audio)
        assertEquals(Instant.parse("2026-12-23T11:00:00Z"), e.published)
        assertEquals("https://hp/art.jpg", e.art)
        assertTrue(asked.first().endsWith("term=Holy+Post+podcast"))
    }

    @Test
    fun aFeedWithTheOldestFirst() = runBlocking {
        assertEquals("752: Regret & Santa", podcasts(feed(*newFirst.reversedArray()) + "</channel></rss>").find("holy post").title)
    }

    @Test
    fun aCertainEpisode() = runBlocking {
        val p = podcasts(feed(*newFirst) + "</channel></rss>")
        assertEquals("750: Democracy", p.find("The Holy Post", "episode 750").title)
        assertEquals("751: Islamophobia", p.find("The Holy Post", "Walter Kim").title)
        // In the title before in the description.
        assertEquals("752: Regret & Santa", p.find("The Holy Post", "regret").title)
        assertTrue(why(p, about = "beekeeping").contains("its newest is \"752: Regret & Santa\""))
    }

    @Test
    fun whatWentWrong() {
        assertEquals("the phone could not reach the podcast directory", why(Podcasts { _, _ -> throw IOException() }))
        assertEquals("the podcast directory has no show called \"Nope\"", why(Podcasts { _, take -> take("""{"results":[]}""".byteInputStream()) }, "Nope"))
        assertEquals("The Holy Post's feed could not be read", why(podcasts("<html>not a feed")))
        assertEquals("The Holy Post's feed has no episodes to play", why(podcasts(feed() + "</channel></rss>")))
    }

    @Test
    fun dates() {
        assertEquals(Instant.parse("2026-12-09T16:00:00Z"), Podcasts.date("Wed, 9 Dec 2026 11:00:00 EST"))
        assertEquals(Instant.parse("2026-12-09T11:00:00Z"), Podcasts.date("09 Dec 2026 11:00:00 +0000"))
        assertNull(Podcasts.date("yesterday"))
    }
}
