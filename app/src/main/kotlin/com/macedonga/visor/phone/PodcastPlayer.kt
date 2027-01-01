package com.macedonga.visor.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.macedonga.visor.R
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The tag of this player's media session: the one session of our own that "pause" and "what's playing" may reach. */
internal const val PODCAST_SESSION = "podcast"

/**
 * Plays a podcast episode from its own address, with a media session, so the glasses' touchpad and the Display's music
 * screen work it as they do any player. Keeps the place in each episode. Everything here runs on the main thread;
 * [PodcastService] keeps it allowed to sound with the phone in a pocket.
 */
@Singleton
class PodcastPlayer @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val places = context.getSharedPreferences("podcast_places", Context.MODE_PRIVATE)

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    private var session: MediaSession? = null
    private var player: MediaPlayer? = null
    private var episode: Episode? = null
    private var art: Bitmap? = null
    private var ready = false
    private var started = CompletableDeferred<String?>()
    private var at = 0
    private var tries = 0
    private var paused = false
    private var resumeOnFocus = false
    private var hearsNoisy = false
    internal var service: PodcastService? = null

    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(::focusChanged, main).build()

    // The glasses went off: not out loud from the phone.
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!playing()) return
            keepPlace()
            tries = 0
            main.postDelayed(this, TICK_MS)
        }
    }

    // A pause this long ends the foreground service; the place and the session stay.
    private val rest = Runnable { if (!playing()) service?.finish() }

    /**
     * Plays [e] from where it was left. Null once it plays, or is still [loading] after a while, else
     * why it does not, as a clause. The place it starts from goes to [from], in ms.
     */
    internal suspend fun play(e: Episode, from: (Int) -> Unit = {}, loading: () -> Unit = {}): String? = withContext(Dispatchers.Main) {
        if (e.audio == episode?.audio && ready) {
            from(at)
            return@withContext if (playing() || resume()) null else NOT_ALLOWED
        }
        close()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return@withContext NOT_ALLOWED
        episode = e
        at = places.getInt(e.audio, 0)
        from(at)
        started = CompletableDeferred()
        session().isActive = true
        show(PlaybackState.STATE_BUFFERING)
        if (!hold()) {
            close()
            return@withContext NOT_ALLOWED
        }
        open()
        drawArt(e)
        // On a weak signal it goes on loading, and starts when it can; the answer can't wait for that.
        val waited = withTimeoutOrNull(START_MS) { started.await() ?: "" }
        if (waited == null) loading()
        waited?.ifEmpty { null }
    }

    private fun open() {
        val e = episode ?: return
        ready = false
        player?.release()
        player = MediaPlayer().apply {
            setAudioAttributes(attributes)
            setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            setOnPreparedListener {
                ready = true
                if (at > 0) seekTo(at)
                // Paused or taken over while it loaded.
                if (!resumeOnFocus && !paused) begin()
                describe()
                started.complete(null)
            }
            setOnCompletionListener {
                note("${e.title}: played to the end")
                places.edit().remove(e.audio).apply()
                at = 0
                close(keep = false)
            }
            setOnErrorListener { _, what, extra ->
                failed("$what/$extra")
                true
            }
        }
        runCatching {
            player?.setDataSource(e.audio)
            player?.prepareAsync()
        }.onFailure { failed(it.message.orEmpty()) }
    }

    // A dropped connection is tried again from the same place, a few times.
    private fun failed(why: String) {
        note("The episode's sound stopped: $why")
        ready = false
        if (episode == null) return
        if (tries++ < MAX_TRIES) {
            show(PlaybackState.STATE_BUFFERING)
            main.postDelayed(again, AGAIN_MS * tries)
            return
        }
        started.complete("the episode's sound could not be loaded")
        close()
    }

    private val again = Runnable { open() }

    private fun begin() {
        player?.start()
        show(PlaybackState.STATE_PLAYING)
        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK_MS)
        main.removeCallbacks(rest)
        if (!hearsNoisy) {
            ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
            hearsNoisy = true
        }
    }

    private fun resume(): Boolean {
        if (episode == null) return false
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED || !hold()) return false
        paused = false
        resumeOnFocus = false
        when {
            ready -> begin()
            // The connection was lost while it was paused.
            player == null -> open()
        }
        return true
    }

    private fun pause() {
        paused = true
        resumeOnFocus = false
        halt()
    }

    private fun halt() {
        if (playing()) {
            keepPlace()
            player?.pause()
        }
        main.removeCallbacks(tick)
        show(PlaybackState.STATE_PAUSED)
        main.removeCallbacks(rest)
        main.postDelayed(rest, REST_MS)
    }

    private fun seek(to: Int) {
        val p = player ?: return
        if (!ready) return
        at = to.coerceIn(0, (p.duration - 1_000).coerceAtLeast(0))
        p.seekTo(at)
        episode?.let { places.edit().putInt(it.audio, at).apply() }
        show(if (playing()) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED)
    }

    /** Done with the episode; its place stays unless it played to the end. */
    private fun close(keep: Boolean = true) {
        if (keep && playing()) keepPlace()
        listOf(tick, rest, again).forEach(main::removeCallbacks)
        player?.release()
        player = null
        ready = false
        paused = false
        resumeOnFocus = false
        tries = 0
        episode = null
        art = null
        started.complete("it was stopped")
        audio.abandonAudioFocusRequest(focus)
        if (hearsNoisy) context.unregisterReceiver(noisy)
        hearsNoisy = false
        session?.run {
            setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build())
            isActive = false
        }
        service?.finish()
    }

    private fun focusChanged(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocus) {
                resumeOnFocus = false
                if (ready) begin()
            }
            // A call, a direction, another voice: it goes on after.
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (!paused) {
                halt()
                resumeOnFocus = true
            }
            AudioManager.AUDIOFOCUS_LOSS -> pause()
        }
    }

    private fun playing() = ready && runCatching { player?.isPlaying == true }.getOrDefault(false)

    private fun keepPlace() {
        val e = episode ?: return
        at = player?.currentPosition ?: return
        // Only the last few episodes' places.
        val edit = places.edit()
        if (places.all.size > MAX_PLACES && !places.contains(e.audio)) edit.clear()
        edit.putInt(e.audio, at).apply()
    }

    private fun session() = session ?: MediaSession(context, PODCAST_SESSION).also { s ->
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { resume() }
            override fun onPause() = pause()
            override fun onStop() = close()
            override fun onSeekTo(pos: Long) = seek(pos.toInt())
            override fun onSkipToNext() = skip(AHEAD_MS)
            override fun onSkipToPrevious() = skip(-BACK_MS)
            override fun onFastForward() = skip(AHEAD_MS)
            override fun onRewind() = skip(-BACK_MS)
        }, main)
        context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { s.setSessionActivity(PendingIntent.getActivity(context, NOTICE_ID, it, PendingIntent.FLAG_IMMUTABLE)) }
        session = s
    }

    private fun skip(by: Int) = seek((if (ready) player?.currentPosition ?: at else at) + by)

    private fun show(state: Int) {
        val where = if (ready) player?.currentPosition ?: at else at
        session?.setPlaybackState(
            PlaybackState.Builder().setActions(ACTIONS).setState(state, where.toLong(), if (state == PlaybackState.STATE_PLAYING) 1f else 0f).build(),
        )
        describe()
        service?.show()
    }

    private fun describe() {
        val e = episode ?: return
        session?.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, e.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, e.show)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (ready) player?.duration?.toLong() ?: -1 else -1)
                .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build(),
        )
    }

    private fun drawArt(e: Episode) {
        if (!e.art.startsWith("http")) return
        scope.launch {
            val drawn = withContext(Dispatchers.IO) {
                runCatching {
                    val http = URL(e.art).openConnection().apply { connectTimeout = ART_MS; readTimeout = ART_MS }
                    http.getInputStream().use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
            }
            if (drawn != null && episode == e) {
                art = drawn
                describe()
            }
        }
    }

    /** The foreground service, which the glasses' companion app may start from the background. */
    private fun hold(): Boolean = service != null ||
        runCatching { context.startForegroundService(Intent(context, PodcastService::class.java)) }.onFailure { note("Podcast: ${it.message}") }.isSuccess

    /** What plays, for the notification; null when nothing is left to play. */
    internal fun notification(): Notification? {
        val e = episode ?: return null
        val token = session?.sessionToken ?: return null
        return notice().setContentTitle(e.title).setContentText(e.show).setOngoing(playing())
            .setContentIntent(session?.controller?.sessionActivity)
            .setStyle(Notification.MediaStyle().setMediaSession(token)).build()
    }

    /** One with nothing on it, for a service that starts after its episode was stopped. */
    internal fun notice(): Notification.Builder {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.podcast_channel), NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_visor)
    }

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    internal companion object {
        const val NOTICE_ID = 9013
        const val AHEAD_MS = 30_000
        const val BACK_MS = 15_000
        private const val CHANNEL = "podcast"
        private const val NOT_ALLOWED = "Android did not let it play just now: a call may be on, or the app needs to be opened on the phone once"
        private const val TICK_MS = 5_000L
        private const val START_MS = 6_000L
        private const val AGAIN_MS = 2_000L
        private const val MAX_TRIES = 4
        private const val MAX_PLACES = 50
        private const val ART_MS = 8_000
        private const val REST_MS = 10 * 60_000L
        private const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND
    }
}

/** Keeps the process in front while [PodcastPlayer] plays; Android silences a background app without one. Josh's Glasses only. */
@AndroidEntryPoint
class PodcastService : Service() {
    @Inject lateinit var player: PodcastPlayer

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val playing = player.notification()
        // Android wants this of every start, one whose episode is already over too.
        startForeground(PodcastPlayer.NOTICE_ID, playing ?: player.notice().build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (playing == null) finish() else player.service = this
        return START_NOT_STICKY
    }

    fun show() {
        player.notification()?.let { getSystemService(NotificationManager::class.java).notify(PodcastPlayer.NOTICE_ID, it) }
    }

    fun finish() {
        if (player.service === this) player.service = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (player.service === this) player.service = null
        super.onDestroy()
    }
}
