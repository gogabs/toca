package app.toca

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class SubtitlesUnitTest {
    @Test fun findsSiblingSubtitles() {
        val names = listOf("Filme.mkv", "Filme.en.srt", "Filme.SRT", "Filme.pt-BR.srt", "Filme 2.srt", "Filme.nfo", "Outro.srt", "Filme.a.b.srt")
        val c = Subtitles.candidates("Filme.mkv", names)
        assertEquals(listOf("Filme.SRT", "Filme.pt-BR.srt", "Filme.en.srt"), c.map { it.name })
        assertEquals("pt-BR", c[1].language)
        assertTrue(Subtitles.candidates("musica.flac", listOf("musica.vtt"))[0].language == null)
        assertTrue(Subtitles.candidates("x.mp3", listOf("y.srt")).isEmpty())
    }

    @Test fun detectsUtf8() {
        assertTrue(Subtitles.isUtf8("ação".toByteArray(Charsets.UTF_8)))
        assertFalse(Subtitles.isUtf8("ação".toByteArray(charset("windows-1252"))))
    }
}

private fun writeWav(f: File, seconds: Int, rate: Int = 8000) {
    val n = seconds * rate
    val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVE".toByteArray())
    b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
    b.put("data".toByteArray()).putInt(n * 2)
    f.writeBytes(b.array())
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class SubtitlesPlaybackTest {
    @Test fun attachesLatin1SrtAndPlayerEmitsCues() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val dir = Files.createTempDirectory("subs").toFile()
        val audio = File(dir, "musica.wav").also { writeWav(it, 3) }
        File(dir, "musica.srt").writeBytes(
            "1\r\n00:00:00,200 --> 00:00:01,500\r\nOlá, coração!\r\n\r\n2\r\n00:00:01,800 --> 00:00:02,600\r\n<i>Até já</i>\r\n".toByteArray(charset("windows-1252")),
        )
        val item = MediaItem.Builder().setMediaId(Uri.fromFile(audio).toString()).setUri(Uri.fromFile(audio)).build()
        val withSubs = Subtitles.attach(ctx, listOf(item)).single()
        val sub = withSubs.localConfiguration!!.subtitleConfigurations.single()
        assertEquals(MimeTypes.APPLICATION_SUBRIP, sub.mimeType)

        val player = androidx.media3.test.utils.TestExoPlayerBuilder(ctx).setRenderersFactory(androidx.media3.exoplayer.DefaultRenderersFactory(ctx)).build()
        val seen = ArrayList<String>()
        player.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                val t = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n")
                if (t.isNotBlank()) seen += t
            }
        })
        player.setMediaItem(withSubs)
        player.prepare()
        TestPlayerRunHelper.run(player).untilState(Player.STATE_READY)
        val atCue = ArrayList<String>()
        for (ms in longArrayOf(1000, 2200)) {
            TestPlayerRunHelper.playUntilPosition(player, 0, ms)
            atCue += player.currentCues.cues.mapNotNull { it.text?.toString() }.joinToString("\n")
        }
        assertEquals(listOf("Olá, coração!", "Até já"), atCue)
        player.release()
        assertEquals(listOf("Olá, coração!", "Até já"), seen)
    }
}
