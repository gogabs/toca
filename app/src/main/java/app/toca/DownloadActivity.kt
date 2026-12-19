package app.toca

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputEditText

class DownloadActivity : AppCompatActivity() {
    private lateinit var url: TextInputEditText
    private lateinit var mode: RadioGroup
    private lateinit var format: Spinner
    private lateinit var formatLabel: TextView
    private lateinit var playlist: CheckBox
    private lateinit var start: View
    private lateinit var cancel: View
    private lateinit var update: View
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private val formatValues = arrayOf("flac", "mp3", "opus", "best")
    private var lastStatus = ""

    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_download)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        url = findViewById(R.id.url)
        mode = findViewById(R.id.mode)
        format = findViewById(R.id.format)
        formatLabel = findViewById(R.id.formatLabel)
        playlist = findViewById(R.id.playlist)
        start = findViewById(R.id.start)
        cancel = findViewById(R.id.cancel)
        update = findViewById(R.id.update)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)

        format.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(R.string.dl_formats_flac, R.string.dl_formats_mp3, R.string.dl_formats_opus, R.string.dl_formats_best)
                .map { getString(it) },
        )
        mode.setOnCheckedChangeListener { _, _ -> updateFormatVisibility() }
        updateFormatVisibility()

        intent.getStringExtra(EXTRA_URL)?.let { url.setText(it) }

        start.setOnClickListener { startDownload() }
        cancel.setOnClickListener {
            startService(Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL))
        }
        update.setOnClickListener {
            ContextCompat.startForegroundService(this, Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_UPDATE))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_URL)?.let { url.setText(it) }
    }

    override fun onStart() {
        super.onStart()
        DownloadState.listeners.add(listener)
        render()
    }

    override fun onStop() {
        DownloadState.listeners.remove(listener)
        super.onStop()
    }

    private fun updateFormatVisibility() {
        val audio = mode.checkedRadioButtonId == R.id.modeAudio
        format.visibility = if (audio) View.VISIBLE else View.GONE
        formatLabel.visibility = if (audio) View.VISIBLE else View.GONE
    }

    private fun startDownload() {
        val text = url.text?.toString()?.trim().orEmpty()
        val link = Links.findUrl(text)
        when {
            link == null -> { Toast.makeText(this, R.string.dl_bad_url, Toast.LENGTH_LONG).show(); return }
            Links.isYouTube(link) -> { Toast.makeText(this, R.string.dl_youtube, Toast.LENGTH_LONG).show(); return }
        }
        val audio = mode.checkedRadioButtonId == R.id.modeAudio
        DownloadService.start(
            this, link!!, if (audio) "audio" else "video",
            formatValues[format.selectedItemPosition.coerceIn(0, formatValues.lastIndex)], playlist.isChecked,
        )
    }

    private fun render() {
        val running = DownloadState.running
        start.isEnabled = !running
        update.isEnabled = !running
        cancel.visibility = if (running) View.VISIBLE else View.GONE
        progress.visibility = if (running) View.VISIBLE else View.GONE
        progress.isIndeterminate = DownloadState.progress < 0
        if (DownloadState.progress >= 0) progress.progress = DownloadState.progress
        val s = DownloadState.status.ifBlank { getString(R.string.dl_idle) }
        if (s != lastStatus) {
            lastStatus = s
            status.text = s
            // Só anuncia mudanças de etapa (preparando, concluído, erro), não cada % do progresso.
            status.accessibilityLiveRegion =
                if (s.contains("%")) View.ACCESSIBILITY_LIVE_REGION_NONE else View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
