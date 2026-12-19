package app.toca

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** Estado do download atual, compartilhado entre o serviço e a tela. */
object DownloadState {
    @Volatile var running = false
    @Volatile var status = ""
    @Volatile var progress = -1      // 0..100, ou -1 se indeterminado
    @Volatile var libraryDirty = false
    private val main = Handler(Looper.getMainLooper())
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun update(running: Boolean = this.running, status: String = this.status, progress: Int = this.progress) {
        this.running = running
        this.status = status
        this.progress = progress
        main.post { listeners.forEach { it() } }
    }
}
