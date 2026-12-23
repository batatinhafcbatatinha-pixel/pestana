package io.github.batatinha.pestana.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.batatinha.pestana.R
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.Screen
import io.github.batatinha.pestana.Recording
import io.github.batatinha.pestana.Transcription
import io.github.batatinha.pestana.SongRef
import kotlinx.coroutines.delay

@Composable
fun AppRoot(state: AppState) {
    val t = LocalReading.current
    BackHandler(enabled = state.stack.size > 1 || state.current != Screen.Home) { state.back() }
    val screen = state.current
    // Lists come back where they were left when the screen opened over them closes.
    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val savedKeys = remember { HashSet<String>() }
    fun keyOf(s: Screen) = s.javaClass.name + s.hashCode()
    LaunchedEffect(state.stack.toList()) {
        val open = state.openScreens().mapTo(HashSet(), ::keyOf)
        (savedKeys - open).forEach(saved::removeState)
        savedKeys.clear()
        savedKeys += open
    }
    val showNav = screen !is Screen.Song && screen !is Screen.Import && screen !is Screen.ImportPlaylist
    Box(Modifier.fillMaxSize().background(t.bg)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = screen,
                    transitionSpec = { fadeIn(androidx.compose.animation.core.tween(120)) togetherWith fadeOut(androidx.compose.animation.core.tween(90)) },
                    label = "screen",
                ) { s ->
                    saved.SaveableStateProvider(keyOf(s)) { when (s) {
                        Screen.Home -> HomeScreen(state)
                        Screen.Library -> LibraryScreen(state)
                        Screen.Tuner -> TunerScreen(state)
                        Screen.Metronome -> MetronomeScreen(state)
                        Screen.Settings -> SettingsScreen(state)
                        is Screen.Artist -> ArtistScreen(state, s.artist)
                        is Screen.Album -> AlbumScreen(state, s.album)
                        is Screen.PlaylistDetail -> PlaylistScreen(state, s.id, s.name)
                        is Screen.Song -> SongScreen(state, s.song, s.queue, s.matches)
                        is Screen.Import -> ImportScreen(state, s.text, s.link)
                        is Screen.ImportPlaylist -> ImportPlaylistScreen(state, s.link)
                    } }
                }
            }
            if (showNav) BottomNav(state)
        }
        Toast(state)
        SiteCheck(state)
    }
}

@Composable
private fun BottomNav(state: AppState) {
    val t = LocalReading.current
    Column(Modifier.background(t.bg).navigationBarsPadding()) {
        HorizontalDivider(color = t.line, thickness = 0.5.dp)
        Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            NavItem(state, Screen.Home, Ic.Search, stringResource(R.string.nav_search))
            NavItem(state, Screen.Library, Ic.Library, stringResource(R.string.nav_library))
            NavItem(state, Screen.Tuner, Ic.Tuner, stringResource(R.string.nav_tuner))
            NavItem(state, Screen.Metronome, Ic.Metronome, stringResource(R.string.nav_metronome))
        }
    }
}

@Composable
private fun RowScope.NavItem(state: AppState, root: Screen, icon: ImageVector, label: String) {
    val t = LocalReading.current
    val selected = state.rootTab == root
    Column(
        Modifier.weight(1f).height(60.dp).clickable { if (selected) state.tab(root) else state.tab(root) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(if (selected) t.surface2 else t.bg).padding(horizontal = 18.dp, vertical = 4.dp),
        ) {
            Icon(icon, label, Modifier.size(22.dp), tint = if (selected) t.chord else t.muted)
        }
        Text(label, fontSize = 11.sp, color = if (selected) t.text else t.muted, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun Toast(state: AppState) {
    val msg = state.toast ?: return
    val t = LocalReading.current
    LaunchedEffect(msg) {
        delay(2200)
        state.toast = null
    }
    Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 84.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(shape = RoundedCornerShape(12.dp), color = t.text, shadowElevation = 4.dp) {
            Text(msg, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = t.bg, fontSize = 14.sp)
        }
    }
}

// ---------- shared pieces ----------

@Composable
fun TopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    onSubtitle: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val t = LocalReading.current
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Ic.Back, stringResource(R.string.action_back), tint = t.text) }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = t.text)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    // A link (the artist's page) reads in the chord colour, as on the iPhone.
                    subtitle, fontSize = 13.sp, color = if (onSubtitle != null) t.chord else t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = if (onSubtitle != null) Modifier.clickable(onClick = onSubtitle) else Modifier,
                )
            }
        }
        actions()
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 6.dp),
        style = SectionLabel, color = LocalReading.current.muted,
    )
}

