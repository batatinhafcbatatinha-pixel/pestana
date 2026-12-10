package io.github.batatinha.pestana.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.batatinha.pestana.R
import io.github.batatinha.pestana.AlbumRef
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.ArtistRef
import io.github.batatinha.pestana.Screen
import io.github.batatinha.pestana.Sheet
import io.github.batatinha.pestana.SongRef
import io.github.batatinha.pestana.Source
import kotlinx.coroutines.launch

private val LIB_TABS = listOf(R.string.playlists, R.string.songs, R.string.artists, R.string.albums, R.string.my_sheets)

@Composable
fun LibraryScreen(state: AppState) {
    val t = LocalReading.current
    var tab by rememberSaveable { mutableStateOf(0) }
    var newList by remember { mutableStateOf(false) }
    // Playlists picked by holding one: the top bar then offers to delete them.
    var picked by remember { mutableStateOf(setOf<Long>()) }
    var deletingPicked by remember { mutableStateOf(false) }
    BackHandler(enabled = picked.isNotEmpty()) { picked = emptySet() }
    val v = state.dataVersion
    // Editing playlists or favorite songs: pin them and move them up and down.
    var editing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = editing) { editing = false }
    val favSongs = remember(v, tab) { if (tab == 1) state.db.favs("song").map { SongRef(it.id, it.title, it.sub) } else emptyList() }
    val pinnedSongs = remember(v, tab) { if (tab == 1) state.db.pinnedFavSongs() else emptySet() }
    val favAdded = remember(v, tab) { if (tab == 1) state.db.favSongsAdded() else emptyMap() }
    val favOrder = rememberSongOrder(
        state, "favs", favSongs, stringResource(R.string.order_custom), sorts = Sort.entries,
        active = !editing, pinned = pinnedSongs, added = favAdded,
    )
    val listOrder = rememberPlaylistOrder(state)
    val allLists = remember(v, tab) { if (tab == 0) state.db.playlists() else emptyList() }
    val waitingFavs = rememberWaiting(state, favSongs)
    Column(Modifier.fillMaxSize()) {
        if (picked.isNotEmpty()) {
            TopBar(pluralStringResource(R.plurals.playlists_selected, picked.size, picked.size), null, onBack = { picked = emptySet() }) {
                IconButton(onClick = { deletingPicked = true }) { Icon(Ic.Trash, stringResource(R.string.delete_selected), tint = t.text) }
            }
        } else {
            TopBar(stringResource(R.string.nav_library), stringResource(R.string.library_subtitle)) {
                if (tab == 0 || tab == 1) IconButton(onClick = { editing = !editing }) {
                    Icon(if (editing) Ic.Check else Ic.Edit, stringResource(R.string.edit), tint = if (editing) t.chord else t.text)
                }
                if (tab == 0 && !editing) IconButton(onClick = { newList = true }) { Icon(Ic.Plus, stringResource(R.string.new_playlist), tint = t.text) }
                if (tab == 4) IconButton(onClick = { state.go(Screen.Import()) }) { Icon(Ic.Plus, stringResource(R.string.import_sheet), tint = t.text) }
            }
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LIB_TABS.forEachIndexed { i, s -> Pill(stringResource(s), tab == i) { tab = i; picked = emptySet(); editing = false } }
        }
        DownloadBanner(state)
        // Above the list, so it stays in sight when the list scrolls or leaves editing.
        if (tab == 0 && !editing && allLists.size > 1) listOrder.Bar()
        if (tab == 1 && !editing && favSongs.isNotEmpty()) favOrder.bar()
        Spacer(Modifier.height(4.dp))
        // A new order starts from the top.
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val orderKey = "$tab ${listOrder.sort} ${listOrder.reversed} ${favOrder.sort} ${favOrder.reversed}"
        var lastOrder by rememberSaveable { mutableStateOf(orderKey) }
        LaunchedEffect(orderKey) { if (orderKey != lastOrder) { lastOrder = orderKey; listState.scrollToItem(0) } }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = ListPadding) {
            when (tab) {
                0 -> {
                    val lists = listOrder.arrange(allLists)
                    if (lists.isEmpty()) item { EmptyState(stringResource(R.string.no_playlists), stringResource(R.string.no_playlists_body)) }
                    if (editing) {
                        // Pinned ones stay on top; each moves among its own group. Moving one keeps
                        // the order seen as the custom one.
                        itemsIndexed(lists, key = { _, p -> p.id }) { i, p ->
                            fun move(d: Int) {
                                val j = i + d
                                if (j !in lists.indices || lists[j].pinned != p.pinned) return
                                state.db.reorderPlaylists(lists.map { it.id }.toMutableList().apply { add(j, removeAt(i)) })
                                listOrder.custom()
                                state.changed()
                            }
                            ListRow(p.name, null, leading = { PlaylistCover(p) }, trailing = {
                                ReorderButtons(
                                    pinned = p.pinned,
                                    canUp = i > 0 && lists[i - 1].pinned == p.pinned,
                                    canDown = i < lists.lastIndex && lists[i + 1].pinned == p.pinned,
                                    onPin = {
                                        // Keep the order seen: what was sorted stays where it was.
                                        if (listOrder.sort == ListSort.CUSTOM) state.db.reorderPlaylists(lists.map { it.id })
                                        state.db.pinPlaylist(p.id, !p.pinned); state.changed()
                                    },
                                    onUp = { move(-1) }, onDown = { move(1) },
                                )
                            }) {}
                        }
                    } else items(lists, key = { it.id }) { p ->
                        ListRow(
                            p.name, pluralStringResource(R.plurals.songs_count, p.count, p.count),
                            leading = { PlaylistCover(p, picked = p.id in picked) },
                            trailing = if (p.pinned) ({ Icon(Ic.Pin, stringResource(R.string.pinned), Modifier.size(18.dp), tint = t.chord) }) else null,
                            selected = p.id in picked,
                            onLongClick = { picked = if (p.id in picked) picked - p.id else picked + p.id },
                        ) {
                            // While picking, a tap picks too.
                            if (picked.isEmpty()) state.go(Screen.PlaylistDetail(p.id, p.name))
                            else picked = if (p.id in picked) picked - p.id else picked + p.id
                        }
                    }
                }
                1 -> {
                    val songs = favOrder.shown
                    if (favSongs.isEmpty()) item { EmptyState(stringResource(R.string.no_fav_songs), stringResource(R.string.no_fav_songs_body)) }
                    if (favSongs.isNotEmpty() && songs.isEmpty()) item { EmptyState(stringResource(R.string.no_filter_match), stringResource(R.string.no_filter_match_body)) }
                    if (editing) {
                        // The list as it was shown, pinned ones first; moving a song keeps it as the custom order.
                        val list = favOrder.arranged
                        itemsIndexed(list, key = { _, s -> s.id }) { i, s ->
                            val on = s.id in pinnedSongs
                            fun same(j: Int) = j in list.indices && (list[j].id in pinnedSongs) == on
                            fun move(d: Int) {
                                if (!same(i + d)) return
                                state.db.reorderFavSongs(list.map { it.id }.toMutableList().apply { add(i + d, removeAt(i)) })
                                favOrder.custom()
                                state.changed()
                            }
                            ListRow(s.title, s.artist, leading = { SongThumb(s) }, trailing = {
                                ReorderButtons(
                                    pinned = on, canUp = same(i - 1), canDown = same(i + 1),
                                    onPin = {
                                        // The custom order stays as the user left it, to come back to.
                                        if (favOrder.sort == Sort.MANUAL) state.db.reorderFavSongs(list.map { it.id })
                                        state.db.pinFavSong(s.id, !on); state.changed()
                                    },
                                    onUp = { move(-1) }, onDown = { move(1) },
                                )
                            }) {}
                        }
                    } else items(songs, key = { it.id }) { s ->
                        ListRow(
                            s.title, favOrder.subtitle(s), leading = { SongThumb(s) },
                            trailing = when {
                                s.id in pinnedSongs -> ({ Icon(Ic.Pin, stringResource(R.string.pinned), Modifier.size(18.dp), tint = t.chord) })
                                s.id in waitingFavs -> ({ PendingMark() })
                                else -> null
                            },
                            dim = s.id in waitingFavs,
                        ) { state.openSong(s, songs) }
                    }
                }
                2 -> {
                    val artists = state.db.favs("artist")
                    if (artists.isEmpty()) item { EmptyState(stringResource(R.string.no_fav_artists), stringResource(R.string.no_fav_artists_body)) }
                    items(artists, key = { it.id }) { a ->
                        ListRow(a.title, null, leading = { Monogram(a.title, url = io.github.batatinha.pestana.Images.artist(a.id)) }) { state.go(Screen.Artist(ArtistRef(a.id, a.title))) }
                    }
                }
                3 -> {
                    val albums = state.db.favs("album")
                    if (albums.isEmpty()) item { EmptyState(stringResource(R.string.no_fav_albums), stringResource(R.string.no_fav_albums_body)) }
                    items(albums, key = { it.id }) { a ->
                        val (artistSlug, slug) = a.id.split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                        ListRow(a.title, listOf(a.sub, a.extra).filter { it.isNotBlank() }.joinToString(" · "), leading = { Monogram(a.title, Ic.Album, round = false, url = io.github.batatinha.pestana.Images.album(a.id)) }) {
                            state.go(Screen.Album(AlbumRef(slug, a.title, a.sub, artistSlug, a.extra)))
                        }
                    }
                }
                4 -> {
                    val local = state.db.localSongs()
                    val versions = state.db.userVersions()
                    if (local.isEmpty() && versions.isEmpty()) item { EmptyState(stringResource(R.string.no_own_sheets), stringResource(R.string.no_own_sheets_body)) }
                    items(local, key = { it.id }) { SongRow(state, it, local) }
                    // Versions opened by their own link: open the song on that version.
                    items(versions, key = { "v" + it.url }) { uv ->
                        val ref = SongRef(uv.songId, uv.title, uv.artist)
                        ListRow(
                            "${uv.title} (${uv.label})", uv.artist, leading = { SongThumb(ref) },
                            trailing = {
                                IconButton(onClick = { state.db.deleteUserVersion(uv.songId, uv.url); state.changed() }) {
                                    Icon(Ic.Trash, stringResource(R.string.remove), tint = t.muted)
                                }
                            },
                        ) {
                            val version = state.db.reference(SongRef.fromLink(uv.url, uv.title, uv.artist).id)
                                ?: SongRef.fromLink(uv.url, uv.title, uv.artist).copy(edition = uv.label, variantLabel = uv.label)
                            state.go(Screen.Song(version, matches = listOf(ref)))
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(v.coerceAtMost(0).dp)) }
        }
    }
    if (deletingPicked) {
        val n = picked.size
        AlertDialog(
            onDismissRequest = { deletingPicked = false }, containerColor = t.surface,
            title = { Text(if (n == 1) stringResource(R.string.delete_selected_playlist_q) else pluralStringResource(R.plurals.delete_selected_playlists_q, n, n)) },
            text = { Text(stringResource(R.string.delete_playlists_body)) },
            confirmButton = {
                TextButton(onClick = {
                    picked.forEach { state.db.deletePlaylist(it) }
                    picked = emptySet(); deletingPicked = false; state.changed()
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deletingPicked = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (newList) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newList = false },
            containerColor = t.surface,
            title = { Text(stringResource(R.string.new_playlist)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text(stringResource(R.string.name)) }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    state.db.createPlaylist(name.trim()); state.changed(); newList = false
                }) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton(onClick = { newList = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun PlaylistScreen(state: AppState, id: Long, initialName: String) {
    val t = LocalReading.current
    var name by remember { mutableStateOf(initialName) }
    var songs by remember(state.dataVersion) { mutableStateOf(state.db.playlistSongs(id)) }
    var editing by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    // Songs picked by holding one: the top bar then offers to add them to another playlist or take them out.
    var picked by remember { mutableStateOf(setOf<String>()) }
    var copyingPicked by remember { mutableStateOf(false) }
    var removingPicked by remember { mutableStateOf(false) }
    BackHandler(enabled = picked.isNotEmpty()) { picked = emptySet() }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val info = remember(state.dataVersion, songs.size) { state.db.playlist(id) }
    // A picture of the user's own for the playlist, instead of its artists' photos.
    val pickCover = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) scope.launch {
            val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { io.github.batatinha.pestana.Covers.save(ctx, id, uri) }.getOrNull()
            }
            if (saved == null) {
                state.toast = ctx.getString(R.string.toast_invalid_file)
            } else {
                io.github.batatinha.pestana.Covers.drop(state.db.playlist(id)?.image)
                state.db.setPlaylistImage(id, saved)
                state.changed()
            }
        }
    }
    fun togglePick(songId: String) { picked = if (songId in picked) picked - songId else picked + songId }

    // Moving songs up and down starts from the order shown, which then becomes the custom one.
    val order = rememberSongOrder(state, "playlist$id", songs, stringResource(R.string.order_playlist), active = !editing)
    val shown = order.shown
    val filtering = order.filtering

    Column(Modifier.fillMaxSize()) {
        val count = pluralStringResource(R.plurals.songs_count, songs.size, songs.size)
        if (picked.isNotEmpty()) {
            TopBar(pluralStringResource(R.plurals.songs_selected, picked.size, picked.size), null, onBack = { picked = emptySet() }) {
                IconButton(onClick = { copyingPicked = true }) { Icon(Ic.Plus, stringResource(R.string.add_to_other_playlist), tint = t.text) }
                IconButton(onClick = { removingPicked = true }) { Icon(Ic.Trash, stringResource(R.string.remove_from_playlist), tint = t.text) }
            }
        } else {
            TopBar(name, if (filtering && !editing) stringResource(R.string.n_of_count, shown.size, count) else count, onBack = { state.back() }) {
                IconButton(onClick = { editing = !editing; picked = emptySet() }) { Icon(if (editing) Ic.Check else Ic.Edit, stringResource(R.string.edit), tint = if (editing) t.chord else t.text) }
            }
        }
        if (editing) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(stringResource(R.string.rename), false) { renaming = true }
                Pill(stringResource(R.string.choose_cover), false) {
                    pickCover.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                if (info?.image?.isNotBlank() == true) Pill(stringResource(R.string.remove_cover), false) {
                    io.github.batatinha.pestana.Covers.drop(info.image)
                    state.db.setPlaylistImage(id, "")
                    state.changed()
                }
                Pill(stringResource(R.string.delete_playlist), false) { deleting = true }
            }
        } else if (songs.isNotEmpty()) {
            order.bar()
        }
        DownloadBanner(state)
        // While sheets are being saved, the songs not on the phone yet are faded; they open all the same.
        val waiting = rememberWaiting(state, songs)
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val orderKey = "${order.sort} ${order.reversed}"
        var lastOrder by rememberSaveable { mutableStateOf(orderKey) }
        LaunchedEffect(orderKey) { if (orderKey != lastOrder) { lastOrder = orderKey; listState.scrollToItem(0) } }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = ListPadding) {
            if (!editing && picked.isEmpty()) item {
                if (info != null && (info.image.isNotBlank() || info.artists.isNotEmpty())) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) { PlaylistCover(info, size = 180.dp) }
                }
                // Where an imported playlist came from, kept out of the way.
                if (info != null && info.source.isNotBlank()) {
                    Text(
                        info.source, color = t.muted.copy(alpha = 0.7f), fontSize = 11.sp, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 6.dp),
                    )
                }
            }
            if (songs.isEmpty()) item { EmptyState(stringResource(R.string.empty_playlist), stringResource(R.string.empty_playlist_body)) }
            if (songs.isNotEmpty() && shown.isEmpty()) item { EmptyState(stringResource(R.string.no_filter_match), stringResource(R.string.no_filter_match_body)) }
            itemsIndexed(if (editing) order.arranged else shown, key = { _, s -> s.id }) { i, s ->
                if (editing) {
                    fun move(d: Int) {
                        songs = order.arranged.toMutableList().apply { add(i + d, removeAt(i)) }
                        state.db.reorderPlaylist(id, songs)
                        order.custom()
                    }
                    ListRow(s.title, s.artist, leading = { SongThumb(s) }, trailing = {
                        Row {
                            IconButton(enabled = i > 0, onClick = { move(-1) }) { Icon(Ic.Up, stringResource(R.string.move_up), tint = t.muted) }
                            IconButton(enabled = i < songs.lastIndex, onClick = { move(1) }) { Icon(Ic.Down, stringResource(R.string.move_down), tint = t.muted) }
                            IconButton(onClick = { state.db.removeFromPlaylist(id, s.id); state.changed() }) { Icon(Ic.Trash, stringResource(R.string.remove), tint = t.muted) }
                        }
                    }) {}
                } else {
                    val on = s.id in picked
                    ListRow(
                        s.title, order.subtitle(s),
                        leading = { if (on) Monogram(s.title, Ic.Check, round = false) else SongThumb(s) },
                        selected = on,
                        onLongClick = { togglePick(s.id) },
                        dim = s.id in waiting,
                        trailing = if (s.id in waiting && !on) ({ PendingMark() }) else null,
                    ) {
                        // While picking, a tap picks too.
                        if (picked.isEmpty()) state.openSong(s, shown) else togglePick(s.id)
                    }
                }
            }
        }
    }
    if (copyingPicked) {
        AddToPlaylistDialog(state, songs.filter { it.id in picked }, exclude = id) { added ->
            copyingPicked = false
            if (added) picked = emptySet()
        }
    }
    if (removingPicked) {
        val n = picked.size
        AlertDialog(
            onDismissRequest = { removingPicked = false }, containerColor = t.surface,
            title = { Text(if (n == 1) stringResource(R.string.remove_selected_song_q) else pluralStringResource(R.plurals.remove_selected_songs_q, n, n)) },
            text = { Text(stringResource(R.string.remove_songs_body)) },
            confirmButton = {
                TextButton(onClick = {
                    picked.forEach { state.db.removeFromPlaylist(id, it) }
                    picked = emptySet(); removingPicked = false; state.changed()
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = { TextButton(onClick = { removingPicked = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (renaming) {
        var n by remember { mutableStateOf(name) }
        AlertDialog(
            onDismissRequest = { renaming = false }, containerColor = t.surface,
            title = { Text(stringResource(R.string.rename)) },
            text = { OutlinedTextField(n, { n = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = n.isNotBlank(), onClick = {
                    state.db.renamePlaylist(id, n.trim()); name = n.trim(); state.changed(); renaming = false
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false }, containerColor = t.surface,
            title = { Text(stringResource(R.string.delete_named_q, name)) },
            text = { Text(stringResource(R.string.delete_playlist_body)) },
            confirmButton = { TextButton(onClick = { state.db.deletePlaylist(id); state.changed(); deleting = false; state.back() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Paste a chord sheet, or a link to one, and keep it locally. */
@Composable
fun ImportScreen(state: AppState, initialText: String, initialLink: String) {
    val t = LocalReading.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf("") }
    var artist by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf(initialText) }
    var link by rememberSaveable { mutableStateOf(initialLink) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun fetchLink() {
        val l = link.trim()
        if (!l.startsWith("http")) { error = ctx.getString(R.string.paste_http_link); return }
        if (Source.isPlaylistLink(l)) { state.replace(Screen.ImportPlaylist(l)); return }
        busy = true; error = null
        scope.launch {
            runCatching {
                val ref = SongRef.fromLink(l, "", "")
                val s = Source.fetchSheet(ctx, l, ref.id, "", "")
                // One version of a song ("…/dosed/versao-2.html"): kept with the song, among
                // its versions, and opened there; listed in "My sheets".
                val main = Source.mainSongOf(ctx, l, s)
                if (main != null) {
                    val label = Source.versionNameOf(s.title).ifBlank { if (Source.isUg(l)) "" else Source.versionNameOfLink(l) }.ifBlank {
                        if (Source.isUg(l)) Source.UG_LABEL + " " + Source.ugKind(l).ifBlank { "chords" } else ctx.getString(R.string.my_version)
                    }.replaceFirstChar { it.uppercase() }
                    state.db.saveSheet(s.copy(songId = main.id))
                    state.db.addUserVersion(io.github.batatinha.pestana.Db.UserVersion(main.id, s.url, label, main.title.ifBlank { s.title }, main.artist.ifBlank { s.artist }))
                    state.changed()
                    val version = SongRef.fromLink(s.url, s.title, s.artist).copy(edition = label, variantLabel = label)
                    state.replace(Screen.Song(version, matches = listOf(main)))
                } else {
                    state.db.saveSheet(s)
                    state.replace(Screen.Song(SongRef.fromLink(l, s.title.ifBlank { ctx.getString(R.string.untitled) }, s.artist)))
                }
            }.onFailure { error = it.message ?: ctx.getString(R.string.error_read_link) }
            busy = false
        }
    }

    LaunchedEffect(initialLink) { if (initialLink.isNotBlank()) fetchLink() }

    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(stringResource(R.string.import_sheet), stringResource(R.string.import_sheet_subtitle), onBack = { state.back() })
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.chord, trackColor = t.bg)
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            item {
                SectionTitle(stringResource(R.string.import_from_link), Modifier.padding(start = 0.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(link, { link = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("https://…") })
                    Spacer(Modifier.size(8.dp))
                    Button(onClick = ::fetchLink, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = t.chord, contentColor = t.bg)) { Text(stringResource(R.string.open)) }
                }
                error?.let { Text(it, color = t.chord, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(10.dp))
                Pill(stringResource(R.string.import_cc_playlist), false) { state.replace(Screen.ImportPlaylist()) }
                SectionTitle(stringResource(R.string.or_paste_text), Modifier.padding(start = 0.dp))
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.title)) })
                Spacer(Modifier.height(8.dp))
                Row {
                    OutlinedTextField(artist, { artist = it }, Modifier.weight(1f), singleLine = true, label = { Text(stringResource(R.string.artist)) })
                    Spacer(Modifier.size(8.dp))
                    OutlinedTextField(key, { key = it }, Modifier.size(width = 96.dp, height = 64.dp), singleLine = true, label = { Text(stringResource(R.string.key)) })
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().height(360.dp),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = t.text),
                    placeholder = { Text(stringResource(R.string.import_text_hint), fontFamily = FontFamily.Monospace, fontSize = 13.sp) },
                )
                Spacer(Modifier.height(80.dp))
            }
        }
        Box(Modifier.fillMaxWidth().background(t.bg).navigationBarsPadding().padding(16.dp)) {
            Button(
                onClick = {
                    val id = state.db.nextLocalId()
                    val s = Sheet("local:$id", id, title.trim().ifBlank { ctx.getString(R.string.untitled) }, artist.trim(), key.trim(), 0, "", text, emptyList())
                    state.db.saveSheet(s)
                    state.changed()
                    state.replace(Screen.Song(SongRef(id, s.title, s.artist)))
                },
                enabled = text.isNotBlank() && !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = t.chord, contentColor = t.bg),
            ) { Text(stringResource(R.string.save_and_open)) }
        }
    }
}

/** Pin, move up and move down, for a row being arranged. */
@Composable
private fun ReorderButtons(pinned: Boolean, canUp: Boolean, canDown: Boolean, onPin: () -> Unit, onUp: () -> Unit, onDown: () -> Unit) {
    val t = LocalReading.current
    Row {
        IconButton(onClick = onPin) {
            Icon(Ic.Pin, stringResource(if (pinned) R.string.unpin else R.string.pin), tint = if (pinned) t.chord else t.muted)
        }
        IconButton(enabled = canUp, onClick = onUp) { Icon(Ic.Up, stringResource(R.string.move_up), tint = if (canUp) t.muted else t.muted.copy(alpha = 0.3f)) }
        IconButton(enabled = canDown, onClick = onDown) { Icon(Ic.Down, stringResource(R.string.move_down), tint = if (canDown) t.muted else t.muted.copy(alpha = 0.3f)) }
    }
}
