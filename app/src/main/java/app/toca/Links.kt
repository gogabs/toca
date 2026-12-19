package app.toca

import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

sealed class Link {
    data class YouTube(val videoId: String?, val playlistId: String?) : Link()
    data class PeerTube(val host: String, val id: String) : Link()
}

object Links {
    private val urlRegex = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val idRegex = Regex("^[A-Za-z0-9_-]{6,}$")

    fun isYouTube(url: String): Boolean {
        val h = try { Uri.parse(url).host?.lowercase()?.removePrefix("www.") } catch (_: Exception) { null } ?: return false
        return h == "youtu.be" || h == "youtube.com" || h.endsWith(".youtube.com") || h == "youtube-nocookie.com" ||
            h.endsWith(".youtube-nocookie.com")
    }

    fun findUrl(text: String?): String? = text?.let { urlRegex.find(it)?.value?.trimEnd('.', ',', ')') }

    fun parse(text: String?): Link? {
        val raw = findUrl(text) ?: return null
        val uri = try { Uri.parse(raw) } catch (_: Exception) { return null }
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        val segs = uri.pathSegments

        val yt = host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com"
        if (yt) {
            val list = uri.getQueryParameter("list")?.takeIf { idRegex.matches(it) }
            val id = when {
                host == "youtu.be" -> segs.firstOrNull()
                uri.getQueryParameter("v") != null -> uri.getQueryParameter("v")
                segs.size >= 2 && segs[0] in setOf("shorts", "embed", "live", "v") -> segs[1]
                else -> null
            }?.takeIf { idRegex.matches(it) }
            return if (id != null || list != null) Link.YouTube(id, list) else null
        }

        // PeerTube: /w/<id>, /videos/watch/<id>, /videos/embed/<id>
        val id = when {
            segs.size >= 2 && segs[0] == "w" && segs[1] != "p" -> segs[1]
            segs.size >= 3 && segs[0] == "videos" && (segs[1] == "watch" || segs[1] == "embed") -> segs[2]
            else -> null
        }?.takeIf { idRegex.matches(it) }
        return if (id != null) Link.PeerTube(uri.host!!, id) else null
    }

    /** Busca os dados do vídeo na API pública do PeerTube. Chamar fora da thread principal. */
    fun fetchPeerTube(link: Link.PeerTube): Track? {
        val conn = URL("https://${link.host}/api/v1/videos/${link.id}").openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "Toca/1.0")
        try {
            if (conn.responseCode != 200) return null
            val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val streamUrl = pickStream(o) ?: return null
            val channel = o.optJSONObject("channel")?.optString("displayName").orEmpty()
                .ifBlank { o.optJSONObject("account")?.optString("displayName").orEmpty() }
            return Track(
                id = 0, uri = Uri.parse(streamUrl), title = o.optString("name").ifBlank { link.id },
                artist = channel, album = link.host, albumId = 0,
                durationMs = o.optLong("duration", 0) * 1000, folder = "", displayName = o.optString("name"),
                trackNo = 0, isVideo = true,
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun pickStream(o: JSONObject): String? {
        // 1) arquivos MP4 diretos: o maior até 720p
        val files = o.optJSONArray("files")
        var best: Pair<Int, String>? = null
        var smallest: Pair<Int, String>? = null
        if (files != null) for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val url = f.optString("fileUrl").takeIf { it.startsWith("http") } ?: continue
            val res = f.optJSONObject("resolution")?.optInt("id", 0) ?: 0
            if (res in 1..720 && (best == null || res > best.first)) best = res to url
            if (smallest == null || res < smallest.first) smallest = res to url
        }
        best?.let { return it.second }
        // 2) HLS
        val pls = o.optJSONArray("streamingPlaylists")
        if (pls != null) for (i in 0 until pls.length()) {
            val u = pls.optJSONObject(i)?.optString("playlistUrl")
            if (!u.isNullOrBlank()) return u
        }
        return smallest?.second
    }
}
