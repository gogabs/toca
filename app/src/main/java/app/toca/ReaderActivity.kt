package app.toca

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

class ReaderActivity : AppCompatActivity() {
    private lateinit var toolbar: MaterialToolbar
    private lateinit var list: RecyclerView
    private lateinit var lm: LinearLayoutManager
    private lateinit var adapter: ParaAdapter
    private lateinit var chapterLabel: TextView
    private lateinit var emptyChapter: View
    private lateinit var play: ImageButton
    private lateinit var speed: Button
    private lateinit var timer: Button
    private var shownVersion = -1
    private var shownPara = -1
    private val rates = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
    private val rateFmt = DecimalFormat("0.##", DecimalFormatSymbols(Locale("pt", "BR")))
    private val listener: () -> Unit = { sync() }
    private var probe: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reader)
        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        chapterLabel = findViewById(R.id.chapterLabel)
        emptyChapter = findViewById(R.id.emptyChapter)
        play = findViewById(R.id.play)
        speed = findViewById(R.id.speed)
        timer = findViewById(R.id.timer)

        adapter = ParaAdapter(::onParaClick, prefs().getInt("sp", 18))
        lm = LinearLayoutManager(this)
        list = findViewById(R.id.list)
        list.layoutManager = lm
        list.adapter = adapter
        list.itemAnimator = null

        play.setOnClickListener { toggle() }
        findViewById<View>(R.id.nextP).setOnClickListener { navPara(+1) }
        findViewById<View>(R.id.prevP).setOnClickListener { navPara(-1) }
        findViewById<View>(R.id.nextCh).setOnClickListener { navChapter(+1) }
        findViewById<View>(R.id.prevCh).setOnClickListener { navChapter(-1) }
        speed.setOnClickListener { showSpeedDialog() }
        findViewById<View>(R.id.voice).setOnClickListener { showVoiceDialog() }
        timer.setOnClickListener { showTimerDialog() }
        findViewById<View>(R.id.chapters).setOnClickListener { showChapters() }
        findViewById<View>(R.id.smaller).setOnClickListener { changeSize(-2) }
        findViewById<View>(R.id.bigger).setOnClickListener { changeSize(+2) }

        val id = intent.getStringExtra(EXTRA_BOOK)
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val b = (id?.let { BookStore.get(applicationContext, it) } ?: ReaderState.book) ?: error("sem livro")
                    ReaderState.open(b)
                }.isSuccess
            }
            if (!ok) { Toast.makeText(this@ReaderActivity, R.string.books_import_failed, Toast.LENGTH_LONG).show(); finish() }
            else sync(forceScroll = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        ReaderState.listeners.add(listener)
        sync(forceScroll = true)
    }

    override fun onStop() {
        ReaderState.listeners.remove(listener)
        ReaderState.save(this)
        super.onStop()
    }

    override fun onDestroy() {
        probe?.shutdown()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("reader", 0)

    private fun sync(forceScroll: Boolean = false) {
        val b = ReaderState.book ?: return
        toolbar.title = b.title
        val paras = ReaderState.paragraphs
        if (ReaderState.version != shownVersion) {
            shownVersion = ReaderState.version
            adapter.setData(paras)
            shownPara = -1
        }
        emptyChapter.visibility = if (paras.isEmpty()) View.VISIBLE else View.GONE
        adapter.setCurrent(ReaderState.para)
        if (ReaderState.para != shownPara || forceScroll) {
            shownPara = ReaderState.para
            if (paras.isNotEmpty()) lm.scrollToPositionWithOffset(ReaderState.para, dp(72))
        }
        chapterLabel.text = getString(R.string.reader_chapter_fmt, ReaderState.chapterTitle(), ReaderState.chapter + 1, ReaderState.chapterCount())
        val speaking = ReaderState.speaking
        play.setImageResource(if (speaking) R.drawable.ic_pause else R.drawable.ic_play)
        play.contentDescription = getString(if (speaking) R.string.cd_pause else R.string.cd_play)
        speed.text = getString(R.string.reader_speed_fmt, rateFmt.format(ReaderState.rate))
        val d = ReaderState.sleepDeadline
        timer.text = when {
            d == -1L -> getString(R.string.reader_timer_chapter)
            d > 0 -> getString(R.string.reader_timer_fmt, ((d - SystemClock.elapsedRealtime()) / 60_000L + 1).coerceAtLeast(1).toInt())
            else -> getString(R.string.reader_timer_off)
        }
    }

    // ---- Ações ----------------------------------------------------------------------------

    private fun toggle() {
        if (ReaderState.speaking) ReaderService.send(this, ReaderService.ACTION_PAUSE)
        else ReaderService.send(this, ReaderService.ACTION_PLAY)
    }

    private fun onParaClick(i: Int) {
        ReaderState.para = i
        ReaderState.notifyChanged()
        ReaderService.send(this, ReaderService.ACTION_PLAY) { putExtra(ReaderService.EXTRA_PARA, i) }
    }

    private fun navPara(delta: Int) {
        if (ReaderState.speaking) {
            ReaderService.send(this, if (delta > 0) ReaderService.ACTION_NEXT_PARA else ReaderService.ACTION_PREV_PARA)
            return
        }
        val n = ReaderState.para + delta
        when {
            n in 0 until ReaderState.paragraphs.size -> { ReaderState.para = n; ReaderState.save(this); ReaderState.notifyChanged() }
            n >= ReaderState.paragraphs.size -> navChapter(+1)
            n < 0 -> navChapter(-1)
        }
    }

    private fun navChapter(delta: Int) {
        if (ReaderState.speaking) {
            ReaderService.send(this, if (delta > 0) ReaderService.ACTION_NEXT_CH else ReaderService.ACTION_PREV_CH)
        } else {
            ReaderState.goChapter(this, ReaderState.chapter + delta)
        }
    }

    private fun showChapters() {
        val e = ReaderState.epub ?: return
        val titles = e.chapters.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.reader_chapters)
            .setSingleChoiceItems(titles, ReaderState.chapter) { d, which ->
                d.dismiss()
                if (ReaderState.speaking) {
                    // vai para o capítulo escolhido e continua lendo
                    ReaderState.goChapter(this, which, 0) { ReaderService.send(this, ReaderService.ACTION_PLAY) }
                } else ReaderState.goChapter(this, which)
            }
            .show()
    }

    private fun changeSize(delta: Int) {
        val sp = (prefs().getInt("sp", 18) + delta).coerceIn(12, 40)
        prefs().edit().putInt("sp", sp).apply()
        adapter.setSize(sp)
    }

    private fun showSpeedDialog() {
        val labels = rates.map { getString(R.string.reader_speed_fmt, rateFmt.format(it)) }.toTypedArray()
        val cur = rates.indexOfFirst { kotlin.math.abs(it - ReaderState.rate) < 0.01f }
        AlertDialog.Builder(this)
            .setTitle(R.string.reader_speed_title)
            .setSingleChoiceItems(labels, cur) { d, which ->
                d.dismiss()
                if (ReaderState.speaking) ReaderService.send(this, ReaderService.ACTION_RATE) { putExtra(ReaderService.EXTRA_RATE, rates[which]) }
                else { ReaderState.rate = rates[which]; ReaderState.notifyChanged() }
            }
            .show()
    }

    private fun showTimerDialog() {
        if (!ReaderState.speaking) { Toast.makeText(this, R.string.reader_timer_need_playing, Toast.LENGTH_SHORT).show(); return }
        val labels = arrayOf(
            getString(R.string.sleep_cancel), getString(R.string.sleep_15), getString(R.string.sleep_30),
            getString(R.string.sleep_45), getString(R.string.sleep_60), getString(R.string.sleep_end_chapter),
        )
        val values = intArrayOf(0, 15, 30, 45, 60, -1)
        AlertDialog.Builder(this)
            .setTitle(R.string.sleep_title)
            .setItems(labels) { _, which ->
                ReaderService.send(this, ReaderService.ACTION_SLEEP) { putExtra(ReaderService.EXTRA_MINUTES, values[which]) }
            }
            .show()
    }

    private fun showVoiceDialog() {
        probe?.shutdown()
        probe = TextToSpeech(applicationContext) { status ->
            runOnUiThread {
                val p = probe
                if (isDestroyed || p == null) return@runOnUiThread
                val voices: List<Voice> = if (status != TextToSpeech.SUCCESS) emptyList() else
                    try { p.voices?.toList().orEmpty() } catch (_: Exception) { emptyList() }
                p.shutdown()
                probe = null
                buildVoiceDialog(voices)
            }
        }
    }

    /** Lista: vozes neurais baixadas, depois as do sistema, e os atalhos para baixar/gerenciar. */
    private fun buildVoiceDialog(voices: List<Voice>) {
        val lang = ReaderState.book?.language?.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it).language }
        val sorted = voices.sortedWith(
            compareBy<Voice>({ lang != null && it.locale.language != lang }, { it.isNetworkConnectionRequired }, { -it.quality }, { it.name }),
        )
        val neural = VoiceStore.installed(this).flatMap { m -> m.voices.map { NeuralVoice(m, it.sid) } }
        val labels = ArrayList<String>()
        val keys = ArrayList<String?>()   // valor salvo em "voice"; null = ação
        neural.forEach { labels += it.label; keys += it.key }
        labels += getString(R.string.reader_voice_auto); keys += ""
        sorted.forEach { labels += getString(R.string.reader_voice_system_prefix, describe(it)); keys += it.name }
        val getNeural = labels.size
        labels += getString(R.string.reader_voice_get_neural); keys += null
        val manage = labels.size
        labels += getString(R.string.reader_voice_manage); keys += null
        val curKey = prefs().getString("voice", "") ?: ""
        val cur = keys.indexOf(curKey).let { if (it < 0) keys.indexOf("") else it }
        AlertDialog.Builder(this)
            .setTitle(R.string.reader_voice_title)
            .setSingleChoiceItems(labels.toTypedArray(), cur) { d, which ->
                d.dismiss()
                when (which) {
                    getNeural -> startActivity(Intent(this, VoicesActivity::class.java))
                    manage -> openVoiceSettings()
                    else -> {
                        prefs().edit().putString("voice", keys[which]).apply()
                        if (ReaderState.speaking) ReaderService.send(this, ReaderService.ACTION_VOICE)
                    }
                }
            }
            .show()
    }

    private fun describe(v: Voice): String {
        val parts = ArrayList<String>()
        parts += v.locale.getDisplayName(Locale("pt", "BR"))
        parts += getString(if (v.isNetworkConnectionRequired) R.string.reader_voice_online else R.string.reader_voice_offline)
        if (v.quality >= Voice.QUALITY_HIGH) parts += getString(R.string.reader_voice_high)
        return "${v.name} (${parts.joinToString(", ")})"
    }

    private fun openVoiceSettings() {
        val tries = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
        )
        for (i in tries) {
            try { startActivity(i); return } catch (_: Exception) {}
        }
    }

    // ---- Lista de parágrafos ----------------------------------------------------------------

    private class ParaAdapter(private val onClick: (Int) -> Unit, private var sp: Int) : RecyclerView.Adapter<ParaAdapter.VH>() {
        private var data: List<String> = emptyList()
        private var current = -1

        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

        fun setData(d: List<String>) { data = d; current = -1; notifyDataSetChanged() }
        fun setSize(v: Int) { sp = v; notifyDataSetChanged() }
        fun setCurrent(i: Int) {
            if (i == current) return
            val old = current
            current = i
            if (old in data.indices) notifyItemChanged(old)
            if (i in data.indices) notifyItemChanged(i)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_para, parent, false) as TextView)

        override fun getItemCount() = data.size

        override fun onBindViewHolder(h: VH, position: Int) {
            h.tv.text = data[position]
            h.tv.textSize = sp.toFloat()
            h.tv.setBackgroundColor(
                if (position == current) MaterialColors.getColor(h.tv, com.google.android.material.R.attr.colorPrimaryContainer)
                else android.graphics.Color.TRANSPARENT,
            )
            h.tv.setOnClickListener { onClick(h.bindingAdapterPosition.coerceAtLeast(0)) }
        }
    }

    companion object {
        const val EXTRA_BOOK = "book"
    }
}
