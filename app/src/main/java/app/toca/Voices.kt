package app.toca

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Tipo de modelo, que define como o sherpa-onnx é configurado. */
enum class VoiceKind { SUPERTONIC, KOKORO, PIPER }

/** Uma voz dentro de um modelo: [sid] é o número do locutor no modelo. */
data class VoiceOption(val sid: Int, val label: String)

/** Modelo de voz neural baixável, publicado nas releases do sherpa-onnx. */
data class VoiceModel(
    val id: String,
    val name: String,
    val description: String,
    val archive: String,
    val bytes: Long,
    val kind: VoiceKind,
    val voices: List<VoiceOption>,
) {
    val url get() = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$archive.tar.bz2"
    val sizeMb get() = (bytes / 1_000_000L).toInt()
}

/** Voz neural escolhida: modelo + locutor. Guardada nas preferências como "neural:<modelo>:<sid>". */
data class NeuralVoice(val model: VoiceModel, val sid: Int) {
    val key get() = "neural:${model.id}:$sid"
    val label get() = "${model.name} · ${model.voices.firstOrNull { it.sid == sid }?.label ?: sid.toString()}"

    companion object {
        fun parse(key: String?): NeuralVoice? {
            if (key == null || !key.startsWith("neural:")) return null
            val p = key.split(':')
            if (p.size != 3) return null
            val m = VoiceCatalog.byId(p[1]) ?: return null
            val sid = p[2].toIntOrNull() ?: return null
            return NeuralVoice(m, sid)
        }
    }
}

object VoiceCatalog {
    private fun numbered(prefix: String, from: Int, count: Int) =
        (0 until count).map { VoiceOption(from + it, "$prefix ${it + 1}") }

    val models = listOf(
        VoiceModel(
            id = "supertonic3",
            name = "Supertonic 3",
            description = "Multilíngue (português incluso), 10 vozes, natural e rápido. O mais recomendado.",
            archive = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11",
            bytes = 128_774_318L,
            kind = VoiceKind.SUPERTONIC,
            voices = numbered("Feminina", 0, 5) + numbered("Masculina", 5, 5),
        ),
        VoiceModel(
            id = "kokoro",
            name = "Kokoro",
            description = "3 vozes brasileiras, muito natural, mas pesado: em celular mais fraco pode fazer pausas.",
            archive = "kokoro-int8-multi-lang-v1_0",
            bytes = 132_353_410L,
            kind = VoiceKind.KOKORO,
            voices = listOf(VoiceOption(42, "Dora"), VoiceOption(43, "Alex"), VoiceOption(44, "Santa")),
        ),
        VoiceModel(
            id = "piper-faber",
            name = "Piper Faber",
            description = "Voz brasileira simples e bem leve de rodar.",
            archive = "vits-piper-pt_BR-faber-medium",
            bytes = 67_183_065L,
            kind = VoiceKind.PIPER,
            voices = listOf(VoiceOption(0, "Faber")),
        ),
        VoiceModel(
            id = "piper-dii",
            name = "Piper Dii",
            description = "Voz brasileira, qualidade alta do Piper.",
            archive = "vits-piper-pt_BR-dii-high",
            bytes = 67_238_016L,
            kind = VoiceKind.PIPER,
            voices = listOf(VoiceOption(0, "Dii")),
        ),
        VoiceModel(
            id = "piper-miro",
            name = "Piper Miro",
            description = "Voz brasileira, qualidade alta do Piper.",
            archive = "vits-piper-pt_BR-miro-high",
            bytes = 67_207_707L,
            kind = VoiceKind.PIPER,
            voices = listOf(VoiceOption(0, "Miro")),
        ),
        VoiceModel(
            id = "piper-cadu",
            name = "Piper Cadu",
            description = "A menor de todas (21 MB), pra quem tem pouco espaço.",
            archive = "vits-piper-pt_BR-cadu-medium-int8",
            bytes = 21_135_464L,
            kind = VoiceKind.PIPER,
            voices = listOf(VoiceOption(0, "Cadu")),
        ),
    )

