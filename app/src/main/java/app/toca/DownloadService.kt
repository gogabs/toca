package app.toca

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.Executors

/** Baixa um link com o yt-dlp e salva o resultado na biblioteca (Música/Toca ou Filmes/Toca). */
class DownloadService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelled = true
                try { YoutubeDL.getInstance().destroyProcessById(PROCESS_ID) } catch (_: Throwable) {}
                return START_NOT_STICKY
            }
            ACTION_UPDATE -> { startFg(getString(R.string.dl_updating)); worker.execute { runUpdate() }; return START_NOT_STICKY }
        }
        val url = intent?.getStringExtra(EXTRA_URL)
        if (url == null || DownloadState.running) { if (!DownloadState.running) stopSelf(); return START_NOT_STICKY }
        val mode = intent.getStringExtra(EXTRA_MODE) ?: "audio"
        val fmt = intent.getStringExtra(EXTRA_FORMAT) ?: "flac"
        val playlist = intent.getBooleanExtra(EXTRA_PLAYLIST, false)
        cancelled = false
        DownloadState.update(running = true, status = getString(R.string.dl_preparing), progress = -1)
        startFg(getString(R.string.dl_preparing))
        worker.execute { runDownload(url, mode, fmt, playlist) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    // ---- Execução ----------------------------------------------------------------------

    private fun initTools() {
        YoutubeDL.getInstance().init(applicationContext)
        FFmpeg.getInstance().init(applicationContext)
    }

    private fun runUpdate() {
        DownloadState.update(running = true, status = getString(R.string.dl_updating), progress = -1)
        try {
            initTools()
            YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
            finish(getString(R.string.dl_updated))
        } catch (t: Throwable) {
            finish(getString(R.string.dl_failed, shortError(t)))
        }
    }

    private fun runDownload(url: String, mode: String, fmt: String, playlist: Boolean) {
        val work = File(getExternalFilesDir(null) ?: filesDir, "dl").apply { deleteRecursively(); mkdirs() }
        val startedAt = System.currentTimeMillis()
        try {
            initTools()
            val req = YoutubeDLRequest(url)
            req.addOption("-o", File(work, "%(title)s.%(ext)s").absolutePath)
            req.addOption("--trim-filenames", "120")
            req.addOption("--no-mtime")
            req.addOption(if (playlist) "--yes-playlist" else "--no-playlist")
            req.addOption("--embed-metadata")
            // Defesa extra: o app não suporta o YouTube.
            req.addOption("--use-extractors", "default,-youtube.*")
            if (mode == "audio") {
                req.addOption("-x")
                req.addOption("--audio-format", fmt)   // flac | mp3 | opus | best
                req.addOption("-f", "ba/b")
            } else {
                req.addOption("-f", "bv*+ba/b")
                req.addOption("--merge-output-format", "mp4/mkv")
            }
            var lastNotif = 0L
            YoutubeDL.getInstance().execute(req, PROCESS_ID) { progress, _, _ ->
                val p = progress.toInt().coerceIn(0, 100)
                val text = if (p >= 100) getString(R.string.dl_converting) else getString(R.string.dl_downloading, p)
                DownloadState.update(status = text, progress = if (p >= 100) -1 else p)
                val now = System.currentTimeMillis()
                if (now - lastNotif > 1500) { lastNotif = now; notify(text, p) }
            }
            if (cancelled) { finish(getString(R.string.dl_cancelled)); return }
            DownloadState.update(status = getString(R.string.dl_saving), progress = -1)
            val saved = importResults(work, startedAt)
            finish(if (saved > 0) getString(R.string.dl_done, saved) else getString(R.string.dl_failed, "nenhum arquivo foi gerado"))
        } catch (t: Throwable) {
            finish(if (cancelled) getString(R.string.dl_cancelled) else getString(R.string.dl_failed, shortError(t)))
        } finally {
            work.deleteRecursively()
        }
    }

    private fun importResults(dir: File, since: Long): Int {
        var n = 0
        dir.walkTopDown().filter { it.isFile && it.lastModified() >= since - 5000 }.forEach { f ->
            val ext = f.extension.lowercase()
            val mime = MIMES[ext] ?: return@forEach
            val video = mime.startsWith("video/")
            val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/Toca" else "Music/Toca")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val cr = contentResolver
            val uri = cr.insert(collection, values) ?: return@forEach
            try {
                cr.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                n++
            } catch (e: Exception) {
                cr.delete(uri, null, null)
            }
        }
        return n
    }

    private fun shortError(t: Throwable): String {
        val m = (t.message ?: t.javaClass.simpleName).trim().lines().lastOrNull { it.isNotBlank() } ?: "erro desconhecido"
        return m.take(200)
    }

    private fun finish(message: String) {
        DownloadState.libraryDirty = true
        DownloadState.update(running = false, status = message, progress = -1)
        stopForeground(STOP_FOREGROUND_REMOVE)
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(DONE_ID, build(message, -2, ongoing = false))
        stopSelf()
    }

    // ---- Notificação -------------------------------------------------------------------

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.dl_notif_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    private fun build(text: String, progress: Int, ongoing: Boolean = true): Notification {
        ensureChannel()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, DownloadActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.dl_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setAutoCancel(!ongoing)
        if (ongoing) {
            if (progress in 0..100) b.setProgress(100, progress, false) else b.setProgress(0, 0, true)
            b.addAction(
                0, getString(R.string.dl_cancel),
                PendingIntent.getService(
                    this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
        return b.build()
    }

    private fun startFg(text: String) {
        startForeground(NOTIF_ID, build(text, -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun notify(text: String, progress: Int) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(text, progress))
    }

    companion object {
        const val ACTION_CANCEL = "app.toca.DL_CANCEL"
        const val ACTION_UPDATE = "app.toca.DL_UPDATE"
        const val EXTRA_URL = "url"
        const val EXTRA_MODE = "mode"
        const val EXTRA_FORMAT = "format"
        const val EXTRA_PLAYLIST = "playlist"
        private const val PROCESS_ID = "toca-download"
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 42
        private const val DONE_ID = 43

        private val MIMES = mapOf(
            "flac" to "audio/flac", "mp3" to "audio/mpeg", "ogg" to "audio/ogg", "opus" to "audio/ogg",
            "oga" to "audio/ogg", "m4a" to "audio/mp4", "aac" to "audio/aac", "wav" to "audio/x-wav",
            "mka" to "audio/x-matroska", "webm" to "video/webm", "mp4" to "video/mp4", "mkv" to "video/x-matroska",
        )

        fun start(ctx: Context, url: String, mode: String, format: String, playlist: Boolean) {
            ctx.startForegroundService(
                Intent(ctx, DownloadService::class.java)
                    .putExtra(EXTRA_URL, url).putExtra(EXTRA_MODE, mode)
                    .putExtra(EXTRA_FORMAT, format).putExtra(EXTRA_PLAYLIST, playlist),
            )
        }
    }
}
