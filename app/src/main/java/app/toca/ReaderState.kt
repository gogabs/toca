package app.toca

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Estado de leitura compartilhado entre a tela do leitor e o serviço de voz. */
object ReaderState {
    @Volatile var book: Book? = null
    @Volatile var epub: EpubBook? = null
    @Volatile var chapter = 0
    @Volatile var paragraphs: List<String> = emptyList()
    @Volatile var para = 0
    @Volatile var version = 0            // muda quando a lista de parágrafos é trocada
    @Volatile var speaking = false
    @Volatile var rate = 1.0f
    @Volatile var sleepDeadline = 0L     // 0 = desligado, -1 = fim do capítulo, senão elapsedRealtime
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    fun notifyChanged() {
        main.post { listeners.forEach { it() } }
    }

    /** Abre o livro (bloqueante, chamar fora da thread principal). Mantém o estado se já está aberto. */
    @Synchronized
    fun open(b: Book) {
        if (book?.id == b.id && epub != null) return
        val e = EpubBook.open(File(b.path))
        epub = e
        book = b
        chapter = b.chapter.coerceIn(0, e.chapters.lastIndex)
        paragraphs = e.paragraphs(chapter)
        para = b.para.coerceIn(0, maxOf(0, paragraphs.size - 1))
        version++
        notifyChanged()
    }

    fun chapterCount() = epub?.chapters?.size ?: 0
    fun chapterTitle(i: Int = chapter) = epub?.chapters?.getOrNull(i)?.title.orEmpty()

    /** Troca de capítulo em segundo plano; [done] roda na thread principal. */
    fun goChapter(ctx: Context, index: Int, startPara: Int = 0, done: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        io.execute {
            val e = epub ?: return@execute
            val c = index.coerceIn(0, e.chapters.lastIndex)
            val ps = e.paragraphs(c)
            chapter = c
            paragraphs = ps
            para = startPara.coerceIn(0, maxOf(0, ps.size - 1))
            version++
            save(app)
            notifyChanged()
            done?.let { main.post(it) }
        }
    }

    fun save(ctx: Context) {
        book?.let { BookStore.savePosition(ctx.applicationContext, it.id, chapter, para) }
    }
}