    fun byId(id: String) = models.firstOrNull { it.id == id }
}

/** Baixa, extrai e apaga modelos de voz em filesDir/voices/<id>. */
object VoiceStore {
    /** Progresso de cada download ativo: 0..100. */
    val progress = ConcurrentHashMap<String, Int>()
    val errors = ConcurrentHashMap<String, String>()
    val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val io = Executors.newFixedThreadPool(2)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun root(ctx: Context) = File(ctx.filesDir, "voices")
    fun dir(ctx: Context, m: VoiceModel) = File(root(ctx), m.id)
    fun isInstalled(ctx: Context, m: VoiceModel) = File(dir(ctx, m), ".ok").exists()
    fun isDownloading(m: VoiceModel) = progress.containsKey(m.id)
    fun installed(ctx: Context) = VoiceCatalog.models.filter { isInstalled(ctx, it) }
    fun anyActive() = progress.isNotEmpty()

    private fun changed() = main.post { listeners.forEach { it() } }

    /** Começa o download em segundo plano; [onFinished] roda na thread principal. */
    fun download(ctx: Context, m: VoiceModel, onFinished: () -> Unit = {}) {
        if (progress.putIfAbsent(m.id, 0) != null) return
        cancelled.remove(m.id)
        errors.remove(m.id)
        changed()
        val app = ctx.applicationContext
        io.execute {
            try {
                fetch(app, m)
            } catch (e: Exception) {
                if (m.id !in cancelled) errors[m.id] = e.message ?: e.javaClass.simpleName
            } finally {
                File(root(app), "${m.id}.part").deleteRecursively()
                progress.remove(m.id)
                changed()
                main.post(onFinished)
            }
        }
    }

    fun cancel(m: VoiceModel) {
        cancelled.add(m.id)
    }

    fun delete(ctx: Context, m: VoiceModel) {
        dir(ctx, m).deleteRecursively()
        changed()
    }

    private fun fetch(ctx: Context, m: VoiceModel) {
        val tmp = File(root(ctx), "${m.id}.part")
        tmp.deleteRecursively()
        tmp.mkdirs()
        val conn = open(m.url)
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: m.bytes
        var read = 0L
        var lastPct = -1
        val counting = object : FilterInputStream(conn.inputStream) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (m.id in cancelled) throw InterruptedException("cancelado")
                val n = super.read(b, off, len)
                if (n > 0) {
                    read += n
                    val pct = (read * 100 / total).toInt().coerceIn(0, 99)
                    if (pct != lastPct) { lastPct = pct; progress[m.id] = pct; changed() }
                }
                return n
            }
        }
        counting.buffered(1 shl 16).use { extract(it, tmp) }
        conn.disconnect()
        File(tmp, ".ok").writeText(m.archive)
        val dest = dir(ctx, m)
        dest.deleteRecursively()
        if (!tmp.renameTo(dest)) error("não consegui salvar o modelo")
    }

    private fun open(url: String): HttpURLConnection {
        var u = url
        repeat(5) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            val code = c.responseCode
            if (code in 300..399) {
                u = c.getHeaderField("Location") ?: error("redirecionamento sem destino")
                c.disconnect()
            } else if (code == 200) {
                return c
            } else {
                c.disconnect()
                error("HTTP $code")
            }
        }
        error("redirecionamentos demais")
    }

    /** Extrai o .tar.bz2 tirando a pasta de topo do arquivo (cada modelo vem dentro de uma). */
    internal fun extract(input: InputStream, dest: File) {
        val base = dest.canonicalPath + File.separator
        TarArchiveInputStream(BZip2CompressorInputStream(input)).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty() || rel.startsWith("test_wavs/")) continue
                val out = File(dest, rel)
                if (!out.canonicalPath.startsWith(base)) continue   // nada fora da pasta
                if (e.isDirectory) {
                    out.mkdirs()
                } else if (e.isFile) {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { tar.copyTo(it) }
                }
            }
        }
    }
}
