package com.hectrvictorious.rehearse.glasses

/** Something on the phone's screen that can be tapped: its words and its edges, as fractions of the screen. */
data class Spot(val words: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val x: Float get() = (left + right) / 2
    val y: Float get() = (top + bottom) / 2
}

/** One look at the phone's screen: the picture, its size, and what can be tapped on it. */
class ScreenLook(val jpeg: ByteArray, val width: Int, val height: Int, val spots: List<Spot>, val app: String?) {
    /** The same screen as [other], as far as a look can tell: same app, same things to tap, same picture size. */
    fun same(other: ScreenLook?): Boolean =
        other != null && other.app == app && other.spots == spots && other.width == width && other.height == height &&
            kotlin.math.abs(other.jpeg.size - jpeg.size) <= jpeg.size / SAME_BYTES

    private companion object {
        // Pictures of one screen differ by a clock's minute or a blinking cursor: a few percent of their bytes.
        const val SAME_BYTES = 40
    }
}

/** Josh's phone's own screen, through his screen helper. */
interface PhoneScreen {
    /** Null when it can be used; otherwise what's missing, in words for Josh. */
    fun missing(): String?

    /** Keeps the helper answering while the window shows ([on]), or lets it stop. It stops by itself a minute after. */
    fun keep(on: Boolean)

    /** The screen now. Throws with the reason when there's no picture. */
    suspend fun look(): ScreenLook

    /** A tap at a point given as fractions of the screen. */
    suspend fun tap(x: Float, y: Float): Boolean

    /** One of the phone's own keys. */
    suspend fun press(key: Key): Boolean

    enum class Key(val words: String) {
        SCROLL_DOWN("Scroll down"),
        SCROLL_UP("Scroll up"),
        BACK("Back"),
        HOME("Home"),
    }
}

/** The phone's screen in a window of its own on the Display. */
interface PhoneScreenWindow {
    /** Puts the phone's screen on the Display; throws with the reason when it can't. */
    suspend fun show()

    suspend fun close()
}

/** What a swipe can land on: a spot on the screen, or one of the phone's keys after them. */
sealed interface Pick {
    val words: String

    data class Tap(val spot: Spot) : Pick {
        override val words: String get() = spot.words
    }

    data class Press(val key: PhoneScreen.Key) : Pick {
        override val words: String get() = key.words
    }
}

/** The window's arithmetic, apart from drawing: what can be picked, which part of the screen shows, and its words. */
object PhonePicks {
    /** The screen's spots in reading order, then the keys. */
    fun picks(look: ScreenLook): List<Pick> = look.spots.map { Pick.Tap(it) } + PhoneScreen.Key.entries.map { Pick.Press(it) }

    /**
     * How much of the screen's height shows at once, as a fraction: the whole width, cut to the window's shape. A
     * screen wider than the window shows whole.
     */
    fun slice(look: ScreenLook, boxW: Int, boxH: Int): Float =
        if (look.width <= 0 || look.height <= 0) 1f else minOf(1f, look.width.toFloat() * boxH / boxW / look.height)

    /**
     * Where the part shown starts, as a fraction of the screen's height: where it was, unless [pick] is a spot outside
     * it, which then sits in the middle. Always within the screen.
     */
    fun top(pick: Pick?, slice: Float, was: Float): Float {
        val most = (1f - slice).coerceAtLeast(0f)
        val spot = (pick as? Pick.Tap)?.spot ?: return was.coerceIn(0f, most)
        val inside = spot.top >= was && spot.bottom <= was + slice
        return (if (inside) was else spot.y - slice / 2).coerceIn(0f, most)
    }

    /** The line under the picture: the pick's words and where it is among them, or what's happening. */
    fun caption(picks: List<Pick>, mark: Int, busy: String?): String {
        if (busy != null) return busy
        val pick = picks.getOrNull(mark) ?: return "Nothing to pick"
        val words = pick.words.ifBlank { "Unlabeled button" }
        return if (pick is Pick.Tap) "$words · ${mark + 1} of ${picks.count { it is Pick.Tap }}" else "▸ $words"
    }

    /** The mark one step on ([by] 1) or back (-1), round from the last to the first. */
    fun step(mark: Int, by: Int, size: Int): Int = if (size == 0) 0 else Math.floorMod(mark + by, size)
}
