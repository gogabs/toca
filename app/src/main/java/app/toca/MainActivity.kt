package app.toca

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.view.MenuItemCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class MainActivity : AppCompatActivity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()


    private var all: List<Track> = emptyList()
    private var tab = 0
    private var openGroup: String? = null
    private var openGroupTitle = ""
    private var query = ""
    private var shown: List<Track> = emptyList()
    private var controller: MediaController? = null
    private var permissionAskedOnce = false
    private var loading = false

    private lateinit var toolbar: MaterialToolbar
    private lateinit var tabs: TabLayout
    private lateinit var actions: View
    private lateinit var list: RecyclerView
    private lateinit var emptyScroll: View
    private lateinit var emptyText: TextView
    private lateinit var emptyGrant: MaterialButton
    private lateinit var emptyPick: MaterialButton
    private lateinit var emptyRefresh: MaterialButton
    private lateinit var mini: View
    private lateinit var miniInfo: View
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlay: android.widget.ImageButton
    private lateinit var adapter: RowAdapter
    private var searchItem: MenuItem? = null
    private var searchView: SearchView? = null

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeGroup()
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionAskedOnce = true
            loadLibrary()
        }

    private val pickLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) playUris(uris)
        }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = updateMini()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        tabs = findViewById(R.id.tabs)
        actions = findViewById(R.id.actions)
        list = findViewById(R.id.list)
        emptyScroll = findViewById(R.id.emptyScroll)
        emptyText = findViewById(R.id.emptyText)
        emptyGrant = findViewById(R.id.emptyGrant)
        emptyPick = findViewById(R.id.emptyPick)
        emptyRefresh = findViewById(R.id.emptyRefresh)
        mini = findViewById(R.id.mini)
        miniInfo = findViewById(R.id.miniInfo)
        miniTitle = findViewById(R.id.miniTitle)
        miniArtist = findViewById(R.id.miniArtist)
        miniPlay = findViewById(R.id.miniPlay)

        for (label in intArrayOf(R.string.tab_songs, R.string.tab_albums, R.string.tab_folders, R.string.tab_videos)) {
            tabs.addTab(tabs.newTab().setText(label))
        }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) {
                tab = t.position
                openGroup = null
                render()
            }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {
                if (openGroup != null) closeGroup()
            }
        })

        adapter = RowAdapter(::onRowClick)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null

        findViewById<View>(R.id.playAll).setOnClickListener { playShown(shuffle = false) }
        findViewById<View>(R.id.shuffleAll).setOnClickListener { playShown(shuffle = true) }
        emptyGrant.setOnClickListener { onGrantClicked() }
        emptyPick.setOnClickListener { pickLauncher.launch(arrayOf("*/*")) }
        emptyRefresh.setOnClickListener { refreshWithScan() }

        miniInfo.setOnClickListener { openPlayer() }
        miniInfo.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        miniPlay.setOnClickListener { controller?.togglePlay() }
        findViewById<View>(R.id.miniPrev).setOnClickListener { controller?.seekToPrevious() }
        findViewById<View>(R.id.miniNext).setOnClickListener { controller?.seekToNext() }

        onBackPressedDispatcher.addCallback(this, backCallback)

        if (savedInstanceState == null) { handleIntent(intent); applyNav(intent) }
        loadLibrary()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        applyNav(intent)
    }

    /** Atalhos vindos da tela inicial: aba a abrir e/ou ação (link, escolher arquivos). */
    private fun applyNav(i: Intent?) {
        val t = i?.getIntExtra(EXTRA_TAB, -1) ?: -1
        if (t in 0..3) tabs.getTabAt(t)?.select()
        when (i?.getStringExtra(EXTRA_ACTION)) {
            "link" -> showLinkDialog()
            "pick" -> pickLauncher.launch(arrayOf("*/*"))
        }
        i?.removeExtra(EXTRA_TAB)
        i?.removeExtra(EXTRA_ACTION)
    }

    override fun onStart() {
        super.onStart()
        PlayerClient.get(this) { c ->
            if (isDestroyed) return@get
            controller?.removeListener(playerListener)
            controller = c
            c.addListener(playerListener)
            updateMini()
        }
    }

    override fun onStop() {
        controller?.removeListener(playerListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Pega permissão concedida nas configurações e arquivos novos.
        if (DownloadState.libraryDirty) {
            DownloadState.libraryDirty = false
            if (hasPermission()) loadLibrary()
        } else if (!loading && hasPermission() && (all.isEmpty())) loadLibrary()
    }

    // ---- Menu ------------------------------------------------------------------------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        val item = menu.findItem(R.id.action_search)
        searchItem = item
        val sv = item.actionView as SearchView
        searchView = sv
        sv.queryHint = getString(R.string.search_hint)
        sv.maxWidth = Int.MAX_VALUE
        sv.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(q: String?): Boolean {
                sv.clearFocus()
                return true
            }
            override fun onQueryTextChange(q: String?): Boolean {
                query = q.orEmpty()
                render()
                return true
            }
        })
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(i: MenuItem): Boolean = true
            override fun onMenuItemActionCollapse(i: MenuItem): Boolean {
                query = ""
                render()
                return true
            }
        })
        MenuItemCompat.setContentDescription(item, getString(R.string.search))
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_download -> { startActivity(Intent(this, DownloadActivity::class.java)); true }
        R.id.action_link -> { showLinkDialog(); true }
        R.id.action_open -> { pickLauncher.launch(arrayOf("*/*")); true }
        R.id.action_refresh -> { refreshWithScan(); true }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        if (openGroup != null) { closeGroup(); return true }
        return super.onSupportNavigateUp()
    }

    // ---- Permissões e biblioteca --------------------------------------------------------

    private fun audioPermission() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED

    private fun onGrantClicked() {
        val blocked = permissionAskedOnce && !shouldShowRequestPermissionRationale(audioPermission())
        if (blocked) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            )
        } else {
            val perms = ArrayList<String>()
            perms += audioPermission()
            if (Build.VERSION.SDK_INT >= 33) {
                perms += Manifest.permission.READ_MEDIA_VIDEO
                perms += Manifest.permission.POST_NOTIFICATIONS
            }
            permLauncher.launch(perms.toTypedArray())
        }
    }

    private fun loadLibrary() {
        if (!hasPermission()) {
            all = emptyList()
            render()
            // Primeira abertura: já pede a permissão.
            if (!permissionAskedOnce) onGrantClicked()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !permissionAskedOnce
        ) {
            permissionAskedOnce = true
            permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        if (loading) return
        loading = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { Library.load(applicationContext) }
            all = result
            loading = false
            render()
        }
    }

    @Suppress("DEPRECATION")
    private fun refreshWithScan() {
        if (!hasPermission()) { onGrantClicked(); return }
        Toast.makeText(this, R.string.refreshing, Toast.LENGTH_SHORT).show()
        val app = applicationContext
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val roots = listOf(
                        Environment.DIRECTORY_MUSIC, Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_PODCASTS,
                        "Audiobooks", Environment.DIRECTORY_MOVIES, Environment.DIRECTORY_DCIM,
                    ).map { Environment.getExternalStoragePublicDirectory(it) }
                    val found = ArrayList<String>()
                    fun walk(f: File, depth: Int) {
                        if (depth > 6 || found.size > 20000) return
                        val kids = f.listFiles() ?: return
                        for (k in kids) {
                            if (k.isDirectory) {
                                if (!k.name.startsWith(".")) walk(k, depth + 1)
                            } else if (k.extension.lowercase() in Library.MEDIA_EXTS) {
                                found += k.absolutePath
                            }
                        }
                    }
                    roots.forEach { walk(it, 0) }
                    if (found.isNotEmpty()) {
                        val latch = CountDownLatch(found.size)
                        MediaScannerConnection.scanFile(app, found.toTypedArray(), null) { _, _ -> latch.countDown() }
                        latch.await(20, TimeUnit.SECONDS)
                    }
                } catch (_: Exception) {
                }
            }
            loading = false
            loadLibrary()
            Toast.makeText(this@MainActivity, R.string.library_updated, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Lista -----------------------------------------------------------------------

    private fun matches(t: Track, q: String): Boolean {
        if (q.isEmpty()) return true
        return t.title.contains(q, true) || t.artist.contains(q, true) ||
            t.album.contains(q, true) || t.displayName.contains(q, true)
    }

    private fun trackRow(t: Track): Row {
        val artist = t.artist.ifBlank { if (t.isVideo) "" else getString(R.string.unknown_artist) }
        val dur = if (t.durationMs > 0) Fmt.time(t.durationMs) else ""
        val sub = listOf(artist, dur).filter { it.isNotBlank() }.joinToString(" · ")
        val spoken = buildList {
            add(t.title)
            if (artist.isNotBlank()) add(artist)
            if (t.durationMs > 0) add(Fmt.spoken(this@MainActivity, t.durationMs))
        }.joinToString(", ")
        return Row(t.mediaId, t.title, sub, spoken, if (t.isVideo) R.drawable.ic_movie else R.drawable.ic_music, t, null)
    }

    private fun render() {
        val q = query.trim()
        val audio = all.filter { !it.isVideo }
        val byTitle = compareBy<Track, String>(Fmt.natural) { it.title }
        val rows = ArrayList<Row>()
        shown = emptyList()
        val group = openGroup

        if (group != null) {
            val src = if (tab == 1) {
                audio.filter { it.albumId.toString() == group }
                    .sortedWith(compareBy<Track> { if (it.trackNo > 0) it.trackNo % 1000 else Int.MAX_VALUE }.then(byTitle))
            } else {
                all.filter { it.folder == group }.sortedWith(compareBy(Fmt.natural) { it.displayName })
            }
            shown = src.filter { matches(it, q) }
            shown.forEach { rows += trackRow(it) }
        } else when (tab) {
            0 -> { shown = audio.filter { matches(it, q) }.sortedWith(byTitle); shown.forEach { rows += trackRow(it) } }
            3 -> { shown = all.filter { it.isVideo && matches(it, q) }.sortedWith(byTitle); shown.forEach { rows += trackRow(it) } }
            1 -> {
                audio.filter { matches(it, q) }.groupBy { it.albumId }.forEach { (id, ts) ->
                    val album = ts.first().album.ifBlank { getString(R.string.unknown_album) }
                    val artists = ts.map { it.artist }.filter { it.isNotBlank() }.distinct()
                    val artist = when {
                        artists.isEmpty() -> getString(R.string.unknown_artist)
                        artists.size == 1 -> artists[0]
                        else -> getString(R.string.various_artists)
                    }
                    val count = resources.getQuantityString(R.plurals.n_songs, ts.size, ts.size)
                    rows += Row("g:$id", album, "$artist · $count", "$album, $artist, $count",
                        R.drawable.ic_album, null, id.toString())
                }
                rows.sortWith(compareBy(Fmt.natural) { it.title })
            }
            2 -> {
                all.filter { matches(it, q) }.groupBy { it.folder }.forEach { (folder, ts) ->
                    val name = if (folder.isBlank()) getString(R.string.unknown_folder) else File(folder).name
                    val count = resources.getQuantityString(R.plurals.n_songs, ts.size, ts.size)
                    val path = Library.prettyFolder(folder)
                    rows += Row("g:$folder", name, listOf(count, path).filter { it.isNotBlank() }.joinToString(" · "),
                        "$name, $count", R.drawable.ic_folder, null, folder)
                }
                rows.sortWith(compareBy(Fmt.natural) { it.title })
            }
        }

        adapter.submitList(rows)
        adapter.playingId = controller?.currentMediaItem?.mediaId

        // Barra de título / navegação
        supportActionBar?.setDisplayHomeAsUpEnabled(group != null)
        supportActionBar?.title = if (group != null) openGroupTitle else getString(R.string.app_name)
        backCallback.isEnabled = group != null

        // Botões "tocar tudo / aleatório" só quando a lista são faixas
        actions.visibility = if (shown.isNotEmpty()) View.VISIBLE else View.GONE

        // Estado vazio
        if (rows.isEmpty() && !loading) {
            val noPerm = !hasPermission()
            emptyScroll.visibility = View.VISIBLE
            list.visibility = View.GONE
            emptyGrant.visibility = if (noPerm) View.VISIBLE else View.GONE
            emptyGrant.setText(
                if (permissionAskedOnce && !shouldShowRequestPermissionRationale(audioPermission())) R.string.open_settings
                else R.string.grant_access,
            )
            val searching = q.isNotEmpty()
            emptyPick.visibility = if (searching) View.GONE else View.VISIBLE
            emptyRefresh.visibility = if (searching || noPerm) View.GONE else View.VISIBLE
            emptyText.text = getString(
                when {
                    noPerm -> R.string.empty_no_permission
                    searching -> R.string.empty_search
                    else -> R.string.empty_none
                },
            )
        } else {
            emptyScroll.visibility = View.GONE
            list.visibility = View.VISIBLE
        }
    }

    private fun closeGroup() {
        openGroup = null
        render()
    }

    private fun onRowClick(row: Row) {
        val t = row.track
        if (t != null) {
            val idx = shown.indexOfFirst { it.mediaId == t.mediaId }.coerceAtLeast(0)
            playQueue(shown, idx, null)
        } else {
            openGroup = row.groupKey
            openGroupTitle = row.title
            render()
            list.scrollToPosition(0)
            list.announceForAccessibility("${row.title}. ${row.subtitle}")
        }
    }

    // ---- Reprodução ------------------------------------------------------------------

    private fun withController(block: (MediaController) -> Unit) {
        val c = controller
        if (c != null && c.isConnected) block(c)
        else PlayerClient.get(this) { nc ->
            controller = nc
            block(nc)
        }
    }

    private fun playQueue(tracks: List<Track>, start: Int, shuffle: Boolean?) {
        if (tracks.isEmpty()) return
        val items = tracks.map { it.toMediaItem() }
        withController { c ->
            c.setMediaItems(items, start.coerceIn(0, items.lastIndex), 0L)
            if (shuffle != null) c.shuffleModeEnabled = shuffle
            c.prepare()
            c.play()
            if (tracks[start.coerceIn(0, items.lastIndex)].isVideo) openPlayer()
        }
    }

    private fun playShown(shuffle: Boolean) {
        if (shown.isEmpty()) return
        playQueue(shown, if (shuffle) Random.nextInt(shown.size) else 0, shuffle)
    }

    private fun playUris(uris: List<Uri>) {
        val tracks = uris.map { Library.fromUri(this, it) }.sortedWith(compareBy(Fmt.natural) { it.displayName })
        playQueue(tracks, 0, null)
        openPlayer()
    }

    private fun showLinkDialog() {
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.link_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            minHeight = dp(48)
            val clip = (getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            if (Links.parse(clip) != null) setText(Links.findUrl(clip))
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.link_title)
            .setView(box)
            .setPositiveButton(R.string.link_open) { _, _ -> openLink(input.text.toString()) }
            .setNegativeButton(R.string.link_cancel, null)
            .create()
        dlg.show()
        input.requestFocus()
    }

    private fun openLink(text: String?) {
        when (val link = Links.parse(text)) {
            null -> {
                val u = Links.findUrl(text)
                if (u == null) Toast.makeText(this, R.string.link_invalid, Toast.LENGTH_LONG).show()
                else if (Links.isYouTube(u)) Toast.makeText(this, R.string.link_youtube_unsupported, Toast.LENGTH_LONG).show()
                else startActivity(Intent(this, DownloadActivity::class.java).putExtra(DownloadActivity.EXTRA_URL, u))
            }
            is Link.YouTube -> Toast.makeText(this, R.string.link_youtube_unsupported, Toast.LENGTH_LONG).show()
            is Link.PeerTube -> {
                Toast.makeText(this, R.string.link_loading, Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val track = withContext(Dispatchers.IO) { runCatching { Links.fetchPeerTube(link) }.getOrNull() }
                    if (track == null) Toast.makeText(this@MainActivity, R.string.link_failed, Toast.LENGTH_LONG).show()
                    else { playQueue(listOf(track), 0, null); openPlayer() }
                }
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            openLink(intent.getStringExtra(Intent.EXTRA_TEXT))
            return
        }
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val t = Library.fromUri(this, uri, intent.type)
        playQueue(listOf(t), 0, null)
        openPlayer()
    }

    private fun openPlayer() {
        startActivity(Intent(this, NowPlayingActivity::class.java))
    }

    private fun updateMini() {
        val c = controller
        val item = c?.currentMediaItem
        if (c == null || item == null) {
            mini.visibility = View.GONE
            adapter.playingId = null
            return
        }
        val md = c.mediaMetadata
        val title = (md.title ?: item.mediaMetadata.title)?.toString().orEmpty()
        val artist = (md.artist ?: item.mediaMetadata.artist)?.toString().orEmpty()
        mini.visibility = View.VISIBLE
        setIfChanged(miniTitle, title)
        setIfChanged(miniArtist, artist)
        miniArtist.visibility = if (artist.isBlank()) View.GONE else View.VISIBLE
        miniInfo.contentDescription =
            if (artist.isBlank()) getString(R.string.mini_open, title) else getString(R.string.mini_open_artist, title, artist)
        val pause = c.showsPause()
        miniPlay.setImageResource(if (pause) R.drawable.ic_pause else R.drawable.ic_play)
        miniPlay.contentDescription = getString(if (pause) R.string.cd_pause else R.string.cd_play)
        adapter.playingId = item.mediaId
    }

    private fun setIfChanged(tv: TextView, s: String) {
        if (tv.text.toString() != s) tv.text = s
    }

    companion object {
        const val EXTRA_TAB = "tab"
        const val EXTRA_ACTION = "action"
    }
}
