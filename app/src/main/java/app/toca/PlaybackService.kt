package app.toca

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.text.CueGroup
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executors

/**
 * Dono do player. Roda como serviço em primeiro plano (notificação de mídia),
 * então a música continua com a tela apagada e responde a fones/bluetooth.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var exo: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null
    private var cues: CueReader? = null
    private val subsIo = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())

    override fun onCreate() {
        super.onCreate()
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        val player = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()

        exo = player
        val reader = CueReader(this, player)
        cues = reader
        player.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                reader.onCue(cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n").trim())
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying && player.playbackState != Player.STATE_BUFFERING) reader.clear()
            }

            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) reader.clear()
            }

            override fun onPlayerError(error: PlaybackException) {
                // Arquivo que não toca: avisa e segue pro próximo em vez de travar a fila.
                Toast.makeText(applicationContext, R.string.skip_unsupported, Toast.LENGTH_SHORT).show()
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) clearSleep()
            }
        })

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, NowPlayingActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(Callback())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        cues?.release()
        cues = null
        subsIo.shutdown()
        session?.run {
            player.release()
            release()
        }
        session = null
        exo = null
        super.onDestroy()
    }

    // ---- Timer de dormir -------------------------------------------------------------

    private fun setSleep(minutes: Int) {
        val s = session ?: return
        clearSleep(publish = false)
        when {
            minutes > 0 -> {
                val deadline = SystemClock.elapsedRealtime() + minutes * 60_000L
                val r = Runnable {
                    s.player.pause()
                    clearSleep()
                }
                sleepRunnable = r
                handler.postDelayed(r, minutes * 60_000L)
                publishSleep(deadline)
            }
            minutes == SLEEP_END_OF_TRACK -> {
                exo?.pauseAtEndOfMediaItems = true
                publishSleep(DEADLINE_END_OF_TRACK)
            }
            else -> publishSleep(0L)
        }
    }

    private fun clearSleep(publish: Boolean = true) {
        sleepRunnable?.let { handler.removeCallbacks(it) }
        sleepRunnable = null
        exo?.pauseAtEndOfMediaItems = false
        if (publish) publishSleep(0L)
    }

    private fun publishSleep(deadline: Long) {
        session?.setSessionExtras(Bundle().apply { putLong(EXTRA_SLEEP_DEADLINE, deadline) })
    }

    private inner class Callback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(ACTION_SLEEP, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.accept(commands, MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
        }

        /** Anexa legendas .srt/.vtt/.ass com o mesmo nome do arquivo, se houver. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = subsIo.submit<List<MediaItem>> { Subtitles.attach(this@PlaybackService, mediaItems) }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == ACTION_SLEEP) {
                setSleep(args.getInt(EXTRA_MINUTES, 0))
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
    }

    companion object {
        const val ACTION_SLEEP = "app.toca.SLEEP"
        const val EXTRA_MINUTES = "minutes"
        const val EXTRA_SLEEP_DEADLINE = "sleepDeadline"
        const val SLEEP_END_OF_TRACK = -1
        const val DEADLINE_END_OF_TRACK = -1L
    }
}
