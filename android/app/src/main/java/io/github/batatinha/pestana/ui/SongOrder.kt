package io.github.batatinha.pestana.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.R
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import io.github.batatinha.pestana.Db
import io.github.batatinha.pestana.Native
import io.github.batatinha.pestana.SongRef
import io.github.batatinha.pestana.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** How a list of songs is ordered. Tapping the chosen order again turns it around. */
enum class Sort(@StringRes val label: Int) {
    /** The order the list came in; each screen names it. */
    MANUAL(0),
    PLAYED(R.string.sort_played),
    RELEASE(R.string.sort_release),
    TITLE(R.string.sort_title),
    ARTIST(R.string.artist),
    ALBUM(R.string.album),
    /** Newest first; only where the list knows when each song was added. */
    ADDED(R.string.sort_added),
}

/** How the playlists are ordered. */
enum class ListSort(@StringRes val label: Int) {
    CUSTOM(R.string.order_custom),
    NAME(R.string.sort_title),
    MODIFIED(R.string.sort_modified),
    COUNT(R.string.sort_count),
    ARTIST(R.string.artist),
}

/** The order pill (with its menu) and the arrow that turns the order around. */
@Composable
fun OrderPills(names: List<String>, chosen: Int, reversed: Boolean, onChoose: (Int) -> Unit) {
    val t = LocalReading.current
    var menu by remember { mutableStateOf(false) }
    Box {
        Pill(names[chosen], false) { menu = true }
        DropdownMenu(menu, { menu = false }, containerColor = t.surface) {
            names.forEachIndexed { i, n ->
                DropdownMenuItem(
                    text = { Text(n, color = t.text, fontWeight = if (i == chosen) FontWeight.SemiBold else FontWeight.Normal) },
                    trailingIcon = { if (i == chosen) Icon(Ic.Check, null, Modifier.size(18.dp), tint = t.chord) },
                    // Picking the order already chosen turns it around.
                    onClick = { onChoose(i); menu = false },
                )
            }
        }
    }
    // The arrow shows which way the order runs; tapping it turns the order around.
    Box(
        Modifier.size(34.dp).clip(CircleShape).background(t.surface).clickable { onChoose(chosen) },
        contentAlignment = Alignment.Center,
    ) { Icon(if (reversed) Ic.Up else Ic.Down, stringResource(if (reversed) R.string.order_reversed else R.string.reverse_order), Modifier.size(18.dp), tint = t.text) }
}

/** Playlists as ordered, pinned ones first (ordered the same way among themselves). */
class PlaylistOrder(
    val sort: ListSort,
    val reversed: Boolean,
    /** Moving one by hand: the order seen becomes the custom one. */
    val custom: () -> Unit,
    val choose: (ListSort) -> Unit,
) {
    fun arrange(lists: List<io.github.batatinha.pestana.Playlist>): List<io.github.batatinha.pestana.Playlist> {
        val byName = compareBy<io.github.batatinha.pestana.Playlist, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val sorted = when (sort) {
            ListSort.CUSTOM -> lists
            ListSort.NAME -> lists.sortedWith(byName)
            ListSort.MODIFIED -> lists.sortedByDescending { it.modified }
            ListSort.COUNT -> lists.sortedByDescending { it.count }
            ListSort.ARTIST -> lists.sortedWith(compareBy<io.github.batatinha.pestana.Playlist, String>(String.CASE_INSENSITIVE_ORDER) { it.artists.firstOrNull() ?: "\uFFFF" }.then(byName))
        }
        val ordered = if (reversed) sorted.reversed() else sorted
        return ordered.filter { it.pinned } + ordered.filter { !it.pinned }
    }

    @Composable
    fun Bar() {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val names = ListSort.entries.map { stringResource(it.label) }
            OrderPills(names, sort.ordinal, reversed) { choose(ListSort.entries[it]) }
        }
    }
}

