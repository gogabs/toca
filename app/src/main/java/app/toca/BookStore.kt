package app.toca

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Book(
    val id: String,
    val title: String,
    val author: String,
    val language: String,
    val path: String,
    val chapters: Int,
    val chapter: Int,
    val para: Int,
    val lastOpen: Long,
)

/** Biblioteca de livros: cópias dos EPUBs em filesDir/books e metadados/posição nas preferências. */
object BookStore {
    private const val PREFS = "books"
    private val lock = Any()

    fun all(ctx: Context): List<Book> = synchronized(lock) {
        val raw = ctx.getSharedPreferences(PREFS, 0).getString("list", "[]") ?: "[]"
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Book(
                o.getString("id"), o.optString("title"), o.optString("author"), o.optString("lang"), o.getString("path"),
                o.optInt("chapters"), o.optInt("chapter"), o.optInt("para"), o.optLong("lastOpen"),
            )
        }
    }

    private fun write(ctx: Context, list: List<Book>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("title", it.title).put("author", it.author).put("lang", it.language)
                    .put("path", it.path).put("chapters", it.chapters).put("chapter", it.chapter).put("para", it.para)
                    .put("lastOpen", it.lastOpen),
            )
        }
        ctx.getSharedPreferences(PREFS, 0).edit().putString("list", arr.toString()).apply()
    }

    fun get(ctx: Context, id: String): Book? = all(ctx).firstOrNull { it.id == id }

    fun lastRead(ctx: Context): Book? = all(ctx).filter { it.lastOpen > 0 }.maxByOrNull { it.lastOpen }

    /** Copia o EPUB para o armazenamento do app e registra. Chamar fora da thread principal. */
    fun import(ctx: Context, uri: Uri): Book {
        val dir = File(ctx.filesDir, "books").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val dest = File(dir, "$id.epub")
        try {
            ctx.contentResolver.openInputStream(uri)!!.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
            val epub = EpubBook.open(dest)
            synchronized(lock) {
                val list = all(ctx)
                list.firstOrNull { it.title == epub.title && it.author == epub.author }?.let {
                    dest.delete()
                    return it
                }
                val b = Book(id, epub.title, epub.author, epub.language, dest.absolutePath, epub.chapters.size, 0, 0, 0)
                write(ctx, list + b)
                return b
            }
        } catch (t: Throwable) {
            dest.delete()
            throw t
        }
    }

    fun remove(ctx: Context, id: String) = synchronized(lock) {
        val list = all(ctx)
        list.firstOrNull { it.id == id }?.let { File(it.path).delete() }
        write(ctx, list.filter { it.id != id })
    }

    fun savePosition(ctx: Context, id: String, chapter: Int, para: Int) = synchronized(lock) {
        write(ctx, all(ctx).map { if (it.id == id) it.copy(chapter = chapter, para = para, lastOpen = System.currentTimeMillis()) else it })
    }
}
