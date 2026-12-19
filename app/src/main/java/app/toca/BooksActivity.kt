package app.toca

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BooksActivity : AppCompatActivity() {
    private lateinit var adapter: RowAdapter
    private lateinit var empty: View

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importAndOpen(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_books)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        empty = findViewById(R.id.empty)
        adapter = RowAdapter(::open, ::confirmRemove)
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@BooksActivity)
            adapter = this@BooksActivity.adapter
            itemAnimator = null
        }
        findViewById<View>(R.id.add).setOnClickListener { pick.launch(arrayOf("application/epub+zip", "application/octet-stream", "*/*")) }
        if (savedInstanceState == null && intent?.action == Intent.ACTION_VIEW) intent.data?.let { importAndOpen(it) }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val books = BookStore.all(this).sortedByDescending { it.lastOpen }
        adapter.submitList(books.map { b ->
            val prog = getString(R.string.books_progress, b.chapter + 1, b.chapters)
            val sub = listOf(b.author, prog).filter { it.isNotBlank() }.joinToString(" · ")
            Row("book:${b.id}", b.title, sub, "${b.title}, $sub", R.drawable.ic_book, null, b.id)
        })
        empty.visibility = if (books.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun open(row: Row) {
        startActivity(Intent(this, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, row.groupKey))
    }

    private fun confirmRemove(row: Row) {
        AlertDialog.Builder(this)
            .setTitle(R.string.books_remove_title)
            .setMessage(row.title)
            .setPositiveButton(R.string.books_remove) { _, _ ->
                row.groupKey?.let { BookStore.remove(this, it) }
                if (ReaderState.book?.id == row.groupKey) { ReaderState.book = null; ReaderState.epub = null }
                refresh()
            }
            .setNegativeButton(R.string.link_cancel, null)
            .show()
    }

    private fun importAndOpen(uri: Uri) {
        Toast.makeText(this, R.string.books_importing, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { BookStore.import(applicationContext, uri) } }
            r.onSuccess { b ->
                refresh()
                startActivity(Intent(this@BooksActivity, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, b.id))
            }
            r.onFailure { Toast.makeText(this@BooksActivity, R.string.books_import_failed, Toast.LENGTH_LONG).show() }
        }
    }
}
