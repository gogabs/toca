package app.toca

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Atualizador baseado nos Releases do GitHub (o CI publica um release a cada push na main). */
object Updater {
    const val REPO = "gogabs/toca"
    private const val PREFS = "updater"

    data class Update(val versionCode: Long, val name: String, val notes: String, val assetUrl: String, val size: Long)

    class UpdateException(message: String) : Exception(message)

    fun token(ctx: Context): String = ctx.getSharedPreferences(PREFS, 0).getString("token", "").orEmpty()
    fun setToken(ctx: Context, t: String) = ctx.getSharedPreferences(PREFS, 0).edit().putString("token", t.trim()).apply()
    fun lastCheck(ctx: Context): Long = ctx.getSharedPreferences(PREFS, 0).getLong("last", 0)
    fun markChecked(ctx: Context) = ctx.getSharedPreferences(PREFS, 0).edit().putLong("last", System.currentTimeMillis()).apply()

    fun currentVersionCode(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    private fun open(url: String, accept: String, token: String?, follow: Boolean = true): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = follow
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("User-Agent", "Toca-Updater")
        if (!token.isNullOrBlank()) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    /** Devolve a atualização se houver uma versão mais nova; null se já está em dia. Chamar fora da thread principal. */
    fun check(ctx: Context): Update? {
        val tk = token(ctx)
        val c = open("https://api.github.com/repos/$REPO/releases/latest", "application/vnd.github+json", tk)
        try {
            when (c.responseCode) {
                200 -> {}
                404 -> throw UpdateException(
                    if (tk.isBlank()) "Não achei releases. Se o repositório é privado, configure o token do GitHub."
                    else "Não achei nenhum release ainda.",
                )
                401, 403 -> throw UpdateException("O GitHub recusou o acesso. Confira o token.")
                else -> throw UpdateException("Erro do GitHub: ${c.responseCode}")
            }
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val code = o.optString("tag_name").removePrefix("v").toLongOrNull() ?: return null
            if (code <= currentVersionCode(ctx)) return null
            val assets = o.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) {
                    return Update(code, o.optString("name", "v$code"), o.optString("body"), a.getString("url"), a.optLong("size"))
                }
            }
            return null
        } finally {
            c.disconnect()
        }
    }

    /** Baixa o APK pra cache. Repositório privado exige redirecionar manualmente (sem mandar o token pro CDN). */
    fun download(ctx: Context, up: Update, onProgress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "Toca-${up.versionCode}.apk")
        var c = open(up.assetUrl, "application/octet-stream", token(ctx), follow = false)
        var hops = 0
        while (c.responseCode in 301..303 || c.responseCode == 307 || c.responseCode == 308) {
            val loc = c.getHeaderField("Location") ?: throw UpdateException("Redirecionamento inválido")
            c.disconnect()
            c = open(loc, "application/octet-stream", null, follow = true)
            if (++hops > 5) throw UpdateException("Redirecionamentos demais")
        }
        try {
            if (c.responseCode != 200) throw UpdateException("Falha no download: ${c.responseCode}")
            val total = if (c.contentLengthLong > 0) c.contentLengthLong else up.size
            var done = 0L
            var last = -1
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != last) { last = p; onProgress(p) }
                        }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return out
    }

    /** Abre o instalador do Android. Retorna false se precisou mandar o usuário liberar "instalar apps desconhecidos". */
    fun install(ctx: Context, apk: File): Boolean {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }
}
