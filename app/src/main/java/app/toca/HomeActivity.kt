package app.toca

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar

/** Tela inicial enxuta: o usuário escolhe quais atalhos aparecem. */
class HomeActivity : AppCompatActivity() {

    private enum class Tile(val id: String, val label: Int, val icon: Int, val defaultOn: Boolean) {
        NOW("now", R.string.tile_now, R.drawable.ic_volume, true),
        READING("reading", R.string.tile_reading, R.drawable.ic_book, true),
        SONGS("songs", R.string.tab_songs, R.drawable.ic_music, true),
        ALBUMS("albums", R.string.tab_albums, R.drawable.ic_album, false),
        FOLDERS("folders", R.string.tab_folders, R.drawable.ic_folder, false),
        VIDEOS("videos", R.string.tab_videos, R.drawable.ic_movie, true),
        BOOKS("books", R.string.tile_books, R.drawable.ic_book, true),
        DOWNLOAD("download", R.string.tile_download, R.drawable.ic_download, true),
        LINK("link", R.string.tile_link, R.drawable.ic_movie, false),
        FILES("files", R.string.tile_files, R.drawable.ic_folder, false),
    }

    private lateinit var adapter: RowAdapter
    private var controller: MediaController? = null
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        adapter = RowAdapter(::onRow)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null
        refresh()
        if (System.currentTimeMillis() - Updater.lastCheck(this) > 12 * 3600_000L) UpdateUi.check(this, silent = true)
    }

    override fun onStart() {
        super.onStart()
        PlayerClient.get(this) { c ->
            if (isDestroyed) return@get
            controller?.removeListener(listener)
            controller = c
            c.addListener(listener)
            refresh()
        }
    }

    override fun onStop() {
        controller?.removeListener(listener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        UpdateUi.resumePending(this)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_home, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_voices -> { startActivity(Intent(this, VoicesActivity::class.java)); true }
        R.id.action_update -> { UpdateUi.check(this, silent = false); true }
        R.id.action_token -> { UpdateUi.tokenDialog(this); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun enabled(): Set<String> =
        getSharedPreferences("home", 0).getStringSet("tiles", null)
            ?: Tile.values().filter { it.defaultOn }.map { it.id }.toSet()

    private fun refresh() {
        val on = enabled()
        val rows = ArrayList<Row>()
        for (t in Tile.values()) {
            if (t.id !in on) continue
            when (t) {
                Tile.NOW -> {
                    val c = controller
                    val item = c?.currentMediaItem ?: continue
                    val title = (c.mediaMetadata.title ?: item.mediaMetadata.title)?.toString().orEmpty()
                    val state = getString(if (c.showsPause()) R.string.state_playing else R.string.state_paused)
                    rows += Row("tile:now", getString(R.string.tile_now), "$title · $state",
                        "${getString(R.string.tile_now)}: $title, $state", t.icon, null, t.id)
                }
                Tile.READING -> {
                    val b = BookStore.lastRead(this) ?: continue
                    rows += Row("tile:reading", getString(R.string.tile_reading), b.title,
                        "${getString(R.string.tile_reading)}: ${b.title}", t.icon, null, t.id)
                }
                else -> rows += Row("tile:${t.id}", getString(t.label), "", getString(t.label), t.icon, null, t.id)
            }
        }
        rows += Row("tile:customize", getString(R.string.tile_customize), "", getString(R.string.tile_customize),
            R.drawable.ic_tune, null, "customize")
        adapter.submitList(rows)
    }

    private fun main(tab: Int = -1, action: String? = null) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, tab)
                .putExtra(MainActivity.EXTRA_ACTION, action),
        )
    }

    private fun onRow(row: Row) {
        when (row.groupKey) {
            "now" -> startActivity(Intent(this, NowPlayingActivity::class.java))
            "reading" -> BookStore.lastRead(this)?.let {
                startActivity(Intent(this, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_BOOK, it.id))
            }
            "songs" -> main(0)
            "albums" -> main(1)
            "folders" -> main(2)
            "videos" -> main(3)
            "books" -> startActivity(Intent(this, BooksActivity::class.java))
            "download" -> startActivity(Intent(this, DownloadActivity::class.java))
            "link" -> main(action = "link")
            "files" -> main(action = "pick")
            "customize" -> customize()
        }
    }

    private fun customize() {
        val tiles = Tile.values()
        val on = enabled()
        val checked = BooleanArray(tiles.size) { tiles[it].id in on }
        AlertDialog.Builder(this)
            .setTitle(R.string.tile_customize_title)
            .setMultiChoiceItems(tiles.map { getString(it.label) }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton(R.string.upd_token_save) { _, _ ->
                val set = tiles.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet()
                getSharedPreferences("home", 0).edit().putStringSet("tiles", set).apply()
                refresh()
            }
            .setNegativeButton(R.string.link_cancel, null)
            .show()
    }
}
