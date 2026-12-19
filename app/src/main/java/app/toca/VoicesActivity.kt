package app.toca

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

/** Catálogo de vozes neurais: baixar, ouvir, escolher para o leitor e apagar. */
class VoicesActivity : AppCompatActivity(), NeuralSpeaker.Listener {
    private class Card(val root: View, val status: TextView, val progress: LinearProgressIndicator,
                       val primary: MaterialButton, val secondary: MaterialButton)

    private val cards = LinkedHashMap<String, Card>()
    private val listener: () -> Unit = { refresh() }
    private var sampler: NeuralSpeaker? = null
    private var sampleGen = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voices)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        val container = findViewById<LinearLayout>(R.id.models)
        val inflater = LayoutInflater.from(this)
        for (m in VoiceCatalog.models) {
            val v = inflater.inflate(R.layout.item_voice_model, container, false)
            v.findViewById<TextView>(R.id.name).text = m.name
            v.findViewById<TextView>(R.id.desc).text = "${m.description} ${getString(R.string.voices_size_fmt, m.sizeMb)}."
            cards[m.id] = Card(v, v.findViewById(R.id.status), v.findViewById(R.id.progress), v.findViewById(R.id.primary), v.findViewById(R.id.secondary))
            container.addView(v)
        }
    }

    override fun onStart() {
        super.onStart()
        VoiceStore.listeners.add(listener)
        refresh()
    }

    override fun onStop() {
        VoiceStore.listeners.remove(listener)
        stopSample()
        super.onStop()
    }

    override fun onDestroy() {
        sampler?.release()
        sampler = null
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("reader", 0)

    private fun refresh() {
        val current = NeuralVoice.parse(prefs().getString("voice", ""))
        for (m in VoiceCatalog.models) {
            val c = cards[m.id] ?: continue
            val pct = VoiceStore.progress[m.id]
            val installed = VoiceStore.isInstalled(this, m)
            val err = VoiceStore.errors[m.id]
            c.progress.visibility = if (pct != null) View.VISIBLE else View.GONE
            if (pct != null) c.progress.setProgressCompat(pct, true)
            c.status.text = when {
                pct != null -> getString(R.string.voices_downloading_fmt, pct)
                installed && current?.model?.id == m.id ->
                    getString(R.string.voices_in_use_fmt, m.voices.firstOrNull { it.sid == current.sid }?.label ?: "")
                installed -> getString(R.string.voices_installed)
                err != null -> getString(R.string.voices_failed_fmt, err)
                else -> ""
            }
            c.status.visibility = if (c.status.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            when {
                pct != null -> {
                    c.primary.text = getString(R.string.voices_cancel)
                    c.primary.setOnClickListener { VoiceStore.cancel(m) }
                    c.secondary.visibility = View.GONE
                }
                installed -> {
                    c.primary.text = getString(R.string.voices_listen)
                    c.primary.setOnClickListener { pickVoice(m) }
                    c.secondary.visibility = View.VISIBLE
                    c.secondary.text = getString(R.string.voices_delete)
                    c.secondary.contentDescription = "${getString(R.string.voices_delete)} ${m.name}"
                    c.secondary.setOnClickListener { confirmDelete(m) }
                }
                else -> {
                    c.primary.text = getString(R.string.voices_download, m.sizeMb)
                    c.primary.setOnClickListener { VoiceDownloadService.start(this, m) }
                    c.secondary.visibility = View.GONE
                }
            }
            c.primary.contentDescription = "${c.primary.text} ${m.name}"
        }
    }

    private fun pickVoice(m: VoiceModel) {
        val current = NeuralVoice.parse(prefs().getString("voice", ""))
        var chosen = if (current?.model?.id == m.id) m.voices.indexOfFirst { it.sid == current.sid } else -1
        val labels = m.voices.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.voices_pick_title, m.name))
            .setSingleChoiceItems(labels, chosen) { _, which ->
                chosen = which
                playSample(NeuralVoice(m, m.voices[which].sid))
            }
            .setPositiveButton(R.string.voices_use) { _, _ ->
                val i = if (chosen >= 0) chosen else 0
                val v = NeuralVoice(m, m.voices[i].sid)
                prefs().edit().putString("voice", v.key).apply()
                if (ReaderState.speaking) ReaderService.send(this, ReaderService.ACTION_VOICE)
                Toast.makeText(this, getString(R.string.voices_selected_fmt, v.label), Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton(R.string.voices_close, null)
            .setOnDismissListener { stopSample() }
            .show()
    }

    private fun playSample(v: NeuralVoice) {
        if (ReaderState.speaking) ReaderService.send(this, ReaderService.ACTION_PAUSE)
        val s = sampler ?: NeuralSpeaker(applicationContext, this).also { sampler = it }
        Toast.makeText(this, R.string.voices_loading, Toast.LENGTH_SHORT).show()
        s.start(++sampleGen, v, listOf(getString(R.string.voices_sample)), 0, ReaderState.rate)
    }

    private fun stopSample() {
        sampleGen++
        sampler?.stop()
    }

    override fun onParaStart(gen: Int, para: Int) {}
    override fun onEnd(gen: Int) {}
    override fun onError(gen: Int, message: String) {
        runOnUiThread {
            if (gen == sampleGen) Toast.makeText(this, getString(R.string.voices_error_fmt, message), Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(m: VoiceModel) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.voices_delete_title, m.name))
            .setMessage(R.string.voices_delete_msg)
            .setPositiveButton(R.string.voices_delete) { _, _ ->
                stopSample()
                sampler?.release()
                sampler = null
                if (NeuralVoice.parse(prefs().getString("voice", ""))?.model?.id == m.id) {
                    if (ReaderState.speaking) ReaderService.send(this, ReaderService.ACTION_PAUSE)
                    prefs().edit().putString("voice", "").apply()
                }
                VoiceStore.delete(this, m)
            }
            .setNegativeButton(R.string.voices_close, null)
            .show()
    }
}

/** Mantém o app vivo (em primeiro plano) enquanto houver vozes baixando. */
class VoiceDownloadService : Service() {
    private val listener: () -> Unit = { update() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        VoiceStore.listeners.add(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val m = intent?.getStringExtra(EXTRA_MODEL)?.let { VoiceCatalog.byId(it) }
        if (m != null) VoiceStore.download(this, m) { update() } else update()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        VoiceStore.listeners.remove(listener)
        super.onDestroy()
    }

    private fun update() {
        if (!VoiceStore.anyActive()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build())
    }

    private fun build(): android.app.Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.voices_notif_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val active = VoiceStore.progress.entries.firstOrNull()
        val name = active?.key?.let { VoiceCatalog.byId(it)?.name }.orEmpty()
        val open = PendingIntent.getActivity(this, 0, Intent(this, VoicesActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(getString(R.string.voices_notif_fmt, name))
            .setProgress(100, active?.value ?: 0, active == null)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "voices"
        private const val NOTIF_ID = 45
        private const val EXTRA_MODEL = "model"

        fun start(ctx: Context, m: VoiceModel) {
            ctx.startForegroundService(Intent(ctx, VoiceDownloadService::class.java).putExtra(EXTRA_MODEL, m.id))
        }
    }
}
