package io.github.batatinha.pestana.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.batatinha.pestana.R
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.Screen
import io.github.batatinha.pestana.SongRef
import io.github.batatinha.pestana.Source
import kotlinx.coroutines.launch

/**
 * Imports playlists into local playlists: paste the link of a Cifra Club
 * playlist, of a Spotify playlist or album (its tracks are looked for on the
 * chord sites, and its cover becomes the playlist's picture), of a playlist
 * shared on Ultimate Guitar, or of a Cifra Club or Spotify profile to pick
 * among its public playlists. Each playlist keeps where it came from.
 */
@Composable
fun ImportPlaylistScreen(state: AppState, initialLink: String) {
    val t = LocalReading.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf(initialLink) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf<Source.PlaylistPage?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var offline by rememberSaveable { mutableStateOf(true) }
    val picked = remember { mutableStateListOf<String>() }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current

    fun read() {
        // The keyboard would cover the songs and playlists the link turns into.
        focus.clearFocus()
        val l = link.trim()
        if (!l.startsWith("http")) { status = ctx.getString(R.string.paste_playlist_link); return }
        busy = true; status = ctx.getString(R.string.reading_page); page = null
        scope.launch {
            runCatching {
                Source.readPlaylistPage(ctx, l) { done, total, reading ->
                    status = ctx.getString(if (reading) R.string.reading_tracks else R.string.matching_tracks, done, total)
                }
            }
                .onSuccess { p ->
                    page = p
                    name = p.title.ifBlank { ctx.getString(R.string.imported_playlist) }
                    picked.clear(); picked.addAll(p.playlists.map { it.url })
                    status = null
                }
                .onFailure { status = it.message ?: ctx.getString(R.string.error_read_link) }
            busy = false
        }
    }

    fun importAll() {
        val p = page ?: return
        if (p.songs.isNotEmpty()) {
            val id = state.savePlaylist(name.trim().ifBlank { ctx.getString(R.string.imported_playlist) }, p.songs, p.image, p.source)
            state.changed()
            if (offline) state.downloadForOffline(p.songs)
            state.replace(Screen.PlaylistDetail(id, name.trim()))
        } else {
            // Read in the background: each list shows up in the library as it is read.
            state.importPlaylists(p.playlists.filter { it.url in picked }, p.source, offline)
            state.tab(Screen.Library)
        }
    }

    LaunchedEffect(initialLink) { if (initialLink.isNotBlank()) read() }

    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(stringResource(R.string.import_playlist), stringResource(R.string.import_playlist_subtitle), onBack = { state.back() })
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.chord, trackColor = t.bg)
        LazyColumn(Modifier.weight(1f)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(
                        stringResource(R.string.import_playlist_help),
                        color = t.muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            link, { link = it }, Modifier.weight(1f), singleLine = true,
                            placeholder = { Text("cifraclub.com.br/… · open.spotify.com/…") },
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                                imeAction = androidx.compose.ui.text.input.ImeAction.Go,
                            ),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { if (!busy) read() }),
                        )
                        Spacer(Modifier.size(8.dp))
                        Button(onClick = ::read, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = t.chord, contentColor = t.bg)) { Text(stringResource(R.string.read)) }
                    }
                    status?.let { Text(it, color = t.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
                }
            }
            val p = page
            if (p != null) {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.download_offline), color = t.text, fontSize = 15.sp)
                            Text(stringResource(R.string.download_offline_sub), color = t.muted, fontSize = 12.sp)
                        }
                        Switch(offline, { offline = it }, colors = SwitchDefaults.colors(checkedTrackColor = t.chord, checkedThumbColor = t.bg))
                    }
                }
                if (p.image.isNotBlank()) {
                    item {
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Monogram(name, Ic.Playlist, round = false, url = p.image, size = 160.dp)
                        }
                    }
                }
                if (p.songs.isNotEmpty()) {
                    item {
                        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true, label = { Text(stringResource(R.string.playlist_name)) })
                        SectionTitle(pluralStringResource(R.plurals.songs_count, p.songs.size, p.songs.size))
                    }
                    items(p.songs, key = { it.id }) { s -> ListRow(s.title, s.artist, leading = { SongThumb(s) }) {} }
                    if (p.missing.isNotEmpty()) {
                        item { SectionTitle(pluralStringResource(R.plurals.tracks_not_found, p.missing.size, p.missing.size)) }
                        items(p.missing) { m -> Text(m, color = t.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 3.dp)) }
                    }
                } else {
                    item {
                        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                SectionTitle(pluralStringResource(R.plurals.playlists_in_profile, p.playlists.size, p.playlists.size))
                            }
                            val every = picked.size == p.playlists.size
                            TextButton(onClick = {
                                picked.clear()
                                if (!every) picked.addAll(p.playlists.map { it.url })
                            }) { Text(stringResource(if (every) R.string.select_none else R.string.select_all), color = t.chord) }
                        }
                    }
                    items(p.playlists, key = { it.url }) { pl ->
                        val sub = if (pl.tracks >= 0) pluralStringResource(R.plurals.songs_count, pl.tracks, pl.tracks) else null
                        ListRow(pl.label, sub, leading = { Monogram(pl.label, Ic.Playlist, round = false, url = pl.image.ifBlank { null }) }, trailing = {
                            Checkbox(pl.url in picked, { on -> if (on) picked.add(pl.url) else picked.remove(pl.url) },
                                colors = CheckboxDefaults.colors(checkedColor = t.chord, checkmarkColor = t.bg))
                        }) { if (pl.url in picked) picked.remove(pl.url) else picked.add(pl.url) }
                    }
                }
            }
        }
        val p = page
        if (p != null) {
            Column(Modifier.fillMaxWidth().background(t.bg).navigationBarsPadding().padding(16.dp)) {
                val n = if (p.songs.isNotEmpty()) p.songs.size else picked.size
                Button(
                    onClick = ::importAll,
                    enabled = !busy && n > 0,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = t.chord, contentColor = t.bg),
                ) { Text(if (p.songs.isNotEmpty()) pluralStringResource(R.plurals.import_n_songs, n, n) else pluralStringResource(R.plurals.import_n_playlists, n, n)) }
            }
        }
    }
}
