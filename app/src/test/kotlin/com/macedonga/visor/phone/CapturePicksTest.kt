package com.macedonga.visor.phone

import com.macedonga.visor.core.media.Asset
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.Kept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapturePicksTest {
    private val t0 = 1_766_000_000_000L
    private fun min(m: Int) = t0 + m * 60_000L

    // A photo: a thumbnail and the full still. A video: kind 3074, the clip and its poster.
    private fun photo(handle: String, at: Long) =
        Capture(handle, 3073, listOf(Asset("$handle-t", 2, 40_000), Asset("$handle-s", 2, 3_000_000)), at * 1_000_000)
    private fun video(handle: String, at: Long) =
        Capture(handle, 3074, listOf(Asset("$handle-v", 1, 20_000_000), Asset("$handle-p", 2, 40_000)), at * 1_000_000)
    private fun kept(handle: String, at: Long, type: CaptureType = CaptureType.PHOTO) = Kept(handle, "content://media/$handle", type, at)

    private fun handles(picks: List<CapturePick>) = picks.map { it.handle }

    @Test
    fun theNewestPhotosFromPhoneAndGlassesOldestFirst() {
        val picks = newestCaptures(
            kept = listOf(kept("a", min(100))),
            onGlasses = listOf(photo("b", min(110)), photo("c", min(120)), photo("old", min(50))),
            dismissed = emptySet(), photos = 3, videos = 0, since = min(0),
        )
        assertEquals(listOf("a", "b", "c"), handles(picks))
        assertEquals("content://media/a", picks[0].uri)
        assertNull(picks[1].uri)
        assertEquals("b", picks[1].capture?.handle)
    }

    @Test
    fun photosOnlyWhenNoVideoIsAskedFor() {
        val picks = newestCaptures(
            kept = listOf(kept("v1", min(130), CaptureType.VIDEO), kept("gone", min(125))),
            onGlasses = listOf(video("v2", min(140)), photo("gone", min(125)), photo("p", min(120)), photo("before", min(-10))),
            dismissed = setOf("gone"), photos = 5, videos = 0, since = min(0),
        )
        assertEquals(listOf("p"), handles(picks))
    }

    @Test
    fun theNewestVideoWithThePhotosInTimeOrder() {
        val picks = newestCaptures(
            kept = listOf(kept("v1", min(30), CaptureType.VIDEO)),
            onGlasses = listOf(video("v2", min(40)), photo("p1", min(35)), photo("p2", min(45))),
            dismissed = emptySet(), photos = 2, videos = 1, since = min(0),
        )
        assertEquals(listOf("p1", "v2", "p2"), handles(picks))
        assertEquals(listOf(false, true, false), picks.map { it.video })
    }

    @Test
    fun aCaptureOnBothIsTheCopyOnThePhone() {
        val picks = newestCaptures(listOf(kept("a", min(10))), listOf(photo("a", min(10))), emptySet(), 2, 0, min(0))
        assertEquals(listOf("a"), handles(picks))
        assertEquals("content://media/a", picks.single().uri)
    }

    @Test
    fun aLivePhotoIsAPhoto() {
        val live = Capture("l", 3072, listOf(Asset("l-t", 2, 40_000), Asset("l-s", 2, 3_000_000), Asset("l-v", 1, 2_000_000)), min(5) * 1_000_000)
        assertEquals(CaptureType.LIVE, live.type)
        assertEquals(listOf("l"), handles(newestCaptures(emptyList(), listOf(live), emptySet(), 1, 0, min(0))))
        assertEquals(emptyList<String>(), handles(newestCaptures(emptyList(), listOf(live), emptySet(), 0, 1, min(0))))
    }

    @Test
    fun aVideoTakenAfterThePhotosIsNoted() {
        assertEquals(min(30), newerVideo(emptyList(), listOf(video("v", min(30))), since = min(0), after = min(20)))
        assertEquals(min(31), newerVideo(listOf(kept("v", min(31), CaptureType.VIDEO)), emptyList(), since = min(0), after = min(20)))
        assertNull(newerVideo(emptyList(), listOf(video("v", min(10))), since = min(0), after = min(20)))
    }

    @Test
    fun whatIsSentInWords() {
        assertEquals("a photo", captureWords(1, 0))
        assertEquals("3 photos", captureWords(3, 0))
        assertEquals("a video", captureWords(0, 1))
        assertEquals("2 photos and a video", captureWords(2, 1))
    }
}
