package app.toca

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Lê texto com um modelo neural do sherpa-onnx, totalmente offline.
 *
 * Uma thread gera o áudio frase a frase (adiantando algumas frases) e outra toca pelo AudioTrack,
 * assim não fica silêncio entre as frases. Cada leitura tem um número de geração: quando ele muda,
 * tudo o que era da leitura anterior é descartado.
 */
class NeuralSpeaker(private val ctx: Context, private val listener: Listener) {
    interface Listener {
        /** Começou a tocar o parágrafo [para] (chamado fora da thread principal). */
        fun onParaStart(gen: Int, para: Int)
        /** Terminou de tocar o último parágrafo. */
        fun onEnd(gen: Int)
        fun onError(gen: Int, message: String)
    }

    private class Item(val gen: Int, val para: Int, val first: Boolean, val samples: FloatArray?, val rate: Int)

    @Volatile private var gen = 0
    private val queue = LinkedBlockingQueue<Item>(6)
    private val producer = Executors.newSingleThreadExecutor()
    private var tts: OfflineTts? = null
    private var loadedId: String? = null
    @Volatile private var released = false
    private val player = Thread(::playLoop, "toca-neural-player").apply { isDaemon = true; start() }

    /** Lê os parágrafos a partir de [from]. Substitui qualquer leitura em andamento. */
    fun start(gen: Int, voice: NeuralVoice, paras: List<String>, from: Int, speed: Float) {
        this.gen = gen
        queue.clear()
        producer.execute { produce(gen, voice, paras, from, speed) }
    }

    fun stop() {
        gen++
        queue.clear()
    }

    fun release() {
        released = true
        stop()
        player.interrupt()
        producer.execute { tts?.release(); tts = null; loadedId = null }
        producer.shutdown()
    }

    // ---- Geração ------------------------------------------------------------------------------

    private fun produce(myGen: Int, voice: NeuralVoice, paras: List<String>, from: Int, speed: Float) {
        if (myGen != gen) return
        val engine = try {
            load(voice.model)
        } catch (e: Throwable) {
            listener.onError(myGen, e.message ?: "falha ao carregar a voz")
            return
        }
        val cfg = GenerationConfig(
            sid = voice.sid,
            speed = speed * if (voice.model.kind == VoiceKind.SUPERTONIC) 1.05f else 1f,
            numSteps = 8,
            extra = if (voice.model.kind == VoiceKind.SUPERTONIC) mapOf("lang" to "pt") else null,
        )
        var firstPiece = true
        for (p in from until paras.size) {
            val pieces = pieces(paras[p], firstPiece)
            if (pieces.isEmpty()) {
                if (!put(Item(myGen, p, true, FloatArray(0), engine.sampleRate()))) return
                continue
            }
            pieces.forEachIndexed { k, text ->
                if (myGen != gen) return
                val audio = try {
                    engine.generateWithConfig(text, cfg)
                } catch (e: Throwable) {
                    listener.onError(myGen, e.message ?: "falha ao gerar a fala")
                    return
                }
                firstPiece = false
                if (!put(Item(myGen, p, k == 0, audio.samples, audio.sampleRate))) return
            }
        }
        put(Item(myGen, -1, false, null, 0))
    }

    /** Põe na fila esperando espaço; desiste se a leitura mudou. */
    private fun put(item: Item): Boolean {
        while (item.gen == gen && !released) {
            if (queue.offer(item, 100, TimeUnit.MILLISECONDS)) return true
        }
        return false
    }

