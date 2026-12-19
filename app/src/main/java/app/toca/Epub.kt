package app.toca

import android.text.Html
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile

/** Leitor mínimo de EPUB: lê metadados, ordem de leitura (spine), sumário e extrai o texto dos capítulos. */
class EpubBook private constructor(
    val file: File,
    val title: String,
    val author: String,
    val language: String,
    val chapters: List<Chapter>,
) {
    data class Chapter(val title: String, val path: String)

    fun paragraphs(index: Int): List<String> {
        val ch = chapters.getOrNull(index) ?: return emptyList()
        return try {
            ZipFile(file).use { z ->
                val e = z.getEntry(ch.path) ?: return emptyList()
                paragraphsFromHtml(z.getInputStream(e).readBytes().toString(Charsets.UTF_8))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private val OPTS = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        private val ATTR = Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

        private fun attrs(tag: String): Map<String, String> =
            ATTR.findAll(tag).associate { it.groupValues[1].lowercase() to (it.groupValues[2].ifEmpty { it.groupValues[3] }) }

        private fun plain(s: String): String =
            Html.fromHtml(s.replace(Regex("<[^>]+>"), " "), Html.FROM_HTML_MODE_LEGACY).toString()
                .replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

        private fun resolve(baseDir: String, rel: String): String {
            val decoded = try { URLDecoder.decode(rel.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { rel }
            val parts = ArrayList<String>()
            val all = (if (decoded.startsWith("/")) decoded.removePrefix("/") else (if (baseDir.isEmpty()) decoded else "$baseDir/$decoded")).split('/')
            for (p in all) when (p) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts += p
            }
            return parts.joinToString("/")
        }

        private fun dirOf(path: String) = path.substringBeforeLast('/', "")

        fun paragraphsFromHtml(html: String): List<String> {
            var s = html
            Regex("<body[^>]*>(.*)</body>", OPTS).find(s)?.let { s = it.groupValues[1] }
            s = s.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), " ")
            s = s.replace(Regex("<(script|style|svg|head)\\b.*?</\\1>", OPTS), " ")
            s = s.replace(Regex("</(p|div|h[1-6]|li|tr|blockquote|section|article|figcaption|dt|dd|pre|table)>|<br\\s*/?>|<hr\\s*/?>", RegexOption.IGNORE_CASE), "\uE000")
            val text = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().replace("\uFFFC", "")
            return text.split('\uE000', '\n')
                .map { it.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim() }
                .filter { p -> p.any { it.isLetterOrDigit() } }
        }

        fun open(file: File): EpubBook {
            ZipFile(file).use { z ->
                fun read(path: String): String? =
                    z.getEntry(path)?.let { z.getInputStream(it).readBytes().toString(Charsets.UTF_8) }

                val container = read("META-INF/container.xml") ?: throw IllegalArgumentException("Não é um EPUB válido")
                val opfPath = Regex("full-path\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .find(container)?.groupValues?.get(1) ?: throw IllegalArgumentException("EPUB sem pacote OPF")
                val opf = read(opfPath) ?: throw IllegalArgumentException("EPUB sem pacote OPF")
                val base = dirOf(opfPath)

                fun meta(name: String) = Regex("<(?:dc:)?$name\\b[^>]*>(.*?)</(?:dc:)?$name>", OPTS).find(opf)?.groupValues?.get(1)?.let(::plain).orEmpty()
                val title = meta("title").ifBlank { file.nameWithoutExtension }
                val author = meta("creator")
                val language = meta("language")

                class Item(val href: String, val type: String, val props: String)
                val manifest = HashMap<String, Item>()
                Regex("<item\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).forEach {
                    val a = attrs(it.value)
                    val id = a["id"] ?: return@forEach
                    manifest[id] = Item(a["href"].orEmpty(), a["media-type"].orEmpty(), a["properties"].orEmpty())
                }
                val spineTag = Regex("<spine\\b[^>]*>", RegexOption.IGNORE_CASE).find(opf)?.value.orEmpty()
                val spineToc = attrs(spineTag)["toc"]
                val spineIds = Regex("<itemref\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).mapNotNull { attrs(it.value)["idref"] }.toList()

                // Sumário: nav (EPUB3) ou NCX (EPUB2)
                val toc = LinkedHashMap<String, String>()
                manifest.values.firstOrNull { "nav" in it.props.split(' ') }?.let { nav ->
                    val p = resolve(base, nav.href)
                    read(p)?.let { html ->
                        val section = Regex("<nav\\b[^>]*type\\s*=\\s*[\"']toc[\"'][^>]*>(.*?)</nav>", OPTS).find(html)?.groupValues?.get(1) ?: html
                        Regex("<a\\b[^>]*href\\s*=\\s*[\"']([^\"']*)[\"'][^>]*>(.*?)</a>", OPTS).findAll(section).forEach { m ->
                            val key = resolve(dirOf(p), m.groupValues[1].substringBefore('#'))
                            val t = plain(m.groupValues[2])
                            if (t.isNotBlank() && key !in toc) toc[key] = t
                        }
                    }
                }
                if (toc.isEmpty()) {
                    val ncx = manifest[spineToc] ?: manifest.values.firstOrNull { it.type == "application/x-dtbncx+xml" }
                    if (ncx != null) {
                        val p = resolve(base, ncx.href)
                        read(p)?.let { xml ->
                            Regex("<navPoint\\b.*?<text>(.*?)</text>.*?<content[^>]*src\\s*=\\s*[\"']([^\"']*)[\"']", OPTS).findAll(xml).forEach { m ->
                                val key = resolve(dirOf(p), m.groupValues[2].substringBefore('#'))
                                val t = plain(m.groupValues[1])
                                if (t.isNotBlank() && key !in toc) toc[key] = t
                            }
                        }
                    }
                }

                val chapters = ArrayList<Chapter>()
                for (id in spineIds) {
                    val it = manifest[id] ?: continue
                    if (!(it.type.contains("html") || it.type.contains("xml") && !it.type.contains("ncx"))) continue
                    val path = resolve(base, it.href)
                    if (z.getEntry(path) == null) continue
                    chapters += Chapter(toc[path] ?: "Parte ${chapters.size + 1}", path)
                }
                if (chapters.isEmpty()) throw IllegalArgumentException("EPUB sem capítulos")
                return EpubBook(file, title, author, language, chapters)
            }
        }
    }
}