/**
 * Photo (artist or album cover) with a letter/icon placeholder underneath, so
 * rows never jump while the picture loads. Pictures are cached in memory only.
 */
@Composable
fun Monogram(
    text: String,
    icon: ImageVector? = null,
    round: Boolean = true,
    url: String? = null,
    size: androidx.compose.ui.unit.Dp = 42.dp,
) {
    val t = LocalReading.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    Box(
        Modifier.size(size).clip(if (round) CircleShape else RoundedCornerShape(if (size > 60.dp) 16.dp else 10.dp)).background(t.surface2),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(size * 0.48f), tint = t.muted)
        } else {
            Text(text.trim().take(1).uppercase(), color = t.chord, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.4f).sp)
        }
        if (!url.isNullOrEmpty()) {
            // Request only the size drawn, so memory stays small.
            val req = remember(url, px) { coil.request.ImageRequest.Builder(ctx).data(url).size(px).build() }
            coil.compose.AsyncImage(req, null, Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        }
    }
}

/**
 * A playlist's picture: its own cover (a Spotify list's), else the photos of
 * the artists of its first songs, four in a grid when there are four, else one.
 */
@Composable
fun PlaylistCover(p: io.github.batatinha.pestana.Playlist, size: androidx.compose.ui.unit.Dp = 42.dp, picked: Boolean = false) {
    val t = LocalReading.current
    val ctx = LocalContext.current
    if (picked) { Monogram(p.name, Ic.Check, round = false, size = size); return }
    if (p.image.isNotBlank()) { Monogram(p.name, Ic.Playlist, round = false, url = p.image, size = size); return }
    // Look up the photos of the first artists the app has none of yet.
    val wanted = p.artists.take(6)
    LaunchedEffect(wanted) { wanted.forEach { io.github.batatinha.pestana.Images.ensureArtist(ctx, it) } }
    val photos = p.artists.mapNotNull { io.github.batatinha.pestana.Images.artist(it) }.distinct()
    when {
        photos.size >= 4 -> {
            val half = size / 2
            val px = with(androidx.compose.ui.platform.LocalDensity.current) { half.roundToPx() }
            Column(Modifier.size(size).clip(RoundedCornerShape(if (size > 60.dp) 16.dp else 10.dp)).background(t.surface2)) {
                for (row in 0..1) Row {
                    for (col in 0..1) {
                        val url = photos[row * 2 + col]
                        val req = remember(url, px) { coil.request.ImageRequest.Builder(ctx).data(url).size(px).build() }
                        coil.compose.AsyncImage(req, null, Modifier.size(half), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    }
                }
            }
        }
        photos.isNotEmpty() -> Monogram(p.name, Ic.Playlist, round = false, url = photos[0], size = size)
        else -> Monogram(p.name, Ic.Playlist, round = false, size = size)
    }
}

/** Artist photo for a song row; looks it up once if the search never saw this artist. */
@Composable
fun SongThumb(s: SongRef, size: androidx.compose.ui.unit.Dp = 42.dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Songsterr's addresses do not name the artist: found by the name, written as the other sites do.
    val slug = remember(s) { s.artistSlug.ifEmpty { if (s.isLocal) "" else io.github.batatinha.pestana.Songsterr.slug(s.artist, "") } }
    val url = io.github.batatinha.pestana.Images.artist(slug)
    if (url == null && !s.isLocal) LaunchedEffect(slug) { io.github.batatinha.pestana.Images.ensureArtist(ctx, slug) }
    Monogram(s.title, Ic.Note, round = false, url = url, size = size)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    /** Shown faded: a song whose sheet is still on its way (it opens all the same). */
    dim: Boolean = false,
    onClick: () -> Unit,
) {
    val t = LocalReading.current
    Row(
        Modifier.fillMaxWidth().background(if (selected) t.surface else t.bg.copy(alpha = 0f))
            .alpha(if (dim) 0.45f else 1f)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = t.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = t.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) trailing()
    }
}

