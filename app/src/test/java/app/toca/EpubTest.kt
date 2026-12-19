package app.toca

import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun makeEpub(dir: File): File {
    val f = File(dir, "livro.epub")
    ZipOutputStream(f.outputStream()).use { z ->
        fun add(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
        add("mimetype", "application/epub+zip")
        add("META-INF/container.xml", """<?xml version="1.0"?><container><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
        add("OEBPS/content.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:title>Dom Casmurro &amp; Cia</dc:title><dc:creator>Machado de Assis</dc:creator><dc:language>pt-BR</dc:language></metadata>
            <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="c1" href="text/cap%201.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="text/cap2.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
        add("OEBPS/nav.xhtml", """<html xmlns:epub="x"><body><nav epub:type="toc"><ol><li><a href="text/cap%201.xhtml">Do título</a></li><li><a href="text/cap2.xhtml#a">Do livro</a></li></ol></nav></body></html>""")
        add("OEBPS/text/cap 1.xhtml", """<html><head><title>x</title><style>p{color:red}</style></head><body><h1>Capítulo I</h1><p>Uma noite destas, vindo da cidade para o Engenho Novo.</p><p>Encontrei no trem&nbsp;um rapaz.</p></body></html>""")
        add("OEBPS/text/cap2.xhtml", """<html><body><div>Texto <b>do</b> segundo.<br/>Outra linha.</div></body></html>""")
    }
    return f
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class EpubTest {
    @Test fun parsesMetadataTocAndText() {
        val dir = createTempDir()
        val book = EpubBook.open(makeEpub(dir))
        assertEquals("Dom Casmurro & Cia", book.title)
        assertEquals("Machado de Assis", book.author)
        assertEquals("pt-BR", book.language)
        assertEquals(listOf("Do título", "Do livro"), book.chapters.map { it.title })
        val p1 = book.paragraphs(0)
        assertEquals(3, p1.size)
        assertEquals("Capítulo I", p1[0])
        assertTrue(p1[2].contains("trem um rapaz"))
        assertTrue(p1.none { it.contains("color:red") })
        assertEquals(listOf("Texto do segundo.", "Outra linha."), book.paragraphs(1))
    }

    @Test fun importOpensReaderAndBooksScreens() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val file = makeEpub(createTempDir())
        val b = BookStore.import(app, android.net.Uri.fromFile(file))
        assertEquals("Dom Casmurro & Cia", b.title)
        assertEquals(1, BookStore.all(app).size)
        assertEquals(b.id, BookStore.import(app, android.net.Uri.fromFile(file)).id)   // sem duplicar

        val books = Robolectric.buildActivity(BooksActivity::class.java).create().start().resume().get()
        assertEquals(View.GONE, books.findViewById<View>(R.id.empty).visibility)

        val reader = Robolectric.buildActivity(
            ReaderActivity::class.java, android.content.Intent(app, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, b.id),
        ).create().get()
        assertNotNull(reader.findViewById<View>(R.id.play))
        val deadline = System.currentTimeMillis() + 5000
        while (ReaderState.book == null && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals(b.id, ReaderState.book?.id)
        assertEquals(3, ReaderState.paragraphs.size)
    }

    @Test fun homeInflates() {
        val a = Robolectric.buildActivity(HomeActivity::class.java).create().get()
        assertNotNull(a.findViewById<View>(R.id.list))
    }

    @Test fun readerServiceCreates() {
        Robolectric.buildService(ReaderService::class.java).create().get()
    }
}
