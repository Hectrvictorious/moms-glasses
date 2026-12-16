package com.hectrvictorious.rehearse

import android.app.Application

/** Josh's Glasses: Rehearse's sermon reader, his glasses' side of The Landing and Claude, and Mom's phone. */
class GlassesApp : Application() {
    val glasses: Glasses by lazy { Glasses(this) }
    val mom: Mom by lazy { Mom(this) }
}
