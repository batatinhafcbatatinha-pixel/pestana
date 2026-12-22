package io.github.batatinha.pestana.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.batatinha.pestana.CatalogSearch
import io.github.batatinha.pestana.SheetSource
import io.github.batatinha.pestana.Transcription
import io.github.batatinha.pestana.preferredTranscription
import io.github.batatinha.pestana.searchOrNull
import io.github.batatinha.pestana.searchSongGroups
import io.github.batatinha.pestana.searchRepresentative
import io.github.batatinha.pestana.R
import io.github.batatinha.pestana.AlbumRef
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.ArtistRef
import io.github.batatinha.pestana.Screen
import io.github.batatinha.pestana.SearchResults
import io.github.batatinha.pestana.SongRef
import io.github.batatinha.pestana.Source
import kotlinx.coroutines.delay

/** The app mark: six strings and a barre. */
@Composable
fun Logo(size: androidx.compose.ui.unit.Dp = 28.dp) {
    val t = LocalReading.current
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        for (i in 0 until 6) {
            val y = h * (0.2f + i * 0.12f)
            drawLine(t.text.copy(alpha = 0.85f), Offset(w * 0.06f, y), Offset(w * 0.94f, y), strokeWidth = w * (0.025f + i * 0.006f))
        }
        drawRoundRect(t.chord, Offset(w * 0.38f, h * 0.1f), Size(w * 0.2f, h * 0.84f), CornerRadius(w * 0.1f))
    }
}

@Composable
fun HomeScreen(state: AppState) {
    val t = LocalReading.current
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val h = state.search
    val query = h.query
    val results = h.results
    fun ask(text: String) = h.ask(text, if (state.settings.source == SheetSource.SONGSTERR.preference) CatalogSearch.providers
        else CatalogSearch.providers - SheetSource.SONGSTERR)
    val recents = remember(state.dataVersion) { state.db.recents() }

    val catalog = remember(ctx) { CatalogSearch(ctx) }

    LaunchedEffect(query, h.page) {
        val page = h.page
        // Back from a result: the list is still here.
        if (h.answered == query to page) return@LaunchedEffect
        if (page == 1) {
            h.results = SearchResults()
            h.error = null
            h.silent = emptySet()
            h.answered = null
            h.list.requestScrollToItem(0)
        }
        h.loading = query.isNotBlank()
        if (!h.loading) return@LaunchedEffect
        if (page == 1) delay(280)
        val requested = h.nextSources
        val pages = catalog.page(query, page, requested)
        val cc = pages[SheetSource.CIFRA_CLUB]?.results
        val added = pages.values.flatMap { it.results.songs }
        h.results = SearchResults(
            artists = (h.results.artists + cc?.artists.orEmpty()).distinctBy { it.slug },
            songs = (h.results.songs + added).distinctBy { it.id },
            albums = (h.results.albums + cc?.albums.orEmpty()).distinctBy { it.key },
        )
        h.silent = requested - pages.keys
        val seenBySource = h.seenBySource
        h.nextSources = pages.filter { (source, answer) ->
            answer.hasMore && (page == 1 || answer.results.songs.any { it.id !in seenBySource[source].orEmpty() })
        }.keys
        h.seenBySource = seenBySource + pages.mapValues { (source, answer) ->
            seenBySource[source].orEmpty() + answer.results.songs.map { it.id }
        }
        if (pages.isEmpty() && h.results.isEmpty) h.error = ctx.getString(R.string.error_search_offline)
        h.loading = false
        // Nothing answered: asked again when the person comes back to it.
        if (pages.isNotEmpty()) h.answered = query to page
        if (page == 1 && cc != null) {
            val shown = h.results
            val more = searchOrNull { Source.moreArtists(ctx, query, shown) }
            if (more != null && h.results === shown && more.size > shown.artists.size) h.results = shown.copy(artists = more)
        }
    }
    val groups = remember(results.songs) { searchSongGroups(results.songs) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(start = 20.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Logo(26.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.app_name), fontSize = 21.sp, fontWeight = FontWeight.Bold, color = t.text, modifier = Modifier.weight(1f))
            IconButton(onClick = { state.go(Screen.Import()) }) { Icon(Ic.Import, stringResource(R.string.import_sheet), tint = t.muted) }
            IconButton(onClick = { state.go(Screen.Settings) }) { Icon(Ic.Settings, stringResource(R.string.settings), tint = t.muted) }
        }
        // Search field
        Row(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(24.dp)).background(t.surface)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Ic.Search, null, Modifier.size(20.dp), tint = t.muted)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text(stringResource(R.string.search_hint), color = t.muted, fontSize = 16.sp)
                BasicTextField(
                    query, ::ask, singleLine = true,
                    textStyle = TextStyle(color = t.text, fontSize = 16.sp),
                    cursorBrush = SolidColor(t.chord),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Icon(Ic.Close, stringResource(R.string.action_clear), Modifier.size(20.dp).clickable { ask("") }, tint = t.muted)
            }
        }
        Box(Modifier.height(3.dp).fillMaxWidth().padding(horizontal = 32.dp)) {
            if (h.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.chord, trackColor = t.bg)
        }
        UpdateNotice(state)
        // The artist searched by name comes before the songs.
        val artistFirst = results.artists.firstOrNull()?.let { Source.loose(it.name) == Source.loose(query) } == true
        LazyColumn(Modifier.fillMaxSize(), state = h.list, contentPadding = ListPadding) {
            fun artists() {
                if (results.artists.isEmpty()) return
                item { SectionTitle(stringResource(R.string.artists)) }
                items(results.artists, key = { "a" + it.slug }) { a ->
                    ListRow(a.name, null, leading = { Monogram(a.name, url = a.img.ifEmpty { null } ?: io.github.batatinha.pestana.Images.artist(a.slug)) }) { state.go(Screen.Artist(a)) }
                }
            }
            if (query.isBlank()) {
                if (recents.isEmpty()) {
                    item {
                        EmptyState(
                            stringResource(R.string.home_empty_title),
                            stringResource(R.string.home_empty_body),
                        )
                    }
                } else {
                    item { SectionTitle(stringResource(R.string.recently_opened)) }
                    items(recents, key = { "r" + it.id }) { SongRow(state, it) }
                }
            } else {
                val error = h.error
                if (error != null && groups.isEmpty()) item { EmptyState(stringResource(R.string.oops), error) }
                if (error == null && !h.loading && h.silent.isNotEmpty()) item {
                    Text(
                        stringResource(R.string.search_site_silent, h.silent.joinToString(", ") { it.label }),
                        color = t.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                if (artistFirst) artists()
                if (groups.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.songs)) }
                    items(groups, key = { "s" + it.first().id }) { hits ->
                        val choices = remember(hits) { hits.map(::Transcription) }
                        val first = searchRepresentative(choices, query)
                        val chosen = preferredTranscription(first, choices, state.settings.source) ?: first
                        SongRow(state, chosen.ref, matches = hits)
                    }
                }
                if (!h.loading && h.page < CatalogSearch.MAX_PAGES && h.nextSources.isNotEmpty()) {
                    item {
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Pill(stringResource(R.string.search_more_results), false) { h.page++ }
                        }
                    }
                }
                if (!artistFirst) artists()
                if (results.albums.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.albums)) }
                    items(results.albums, key = { "l" + it.artistSlug + it.slug }) { a ->
                        ListRow(a.name, listOf(a.artist, a.year).filter { it.isNotBlank() }.joinToString(" · "), leading = { Monogram(a.name, Ic.Album, round = false, url = a.img.ifEmpty { null } ?: io.github.batatinha.pestana.Images.album(a.key)) }) {
                            state.go(Screen.Album(a))
                        }
                    }
                }
                if (!h.loading && error == null && results.isEmpty) {
                    item { EmptyState(stringResource(R.string.nothing_found), stringResource(R.string.nothing_found_body)) }
                }
            }
        }
    }
}

