package app.toca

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
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Lê o livro em voz alta, em primeiro plano, com notificação e controles. Funciona com a tela apagada.
 * Usa o mecanismo de voz do Android (TTS) ou, se escolhida, uma voz neural offline ([NeuralSpeaker]).
 */
class ReaderService : Service(), NeuralSpeaker.Listener {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingPlay = false
    private var gen = 0
    private var errors = 0
    private var wantPlaying = false
    private var resumeAfterFocus = false
    private var focusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sleepRunnable: Runnable? = null
    private var idleStop: Runnable? = null
    private var foreground = false
    private var neural: NeuralSpeaker? = null

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { pause() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        androidx.core.content.ContextCompat.registerReceiver(
            this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) onTtsReady() else if (neuralVoice() == null) {
                ReaderState.speaking = false
                ReaderState.notifyChanged()
                stopSelf()
            }
        }
    }

    private fun onTtsReady() {
        val t = tts ?: return
        t.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        )
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { onUtterance(id, ok = true) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) { onUtterance(id, ok = false) }
        })
        ttsReady = true
        applyVoice()
        t.setSpeechRate(ReaderState.rate)
        if (pendingPlay) { pendingPlay = false; play() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) { stopAll(); return START_NOT_STICKY }
        ensureForeground()
        when (action) {
            ACTION_PLAY -> {
                intent.getIntExtra(EXTRA_PARA, -1).takeIf { it >= 0 }?.let { ReaderState.para = it }
                if (canSpeak()) play() else pendingPlay = true
            }
            ACTION_PAUSE -> pause()
            ACTION_TOGGLE -> if (wantPlaying) pause() else if (canSpeak()) play() else pendingPlay = true
            ACTION_NEXT_PARA -> skipPara(+1)
            ACTION_PREV_PARA -> skipPara(-1)
            ACTION_NEXT_CH -> skipChapter(+1)
            ACTION_PREV_CH -> skipChapter(-1)
            ACTION_RATE -> setRate(intent.getFloatExtra(EXTRA_RATE, 1f))
            ACTION_VOICE -> { applyVoice(); restartIfPlaying() }
            ACTION_SLEEP -> setSleep(intent.getIntExtra(EXTRA_MINUTES, 0))
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        try { unregisterReceiver(noisy) } catch (_: Exception) {}
        tts?.stop(); tts?.shutdown(); tts = null
        neural?.release(); neural = null
        abandonFocus()
        releaseWake()
        ReaderState.speaking = false
        ReaderState.notifyChanged()
        super.onDestroy()
    }

    // ---- Controle de leitura -------------------------------------------------------------

    private fun play() {
        if (ReaderState.book == null) { stopAll(); return }
        idleStop?.let { main.removeCallbacks(it) }
        requestFocus()
        wantPlaying = true
        ReaderState.speaking = true
        errors = 0
        acquireWake()
        speakCurrent()
    }

    private fun pause() {
        wantPlaying = false
        resumeAfterFocus = false
        halt()
        ReaderState.speaking = false
        releaseWake()
        abandonFocus()
        ReaderState.save(this)
        ReaderState.notifyChanged()
        updateNotification()
        val r = Runnable { stopAll() }   // sem uso por 30 min: encerra
        idleStop = r
        main.postDelayed(r, 30 * 60_000L)
    }

    private fun stopAll() {
        wantPlaying = false
        halt()
        ReaderState.save(this)
        ReaderState.speaking = false
        ReaderState.notifyChanged()
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    private fun restartIfPlaying() { if (wantPlaying) speakCurrent() }

    /** Para qualquer fala em andamento, de qualquer mecanismo. */
    private fun halt() {
        gen++
        tts?.stop()
        neural?.stop()
    }

    private fun neuralVoice(): NeuralVoice? =
        NeuralVoice.parse(getSharedPreferences("reader", 0).getString("voice", ""))
            ?.takeIf { VoiceStore.isInstalled(this, it.model) }

    private fun canSpeak() = ttsReady || neuralVoice() != null

    private fun speakCurrent() {
        val paras = ReaderState.paragraphs
        val i = ReaderState.para
        if (paras.isEmpty() || i >= paras.size) { advanceChapter(); return }
        val voice = neuralVoice()
        if (voice != null) {
            tts?.stop()
            val myGen = ++gen
            val n = neural ?: NeuralSpeaker(applicationContext, this).also { neural = it }
            n.start(myGen, voice, paras, i, ReaderState.rate)
            ReaderState.save(this)
            ReaderState.notifyChanged()
            updateNotification()
            return
        }
        neural?.stop()
        val t = tts ?: return
        val myGen = ++gen
        val chunks = chunk(paras[i], minOf(TextToSpeech.getMaxSpeechInputLength() - 100, 3000))
        chunks.forEachIndexed { k, c ->
            t.speak(c, if (k == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null,
                "g$myGen:$i:${if (k == chunks.lastIndex) 1 else 0}")
        }
        ReaderState.save(this)
        ReaderState.notifyChanged()
        updateNotification()
    }

    private fun onUtterance(id: String, ok: Boolean) {
        val p = id.split(':')
        if (p.size != 3) return
        val g = p[0].removePrefix("g").toIntOrNull() ?: return
        val last = p[2] == "1"
        main.post {
            if (g != gen || !wantPlaying) return@post
            if (!ok) { if (++errors >= 5) { pause(); return@post } } else errors = 0
            if (last || !ok) {
                ReaderState.para = (p[1].toIntOrNull() ?: ReaderState.para) + 1
                speakCurrent()
            }
        }
    }

    // ---- Retornos da voz neural (chegam em outras threads) -------------------------------------

    override fun onParaStart(gen: Int, para: Int) {
        main.post {
            if (gen != this.gen || !wantPlaying) return@post
            if (para != ReaderState.para) {
                ReaderState.para = para
                ReaderState.save(this)
                ReaderState.notifyChanged()
            }
        }
    }

    override fun onEnd(gen: Int) {
        main.post { if (gen == this.gen && wantPlaying) advanceChapter() }
    }

    override fun onError(gen: Int, message: String) {
        main.post {
            if (gen != this.gen) return@post
            android.widget.Toast.makeText(this, getString(R.string.voices_error_fmt, message), android.widget.Toast.LENGTH_LONG).show()
            pause()
        }
    }

    private fun skipPara(delta: Int) {
        val n = ReaderState.para + delta
        when {
            n < 0 -> if (ReaderState.chapter > 0) skipChapter(-1, toEnd = true) else ReaderState.para = 0
            n >= ReaderState.paragraphs.size -> advanceChapter()
            else -> ReaderState.para = n
        }
        if (n in 0 until ReaderState.paragraphs.size) { ReaderState.notifyChanged(); restartIfPlaying() }
    }

    private fun skipChapter(delta: Int, toEnd: Boolean = false) {
        val target = ReaderState.chapter + delta
        if (target < 0 || target >= ReaderState.chapterCount()) return
        halt()
        ReaderState.goChapter(this, target, 0) {
            if (toEnd) ReaderState.para = maxOf(0, ReaderState.paragraphs.size - 1)
            ReaderState.notifyChanged()
            restartIfPlaying()
        }
    }

    private fun advanceChapter() {
        if (ReaderState.sleepDeadline == -1L) {
            ReaderState.sleepDeadline = 0
            if (ReaderState.chapter + 1 < ReaderState.chapterCount()) ReaderState.goChapter(this, ReaderState.chapter + 1, 0)
            pause()
            return
        }
        if (ReaderState.chapter + 1 >= ReaderState.chapterCount()) { stopAll(); return }
        halt()
        ReaderState.goChapter(this, ReaderState.chapter + 1, 0) { if (wantPlaying) speakCurrent() }
    }

    private fun setRate(r: Float) {
        ReaderState.rate = r
        tts?.setSpeechRate(r)
        ReaderState.notifyChanged()
        restartIfPlaying()
    }

    private fun applyVoice() {
        val t = tts ?: return
        val name = getSharedPreferences("reader", 0).getString("voice", "") ?: ""
        try {
            val v = if (name.isNotBlank()) t.voices?.firstOrNull { it.name == name } else null
            if (v != null) { t.voice = v; return }
            val lang = ReaderState.book?.language?.takeIf { it.isNotBlank() }
            if (lang != null) {
                val loc = Locale.forLanguageTag(lang)
                val r = t.setLanguage(loc)
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) t.language = Locale.getDefault()
            }
        } catch (_: Exception) {
        }
    }

    private fun setSleep(minutes: Int) {
        sleepRunnable?.let { main.removeCallbacks(it) }
        sleepRunnable = null
        when {
            minutes > 0 -> {
                ReaderState.sleepDeadline = SystemClock.elapsedRealtime() + minutes * 60_000L
                val r = Runnable { ReaderState.sleepDeadline = 0; pause() }
                sleepRunnable = r
                main.postDelayed(r, minutes * 60_000L)
            }
            minutes < 0 -> ReaderState.sleepDeadline = -1
            else -> ReaderState.sleepDeadline = 0
        }
        ReaderState.notifyChanged()
    }

    private fun chunk(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (s in text.split(Regex("(?<=[.!?…])\\s+"))) {
            var sentence = s
            while (sentence.length > max) {
                if (sb.isNotEmpty()) { out += sb.toString(); sb.setLength(0) }
                out += sentence.substring(0, max)
                sentence = sentence.substring(max)
            }
            if (sb.length + sentence.length + 1 > max) { out += sb.toString(); sb.setLength(0) }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(sentence)
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    // ---- Foco de áudio / wake lock --------------------------------------------------------

    private fun requestFocus() {
        val am = getSystemService(AudioManager::class.java)
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setOnAudioFocusChangeListener { change ->
                main.post {
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> pause()
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (wantPlaying) { resumeAfterFocus = true; pauseKeepFocus() }
                        AudioManager.AUDIOFOCUS_GAIN -> if (resumeAfterFocus) { resumeAfterFocus = false; if (canSpeak()) play() }
                    }
                }
            }
            .build()
        focusRequest = req
        am.requestAudioFocus(req)
    }

    private fun pauseKeepFocus() {
        wantPlaying = false
        halt()
        ReaderState.speaking = false
        ReaderState.notifyChanged()
        updateNotification()
    }

    private fun abandonFocus() {
        focusRequest?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun acquireWake() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "toca:reader").apply { acquire(6 * 3600_000L) }
    }

    private fun releaseWake() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    // ---- Notificação ------------------------------------------------------------------------

    private fun pi(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, ReaderService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun build(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.reader_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val b = ReaderState.book
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, b?.id).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val playing = wantPlaying
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_book)
            .setContentTitle(b?.title ?: getString(R.string.app_name))
            .setContentText(ReaderState.chapterTitle())
            .setContentIntent(open)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_previous, getString(R.string.cd_previous), pi(ACTION_PREV_PARA, 1))
            .addAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (playing) R.string.cd_pause else R.string.cd_play), pi(ACTION_TOGGLE, 2),
            )
            .addAction(R.drawable.ic_next, getString(R.string.cd_next), pi(ACTION_NEXT_PARA, 3))
            .addAction(0, getString(R.string.reader_stop), pi(ACTION_STOP, 4))
            .build()
    }

    private fun ensureForeground() {
        if (foreground) return
        startForeground(NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        foreground = true
    }

    private fun updateNotification() {
        if (foreground) getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build())
    }

    companion object {
        const val ACTION_PLAY = "app.toca.READER_PLAY"
        const val ACTION_PAUSE = "app.toca.READER_PAUSE"
        const val ACTION_TOGGLE = "app.toca.READER_TOGGLE"
        const val ACTION_STOP = "app.toca.READER_STOP"
        const val ACTION_NEXT_PARA = "app.toca.READER_NEXT_PARA"
        const val ACTION_PREV_PARA = "app.toca.READER_PREV_PARA"
        const val ACTION_NEXT_CH = "app.toca.READER_NEXT_CH"
        const val ACTION_PREV_CH = "app.toca.READER_PREV_CH"
        const val ACTION_RATE = "app.toca.READER_RATE"
        const val ACTION_VOICE = "app.toca.READER_VOICE"
        const val ACTION_SLEEP = "app.toca.READER_SLEEP"
        const val EXTRA_PARA = "para"
        const val EXTRA_RATE = "rate"
        const val EXTRA_MINUTES = "minutes"
        private const val CHANNEL = "reader"
        private const val NOTIF_ID = 44

        fun send(ctx: Context, action: String, configure: Intent.() -> Unit = {}) {
            ctx.startForegroundService(Intent(ctx, ReaderService::class.java).setAction(action).apply(configure))
        }
    }
}
