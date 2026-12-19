package app.toca

import android.content.Context
import java.text.Collator
import java.util.Locale

object Fmt {
    fun time(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }

    /** "3 minutos e 45 segundos" — pra leitores de tela. */
    fun spoken(ctx: Context, ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000).toInt()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        val r = ctx.resources
        val parts = ArrayList<String>()
        if (h > 0) parts += r.getQuantityString(R.plurals.n_hours, h, h)
        if (m > 0) parts += r.getQuantityString(R.plurals.n_minutes, m, m)
        if (s > 0 || parts.isEmpty()) parts += r.getQuantityString(R.plurals.n_seconds, s, s)
        return when (parts.size) {
            1 -> parts[0]
            2 -> ctx.getString(R.string.and_join, parts[0], parts[1])
            else -> ctx.getString(R.string.and_join, parts.subList(0, parts.size - 1).joinToString(", "), parts.last())
        }
    }

    private val collator: Collator = Collator.getInstance(Locale("pt", "BR")).apply { strength = Collator.PRIMARY }

    /** Ordem alfabética que entende acentos e números ("2" antes de "10"). */
    val natural: Comparator<String> = Comparator { a, b -> compareNatural(a, b) }

    private fun compareNatural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ie = i
                while (ie < a.length && a[ie].isDigit()) ie++
                var je = j
                while (je < b.length && b[je].isDigit()) je++
                val na = a.substring(i, ie).trimStart('0')
                val nb = b.substring(j, je).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ie
                j = je
            } else {
                var ie = i
                while (ie < a.length && !a[ie].isDigit()) ie++
                var je = j
                while (je < b.length && !b[je].isDigit()) je++
                val c = collator.compare(a.substring(i, ie), b.substring(j, je))
                if (c != 0) return c
                i = ie
                j = je
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
