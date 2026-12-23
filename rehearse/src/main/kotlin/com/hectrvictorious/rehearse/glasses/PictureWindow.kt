package com.hectrvictorious.rehearse.glasses

import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutStyle

/** A picture Claude found, filling the Display over a line that says what it is and where it's from. */
object PictureWindow {
    /** The room for the picture, in pixels. */
    const val WIDE = 600
    const val HIGH = 500

    /** [uri] is the picture itself, null when it couldn't be had. */
    fun layout(picture: Picture, uri: String?, number: Int, of: Int): Layout = Layout {
        padding = 0
        gap = 6
        if (uri != null) image(uri) { height = HIGH } else text("This one didn't load.")
        if (picture.title.isNotBlank()) text(picture.title) { maxLines = 1 }
        text(listOfNotNull(picture.source, "$number of $of · swipe for more".takeIf { of > 1 }).joinToString(" · ")) {
            style = LayoutStyle.META
            maxLines = 1
        }
    }
}