@Composable
fun rememberPlaylistOrder(state: AppState): PlaylistOrder {
    val saved = remember { state.app.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var sort by remember { mutableStateOf(ListSort.entries.getOrElse(saved.getInt("sort.playlists", 0)) { ListSort.CUSTOM }) }
    var reversed by remember { mutableStateOf(saved.getBoolean("reversed.playlists", false)) }
    fun store() = saved.edit().putInt("sort.playlists", sort.ordinal).putBoolean("reversed.playlists", reversed).apply()
    return PlaylistOrder(
        sort, reversed,
        custom = { sort = ListSort.CUSTOM; reversed = false; store() },
        choose = { s -> if (s == sort) reversed = !reversed else { sort = s; reversed = false }; store() },
    )
}

/** What a downloaded sheet tells about its song, for the filters. */
private class SheetFacts(val solo: Boolean, val riff: Boolean, val capo: Boolean, val tuning: String)

private val factsCache = HashMap<String, SheetFacts>()

/** Null while the song's sheet is not on the phone. */
private fun sheetFacts(db: Db, url: String): SheetFacts? {
    val sheet = db.sheet(url) ?: return null
    val cacheKey = url + "|" + sheet.text.length
    synchronized(factsCache) { factsCache[cacheKey] }?.let { return it }
    // The solos view is the shortest thing to render; the flags cover the whole sheet.
    val r = JSONObject(Native.render(sheet.text, sheet.key, 0, false, 2, true, 0, 1000))
    val facts = SheetFacts(r.optBoolean("hasSolos"), r.optBoolean("hasRiffs"), sheet.capo > 0, sheet.tuning.trim())
    synchronized(factsCache) { factsCache[cacheKey] = facts }
    return facts
}

/** With the solos and riffs of the song's other sheets on the phone (its bass, Songsterr's tab), which the reader offers too. */
private fun songFacts(db: Db, s: SongRef): SheetFacts? {
    val own = sheetFacts(db, s.url) ?: return null
    val all = listOf(own) + db.linkedSheets(s.id).map { it.url }.filter { it != s.url }.mapNotNull { sheetFacts(db, it) }
    return SheetFacts(all.any { it.solo }, all.any { it.riff }, own.capo, own.tuning)
}

/** A list of songs as ordered and filtered, with the pills that choose how. */
class SongOrder(
    /** The songs to show, in order. */
    val shown: List<SongRef>,
    /** Whether a filter is hiding some of the songs. */
    val filtering: Boolean,
    /** Every song in the order shown, filters left aside: what moving songs by hand starts from. */
    val arranged: List<SongRef>,
    /** Moving songs by hand: the order becomes the custom one. */
    val custom: () -> Unit,
    val sort: Sort,
    val reversed: Boolean,
    private val info: Map<String, Db.SongInfo>,
    /** The rows of pills: orders, then filters. */
    val bar: @Composable () -> Unit,
) {
    /** Ordered by album or release, each row says which album and year put it there. */
    fun subtitle(s: SongRef): String {
        val album = info[s.id]?.takeIf { sort == Sort.RELEASE || sort == Sort.ALBUM }
        return listOf(s.artist, album?.album ?: "", album?.year?.takeIf { it > 0 }?.toString() ?: "").filter { it.isNotBlank() }.joinToString(" · ")
    }
}

/**
 * Order and filters for `songs`. The order is remembered under `key`; with
 * `active` false the list is left exactly as it came (while it is being edited).
 */
@Composable
fun rememberSongOrder(
    state: AppState,
    key: String,
    songs: List<SongRef>,
    firstLabel: String,
    sorts: List<Sort> = Sort.entries - Sort.ADDED,
    active: Boolean = true,
    /** Songs pinned to the top, ordered the same way among themselves. */
    pinned: Set<String> = emptySet(),
    /** When each song was added, for [Sort.ADDED]. */
    added: Map<String, Long> = emptyMap(),
): SongOrder {
    val t = LocalReading.current
    val ctx = LocalContext.current
    val saved = remember { state.app.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var sort by remember(key) {
        mutableStateOf(Sort.entries.getOrElse(saved.getInt("sort.$key", 0)) { Sort.MANUAL }.takeIf { it in sorts } ?: Sort.MANUAL)
    }
    var reversed by remember(key) { mutableStateOf(saved.getBoolean("reversed.$key", false)) }
    // Once songs were moved by hand, the list's own order is the user's.
    var moved by remember(key) { mutableStateOf(saved.getBoolean("custom.$key", false)) }
    var onlySolo by rememberSaveable(key) { mutableStateOf(false) }
    var onlyRiff by rememberSaveable(key) { mutableStateOf(false) }
    var onlyCapo by rememberSaveable(key) { mutableStateOf(false) }
    var tuning by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var facts by remember { mutableStateOf<Map<String, SheetFacts>>(emptyMap()) }
    var info by remember { mutableStateOf(state.db.songInfo()) }
    var lookingUp by remember { mutableStateOf(false) }
    val played = remember(state.dataVersion) { state.db.lastPlayed() }

    fun choose(s: Sort) {
        if (s == sort) reversed = !reversed else { sort = s; reversed = false }
        saved.edit().putInt("sort.$key", sort.ordinal).putBoolean("reversed.$key", reversed).apply()
    }

    // Solos, riffs, capo and tuning come from the sheets saved on the phone.
    LaunchedEffect(songs, state.dataVersion) {
        facts = withContext(Dispatchers.Default) {
            buildMap { songs.forEach { s -> runCatching { songFacts(state.db, s) }.getOrNull()?.let { put(s.id, it) } } }
        }
    }

    // Albums and years are asked from the search, once per song, when an order needs them.
    LaunchedEffect(sort, songs) {
        if (sort != Sort.RELEASE && sort != Sort.ALBUM) return@LaunchedEffect
        val todo = songs.filter { !it.isLocal && !it.id.startsWith("web/") && !info.containsKey(it.id) }
        if (todo.isEmpty()) return@LaunchedEffect
        lookingUp = true
        try {
            for (s in todo) {
                val found = Source.songAlbum(ctx, s) ?: continue
                state.db.saveSongInfo(s.id, found)
                info = info + (s.id to found)
            }
        } finally {
            lookingUp = false
        }
    }

    // Tunings other than the standard one that the list actually has.
    val tunings = remember(facts, songs) { songs.mapNotNull { facts[it.id]?.tuning }.filter { it.isNotBlank() }.distinct().sorted() }
    // A tuning that left the list stops filtering.
    val wanted = tuning?.takeIf { it.isEmpty() || it in tunings }
    val filtering = active && (onlySolo || onlyRiff || onlyCapo || wanted != null)

    fun arrange(kept: List<SongRef>): List<SongRef> {
        val byTitle = compareBy<SongRef, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
        // Songs the order knows nothing about (no album found, never played) stay at the end either way.
        val (known, unknown) = when (sort) {
            Sort.MANUAL -> kept to emptyList()
            Sort.PLAYED -> kept.partition { played.containsKey(it.id) }.let { (a, b) -> a.sortedByDescending { played[it.id] } to b }
            Sort.RELEASE -> kept.partition { (info[it.id]?.year ?: 0) > 0 }.let { (a, b) -> a.sortedByDescending { info[it.id]?.year } to b }
            Sort.TITLE -> kept.sortedWith(byTitle) to emptyList()
            Sort.ARTIST -> kept.sortedWith(compareBy<SongRef, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }.then(byTitle)) to emptyList()
            Sort.ALBUM -> kept.partition { !info[it.id]?.album.isNullOrBlank() }.let { (a, b) ->
                a.sortedWith(compareBy<SongRef, String>(String.CASE_INSENSITIVE_ORDER) { info[it.id]?.album ?: "" }) to b
            }
            Sort.ADDED -> kept.sortedByDescending { added[it.id] ?: 0L } to emptyList()
        }
        val ordered = (if (reversed) known.reversed() else known) + unknown
        return if (pinned.isEmpty()) ordered else ordered.filter { it.id in pinned } + ordered.filter { it.id !in pinned }
    }
    val arranged = remember(songs, sort, reversed, info, played, pinned, added) { arrange(songs) }
    val shown = remember(arranged, onlySolo, onlyRiff, onlyCapo, wanted, facts, active) {
        if (!active) return@remember songs
        arranged.filter { s ->
            val f = facts[s.id]
            (!onlySolo || f?.solo == true) && (!onlyRiff || f?.riff == true) && (!onlyCapo || f?.capo == true) &&
                (wanted == null || (f != null && f.tuning == wanted))
        }
    }

    val bar: @Composable () -> Unit = {
        var filterMenu by remember { mutableStateOf(false) }
        @Composable fun name(s: Sort) = if (s != Sort.MANUAL) stringResource(s.label) else if (moved) stringResource(R.string.order_custom) else firstLabel
        val filters = listOf(onlySolo, onlyRiff, onlyCapo, wanted != null).count { it }
        Column {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val names = sorts.map { name(it) }
                OrderPills(names, sorts.indexOf(sort).coerceAtLeast(0), reversed) { choose(sorts[it]) }
                Spacer(Modifier.weight(1f))
                if (facts.isNotEmpty()) Box {
                    Pill(if (filters == 0) stringResource(R.string.filters) else stringResource(R.string.filters_n, filters), filters > 0) { filterMenu = true }
                    DropdownMenu(filterMenu, { filterMenu = false }, containerColor = t.surface) {
                        @Composable
                        fun option(label: String, on: Boolean, toggle: () -> Unit) = DropdownMenuItem(
                            text = { Text(label, color = t.text, fontWeight = FontWeight.Normal) },
                            trailingIcon = { if (on) Icon(Ic.Check, null, Modifier.size(18.dp), tint = t.chord) },
                            onClick = toggle,
                        )
                        option(stringResource(R.string.filter_solo), onlySolo) { onlySolo = !onlySolo }
                        option(stringResource(R.string.filter_riff), onlyRiff) { onlyRiff = !onlyRiff }
                        option(stringResource(R.string.filter_capo), onlyCapo) { onlyCapo = !onlyCapo }
                        if (tunings.isNotEmpty()) {
                            HorizontalDivider(color = t.line, thickness = 0.5.dp)
                            option(stringResource(R.string.filter_standard_tuning), wanted == "") { tuning = if (wanted == "") null else "" }
                            tunings.forEach { tn -> option(tn, wanted == tn) { tuning = if (wanted == tn) null else tn } }
                        }
                        if (filters > 0) {
                            HorizontalDivider(color = t.line, thickness = 0.5.dp)
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.clear_filters), color = t.chord) },
                                onClick = { onlySolo = false; onlyRiff = false; onlyCapo = false; tuning = null; filterMenu = false },
                            )
                        }
                    }
                }
            }
            if (lookingUp) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), color = t.chord, trackColor = t.bg)
        }
    }
    val custom = {
        sort = Sort.MANUAL; reversed = false; moved = true
        saved.edit().putInt("sort.$key", sort.ordinal).putBoolean("reversed.$key", false).putBoolean("custom.$key", true).apply()
    }
    return SongOrder(shown, filtering, arranged, custom, sort, reversed, info, bar)
}
