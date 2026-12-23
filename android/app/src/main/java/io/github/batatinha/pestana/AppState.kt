package io.github.batatinha.pestana

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data object Library : Screen
    data object Tuner : Screen
    data object Metronome : Screen
    data object Settings : Screen
    data class Artist(val artist: ArtistRef) : Screen
    data class Album(val album: AlbumRef) : Screen
    data class PlaylistDetail(val id: Long, val name: String) : Screen
    /** [home]: the song as the list has it, when [song] is another of its sheets. [restored]: that one was opened by itself. */
    data class Song(
        val song: SongRef, val queue: List<SongRef> = emptyList(), val matches: List<SongRef> = emptyList(),
        val home: SongRef = song, val restored: Boolean = false,
    ) : Screen
    data class Import(val text: String = "", val link: String = "") : Screen
    data class ImportPlaylist(val link: String = "") : Screen
}

/** The search on the first tab, kept while one of its results is open or another tab is shown. */
class HomeSearch {
    var query by mutableStateOf("")
        private set
    var page by mutableIntStateOf(1)
    var results by mutableStateOf(SearchResults())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** The sites that did not answer the search shown. */
    var silent by mutableStateOf<Set<SheetSource>>(emptySet())
    var nextSources by mutableStateOf<Set<SheetSource>>(emptySet())
    var seenBySource = emptyMap<SheetSource, Set<String>>()
    /** The query and page `results` answers: not asked again on the way back. */
    var answered: Pair<String, Int>? = null
    val list = androidx.compose.foundation.lazy.LazyListState()

    fun ask(text: String, sources: Set<SheetSource>) {
        query = text
        page = 1
        nextSources = sources
        seenBySource = emptyMap()
    }
}

/** App-wide state: database, settings and a simple back stack per tab. */
class AppState(context: Context) {
    val app: Context = context.applicationContext
    val db = Db(app)
    val settings = Settings(app)

    init {
        Images.init(db)
        Source.restoreBlock(app)
    }

    /** A newer release on GitHub, once looked up; null when there is none (or not known yet). */
    var update by mutableStateOf<Updates.Release?>(null)
        private set
    /** How far the update's download got (0..1), while it downloads. */
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    private val updatePrefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    /** The version whose notice the user closed: it is not shown again (Settings still offers it). */
    var updateHidden by mutableStateOf(updatePrefs.getString("hidden", "") ?: "")
        private set