/** Big photo + name header for artist and album pages. */
@Composable
private fun Header(
    title: String, subtitle: String, url: String?, round: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector?,
    onSubtitle: (() -> Unit)? = null,
) {
    val t = LocalReading.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Monogram(title, icon, round = round, url = url, size = 96.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = t.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = t.muted, fontSize = 14.sp, maxLines = 1,
                    modifier = if (onSubtitle != null) Modifier.clickable(onClick = onSubtitle) else Modifier)
            }
        }
    }
}

@Composable
fun ArtistScreen(state: AppState, artist: ArtistRef) {
    val ctx = LocalContext.current
    val cached = remember(artist.slug) { Source.cachedArtist(artist.slug) }
    var songs by remember { mutableStateOf(cached?.first) }
    var albums by remember { mutableStateOf(cached?.second ?: emptyList()) }
    var loading by remember { mutableStateOf(cached == null) }
    var fav by remember(state.dataVersion) { mutableStateOf(state.db.isFav("artist", artist.slug)) }
    val img = artist.img.ifEmpty { null } ?: io.github.batatinha.pestana.Images.artist(artist.slug)
    if (img == null) LaunchedEffect(artist.slug) { io.github.batatinha.pestana.Images.ensureArtist(ctx, artist.slug) }
    // The artist's page on the site: the most played songs and the whole discography.
    var page by remember(artist.slug) { mutableStateOf(Source.cachedArtistPage(artist.slug)) }
    LaunchedEffect(artist) {
        if (page == null) page = Source.artistPage(ctx, artist)
    }
    LaunchedEffect(artist) {
        // Results appear as each query answers (and instantly when cached).
        Source.artistSongs(ctx, artist) { s, a -> if (s.isNotEmpty() || songs == null) songs = s; albums = a }
        loading = false
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("", null, onBack = { state.back() }) {
            FavButton(fav) { fav = state.toggleFavArtist(artist.copy(img = img ?: "")) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = ListPadding) {
            item { Header(artist.name, stringResource(R.string.artist), img, round = true, icon = null) }
            val top = page?.top.orEmpty()
            // Every album the site lists; what the search found until that arrives.
            val discs = page?.albums?.takeIf { it.isNotEmpty() } ?: albums
            // The search's songs that are not among the most played already.
            val others = songs.orEmpty().filter { s -> top.none { it.id == s.id } }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), color = LocalReading.current.chord, trackColor = LocalReading.current.bg) }
            if (top.isEmpty() && others.isEmpty() && songs != null && !loading) {
                item { EmptyState(stringResource(R.string.no_songs), stringResource(R.string.artist_no_songs_body)) }
            }
            if (top.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.most_played)) }
                items(top, key = { "t" + it.id }) { SongRow(state, it, top) }
            }
            if (discs.isNotEmpty()) {
                item { SectionTitle(pluralStringResource(R.plurals.albums_count, discs.size, discs.size)) }
                items(discs, key = { "l" + it.slug }) { a ->
                    val sub = listOf(a.year, if (a.kind == "single") stringResource(R.string.single_ep) else "").filter { it.isNotBlank() }.joinToString(" · ")
                    ListRow(a.name, sub, leading = { Monogram(a.name, Ic.Album, round = false, url = a.img.ifEmpty { null } ?: io.github.batatinha.pestana.Images.album(a.key)) }) { state.go(Screen.Album(a)) }
                }
            }
            if (others.isNotEmpty()) {
                item { SectionTitle(stringResource(if (top.isEmpty()) R.string.songs else R.string.other_songs)) }
                items(others, key = { it.id }) { SongRow(state, it, others) }
            }
        }
    }
}

