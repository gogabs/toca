package app.toca

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.ui.PlayerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class NowPlayingActivity : AppCompatActivity() {

    private var c: MediaController? = null
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var trackTitle: TextView
    private lateinit var trackArtist: TextView
    private lateinit var trackAlbum: TextView
    private lateinit var seek: SeekBar
    private lateinit var timePos: TextView
    private lateinit var timeDur: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var btnShuffle: Button
    private lateinit var btnRepeat: Button
    private lateinit var btnSpeed: Button
    private lateinit var btnSleep: Button
    private lateinit var art: ImageView
    private lateinit var video: PlayerView
    private lateinit var subtitle: TextView
    private lateinit var btnSubs: Button

    private var dragging = false
    private var lastArtKey: Any? = null
    private var lastDescPos = -100_000L
    private var lastDescPlaying: Boolean? = null
    private var lastSeekMax = -1

    private val speeds = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 2f)
    private val speedFmt = DecimalFormat("0.##", DecimalFormatSymbols(Locale("pt", "BR")))

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = render()
        override fun onCues(cueGroup: CueGroup) = showCues(cueGroup)
    }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        ViewCompat.setAccessibilityHeading(toolbar, true)

        trackTitle = findViewById(R.id.trackTitle)
        trackArtist = findViewById(R.id.trackArtist)
        trackAlbum = findViewById(R.id.trackAlbum)
        seek = findViewById(R.id.seek)
        timePos = findViewById(R.id.timePos)
        timeDur = findViewById(R.id.timeDur)
        btnPlay = findViewById(R.id.btnPlay)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnRepeat = findViewById(R.id.btnRepeat)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnSleep = findViewById(R.id.btnSleep)
        art = findViewById(R.id.art)
        video = findViewById(R.id.video)
        subtitle = findViewById(R.id.subtitle)
        btnSubs = findViewById(R.id.btnSubs)
        video.subtitleView?.visibility = View.GONE   // a legenda é desenhada no nosso próprio texto
        btnSubs.setOnClickListener { showSubsDialog() }

        btnPlay.setOnClickListener { c?.togglePlay() }
        findViewById<View>(R.id.btnNext).setOnClickListener { c?.seekToNext() }
        findViewById<View>(R.id.btnPrev).setOnClickListener { c?.seekToPrevious() }
        findViewById<View>(R.id.btnBack10).setOnClickListener { c?.seekBack(); updateSeekDescription(true) }
        findViewById<View>(R.id.btnFwd10).setOnClickListener { c?.seekForward(); updateSeekDescription(true) }
        video.setOnClickListener { c?.togglePlay() }

        btnShuffle.setOnClickListener { c?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
        btnRepeat.setOnClickListener {
            c?.let {
                it.repeatMode = when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
        }
        btnSpeed.setOnClickListener {
            c?.let {
                val cur = it.playbackParameters.speed
                val idx = speeds.indexOfFirst { s -> abs(s - cur) < 0.01f }
                it.setPlaybackSpeed(speeds[(idx + 1) % speeds.size])
            }
        }
        btnSleep.setOnClickListener { showSleepDialog() }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                timePos.text = Fmt.time(progress.toLong())
                if (!dragging) {
                    // Mudança por TalkBack/teclado: não há "toque", então aplica na hora.
                    c?.seekTo(progress.toLong())
                    updateSeekDescription(true)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                dragging = false
                c?.seekTo(sb.progress.toLong())
                updateSeekDescription(true)
            }
        })
    }

    override fun onStart() {
        super.onStart()
        PlayerClient.get(this) { ctrl ->
            if (isDestroyed) return@get
            c?.removeListener(listener)
            c = ctrl
            ctrl.addListener(listener)
            showCues(ctrl.currentCues)
            // Garante que o vídeo volte a decodificar se foi desligado ao sair da tela.
            ctrl.trackSelectionParameters = ctrl.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
            render()
        }
        handler.post(ticker)
        // Primeira vez no player sem a permissão: explica uma vez por que ela é útil.
        if (!Subtitles.canReadAll() && !subsPrefs().getBoolean("asked", false)) {
            subsPrefs().edit().putBoolean("asked", true).apply()
            askAllFiles()
        }
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        c?.let {
            it.removeListener(listener)
            video.player = null
            // Em segundo plano só o áudio importa: não gasta bateria decodificando vídeo.
            it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    // ---- Tela ------------------------------------------------------------------------

    private fun render() {
        val ctrl = c ?: return
        val item = ctrl.currentMediaItem
        if (item == null) {
            trackTitle.text = getString(R.string.nothing_playing)
            trackArtist.visibility = View.GONE
            trackAlbum.visibility = View.GONE
            return
        }
        val md = ctrl.mediaMetadata
        val im = item.mediaMetadata
        val titleText = (md.title ?: im.title)?.toString().orEmpty()
        val artistText = (md.artist ?: im.artist)?.toString().orEmpty()
        val albumText = (md.albumTitle ?: im.albumTitle)?.toString().orEmpty()
        setIfChanged(trackTitle, titleText)
        setIfChanged(trackArtist, artistText)
        setIfChanged(trackAlbum, albumText)
        trackArtist.visibility = if (artistText.isBlank()) View.GONE else View.VISIBLE
        trackAlbum.visibility = if (albumText.isBlank()) View.GONE else View.VISIBLE

        val isVideo = im.extras?.getBoolean(Track.EXTRA_VIDEO) == true
        if (isVideo) {
            if (video.player !== ctrl) video.player = ctrl
            video.visibility = View.VISIBLE
            art.visibility = View.GONE
        } else {
            if (video.player != null) video.player = null
            video.visibility = View.GONE
            art.visibility = View.VISIBLE
            val data = md.artworkData ?: im.artworkData
            val uri = md.artworkUri ?: im.artworkUri
            val key: Any? = data ?: uri
            if (key !== lastArtKey && !(key is Uri && key == lastArtKey)) {
                lastArtKey = key
                loadArt(key, data, uri)
            }
        }
        if (isVideo && ctrl.showsPause()) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val pause = ctrl.showsPause()
        btnPlay.setImageResource(if (pause) R.drawable.ic_pause else R.drawable.ic_play)
        btnPlay.contentDescription = getString(if (pause) R.string.cd_pause else R.string.cd_play)

        btnShuffle.setText(if (ctrl.shuffleModeEnabled) R.string.shuffle_on else R.string.shuffle_off)
        btnRepeat.setText(
            when (ctrl.repeatMode) {
                Player.REPEAT_MODE_ALL -> R.string.repeat_all
                Player.REPEAT_MODE_ONE -> R.string.repeat_one
                else -> R.string.repeat_off
            },
        )
        val sp = speedFmt.format(ctrl.playbackParameters.speed)
        btnSpeed.text = getString(R.string.speed_fmt, sp)
        btnSpeed.contentDescription = getString(R.string.speed_cd, sp)
        updateSleepLabel()
        updateSubsLabel()
        tick()
        updateSeekDescription(false)
    }

    private fun tick() {
        val ctrl = c ?: return
        val dur = ctrl.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val pos = ctrl.currentPosition.coerceAtLeast(0)
        val max = maxOf(dur, pos, 1L).toInt()
        if (max != lastSeekMax) { seek.max = max; lastSeekMax = max }
        if (!dragging) {
            seek.progress = pos.toInt().coerceIn(0, seek.max)
            timePos.text = Fmt.time(pos)
        }
        timeDur.text = if (dur > 0) Fmt.time(dur) else ""
        updateSleepLabel()
        updateSeekDescription(false)
    }

    /** Texto lido pelo TalkBack no controle de posição. Atualiza pouco pra não ficar tagarelando. */
    private fun updateSeekDescription(force: Boolean) {
        val ctrl = c ?: return
        val pos = if (dragging) seek.progress.toLong() else ctrl.currentPosition.coerceAtLeast(0)
        val playing = ctrl.showsPause()
        if (!force && lastDescPlaying == playing && abs(pos - lastDescPos) < 10_000) return
        lastDescPos = pos
        lastDescPlaying = playing
        val dur = ctrl.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val text = if (dur > 0) getString(R.string.time_of_fmt, Fmt.spoken(this, pos), Fmt.spoken(this, dur))
        else Fmt.spoken(this, pos)
        ViewCompat.setStateDescription(seek, text)
    }

    private fun setIfChanged(tv: TextView, s: String) {
        if (tv.text.toString() != s) tv.text = s
    }

    // ---- Capa ------------------------------------------------------------------------

    private fun loadArt(key: Any?, data: ByteArray?, uri: Uri?) {
        if (data == null && uri == null) { setArt(null); return }
        try {
            io.execute {
                val bmp = try {
                    val bytes = data ?: contentResolver.openInputStream(uri!!)?.use { it.readBytes() }
                    bytes?.let { decodeSampled(it, 1024) }
                } catch (_: Throwable) {
                    null
                }
                runOnUiThread { if (!isDestroyed && lastArtKey === key) setArt(bmp) }
            }
        } catch (_: Exception) {
        }
    }

    private fun decodeSampled(bytes: ByteArray, target: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= target && o.outHeight / (sample * 2) >= target) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun setArt(bmp: Bitmap?) {
        if (bmp != null) {
            art.setPadding(0, 0, 0, 0)
            ImageViewCompat.setImageTintList(art, null)
            art.setImageBitmap(bmp)
        } else {
            val p = dp(72)
            art.setPadding(p, p, p, p)
            art.setImageResource(R.drawable.ic_music)
            ImageViewCompat.setImageTintList(
                art,
                ColorStateList.valueOf(
                    MaterialColors.getColor(art, com.google.android.material.R.attr.colorOnSurfaceVariant),
                ),
            )
        }
    }

    // ---- Legendas ----------------------------------------------------------------------

    private fun subsPrefs() = getSharedPreferences(CueReader.PREFS, 0)

    private fun showCues(group: CueGroup) {
        val text = group.cues.mapNotNull { it.text }.joinToString("\n").trim()
        val show = subsPrefs().getBoolean(CueReader.KEY_SHOW, true)
        subtitle.text = text
        subtitle.visibility = if (show && text.isNotEmpty()) View.VISIBLE else View.GONE
        // Sem a leitura em voz alta ligada, deixa o TalkBack anunciar as falas.
        val speak = subsPrefs().getBoolean(CueReader.KEY_SPEAK, false)
        subtitle.accessibilityLiveRegion = if (show && !speak) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
    }

    private fun hasSubs(): Boolean = c?.currentTracks?.groups?.any { it.type == C.TRACK_TYPE_TEXT } == true

    private fun updateSubsLabel() {
        val show = subsPrefs().getBoolean(CueReader.KEY_SHOW, true)
        val speak = subsPrefs().getBoolean(CueReader.KEY_SPEAK, false)
        val text = getString(
            when {
                !hasSubs() -> R.string.subs_none
                show && speak -> R.string.subs_both
                show -> R.string.subs_show
                speak -> R.string.subs_speak
                else -> R.string.subs_off
            },
        )
        if (btnSubs.text.toString() != text) btnSubs.text = text
    }

    private fun showSubsDialog() {
        val p = subsPrefs()
        val checked = booleanArrayOf(p.getBoolean(CueReader.KEY_SHOW, true), p.getBoolean(CueReader.KEY_SPEAK, false))
        val b = AlertDialog.Builder(this)
            .setTitle(R.string.subs_title)
            .setMultiChoiceItems(arrayOf(getString(R.string.subs_opt_show), getString(R.string.subs_opt_speak)), checked) { _, which, on ->
                p.edit().putBoolean(if (which == 0) CueReader.KEY_SHOW else CueReader.KEY_SPEAK, on).apply()
                c?.let { showCues(it.currentCues) }
                updateSubsLabel()
            }
            .setPositiveButton(R.string.subs_ok, null)
        if (!Subtitles.canReadAll()) b.setNeutralButton(R.string.subs_permission) { _, _ -> askAllFiles() }
        b.show()
    }

    private fun askAllFiles() {
        AlertDialog.Builder(this)
            .setTitle(R.string.subs_permission_title)
            .setMessage(R.string.subs_permission_msg)
            .setPositiveButton(R.string.subs_permission_go) { _, _ ->
                val tries = listOf(
                    Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
                    Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                )
                for (i in tries) {
                    try { startActivity(i); return@setPositiveButton } catch (_: Exception) {}
                }
            }
            .setNegativeButton(R.string.voices_close, null)
            .show()
    }

    // ---- Timer de dormir -------------------------------------------------------------

    private fun sleepDeadline(): Long = c?.sessionExtras?.getLong(PlaybackService.EXTRA_SLEEP_DEADLINE, 0L) ?: 0L

    private fun updateSleepLabel() {
        val d = sleepDeadline()
        val text = when {
            d == PlaybackService.DEADLINE_END_OF_TRACK -> getString(R.string.sleep_end_track)
            d > 0 -> {
                val left = ((d - SystemClock.elapsedRealtime()) / 60_000L + 1).coerceAtLeast(1).toInt()
                getString(R.string.sleep_min_fmt, left)
            }
            else -> getString(R.string.sleep_off)
        }
        if (btnSleep.text.toString() != text) btnSleep.text = text
    }

    private fun showSleepDialog() {
        val labels = arrayOf(
            getString(R.string.sleep_cancel), getString(R.string.sleep_15), getString(R.string.sleep_30),
            getString(R.string.sleep_45), getString(R.string.sleep_60), getString(R.string.sleep_90),
            getString(R.string.sleep_end),
        )
        val values = intArrayOf(0, 15, 30, 45, 60, 90, PlaybackService.SLEEP_END_OF_TRACK)
        AlertDialog.Builder(this)
            .setTitle(R.string.sleep_title)
            .setItems(labels) { _, which ->
                val m = values[which]
                c?.sendCustomCommand(
                    SessionCommand(PlaybackService.ACTION_SLEEP, Bundle.EMPTY),
                    Bundle().apply { putInt(PlaybackService.EXTRA_MINUTES, m) },
                )
                Toast.makeText(this, if (m == 0) R.string.sleep_cleared_toast else R.string.sleep_set_toast, Toast.LENGTH_SHORT).show()
                handler.postDelayed({ updateSleepLabel() }, 300)
            }
            .show()
    }
}
