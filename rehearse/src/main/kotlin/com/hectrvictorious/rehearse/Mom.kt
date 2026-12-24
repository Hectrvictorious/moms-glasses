package com.hectrvictorious.rehearse

import android.content.Context
import android.util.Log
import com.hectrvictorious.rehearse.mom.Act
import com.hectrvictorious.rehearse.mom.MomCode
import com.hectrvictorious.rehearse.mom.MomLink
import com.hectrvictorious.rehearse.mom.NtfyRelay
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Mom's phone, as the Mom tab reaches it: her phone's code, sealed on this phone, and the link it opens to Super Twila
 * through ntfy.sh. The code comes from Josh's page, which her phone's hello gave it.
 */
class Mom(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val keys = KeyKeeper(File(app.filesDir, "mom/code.sealed"), "moms-phone")
    private var linkJob: Job? = null

    private val _link = MutableStateFlow<MomLink?>(null)

    /** The link to her phone, or null until her code is pasted. */
    val link: StateFlow<MomLink?> = _link.asStateFlow()

    init {
        keys.read()?.let(MomCode::parse)?.let(::open)
    }

    /** Pairs with her phone from words that hold her code, as Josh's page copies them. False when they hold none. */
    @Synchronized
    fun pair(text: String): Boolean {
        val code = MomCode.parse(text) ?: return false
        if (_link.value?.code?.text == code.text) return true
        keys.write(code.text)
        val link = open(code)
        // Her phone hears from this app at once, and answers with a fresh report.
        scope.launch { link.ask(Act.CHECK) }
        Log.i(TAG, "paired with her phone")
        return true
    }

    @Synchronized
    fun unpair() {
        close()
        MomWatch.stop(app)
        keys.delete()
        Log.i(TAG, "unpaired")
    }

    /** Does [what] on the link, outliving the screen that asked for it. */
    fun act(what: suspend MomLink.() -> Unit) {
        val link = _link.value ?: return
        scope.launch { link.what() }
    }

    /** Josh left the app: a look at her screen ends, and her topic is let go. */
    fun away() {
        val link = _link.value ?: return
        scope.launch {
            link.stopLook()
            link.quieten()
        }
    }

    private var wanted = 0
    private var keeping: Job? = null

    /** Reads her topic every 15 seconds while the Mom tab is on view, as the page did. Call what it returns when done. */
    fun want(): () -> Unit {
        synchronized(this) {
            if (wanted++ == 0) keeping = scope.launch { keepFresh() }
        }
        var released = false
        return {
            synchronized(this) {
                if (!released) {
                    released = true
                    if (--wanted == 0) {
                        keeping?.cancel()
                        keeping = null
                    }
                }
            }
        }
    }

    private suspend fun keepFresh() {
        while (true) {
            _link.value?.let {
                it.refresh()
                it.stillLooking()
            }
            delay(POLL_MS)
        }
    }

    private fun open(code: MomCode): MomLink {
        close()
        MomWatch.start(app)
        val job = SupervisorJob()
        linkJob = job
        return MomLink(code, NtfyRelay(NTFY, "JoshsGlasses"), CoroutineScope(Dispatchers.IO + job)).also { _link.value = it }
    }

    private fun close() {
        _link.value?.quieten()
        linkJob?.cancel()
        linkJob = null
        _link.value = null
    }

    private companion object {
        const val TAG = "Mom"
        const val NTFY = "https://ntfy.sh"
        const val POLL_MS = 15_000L
    }
}