/** The songs of `songs` with no sheet on the phone yet: shown faded, with [PendingMark]. */
@Composable
fun rememberWaiting(state: AppState, songs: List<SongRef>): Set<String> =
    remember(state.savedVersion, state.dataVersion, songs) {
        val have = state.db.songsWithSheet()
        songs.filter { !it.isLocal && it.id !in have }.mapTo(HashSet()) { it.id }
    }

/** A song whose sheet is still being downloaded. */
@Composable
fun PendingMark() {
    Icon(Ic.Import, stringResource(R.string.song_still_downloading), Modifier.size(18.dp), tint = LocalReading.current.muted)
}

/** A small line when a newer version is out: update now, or close it for good (Settings still offers it). */
@Composable
fun UpdateNotice(state: AppState) {
    val t = LocalReading.current
    val u = state.update ?: return
    if (u.version == state.updateHidden) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(t.surface)
            .padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val p = state.updateProgress
        Text(
            if (p != null) stringResource(R.string.update_downloading, (p * 100).toInt()) else stringResource(R.string.update_available, u.version),
            color = t.text, fontSize = 13.sp, modifier = Modifier.weight(1f),
        )
        androidx.compose.material3.TextButton(onClick = { state.installUpdate() }, enabled = p == null) {
            Text(stringResource(R.string.update_action), color = t.chord, fontSize = 13.sp)
        }
        IconButton(onClick = { state.hideUpdate() }) { Icon(Ic.Close, stringResource(R.string.update_hide), Modifier.size(18.dp), tint = t.muted) }
    }
}

/** What is being imported or saved for offline use, with how far it got; nothing when idle. */
@Composable
fun DownloadBanner(state: AppState) {
    val t = LocalReading.current
    val importing = state.importing
    val download = state.download
    val paused = state.pausedUntil
    if (importing == null && download == null && paused != null) {
        val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(paused))
        Text(stringResource(R.string.downloads_paused, at), color = t.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        return
    }
    if (importing == null && download == null) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Text(
            importing ?: stringResource(R.string.downloading_sheets, download!!.first, download.second),
            color = t.muted, fontSize = 13.sp,
        )
        Spacer(Modifier.height(4.dp))
        if (importing == null && download != null && download.second > 0) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { download.first.toFloat() / download.second },
                modifier = Modifier.fillMaxWidth(), color = t.chord, trackColor = t.surface,
            )
        } else {
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.chord, trackColor = t.surface)
        }
    }
}

@Composable
fun SongRow(
    state: AppState,
    s: SongRef,
    queue: List<SongRef> = emptyList(),
    matches: List<SongRef> = emptyList(),
    trailing: @Composable (() -> Unit)? = null,
) {
    val chosen = remember(s) { Transcription(s) }
    val detail = if (matches.isEmpty()) s.artist else listOfNotNull(
        s.artist, chosen.source.label.takeIf(String::isNotBlank),
        recordingLabel(chosen).takeUnless { chosen.info.kind == Recording.Kind.UNKNOWN },
        scopeLabel(chosen.info.scope).takeUnless { chosen.info.scope == Recording.Scope.FULL },
    ).joinToString(" · ")
    ListRow(
        if (matches.isEmpty()) s.title else chosen.info.baseTitle, detail,
        leading = { SongThumb(s) },
        trailing = trailing,
    ) { state.go(Screen.Song(s, queue, matches)) }
}

@Composable
fun FavButton(on: Boolean, onToggle: () -> Unit) {
    val t = LocalReading.current
    IconButton(onClick = onToggle) {
        Icon(if (on) Ic.HeartFilled else Ic.Heart, stringResource(if (on) R.string.action_unfavorite else R.string.action_favorite), tint = if (on) t.chord else t.muted)
    }
}

