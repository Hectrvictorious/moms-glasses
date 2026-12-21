package com.macedonga.visor.phone

import com.macedonga.visor.core.media.Asset
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.Kept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoPicksTest {
    private val t0 = 1_766_000_000_000L
    private fun min(m: Int) = t0 + m * 60_000L

    // A photo: a thumbnail and the full still. A video: kind 3074, the clip and its poster.
    private fun photo(handle: String, at: Long) =
        Capture(handle, 3073, listOf(Asset("$handle-t", 2, 40_000), Asset("$handle-s", 2, 3_000_000)), at * 1_000_000)
    private fun video(handle: String, at: Long) =
        Capture(handle, 3074, listOf(Asset("$handle-v", 1, 20_000_000), Asset("$handle-p", 2, 40_000)), at * 1_000_000)
    private fun kept(handle: String, at: Long, type: CaptureType = CaptureType.PHOTO) = Kept(handle, "content://media/$handle", type, at)

    private fun handles(picks: List<PhotoPick>) = picks.map { it.handle }

    @Test
    fun theNewestFromPhoneAndGlassesOldestFirst() {
        val picks = newestPhotos(
            kept = listOf(kept("a", min(100))),
            onGlasses = listOf(photo("b", min(110)), photo("c", min(120)), photo("old", min(50))),
            dismissed = emptySet(), count = 3, since = min(0),
        )
        assertEquals(listOf("a", "b", "c"), handles(picks))
        assertEquals("content://media/a", picks[0].uri)
        assertNull(picks[1].uri)
        assertEquals("b", picks[1].capture?.handle)
    }

    @Test
    fun videosDeletedOnesAndOldOnesStayOut() {
        val picks = newestPhotos(
            kept = listOf(kept("v1", min(130), CaptureType.VIDEO), kept("gone", min(125))),
            onGlasses = listOf(video("v2", min(140)), photo("gone", min(125)), photo("p", min(120)), photo("before", min(-10))),
            dismissed = setOf("gone"), count = 5, since = min(0),
        )
        assertEquals(listOf("p"), handles(picks))
    }

    @Test
    fun aPhotoOnBothIsTheCopyOnThePhone() {
        val picks = newestPhotos(listOf(kept("a", min(10))), listOf(photo("a", min(10))), emptySet(), 2, min(0))
        assertEquals(listOf("a"), handles(picks))
        assertEquals("content://media/a", picks.single().uri)
    }

    @Test
    fun aLivePhotoIsAPhoto() {
        val live = Capture("l", 3072, listOf(Asset("l-t", 2, 40_000), Asset("l-s", 2, 3_000_000), Asset("l-v", 1, 2_000_000)), min(5) * 1_000_000)
        assertEquals(CaptureType.LIVE, live.type)
        assertEquals(listOf("l"), handles(newestPhotos(emptyList(), listOf(live), emptySet(), 1, min(0))))
    }

    @Test
    fun aVideoTakenAfterThePhotosIsNoted() {
        assertEquals(min(30), newerVideo(emptyList(), listOf(video("v", min(30))), since = min(0), after = min(20)))
        assertEquals(min(31), newerVideo(listOf(kept("v", min(31), CaptureType.VIDEO)), emptyList(), since = min(0), after = min(20)))
        assertNull(newerVideo(emptyList(), listOf(video("v", min(10))), since = min(0), after = min(20)))
    }
}
