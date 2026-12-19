package app.toca

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

/** Conexão única com o serviço de reprodução. */
object PlayerClient {
    private var future: ListenableFuture<MediaController>? = null

    fun get(ctx: Context, onReady: (MediaController) -> Unit) {
        val app = ctx.applicationContext
        val current = future
        val usable = current != null &&
            (!current.isDone || runCatching { current.get().isConnected }.getOrDefault(false))
        val f = if (usable) current!! else {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            MediaController.Builder(app, token).buildAsync().also { future = it }
        }
        f.addListener({
            val c = runCatching { f.get() }.getOrNull()
            if (c != null) onReady(c)
        }, ContextCompat.getMainExecutor(app))
    }
}
