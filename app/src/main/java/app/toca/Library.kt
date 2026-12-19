package app.toca

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import java.io.File

/** Lê as músicas e vídeos do MediaStore (e monta faixas a partir de URIs avulsas). */
object Library {
    private const val TAG = "Library"
    private const val UNKNOWN = "<unknown>"

    fun load(ctx: Context): List<Track> {
        val out = ArrayList<Track>()
        try { out += queryAudio(ctx.contentResolver) } catch (e: Exception) { Log.w(TAG, "audio query failed", e) }
        try { out += queryVideo(ctx.contentResolver) } catch (e: Exception) { Log.w(TAG, "video query failed", e) }
        return out
    }

    private fun queryAudio(cr: ContentResolver): List<Track> {
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM,
        )
        val list = ArrayList<Track>()
        cr.query(base, proj, null, null, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iData = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val iTrack = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val iRing = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_RINGTONE)
            val iNotif = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_NOTIFICATION)
            val iAlarm = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_ALARM)
            while (c.moveToNext()) {
                try {
                    if (c.getInt(iRing) != 0 || c.getInt(iNotif) != 0 || c.getInt(iAlarm) != 0) continue
                    if (isNoise(c.str(iData))) continue
                    val id = c.getLong(iId)
                    val name = c.str(iName)
                    val title = c.str(iTitle).takeUnless { it.isBlank() || it == UNKNOWN } ?: stripExt(name)
                    list += Track(
                        id = id,
                        uri = ContentUris.withAppendedId(base, id),
                        title = title.ifBlank { "Sem título" },
                        artist = c.str(iArtist).takeUnless { it == UNKNOWN } ?: "",
                        album = c.str(iAlbum).takeUnless { it == UNKNOWN } ?: "",
                        albumId = c.getLong(iAlbumId),
                        durationMs = c.getLong(iDur).coerceAtLeast(0),
                        folder = parentOf(c.str(iData)),
                        displayName = name,
                        trackNo = c.getInt(iTrack),
                        isVideo = false,
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "skip audio row", e)
                }
            }
        }
        return list
    }

    private fun queryVideo(cr: ContentResolver): List<Track> {
        val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DISPLAY_NAME,
        )
        val list = ArrayList<Track>()
        cr.query(base, proj, null, null, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val iData = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
            val iName = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            while (c.moveToNext()) {
                try {
                    if (isNoise(c.str(iData))) continue
                    val id = c.getLong(iId)
                    val name = c.str(iName)
                    val title = c.str(iTitle).takeUnless { it.isBlank() } ?: stripExt(name)
                    list += Track(
                        id = id,
                        uri = ContentUris.withAppendedId(base, id),
                        title = title.ifBlank { "Sem título" },
                        artist = "",
                        album = "",
                        albumId = 0,
                        durationMs = c.getLong(iDur).coerceAtLeast(0),
                        folder = parentOf(c.str(iData)),
                        displayName = name,
                        trackNo = 0,
                        isVideo = true,
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "skip video row", e)
                }
            }
        }
        return list
    }

    /** Monta uma faixa a partir de um URI qualquer (arquivo aberto de outro app / seletor de arquivos). */
    fun fromUri(ctx: Context, uri: Uri, mimeHint: String? = null): Track {
        var name: String? = null
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        } catch (_: Exception) {
        }
        val display = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Arquivo"
        val mime = mimeHint ?: try { ctx.contentResolver.getType(uri) } catch (_: Exception) { null }
        val video = mime?.startsWith("video/") == true
        return Track(
            id = 0, uri = uri, title = stripExt(display).ifBlank { display }, artist = "", album = "",
            albumId = 0, durationMs = 0, folder = "", displayName = display, trackNo = 0, isVideo = video,
        )
    }

    private val NOISE_MARKERS = listOf(
        "/whatsapp", "/cheogram", "/conversations", "/signal/", "/samsung/", "/system/media/audio", "/ringtones/", "/notifications/", "/alarms/", "/android/media/", "/android/data/",
        "/telegram/telegram audio", "/voice notes", "/voice recorder",
    )

    /** Áudios que não são "música": mensagens de voz, toques, notificações, alarmes, mídia de apps. */
    fun isNoise(path: String): Boolean {
        if (path.isBlank()) return false
        val p = path.lowercase()
        return NOISE_MARKERS.any { p.contains(it) }
    }

    private fun Cursor.str(i: Int): String = if (isNull(i)) "" else getString(i) ?: ""

    private fun stripExt(n: String): String {
        val i = n.lastIndexOf('.')
        return if (i > 0) n.substring(0, i) else n
    }

    private fun parentOf(path: String): String {
        if (path.isBlank()) return ""
        return File(path).parent ?: ""
    }

    /** Nome curto da pasta para mostrar na lista. */
    fun prettyFolder(path: String): String {
        if (path.isBlank()) return ""
        return path.removePrefix("/storage/emulated/0/").removePrefix("/sdcard/")
    }

    val MEDIA_EXTS = setOf(
        "mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "wav", "wma", "mka", "ape", "alac", "aiff", "aif", "amr", "mid", "midi",
        "mp4", "mkv", "webm", "3gp", "avi", "mov", "m4v", "ts",
    )
}
