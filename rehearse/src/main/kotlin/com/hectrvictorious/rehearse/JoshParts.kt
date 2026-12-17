package com.hectrvictorious.rehearse

import android.content.Context

/**
 * Josh's own parts of Josh's Glasses: The Landing and the sermons on his glasses, Rehearse, and Mom's phone. One of
 * each for the whole app, which is the glasses app itself (the josh flavor of :app).
 */
object JoshParts {
    @Volatile private var glasses: Glasses? = null
    @Volatile private var mom: Mom? = null

    fun glasses(context: Context): Glasses = glasses ?: synchronized(this) {
        glasses ?: Glasses(context.applicationContext).also { glasses = it }
    }

    fun mom(context: Context): Mom = mom ?: synchronized(this) {
        mom ?: Mom(context.applicationContext).also { mom = it }
    }
}
