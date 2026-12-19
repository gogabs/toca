package app.toca

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/**
 * Legendas "irmãs": um .srt (ou .vtt/.ass) com o mesmo nome do áudio/vídeo, na mesma pasta.
 * Aceita também sufixo de idioma, como "filme.pt-BR.srt".
 */
object Subtitles {
    private val MIMES = mapOf(
        "srt" to MimeTypes.APPLICATION_SUBRIP,
        "vtt" to MimeTypes.TEXT_VTT,
        "ass" to MimeTypes.TEXT_SSA,
        "ssa" to MimeTypes.TEXT_SSA,
    )

    data class Match(val name: String, val language: String?)

    /** Pra ler .srt de outras pastas o Android 11+ exige "acesso a todos os arquivos". */
    fun canReadAll(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /**
     * Legendas candidatas para [mediaName] entre os arquivos [names] da pasta, da melhor pra pior:
     * mesmo nome exato, depois português, depois as outras.
     */
    fun candidates(mediaName: String, names: List<String>): List<Match> {
        val base = mediaName.substringBeforeLast('.', mediaName).lowercase()
        val out = ArrayList<Match>()
        for (n in names) {
            val lower = n.lowercase()
            val ext = lower.substringAfterLast('.', "")
            if (ext !in MIMES) continue
            val stem = lower.dropLast(ext.length + 1)
            when {
                stem == base -> out += Match(n, null)
                stem.startsWith("$base.") -> {
                    val tag = n.dropLast(ext.length + 1).substring(base.length + 1)
                    if (tag.length in 1..12 && !tag.contains('.')) out += Match(n, tag)
                }
            }
        }
        return out.sortedWith(compareBy({ it.language != null }, { it.language?.lowercase()?.startsWith("pt") != true }, { it.name }))
    }

    /** Devolve os itens com as legendas encontradas anexadas. Faz E/S: chamar fora da thread principal. */
    fun attach(ctx: Context, items: List<MediaItem>): List<MediaItem> {
        if (items.isEmpty()) return items
        val uris = items.map { it.localConfiguration?.uri ?: Uri.parse(it.mediaId) }
        val paths = paths(ctx, uris)
        val listings = HashMap<String, List<String>>()
        return items.mapIndexed { i, item ->
            val plain = if (item.localConfiguration == null) item.buildUpon().setUri(uris[i]).build() else item
            try {
                val path = paths[i] ?: return@mapIndexed plain
                val f = File(path)
                val dir = f.parentFile ?: return@mapIndexed plain
                val names = listings.getOrPut(dir.path) { dir.list()?.toList().orEmpty() }
                val found = candidates(f.name, names)
                if (found.isEmpty()) return@mapIndexed plain
                val configs = found.mapIndexed { k, m ->
                    val sub = utf8Copy(ctx, File(dir, m.name))
                    MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(sub))
                        .setMimeType(MIMES[m.name.substringAfterLast('.').lowercase()])
                        .setLanguage(m.language)
                        .setLabel(m.language ?: "Legenda")
                        .setSelectionFlags(if (k == 0) C.SELECTION_FLAG_DEFAULT else 0)
                        .build()
                }
                item.buildUpon().setUri(uris[i]).setSubtitleConfigurations(configs).build()
            } catch (_: Exception) {
                plain
            }
        }
    }

    /** Caminho no disco de cada URI (MediaStore ou file://), em lote. */
    private fun paths(ctx: Context, uris: List<Uri>): List<String?> {
        val out = arrayOfNulls<String>(uris.size)
        val byId = HashMap<Long, MutableList<Int>>()
        uris.forEachIndexed { i, u ->
            when {
                u.scheme == "file" -> out[i] = u.path
                u.scheme == "content" && u.authority == MediaStore.AUTHORITY ->
                    runCatching { ContentUris.parseId(u) }.getOrNull()?.takeIf { it >= 0 }?.let { byId.getOrPut(it) { ArrayList() } += i }
            }
        }
        val files = MediaStore.Files.getContentUri("external")
        byId.keys.chunked(500).forEach { chunk ->
            val sel = "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",")})"
            try {
                @Suppress("DEPRECATION")
                ctx.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA), sel, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val path = c.getString(1) ?: continue
                        byId[c.getLong(0)]?.forEach { out[it] = path }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return out.toList()
    }

    /**
     * O ExoPlayer lê legendas como UTF-8, mas muito .srt brasileiro vem em Windows-1252
     * (acentos viram "�"). Nesses casos, grava uma cópia convertida no cache.
     */
    internal fun utf8Copy(ctx: Context, f: File): File {
        val bytes = f.readBytes()
        if (isUtf8(bytes)) return f
        val text = String(bytes, Charset.forName("windows-1252"))
        val key = MessageDigest.getInstance("SHA-1").digest(f.absolutePath.toByteArray()).joinToString("") { "%02x".format(it) }
        val dir = File(ctx.cacheDir, "subs").apply { mkdirs() }
        return File(dir, "$key.${f.extension.lowercase()}").apply { writeText(text, Charsets.UTF_8) }
    }

    internal fun isUtf8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
    }
}
