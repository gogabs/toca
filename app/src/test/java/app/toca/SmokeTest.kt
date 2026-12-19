package app.toca

import android.Manifest
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class SmokeTest {

    @Test
    fun main_withoutPermission_showsGrantButton() {
        val a = Robolectric.buildActivity(MainActivity::class.java).create().get()
        assertNotNull(a.findViewById(R.id.list))
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.emptyScroll).visibility)
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.emptyGrant).visibility)
        assertTrue(a.findViewById<TextView>(R.id.emptyText).text.isNotBlank())
    }

    @Test
    fun main_withPermission_showsEmptyLibraryMessage() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
        val a = Robolectric.buildActivity(MainActivity::class.java).create().get()
        val deadline = System.currentTimeMillis() + 5000
        while (a.findViewById<View>(R.id.emptyScroll).visibility != View.VISIBLE && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertEquals(View.GONE, a.findViewById<View>(R.id.emptyGrant).visibility)
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.emptyPick).visibility)
    }

    @Test
    fun nowPlaying_portrait_inflates() {
        val a = Robolectric.buildActivity(NowPlayingActivity::class.java).create().get()
        assertNotNull(a.findViewById<SeekBar>(R.id.seek))
        assertNotNull(a.findViewById<View>(R.id.btnPlay))
        assertNotNull(a.findViewById<View>(R.id.video))
    }

    @Test
    @Config(qualifiers = "land")
    fun nowPlaying_landscape_inflates() {
        val a = Robolectric.buildActivity(NowPlayingActivity::class.java).create().get()
        assertNotNull(a.findViewById<SeekBar>(R.id.seek))
        assertNotNull(a.findViewById<View>(R.id.btnPlay))
    }

    @Test
    @Config(qualifiers = "night")
    fun main_darkTheme_inflates() {
        Robolectric.buildActivity(MainActivity::class.java).create().get()
    }

    @Test
    fun service_creates_evenWithoutNativeFfmpeg() {
        val s = Robolectric.buildService(PlaybackService::class.java).create().get()
        assertNotNull(s)
    }

    @Test
    fun naturalSort_ordersNumbersAndAccents() {
        val sorted = listOf("10 - b", "2 - a", "Éa", "a", "01 - z").sortedWith(Fmt.natural)
        assertEquals(listOf("01 - z", "2 - a", "10 - b", "a", "Éa"), sorted)
    }

    @Test
    fun time_formats() {
        assertEquals("0:00", Fmt.time(0))
        assertEquals("3:05", Fmt.time(185_000))
        assertEquals("1:02:03", Fmt.time(3_723_000))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class LinksTest {
    @Test fun youtubeForms() {
        assertEquals(Link.YouTube("dQw4w9WgXcQ", null), Links.parse("olha https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=3"))
        assertEquals(Link.YouTube("dQw4w9WgXcQ", null), Links.parse("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals(Link.YouTube("abcdefghijk", null), Links.parse("https://m.youtube.com/shorts/abcdefghijk"))
        assertEquals(Link.YouTube(null, "PLabc123456"), Links.parse("https://www.youtube.com/playlist?list=PLabc123456"))
    }
    @Test fun peertubeForms() {
        assertEquals(Link.PeerTube("tilvids.com", "abc123XYZ9"), Links.parse("https://tilvids.com/w/abc123XYZ9"))
        assertEquals(Link.PeerTube("peertube.tv", "0e3f6a9c-1111-2222-3333-444455556666"),
            Links.parse("https://peertube.tv/videos/watch/0e3f6a9c-1111-2222-3333-444455556666"))
    }
    @Test fun garbage() {
        assertEquals(null, Links.parse("oi tudo bem"))
        assertEquals(null, Links.parse("https://example.com/"))
    }
}

class NoiseTest {
    @Test fun filtersNonMusic() {
        assertTrue(Library.isNoise("/storage/emulated/0/WhatsApp/Media/WhatsApp Voice Notes/202501/PTT-1.opus"))
        assertTrue(Library.isNoise("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio/a.mp3"))
        assertTrue(Library.isNoise("/storage/emulated/0/Ringtones/toque.ogg"))
        assertTrue(Library.isNoise("/storage/emulated/0/Notifications/ping.ogg"))
        assertTrue(Library.isNoise("/storage/emulated/0/Cheogram/audio.ogg"))
        assertTrue(Library.isNoise("/storage/emulated/0/Samsung/Music/Over_the_Horizon.mp3"))
        assertTrue(Library.isNoise("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/v.mp4"))
        assertTrue(!Library.isNoise("/storage/emulated/0/Music/Album/01.flac"))
        assertTrue(!Library.isNoise("/storage/emulated/0/Download/musica.mp3"))
        assertTrue(!Library.isNoise(""))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [34])
class DownloadUiTest {
    @Test fun inflates() {
        val a = Robolectric.buildActivity(DownloadActivity::class.java).create().start().resume().get()
        assertNotNull(a.findViewById<View>(R.id.start))
        assertEquals(View.GONE, a.findViewById<View>(R.id.cancel).visibility)
    }
    @Test fun youtubeBlocked() {
        assertTrue(Links.isYouTube("https://www.youtube.com/watch?v=abc"))
        assertTrue(Links.isYouTube("https://music.youtube.com/watch?v=abc"))
        assertTrue(Links.isYouTube("https://youtu.be/abc"))
        assertTrue(!Links.isYouTube("https://vimeo.com/123"))
        assertTrue(!Links.isYouTube("https://notyoutube.com/x"))
    }
}
