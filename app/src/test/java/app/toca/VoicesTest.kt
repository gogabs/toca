package app.toca

import android.widget.LinearLayout
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class VoicesUnitTest {
    @Test fun splitsIntoSentencePieces() {
        val text = "Primeira frase curta. Segunda frase! Terceira? " + "Uma frase bem comprida que continua. ".repeat(10)
        val p = NeuralSpeaker.pieces(text, shortFirst = true)
        assertTrue(p.first().length <= 80)
        assertTrue(p.drop(1).all { it.length <= 220 })
        assertEquals(text.trim().replace(Regex("\\s+"), " "), p.joinToString(" "))
        assertTrue(NeuralSpeaker.pieces("  * * *  ", true).isEmpty())
        assertEquals(listOf("Oi."), NeuralSpeaker.pieces("Oi.", false))
    }

    @Test fun parsesSavedVoice() {
        val v = NeuralVoice.parse("neural:kokoro:43")!!
        assertEquals("kokoro", v.model.id)
        assertEquals("Kokoro · Alex", v.label)
        assertEquals("neural:kokoro:43", v.key)
        assertNull(NeuralVoice.parse("pt-br-x-abc-local"))
        assertNull(NeuralVoice.parse("neural:nao-existe:0"))
        assertNull(NeuralVoice.parse(""))
    }

    @Test fun catalogIsConsistent() {
        assertEquals(VoiceCatalog.models.size, VoiceCatalog.models.map { it.id }.toSet().size)
        VoiceCatalog.models.forEach {
            assertTrue(it.voices.isNotEmpty())
            assertFalse(it.id.contains(':'))
            assertTrue(it.url.endsWith(".tar.bz2"))
        }
    }

    @Test fun extractsTarBz2WithoutTopFolderOrEscapes() {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(bytes)).use { tar ->
            fun file(name: String, body: String) {
                val data = body.toByteArray()
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = data.size.toLong() })
                tar.write(data)
                tar.closeArchiveEntry()
            }
            tar.putArchiveEntry(TarArchiveEntry("modelo/")); tar.closeArchiveEntry()
            file("modelo/tokens.txt", "a 1")
            file("modelo/espeak-ng-data/pt_dict", "x")
            file("modelo/test_wavs/0.wav", "w")
            file("modelo/../../fora.txt", "mal")
        }
        val dir = Files.createTempDirectory("voz").toFile()
        val dest = java.io.File(dir, "dest").apply { mkdirs() }
        VoiceStore.extract(ByteArrayInputStream(bytes.toByteArray()), dest)
        assertEquals("a 1", java.io.File(dest, "tokens.txt").readText())
        assertTrue(java.io.File(dest, "espeak-ng-data/pt_dict").exists())
        assertFalse(java.io.File(dest, "test_wavs").exists())
        assertFalse(java.io.File(dir, "fora.txt").exists())
        assertFalse(java.io.File(dir.parentFile, "fora.txt").exists())
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class VoicesScreenTest {
    @Test fun voicesScreenListsCatalog() {
        val a = Robolectric.buildActivity(VoicesActivity::class.java).setup().get()
        val container = a.findViewById<LinearLayout>(R.id.models)
        assertEquals(VoiceCatalog.models.size + 1, container.childCount)   // + texto de introdução
    }
}