    /** Asks GitHub for a newer release: quietly at launch, with an answer when asked from Settings. */
    fun checkUpdate(manual: Boolean) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Updates.latest(app) } }
            r.onSuccess { update = it }
            if (manual) toast = r.fold(
                { if (it == null) app.getString(R.string.update_none, Updates.installedVersion(app)) else null },
                { app.getString(R.string.update_failed, it.message ?: "") },
            )
        }
    }

    fun hideUpdate() {
        val v = update?.version ?: return
        updatePrefs.edit().putString("hidden", v).apply()
        updateHidden = v
    }

    /** Downloads the newer release's APK, checks it and hands it to Android, which asks the user. */
    fun installUpdate() {
        val r = update ?: return
        if (updateProgress != null) return
        if (!Updates.canInstall(app)) {
            toast = app.getString(R.string.update_allow_install)
            app.startActivity(Updates.installPermissionIntent(app))
            return
        }
        scope.launch {
            updateProgress = 0f
            runCatching {
                withContext(Dispatchers.IO) {
                    val apk = Updates.download(app, r) { p -> updateProgress = p }
                    Updates.install(app, apk)
                }
            }.onFailure { toast = app.getString(R.string.update_failed, it.message ?: "") }
            updateProgress = null
        }
    }

    val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()
    val search = HomeSearch()
    /** What each other tab had open, given back when it is chosen again. */
    private val tabStacks = HashMap<Screen, List<Screen>>()
    /** Every screen open, on any tab. */
    fun openScreens(): List<Screen> = stack + tabStacks.values.flatten()

    /** Bumped after any change to favorites/playlists so lists reload. */
    var dataVersion by mutableIntStateOf(0)
        private set

    var toast by mutableStateOf<String?>(null)

    /** App-wide scope for work that outlives a screen (offline downloads). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // The update lookup needs `scope`, so it starts here, once that exists.
    init {
        checkUpdate(manual = false)
    }

    /** Offline download progress: done / total, or null when idle. */
    var download by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    private var downloadJob: Job? = null

    /** Bumped each time a download saves a sheet, so lists can show which songs are on the phone. */
    var savedVersion by mutableIntStateOf(0)
        private set

    /** A profile's playlists being imported: what is being read now, or null when idle. */
    var importing by mutableStateOf<String?>(null)
        private set
    private var importJob: Job? = null

    /** A new playlist with `songs`, each once. */
    fun savePlaylist(name: String, songs: List<SongRef>, image: String = "", source: String = ""): Long {
        val id = db.createPlaylist(name, image, source)
        Source.distinctSongs(songs).forEach { db.addToPlaylist(id, it) }
        return id
    }

    /**
     * Imports a profile's playlists one after another, away from the screen
     * that started it: each shows up in the library as soon as it is read, and
     * their sheets are downloaded after, in the same order.
     */
    fun importPlaylists(lists: List<Source.ListRef>, source: String, offline: Boolean) {
        if (importJob?.isActive == true) {
            toast = app.getString(R.string.toast_already_downloading)
            return
        }
        importJob = scope.launch {
            val all = ArrayList<SongRef>()
            var done = 0
            for (pl in lists) {
                // Spaced out: many pages in a row get the connection refused by the site.
                Source.paceBackground(pl.url, shared = false)
                if (Source.ccBlocked && Source.isCc(pl.url)) break
                val head = app.getString(R.string.importing_playlist, pl.label, done + 1, lists.size)
                importing = head
                runCatching {
                    // A Spotify list's tracks are looked for one by one: say how far it got.
                    Source.readPlaylistPage(app, pl.url, background = true) { n, total, reading ->
                        importing = head + "\n" + app.getString(if (reading) R.string.reading_tracks else R.string.matching_tracks, n, total)
                    }
                }.onSuccess { sub ->
                    if (sub.songs.isNotEmpty()) {
                        // The profile names the owner; the list's own page may not.
                        savePlaylist(pl.label, sub.songs, sub.image, source.ifBlank { sub.source })
                        all += sub.songs
                        dataVersion++
                    }
                }
                done++
            }
            importing = null
            toast = if (done < lists.size) app.getString(R.string.error_site_busy)
            else app.resources.getQuantityString(R.plurals.playlists_imported, lists.size, lists.size)
            changed()
            if (offline && all.isNotEmpty()) downloadForOffline(all.distinctBy { it.id })
        }
    }

    /** Until when (wall clock) Cifra Club holds the downloads back, while there are songs waiting. */
    var pausedUntil by mutableStateOf<Long?>(null)
        private set
    private var resumeJob: Job? = null

    /** Once the site lets this connection in again, the quiet download carries on. */
    private fun resumeAfterBlock() {
        resumeJob?.cancel()
        pausedUntil = System.currentTimeMillis() + Source.ccBlockedMs
        resumeJob = scope.launch {
            delay(Source.ccBlockedMs + 1_000)
            pausedUntil = null
            syncSaved()
        }
    }

    /** Saves every sheet of `songs` that is not on the phone yet. */
    fun downloadForOffline(songs: List<SongRef>) {
        if (downloadJob?.isActive == true) {
            toast = app.getString(R.string.toast_already_downloading)
            return
        }
        // The visible download takes over from the quiet one.
        saveJob?.cancel()
        saving.clear()
        val todo = songs.map { db.reference(it.id) ?: it }.filter { !it.isLocal && !db.hasSheet(it.url) }
        if (todo.isEmpty()) {
            toast = app.getString(R.string.toast_all_offline)
            return
        }
        downloadJob = scope.launch {
            var ok = 0
            download = 0 to todo.size
            for ((i, s) in todo.withIndex()) {
                Source.paceBackground(s.url)
                // Opened meanwhile (the wait can be long): not downloaded twice.
                if (db.hasSheet(s.url)) { download = (i + 1) to todo.size; ok++; continue }
                // The site refuses this connection for now: the rest waits for another time.
                if (Source.ccBlocked && Source.isCc(s.url)) break
                runCatching { Source.fetchSheet(app, s.url, s.id, s.title, s.artist, background = true) }.onSuccess { sheet ->
                    db.saveSheet(sheet)
                    db.updateSongMeta(s.id, s.title.takeIf { s.providerId != null } ?: sheet.title, sheet.artist)
                    savedVersion++
                    ok++
                }
                download = (i + 1) to todo.size
            }
            download = null
            // The quiet download takes the rest: Ultimate Guitar meanwhile, Cifra Club after the pause.
            changed()
            toast = if (Source.ccBlocked && ok < todo.size) app.getString(R.string.error_site_busy)
            else if (ok == todo.size) app.resources.getQuantityString(R.plurals.toast_saved_offline, ok, ok)
            else app.resources.getQuantityString(R.plurals.toast_saved_offline_partial, todo.size, ok, todo.size)
        }
    }

    fun changed() {
        dataVersion++
        syncSaved()
    }

    private val saving = ArrayDeque<SongRef>()
    private var saveJob: Job? = null
    private val saveFailed = HashSet<String>()
    /** Songs Ultimate Guitar does not have, not looked for there again for a week (kept across launches). */
    private val ugPrefs = app.getSharedPreferences("ugMissing", Context.MODE_PRIVATE)
    private val ugMissing: MutableSet<String> = HashSet<String>().also { set ->
        if (System.currentTimeMillis() - ugPrefs.getLong("since", 0L) > 7 * 24 * 3_600_000L) {
            ugPrefs.edit().clear().putLong("since", System.currentTimeMillis()).apply()
        } else {
            set += ugPrefs.getStringSet("ids", emptySet()).orEmpty()
        }
    }

    private fun noteUgMissing(id: String) {
        ugMissing += id
        ugPrefs.edit().putStringSet("ids", HashSet(ugMissing)).apply()
    }

    /**
     * Keeps the phone's copy of the sheets in line with the library: drops the
     * ones nothing refers to any more and quietly downloads the ones missing
     * for favorites, playlists and favorite albums.
     */
    fun syncSaved() {
        db.pruneCache()
        db.forgetUnused()
        // One read of what is saved and what is queued, not a query per song.
        val saved = db.sheetUrls()
        val queued = saving.mapTo(HashSet()) { it.id }
        db.keptSongs()
            .filter { s -> !s.isLocal && s.id !in saveFailed && s.id !in queued && s.url !in saved }
            .forEach { saving.addLast(it) }
        if (saving.isEmpty() || saveJob?.isActive == true || downloadJob?.isActive == true || importJob?.isActive == true) return
        saveJob = scope.launch {
            var waiting = false
            while (true) {
                // A profile being imported goes first: its lists are what the person is waiting for.
                while (importJob?.isActive == true) delay(2_000)
                val queuedSong = saving.removeFirstOrNull() ?: break
                val s = db.reference(queuedSong.id) ?: queuedSong
                if (db.hasSheet(s.url)) continue
                // Cifra Club refuses this connection for now: its sheet is fetched once the
                // pause is over; meanwhile the song gets its Ultimate Guitar one, once.
                val blocked = Source.ccBlocked && Source.isCc(s.url)
                if (blocked) {
                    waiting = true
                    if (pausedUntil == null) pausedUntil = System.currentTimeMillis() + Source.ccBlockedMs
                    if (s.id in ugMissing || db.otherSheetFor(s.id, s.url) != null) continue
                    // Ultimate Guitar too is left alone for a while.
                    if (Source.refused(Source.Site.UG)) continue
                }
                // One page at a time, spaced out at each site's pace, so no site has a reason to refuse.
                if (blocked) {
                    Source.paceBackground(Source.Site.UG)
                    val match = searchOrNull { Source.counterpart(app, s, ug = true) }
                    val ug = match?.let { searchOrNull { Source.fetchSheet(app, it.url, s.id, it.title, it.artist, background = true) } }
                    // Not found (rather than refused): not looked for there again for a while.
                    if (ug != null) {
                        db.saveSheet(ug)
                        db.saveReferences(listOfNotNull(match))
                        savedVersion++
                    } else if (!Source.refused(Source.Site.UG)) noteUgMissing(s.id)
                    continue
                }
                Source.paceBackground(s.url)
                // Opened meanwhile (the wait can be long): not downloaded twice.
                if (db.hasSheet(s.url)) continue
                runCatching { Source.fetchSheet(app, s.url, s.id, s.title, s.artist, background = true) }
                    .onSuccess { sheet ->
                        db.saveSheet(sheet)
                        db.updateSongMeta(s.id, s.title.takeIf { s.providerId != null } ?: sheet.title, sheet.artist)
                        savedVersion++
                    }
                    .onFailure {
                        // Refused: asked again after the pause. Otherwise not retried until the
                        // app starts again (page gone, no connection).
                        if ((Source.ccBlocked || Source.bgHeld) && Source.isCc(s.url)) { waiting = true; saving.addLast(s) } else saveFailed += s.id
                    }
            }
            if (waiting) resumeAfterBlock()
            // Whatever stopped being wanted while this ran goes away.
            db.pruneCache()
            dataVersion++
        }
    }

    /**
     * Opens a song from a list. While Cifra Club holds this connection back,
     * the sheet screen shows the song's Ultimate Guitar sheet instead.
     */
    fun openSong(s: SongRef, queue: List<SongRef>) {
        go(asLeft(s, queue))
    }

    /** The song on the sheet it was last read on: another site's, a live recording's. */
    fun asLeft(s: SongRef, queue: List<SongRef>, matches: List<SongRef> = emptyList()): Screen.Song {
        val last = db.opened(s.id) ?: return Screen.Song(s, queue, matches)
        return Screen.Song(last, queue, (matches + s).distinctBy { it.id }, home = s, restored = true)
    }

    fun go(s: Screen) {
        if (s == current) return
        stack.add(s)
    }

    fun replace(s: Screen) {
        stack[stack.lastIndex] = s
    }

    /** Another tab opens where it was left; the tab already shown goes back to its first screen. */
    fun tab(root: Screen) {
        val next = if (root == rootTab) null else {
            tabStacks[rootTab] = stack.toList()
            tabStacks.remove(root)
        }
        show(next ?: listOf(root))
    }

    private fun show(screens: List<Screen>) = androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
        stack.clear()
        stack.addAll(screens)
    }

    fun back(): Boolean {
        if (stack.size <= 1) {
            if (current != Screen.Home) {
                tabStacks.remove(Screen.Home)
                show(listOf(Screen.Home))
                return true
            }
            return false
        }
        stack.removeAt(stack.lastIndex)
        return true
    }

    val rootTab: Screen get() = stack.first()

    fun toggleFavSong(s: SongRef): Boolean {
        val on = !db.isFav("song", s.id)
        db.setFav("song", s.id, s.title, s.artist, "", on)
        changed()
        return on
    }

    fun toggleFavArtist(a: ArtistRef): Boolean {
        val on = !db.isFav("artist", a.slug)
        db.setFav("artist", a.slug, a.name, "", "", on)
        changed()
        return on
    }

    fun toggleFavAlbum(a: AlbumRef): Boolean {
        val id = "${a.artistSlug}/${a.slug}"
        val on = !db.isFav("album", id)
        db.setFav("album", id, a.name, a.artist, a.year, on)
        changed()
        // A favorite album keeps all its tracks on the phone.
        if (on) scope.launch {
            var songs = Source.cachedAlbum(a.key).orEmpty()
            if (songs.isEmpty()) Source.albumSongs(app, a) { songs = it }
            if (songs.isNotEmpty() && db.isFav("album", id)) {
                db.setAlbumSongs(id, songs)
                changed()
            }
        }
        return on
    }

    /** First launch: a couple of public-domain songs to try the reader offline. */
    fun seedIfEmpty() {
        val p = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (p.getBoolean("seeded", false)) return
        Samples.all.forEach { db.saveSheet(it) }
        p.edit().putBoolean("seeded", true).apply()
    }

    init {
        syncSaved()
    }
}