@Composable
fun AlbumScreen(state: AppState, album: AlbumRef) {
    val ctx = LocalContext.current
    var songs by remember { mutableStateOf(Source.cachedAlbum(album.key)) }
    var loading by remember { mutableStateOf(songs == null) }
    val favId = album.key
    var fav by remember(state.dataVersion) { mutableStateOf(state.db.isFav("album", favId)) }
    val img = album.img.ifEmpty { null } ?: io.github.batatinha.pestana.Images.album(album.key)
    LaunchedEffect(album) {
        Source.albumSongs(ctx, album) { songs = it }
        loading = false
    }
    // Inside one album, ordering by artist, album or release says nothing.
    val order = rememberSongOrder(state, "album", songs.orEmpty(), stringResource(R.string.order_tracks), sorts = listOf(Sort.MANUAL, Sort.PLAYED, Sort.TITLE))
    Column(Modifier.fillMaxSize()) {
        TopBar("", null, onBack = { state.back() }) {
            FavButton(fav) { fav = state.toggleFavAlbum(album) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = ListPadding) {
            // The artist's name opens the artist's page.
            val openArtist: (() -> Unit)? = if (album.artistSlug.isBlank()) null else { { state.go(Screen.Artist(ArtistRef(album.artistSlug, album.artist))) } }
            item { Header(album.name, listOf(album.artist, album.year).filter { it.isNotBlank() }.joinToString(" · "), img, round = false, icon = Ic.Album, onSubtitle = openArtist) }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), color = LocalReading.current.chord, trackColor = LocalReading.current.bg) }
            val list = songs.orEmpty()
            if (list.isEmpty() && !loading) item { EmptyState(stringResource(R.string.no_songs), stringResource(R.string.album_no_songs_body)) }
            if (list.isNotEmpty()) {
                item { order.bar() }
                if (order.shown.isEmpty()) item { EmptyState(stringResource(R.string.no_filter_match), stringResource(R.string.no_filter_match_body)) }
                // The cover and the artist are at the top: each row has its track number, and only another artist's name.
                val tracks = list.withIndex().associate { (i, s) -> s.id to i + 1 }
                items(order.shown, key = { it.id }) { s ->
                    ListRow(s.title, s.artist.takeIf { Source.loose(it) != Source.loose(album.artist) }, leading = {
                        Box(Modifier.size(width = 28.dp, height = 42.dp), contentAlignment = Alignment.Center) {
                            Text("${tracks[s.id] ?: ""}", color = LocalReading.current.muted, fontSize = 15.sp, maxLines = 1, softWrap = false)
                        }
                    }) { state.go(Screen.Song(s, order.shown)) }
                }
            }
        }
    }
}
