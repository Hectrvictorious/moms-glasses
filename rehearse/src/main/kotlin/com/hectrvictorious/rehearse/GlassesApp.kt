package com.hectrvictorious.rehearse

import android.app.Application

/** Josh's Glasses: Rehearse's sermon reader, and his glasses' side of The Landing and Claude. */
class GlassesApp : Application() {
    val glasses: Glasses by lazy { Glasses(this) }
}
