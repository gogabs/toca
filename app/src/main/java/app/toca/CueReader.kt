package app.toca

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.media3.common.Player

/**
 * Lê as legendas em voz alta enquanto o player toca, com a mesma voz escolhida no leitor de livros
 * (do sistema ou neural). Abaixa o volume da mídia enquanto fala. Falas que chegam enquanto ainda
 * está lendo entram numa fila curta; se ela crescer demais, as mais antigas são puladas pra não
 * ficar fora de sincronia.
 */
class CueReader(private val ctx: Context, private val player: Player) : NeuralSpeaker.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences(PREFS, 0)
    private val pending = ArrayDeque<String>()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var neural: NeuralSpeaker? = null
    private var speaking = false
    private var gen = 0
    private var last: String? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_SPEAK && !enabled()) clear()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    fun enabled() = prefs.getBoolean(KEY_SPEAK, false)

    /** Nova legenda na tela (texto vazio = legenda sumiu). */
    fun onCue(text: String) {
        if (text.isBlank()) { last = null; return }
        if (!enabled() || !player.isPlaying || text == last) return
        last = text
        pending.addLast(text)
        while (pending.size > MAX_PENDING) pending.removeFirst()
        if (!speaking) next()
    }

    /** Para de falar e esquece a fila (pausa, pulo, troca de faixa). */
    fun clear() {
        pending.clear()
        last = null
        gen++
        tts?.stop()
        neural?.stop()
        speaking = false
        player.volume = 1f
    }

    fun release() {
        clear()
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        tts?.shutdown()
        tts = null
        neural?.release()
        neural = null
    }

    private fun next() {
        val text = pending.removeFirstOrNull()
        if (text == null) {
            speaking = false
            player.volume = 1f
            return
        }
        val voice = NeuralVoice.parse(ctx.getSharedPreferences("reader", 0).getString("voice", ""))
            ?.takeIf { VoiceStore.isInstalled(ctx, it.model) }
        val myGen = ++gen
        if (voice != null) {
            speaking = true
            player.volume = DUCK
            val n = neural ?: NeuralSpeaker(ctx.applicationContext, this).also { neural = it }
            n.start(myGen, voice, listOf(text), 0, 1f)
            return
        }
        val t = tts
        if (t == null || !ttsReady) {
            pending.addFirst(text)   // espera o mecanismo de voz ficar pronto
            if (t == null) initTts()
            return
        }
        speaking = true
        player.volume = DUCK
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cue$myGen")
    }

    private fun initTts() {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            main.post {
                val t = tts ?: return@post
                if (status != TextToSpeech.SUCCESS) { tts = null; pending.clear(); return@post }
                t.setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                val name = ctx.getSharedPreferences("reader", 0).getString("voice", "") ?: ""
                if (name.isNotBlank() && !name.startsWith("neural:")) {
                    runCatching { t.voices?.firstOrNull { it.name == name }?.let { t.voice = it } }
                }
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) {}
                    override fun onDone(id: String) { finished(id) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String) { finished(id) }
                })
                ttsReady = true
                if (!speaking && pending.isNotEmpty()) next()
            }
        }
    }

    private fun finished(id: String) {
        main.post { if (id == "cue$gen" && speaking) next() }
    }

    override fun onParaStart(gen: Int, para: Int) {}

    override fun onEnd(gen: Int) {
        main.post { if (gen == this.gen && speaking) next() }
    }

    override fun onError(gen: Int, message: String) {
        main.post { if (gen == this.gen && speaking) next() }
    }

    companion object {
        const val PREFS = "subs"
        const val KEY_SHOW = "show"
        const val KEY_SPEAK = "speak"
        private const val MAX_PENDING = 3
        private const val DUCK = 0.3f
    }
}