@Composable
fun EmptyState(title: String, body: String) {
    val t = LocalReading.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = t.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(body, color = t.muted, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit) = Pill(text, selected, 14.sp, onClick)

@Composable
fun Pill(text: String, selected: Boolean, size: androidx.compose.ui.unit.TextUnit, onClick: () -> Unit) {
    val t = LocalReading.current
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (selected) t.text else t.surface).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        // A larger symbol keeps the height of the buttons beside it.
        val line = with(LocalDensity.current) { 24.sp.toDp() }
        Text(
            text, color = if (selected) t.bg else t.text, fontSize = size, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = if (size > 14.sp) Modifier.height(line).wrapContentHeight(unbounded = true) else Modifier,
        )
    }
}

/** Musical symbols are drawn small in the font: this size matches the text of the other pills, in the same height. */
val SymbolSize = 20.sp

/** The flat is drawn smaller than the sharp in the phone's font: at this size they match. */
val FlatSize = 28.sp

/** Choose (or create) a playlist and add the song to it. */
@Composable
fun AddToPlaylistDialog(state: AppState, song: SongRef, onDismiss: () -> Unit) =
    AddToPlaylistDialog(state, listOf(song)) { onDismiss() }

/**
 * Choose (or create) a playlist and add the songs to it; `exclude` is left out
 * of the choices (the playlist they come from). `onDone` tells whether they were added.
 */
@Composable
fun AddToPlaylistDialog(state: AppState, songs: List<SongRef>, exclude: Long? = null, onDone: (Boolean) -> Unit) {
    val t = LocalReading.current
    val res = LocalContext.current.resources
    val lists = remember(state.dataVersion, exclude) { state.db.playlists().filter { it.id != exclude } }
    // A song goes into a playlist only once: what a playlist already has is left out.
    val having = remember(state.dataVersion, songs) { state.db.playlistsHaving(songs.map { it.id }) }
    var creating by rememberSaveable { mutableStateOf(lists.isEmpty()) }
    var name by rememberSaveable { mutableStateOf("") }
    fun add(id: Long, listName: String) {
        val has = having[id].orEmpty()
        val missing = songs.filter { it.id !in has }
        missing.forEach { state.db.addToPlaylist(id, it) }
        state.changed()
        val already = songs.size - missing.size
        state.toast = when {
            missing.size == 1 && already == 0 -> res.getString(R.string.toast_added_to, listName)
            already == 0 -> res.getQuantityString(R.plurals.toast_songs_added_to, missing.size, missing.size, listName)
            else -> res.getQuantityString(R.plurals.toast_added_to_some_already, missing.size, missing.size, listName, already)
        }
        onDone(true)
    }
    AlertDialog(
        onDismissRequest = { onDone(false) },
        containerColor = t.surface,
        title = { Text(stringResource(if (creating) R.string.new_playlist else R.string.add_to_playlist), color = t.text) },
        text = {
            if (creating) {
                OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text(stringResource(R.string.playlist_name_hint)) })
            } else {
                LazyColumn {
                    items(lists, key = { it.id }) { p ->
                        val full = having[p.id].orEmpty().size >= songs.distinctBy { it.id }.size
                        val sub = when {
                            full && songs.size == 1 -> stringResource(R.string.already_in_playlist_one)
                            full -> stringResource(R.string.already_in_playlist_all)
                            else -> pluralStringResource(R.plurals.songs_count, p.count, p.count)
                        }
                        Box(Modifier.alpha(if (full) 0.45f else 1f)) {
                            ListRow(p.name, sub, leading = { Monogram(p.name, if (full) Ic.Check else Ic.Playlist, round = false) }) {
                                if (!full) add(p.id, p.name)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (creating) {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    add(state.db.createPlaylist(name.trim()), name.trim())
                }) { Text(stringResource(R.string.create_and_add)) }
            } else {
                TextButton(onClick = { creating = true }) { Text(stringResource(R.string.new_playlist)) }
            }
        },
        dismissButton = { TextButton(onClick = { onDone(false) }) { Text(stringResource(R.string.cancel)) } },
    )
}

val ListPadding = PaddingValues(bottom = 24.dp)