    private fun load(m: VoiceModel): OfflineTts {
        tts?.let { if (loadedId == m.id) return it }
        tts?.release()
        tts = null
        loadedId = null
        val dir = VoiceStore.dir(ctx, m)
        if (!VoiceStore.isInstalled(ctx, m)) error("A voz ${m.name} não está baixada.")
        fun f(name: String) = File(dir, name).absolutePath
        val model = OfflineTtsModelConfig(numThreads = threads(), debug = false, provider = "cpu")
        when (m.kind) {
            VoiceKind.SUPERTONIC -> model.supertonic = OfflineTtsSupertonicModelConfig(
                durationPredictor = f("duration_predictor.int8.onnx"),
                textEncoder = f("text_encoder.int8.onnx"),
                vectorEstimator = f("vector_estimator.int8.onnx"),
                vocoder = f("vocoder.int8.onnx"),
                ttsJson = f("tts.json"),
                unicodeIndexer = f("unicode_indexer.bin"),
                voiceStyle = f("voice.bin"),
            )
            VoiceKind.KOKORO -> model.kokoro = OfflineTtsKokoroModelConfig(
                model = f("model.int8.onnx"),
                voices = f("voices.bin"),
                tokens = f("tokens.txt"),
                dataDir = f("espeak-ng-data"),
                lexicon = "${f("lexicon-us-en.txt")},${f("lexicon-zh.txt")}",
                lang = "pt-br",
            )
            VoiceKind.PIPER -> model.vits = OfflineTtsVitsModelConfig(
                model = dir.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }?.absolutePath
                    ?: error("modelo Piper incompleto"),
                tokens = f("tokens.txt"),
                dataDir = f("espeak-ng-data"),
            )
        }
        val t = OfflineTts(config = OfflineTtsConfig(model = model, maxNumSentences = 1))
        tts = t
        loadedId = m.id
        return t
    }

    private fun threads() = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    // ---- Reprodução ---------------------------------------------------------------------------

    private fun playLoop() {
        var track: AudioTrack? = null
        var trackRate = 0
        var playingGen = -1
        var written = 0L
        try {
            while (!released) {
                val item = queue.poll(50, TimeUnit.MILLISECONDS)
                val cur = gen
                if (playingGen != cur && track != null && playingGen != -1) {
                    // a leitura mudou: corta o que ainda estava no buffer
                    track.pause()
                    track.flush()
                    written = 0
                    playingGen = -1
                }
                if (item == null || item.gen != cur) continue
                if (item.samples == null) {
                    // fim: espera o buffer esvaziar antes de avisar
                    val t = track
                    if (t != null) {
                        while (gen == cur && !released && (t.playbackHeadPosition.toLong() and 0xffffffffL) < written) Thread.sleep(30)
                    }
                    if (gen == cur) listener.onEnd(cur)
                    continue
                }
                if (track == null || trackRate != item.rate) {
                    track?.release()
                    track = newTrack(item.rate)
                    trackRate = item.rate
                    written = 0
                }
                if (playingGen != cur) {
                    track.play()
                    playingGen = cur
                }
                if (item.first) listener.onParaStart(cur, item.para)
                var off = 0
                val s = item.samples
                while (off < s.size && gen == cur && !released) {
                    val n = track.write(s, off, minOf(4096, s.size - off), AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) break
                    if (n == 0) Thread.sleep(10) else { off += n; written += n }
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            track?.release()
        }
    }

    private fun newTrack(rate: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, rate / 2 * 4))   // ~0,5 s
            .build()
    }

    companion object {
        /**
         * Divide o parágrafo em pedaços de frases. O primeiro pedaço de uma leitura é curto
         * pra a voz começar logo; os outros juntam frases até ~220 caracteres.
         */
        fun pieces(text: String, shortFirst: Boolean): List<String> {
            val clean = text.trim()
            if (clean.isEmpty() || clean.none { it.isLetterOrDigit() }) return emptyList()
            val sentences = clean.split(Regex("(?<=[.!?…;:])\\s+")).filter { it.isNotBlank() }
            val out = ArrayList<String>()
            val sb = StringBuilder()
            for (s in sentences) {
                val limit = if (shortFirst && out.isEmpty()) 80 else 220
                if (sb.isNotEmpty() && sb.length + s.length + 1 > limit) { out += sb.toString(); sb.setLength(0) }
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(s)
            }
            if (sb.isNotEmpty()) out += sb.toString()
            return out
        }
    }
}
