package com.hectrvictorious.rehearse.glasses

import java.net.InetAddress
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where Claude's pictures come from, on made-up answers from the sites. */
class PicturesTest {
    private val asked = mutableListOf<String>()

    private fun pictures(vararg answers: Pair<String, String>) = Pictures(
        { url, _ ->
            synchronized(asked) { asked += url }
            answers.firstOrNull { url.startsWith(it.first) }?.let { Fetched(it.second.encodeToByteArray(), "text/html; charset=utf-8", url) }
        },
        CoroutineScope(Dispatchers.Default),
    )

    private val wikipedia = "https://en.wikipedia.org/" to """{"query":{"pages":[
        {"index":2,"title":"Puffin","thumbnail":{"source":"https://upload.wikimedia.org/b.jpg"}},
        {"index":3,"title":"No picture"},
        {"index":1,"title":"Atlantic puffin","thumbnail":{"source":"https://upload.wikimedia.org/a.jpg"}}]}}"""
    private val commons = "https://commons.wikimedia.org/" to """{"query":{"pages":[
        {"index":1,"title":"File:Puffin_on_a_rock.jpg","imageinfo":[{"thumburl":"https://upload.wikimedia.org/c.jpg"}]},
        {"index":2,"title":"File:Same.jpg","imageinfo":[{"thumburl":"https://upload.wikimedia.org/a.jpg"}]}]}}"""

    @Test
    fun wikipediasPicturesComeFirstInItsOrder() = runBlocking {
        val found = pictures(wikipedia, commons).find("Atlantic puffin", "")
        assertEquals(listOf("Atlantic puffin", "Puffin", "Puffin on a rock"), found.map { it.title })
        assertTrue(asked.any { "gsrsearch=Atlantic+puffin&" in it })
        assertFalse("enough without Openverse", asked.any { "openverse" in it })
    }

    @Test
    fun openverseFillsInWhenTheOthersHaveFew() = runBlocking {
        val more = "https://api.openverse.org/" to """{"results":[{"url":"http://example.org/d.jpg","title":"D"},{"title":"none"}]}"""
        assertEquals(listOf(Picture("https://example.org/d.jpg", "D", "Openverse")), pictures(more).find("something rare", ""))
        assertEquals(emptyList<Picture>(), pictures().find("nothing answers", ""))
    }

    @Test
    fun aPagesOwnPictureComesBeforeTheRest() = runBlocking {
        val page = "https://www.example.com/news/" to """<html><head><meta charset=utf-8>
            <META content='/img/ferry.jpg?w=1200&amp;h=630' property="og:image"/><meta property="og:title" content="Ferry &amp; crew">"""
        val found = pictures(page, wikipedia, commons).find("ferry", "https://www.example.com/news/1")
        assertEquals(Picture("https://www.example.com/img/ferry.jpg?w=1200&h=630", "Ferry & crew", "example.com"), found.first())
        assertEquals(4, found.size)
    }

    @Test
    fun onlySitesOutOnTheInternet() {
        fun open(ip: String) = WebPictures.public(InetAddress.getByName(ip))
        listOf("127.0.0.1", "10.0.0.5", "192.168.1.1", "172.16.4.4", "169.254.169.254", "100.64.0.1", "0.0.0.0", "::1", "fe80::1", "fd00::1").forEach { assertFalse(it, open(it)) }
        listOf("8.8.8.8", "100.128.0.1", "2607:f8b0:4006::1").forEach { assertTrue(it, open(it)) }
        assertFalse(WebPictures.onTheInternet(URI("http://8.8.8.8/")))
        assertFalse(WebPictures.onTheInternet(URI("https://192.168.1.1/")))
        assertFalse(WebPictures.onTheInternet(URI("https://8.8.8.8:8443/")))
        assertTrue(WebPictures.onTheInternet(URI("https://8.8.8.8/a.jpg")))
    }
}
