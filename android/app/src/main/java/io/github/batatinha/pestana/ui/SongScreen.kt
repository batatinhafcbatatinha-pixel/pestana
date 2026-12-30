package io.github.batatinha.pestana.ui

import android.content.Intent
import android.net.Uri
import android.view.KeyEvent as AKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withAnnotation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.batatinha.pestana.CatalogSearch
import io.github.batatinha.pestana.Recording
import io.github.batatinha.pestana.SheetSource
import io.github.batatinha.pestana.Transcription
import io.github.batatinha.pestana.nativeVariant
import io.github.batatinha.pestana.readerGroups
import io.github.batatinha.pestana.searchOrNull
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.ArtistRef
import io.github.batatinha.pestana.Metronome
import io.github.batatinha.pestana.Native
import io.github.batatinha.pestana.Rendered
import io.github.batatinha.pestana.Screen
import io.github.batatinha.pestana.Sheet
import io.github.batatinha.pestana.SongPrefs
import io.github.batatinha.pestana.Songsterr
import io.github.batatinha.pestana.SongRef
import io.github.batatinha.pestana.Source
import io.github.batatinha.pestana.Style
import io.github.batatinha.pestana.R
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A tab of the reader. `fallback`: when its page cannot be loaded, show the
 * main sheet instead (simplified ones then simplify the chords themselves).
 */
private class Section(
    val label: String,
    val url: String?,
    val view: Int,
    val simplified: Boolean = false,
    val fallback: Boolean = simplified,
)

private enum class Panel { NONE, KEY, TEXT, MORE }

private val SHARP_KEYS = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
private val FLAT_KEYS = arrayOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")

/** Transpose a key name like "F#m" for display. */
private fun shiftKey(key: String, semis: Int): String {
    if (key.isEmpty()) return key
    val two = key.length > 1 && (key[1] == '#' || key[1] == 'b')
    val root = key.substring(0, if (two) 2 else 1)
    val idx = SHARP_KEYS.indexOf(root).takeIf { it >= 0 } ?: FLAT_KEYS.indexOf(root)
    if (idx < 0) return key
    val minor = key.endsWith("m")
    val n = Math.floorMod(idx + semis, 12)
    val majorPc = if (minor) (n + 3) % 12 else n
    val flats = majorPc in setOf(5, 10, 3, 8, 1)
    return (if (flats) FLAT_KEYS else SHARP_KEYS)[n] + if (minor) "m" else ""
}

@Composable
fun SongScreen(state: AppState, screen: Screen.Song) {
    val entry = screen.song
    val queue = screen.queue
    val matches = screen.matches
    val home = screen.home
    val song = remember(entry) { state.db.reference(entry.id)?.takeIf { entry.originalUrl == null && entry.providerId == null } ?: entry }
    val t = LocalReading.current
    val ctx = LocalContext.current
    val settings = state.settings
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var main by remember(song.id) { mutableStateOf<Sheet?>(null) }
    var error by remember(song.id) { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var prefs by remember(song.id) { mutableStateOf(state.db.prefs(song.id)) }
    // A favorite read on another of its sheets is still that favorite.
    val homeFav = remember(home.id, song.id, state.dataVersion) { home.id != song.id && state.db.isFav("song", home.id) }
    var fav by remember(song.id, homeFav, state.dataVersion) { mutableStateOf(homeFav || state.db.isFav("song", song.id)) }
    var flags by remember(song.id) { mutableStateOf<Rendered?>(null) }
    var selected by rememberSaveable(song.id) { mutableStateOf(0) }
    // A version chosen on this visit; until then, the song opens on the version last used.
    var picked by rememberSaveable(song.id) { mutableStateOf(false) }
    val extra = remember(song.id) { mutableStateMapOf<String, Sheet>() }
    val failed = remember(song.id) { mutableStateMapOf<String, Boolean>() }
    var bassSheet by remember(song.id) { mutableStateOf<Sheet?>(null) }
    var bassMissing by remember(song.id) { mutableStateOf(false) }
    /** The address found missing (null: the song named none), so that one that turns up later is still read. */
    var bassTried by remember(song.id) { mutableStateOf<String?>(null) }
    var ugChecked by remember(song.id) { mutableStateOf(false) }
    var rendered by remember(song.id) { mutableStateOf<Rendered?>(null) }
    var chrome by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    // The part of the options last looked at: the options button opens there again.
    var lastPanel by remember { mutableStateOf(Panel.KEY) }
    androidx.activity.compose.BackHandler(enabled = panel != Panel.NONE) { panel = Panel.NONE }
    var auto by remember { mutableStateOf(false) }
    var chordPopup by remember { mutableStateOf<String?>(null) }
    var addToList by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    @Suppress("DEPRECATION") val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current

    val catalog = remember(ctx) { CatalogSearch(ctx) }
    var found by remember(song.id, matches) { mutableStateOf(matches) }
    var original by remember(song) { mutableStateOf(Transcription(song)) }
    var loadingExact by remember(song.id) { mutableStateOf(false) }

    // Songsterr's check is offered when the person picked the site here or prefers it, not
    // because the song was left on it some other day (the song's own sheet opens instead).
    fun offerCheck(url: String, picked: Boolean = false) {
        if (!Songsterr.isSongsterr(url)) return
        if (picked || !screen.restored || settings.source == SheetSource.SONGSTERR.preference) Source.offerChallenge(SheetSource.SONGSTERR)
    }

    suspend fun load(force: Boolean) {
        error = null
        loadingExact = true
        try {
            val canonical = SongRef(song.id, song.title, song.artist).url
            val cached = state.db.sheet(song.url) ?: state.db.sheet(canonical)
            val result = if (!force && cached != null) Result.success(cached) else runCatching {
                Source.fetchSheet(
                    ctx, song.url, song.id, song.title, song.artist,
                    version = song.sheetSource == SheetSource.CIFRA_CLUB && !Source.isMainSheet(song.url),
                )
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.map {
                Source.keepFound(it, cached)
            }.onSuccess(state.db::saveSheet)
            val sheet = result.getOrElse {
                offerCheck(song.url)
                // The sheet it was left on does not open (removed, no connection): the song's own.
                if (screen.restored && main == null) {
                    state.replace(Screen.Song(home, queue, matches))
                    return
                }
                error = it.message ?: ctx.getString(R.string.error_opening_sheet)
                return
            }
            if (force || main?.url != sheet.url) {
                extra.clear(); failed.clear(); bassSheet = null; bassMissing = false; bassTried = null; ugChecked = false
                if (!picked) selected = 0
            }
            main = sheet
            val named = song.copy(
                title = song.title.takeIf { song.providerId != null || song.edition.isNotBlank() || song in matches }
                    ?: sheet.title.ifBlank { song.title },
                artist = song.artist.takeIf { song.providerId != null || song in matches } ?: sheet.artist.ifBlank { song.artist },
            )
            original = Transcription(named)
            withContext(Dispatchers.IO) { state.db.saveReferences(listOf(named), keep = true) }
            // One line in the history, whichever of the song's sheets is read.
            state.db.touchRecent(if (home.id == song.id) named else home)
            state.db.saveOpened(home.id, song.id)
            state.db.updateSongMeta(song.id, named.title, named.artist)
        } finally {
            loadingExact = false
        }
    }

    LaunchedEffect(song.id, song.url) {
        if (song.originalUrl != null || song.providerId != null) {
            withContext(Dispatchers.IO) { state.db.saveReferences(listOf(song), keep = true) }
        }
        load(false)
    }
    // A site's check passed (ui/SiteCheck.kt): the sheet it kept from opening is asked again.
    val verified = Source.verified
    LaunchedEffect(verified) { if (verified > 0 && error != null && main == null) load(true) }

    LaunchedEffect(song.id, original.song) {
        val anchor = original
        if (song.isLocal || anchor.song.artist.isBlank() || anchor.song.title.isBlank()) return@LaunchedEffect
        val saved = withContext(Dispatchers.IO) {
            state.db.references(anchor.song) + state.db.linkedSheets(song.id).filter { ref ->
                ref.sheetSource != anchor.source
            }
        }
        found = (matches + saved + found).distinctBy { it.id }
        if (anchor.source != SheetSource.ULTIMATE_GUITAR || matches.count { it.sheetSource == anchor.source } > 1) return@LaunchedEffect
        val query = anchor.ref.artist + " " + anchor.info.baseTitle
        val mainHits = catalog.forSong(anchor, catalog.page(query, 1, setOf(anchor.source)))
        found = (mainHits + found).distinctBy { it.id }
        withContext(Dispatchers.IO) { state.db.saveReferences(mainHits.filter { it.id != song.id }) }
    }
    // A sheet saved by an older version of the app: read the page again quietly, keep the old one offline.
    LaunchedEffect(main?.url) {
        val m = main ?: return@LaunchedEffect
        if (song.isLocal || !state.db.isStale(m.url)) return@LaunchedEffect
        // Not needed to play (the old copy is open): in the background's share of the site.
        Source.paceBackground(m.url)
        runCatching { Source.fetchSheet(ctx, m.url, song.id, m.title, m.artist, background = true) }
            .map { Source.keepFound(it, state.db.sheet(m.url)) }
            .onSuccess { fresh -> state.db.saveSheet(fresh); if (main?.url == fresh.url) main = fresh }
    }
    // A Songsterr sheet saved with an older list of its other sheets (one tab where the
    // song has a rhythm and a solo guitar): the list read again, from the song's meta.
    LaunchedEffect(main?.url) {
        val m = main ?: return@LaunchedEffect
        if (!Songsterr.isSongsterr(m.url)) return@LaunchedEffect
        val now = Songsterr.versions(ctx, m.url) ?: return@LaunchedEffect
        if (now.map { it.label to it.url } == m.versions.map { it.label to it.url }) return@LaunchedEffect
        val cur = main?.takeIf { it.url == m.url } ?: return@LaunchedEffect
        val fresh = cur.copy(versions = now)
        state.db.saveSheet(fresh)
        main = fresh
    }
    // Ultimate Guitar: the song's other sheets (chords, tabs, bass) come from the
    // site's search; looked up once and kept with the sheet.
    // Keyed on the address: the sheet object changes as links are added, which must not cancel the search.
    LaunchedEffect(main?.url) {
        val m = main ?: return@LaunchedEffect
        if (ugChecked) return@LaunchedEffect
        // Looked up once per run while the song lacks one of its kinds (a bass tab most often).
        val kinds = (listOf("chords", "tab", "bass") - Source.ugKind(m.url)).filter { k -> m.versions.none { Source.isUg(it.url) && Source.ugKind(it.url) == k } }
        if (!Source.isUg(m.url) || kinds.isEmpty() || Source.ugVersionsLooked(m.url)) { ugChecked = true; return@LaunchedEffect }
        val found = Source.ugVersions(ctx, m, original)
        // The sheet may have been read again meanwhile (the other site's link added): add to the current one.
        val now = main
        if (now == null || now.url != m.url) return@LaunchedEffect
        val new = found.filter { v -> now.versions.none { it.url == v.url } }
        if (new.isNotEmpty()) {
            val known = now.copy(versions = now.versions + new)
            state.db.saveSheet(known)
            main = known
        }
        ugChecked = true
    }
    // The song's bass version: Cifra Club's <song>/tabs-baixo/, Ultimate
    // Guitar's bass tab. Looked for as the song opens, since bass is offered
    // only when the song has one. In bass mode it is the base sheet:
    // Principal, Simplificada, Solos and Riffs all come from it.
    // Its address: "" while an Ultimate Guitar song's versions (its bass tab is one) are on their way.
    val bassUrl: String? = main?.let { m ->
        if (Source.ugKind(m.url) == "bass" || Songsterr.parse(m.url)?.kind == Songsterr.Kind.BASS) m.url
        else if (Source.isUg(m.url) && !ugChecked) ""
        else m.versions.firstOrNull { isBassVersion(it) && (nativeVariant(original, it.url, it.label) ||
            (original.source == SheetSource.ULTIMATE_GUITAR && original.info.kind == Recording.Kind.UNKNOWN && Source.isUg(it.url))) }?.url
            // The best voted of the bass tabs the search offers under "More".
            ?: found.takeIf { original.source == SheetSource.ULTIMATE_GUITAR }?.firstOrNull { ref ->
                Source.ugKind(ref.url) == "bass" && Transcription(ref).let {
                    original.sameSong(it) && it.info.kind == original.info.kind && it.info.scope == Recording.Scope.FULL
                }
            }?.url
            ?: Source.bassUrl(m.url).takeIf { original.source == SheetSource.CIFRA_CLUB && Source.isMainSheet(m.url) }
    }
    // Keyed on the address, not the sheet: the sheet changes as links are added to it, which must
    // not start the bass page over (nor tell, from the one called off, that the song has none).
    // Bass picked while it is still waited for: started over, read at once.
    val wantBassNow = settings.instrument == "bass"
    LaunchedEffect(main?.url, bassUrl, wantBassNow) {
        val m = main ?: return@LaunchedEffect
        if (bassSheet != null || bassUrl == "" || (bassMissing && bassTried == bassUrl)) return@LaunchedEffect
        bassTried = bassUrl
        bassMissing = false
        val url = bassUrl ?: run {
            bassMissing = true
            return@LaunchedEffect
        }
        // Read on bass, the sheet waits for it; otherwise it is only looked for in the
        // background's share of the site, so that it never costs the next song its page.
        val now = wantBassNow
        val s = state.db.sheet(url) ?: run {
            if (!now) Source.paceBackground(url)
            runCatching { Source.fetchSheet(ctx, url, song.id, m.title, m.artist, version = true, background = !now) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; if (now) offerCheck(url) }
                .onSuccess { state.db.saveSheet(it) }.getOrNull()
        }
        if (!isActive || main?.url != m.url) return@LaunchedEffect
        if (s != null) bassSheet = s else bassMissing = true
    }

    // Cifra Club does not link a song's acoustic version on its page: ask for
    // it once, and keep it with the song's other versions when it exists.
    // After the bass one: one page at a time, the sheet open first.
    val bassLooked = bassSheet != null || bassMissing
    LaunchedEffect(main, bassLooked) {
        val m = main ?: return@LaunchedEffect
        if (!bassLooked) return@LaunchedEffect
        if (original.source != SheetSource.CIFRA_CLUB || !Source.isMainSheet(m.url) || m.versions.any(::isAcousticVersion)) return@LaunchedEffect
        val url = Source.acousticUrl(m.url)
        val s = state.db.sheet(url) ?: run {
            Source.paceBackground(url)
            runCatching { Source.fetchSheet(ctx, url, song.id, m.title, m.artist, version = true, background = true) }
                .onSuccess { state.db.saveSheet(it) }.getOrNull()
        } ?: return@LaunchedEffect
        extra[url] = s
        val known = m.copy(versions = m.versions + io.github.batatinha.pestana.Version("Acústica", url))
        state.db.saveSheet(known)
        if (main === m) main = known
    }
    // Bass is read only when the song has a bass version; ukulele and
    // cavaquinho, whenever the sheet has chords (their diagrams are worked
    // out here). Otherwise the sheet is read as a guitar one.
    val wantBass = settings.instrument == "bass"
    val bass = wantBass && bassSheet != null
    val chordsOnly = settings.instrument == "ukulele" || settings.instrument == "cavaquinho"
    val instrument = when {
        bass -> "bass"
        chordsOnly && flags?.hasChords != false -> settings.instrument
        else -> "guitar"
    }
    LaunchedEffect(bass) { selected = 0 }
    val usingBass = bass
    val base: Sheet? = when {
        !wantBass || bassMissing -> main
        bassSheet != null -> bassSheet
        else -> null // still looking for the bass version
    }

    // Whether the song has chords (ukulele, cavaquinho), told by its main sheet: on bass the base is a tab.
    var mainChords by remember(song.id) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(main?.url, main?.text) {
        val m = main ?: return@LaunchedEffect
        mainChords = withContext(Dispatchers.Default) { Rendered.parse(Native.render(m.text, m.key, 0, false, 0, true, 0, 1000)).hasChords }
    }
    // Which derived sections exist (tabs, solos, riffs) is known from the base text.
    LaunchedEffect(base) {
        val b = base ?: return@LaunchedEffect
        flags = withContext(Dispatchers.Default) { Rendered.parse(Native.render(b.text, b.key, 0, false, 0, true, 0, 1000)) }
    }

    // Songsterr's main sheet is its chords; the solos are in its tab, read with
    // it (another site than Cifra Club's: nothing of its share) to offer them:
    // the solo guitar's, when the song has one of its own, else the tab's.
    val ssKind = base?.let { Songsterr.parse(it.url)?.kind }
    val ssSolo = base?.takeIf { ssKind == Songsterr.Kind.CHORDS || ssKind == Songsterr.Kind.TAB }?.versions?.firstOrNull { it.label == Songsterr.TAB_SOLO }?.url
    val ssTab = ssSolo ?: base?.takeIf { ssKind == Songsterr.Kind.CHORDS }?.versions?.firstOrNull { it.label == "Tab" }?.url
    var ssTabFlags by remember(ssTab) { mutableStateOf<Rendered?>(null) }
    LaunchedEffect(ssTab) {
        val url = ssTab ?: return@LaunchedEffect
        val m = base ?: return@LaunchedEffect
        val tab = extra[url] ?: state.db.sheet(url) ?: runCatching { Source.fetchSheet(ctx, url, song.id, m.title, m.artist, version = true, background = true) }
            .onSuccess { state.db.saveSheet(it) }.getOrNull() ?: return@LaunchedEffect
        extra[url] = tab
        ssTabFlags = withContext(Dispatchers.Default) { Rendered.parse(Native.render(tab.text, tab.key, 0, false, 0, true, 0, 1000)) }
    }

    val userVersions = remember(song.id, state.dataVersion) { state.db.userVersions(song.id) }
    val linked = remember(main, userVersions, original) {
        val sheetLinks = main?.versions.orEmpty().filterNot { nativeVariant(original, it.url, it.label) }
            .filterNot(Source::isOtherSite).map { version ->
                SongRef.fromLink(version.url, original.info.baseTitle, original.ref.artist)
                    .copy(edition = version.label + " " + Source.versionNameOfLink(version.url), variantLabel = version.label)
            }
        sheetLinks + userVersions.filterNot { nativeVariant(original, it.url, it.label) }.map {
            SongRef.fromLink(it.url, it.title, it.artist).copy(variantLabel = it.label)
        }
    }
    val recordings = remember(original, found, linked) {
        readerGroups(listOf(original) + (found + linked).map(::Transcription).filter {
            original.sameSong(it) || linked.any { ref -> ref.id == it.ref.id }
        })
    }
    val currentRecording = recordings.first()
    val siteRecordings = recordings.map { group -> group.filter { it.source == original.source } }
        .filter { it.isNotEmpty() }
    fun select(item: Transcription, additional: List<SongRef> = emptyList()) {
        state.replace(Screen.Song(item.ref, queue, (additional + found + linked + original.ref).distinctBy { it.id }, home = home))
    }
    val ccArtist = if (original.source == SheetSource.CIFRA_CLUB) song.artistSlug else
        found.firstOrNull { it.sheetSource == SheetSource.CIFRA_CLUB && original.sameSong(Transcription(it)) }?.artistSlug.orEmpty()
    // Ukulele and cavaquinho read a song's chords: a guitar's tablature (solos, riffs, tabs) is not theirs.
    val chordsView = instrument == "ukulele" || instrument == "cavaquinho"
    val sections = remember(base, flags, userVersions, ssTabFlags, chordsView, original) {
        val m = base ?: return@remember emptyList()
        val f = flags.takeUnless { chordsView }
        buildList {
            add(Section("Principal", m.url, 0))
            // Only when the song has one ("Simplificar acordes" covers the rest).
            val variants = m.versions.filter { nativeVariant(original, it.url, it.label) }
            val simp = variants.firstOrNull { it.label.equals("Simplificada", true) || it.url.endsWith("/simplificada.html") }
                ?: variants.firstOrNull { it.label.contains("simplif", true) }
            if (simp != null) add(Section("Simplificada", simp.url, 0, simplified = true))
            // The solo guitar's solos before those of the guitar shown (Songsterr's rhythm one plays along under them).
            if (!chordsView && ssSolo != null && ssTabFlags?.hasSolos == true) add(Section("Solos", ssSolo, 2))
            else if (f != null && f.hasSolos) add(Section("Solos", m.url, 2))
            else if (!chordsView && ssTab != null && ssTabFlags?.hasSolos == true) add(Section("Solos", ssTab, 2))
            if (f != null && f.hasRiffs) add(Section("Riffs", m.url, 3))
            variants.filter { v ->
                v.url != simp?.url && !v.label.equals("principal", true) &&
                    !isBassVersion(v) && !Source.isOtherSite(v) && !(chordsView && isTabVersion(v))
            }.forEach { add(Section(it.label.replaceFirstChar { c -> c.uppercase() }, it.url, 0)) }
            // Versions the user opened by their own link, whichever site the song is read on.
            fun same(a: String?, b: String) = a != null && a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)
            userVersions.filter { v -> nativeVariant(original, v.url, v.label) && none { same(it.url, v.url) } && none { it.label == v.label } }
                .forEach { add(Section(it.label, it.url, 0)) }
        }
    }
    // The versions show up one by one (solos and riffs once read, the acoustic one once found).
    LaunchedEffect(sections) {
        if (picked || prefs.section.isEmpty()) return@LaunchedEffect
        val i = sections.indexOfFirst { it.label == prefs.section }
        if (i >= 0) selected = i
    }
    val sec = sections.getOrNull(selected) ?: sections.firstOrNull()

    // Load another version's page when its tab is chosen.
    LaunchedEffect(sec?.url, base) {
        val m = base ?: return@LaunchedEffect
        val url = sec?.url ?: return@LaunchedEffect
        if (url == m.url || extra.containsKey(url) || failed.containsKey(url)) return@LaunchedEffect
        val s = state.db.sheet(url) ?: runCatching { Source.fetchSheet(ctx, url, song.id, m.title, m.artist, version = true) }
            .onSuccess { state.db.saveSheet(it) }.getOrNull()
        if (s == null && isActive) offerCheck(url, picked)
        if (s != null) extra[url] = s else failed[url] = true
    }

    val m = main
    val derived = sec != null && sec.fallback && (sec.url == null || failed.containsKey(sec.url))
    val source: Sheet? = when {
        base == null || sec == null -> null
        derived || sec.url == base.url -> base
        else -> extra[sec.url]
    }
    val simplify = prefs.simplify || (derived && sec?.simplified == true)
    val capo = prefs.capo.coerceAtLeast(0)
    // A song in another tuning (Eb…) played in the player's: the chords move to
    // sound the same (Eb song, D C G -> Db B Gb in standard).
    // Only a sheet with chords: a tab's fret numbers do not move (a bass tab, a solo).
    val tuningOf = base ?: m
    val songTuning = remember(tuningOf?.tuning, flags?.hasChords) {
        if (flags?.hasChords == true) Native.tuningOffset(tuningOf?.tuning ?: "") else 0
    }
    val playTuning = if (songTuning == 0 || prefs.tuning == 0) songTuning else prefs.tuning - 20
    val tuningShift = songTuning - playTuning
    val shapeShift = prefs.transpose - capo + tuningShift
    // A bass version is mostly tablature: keep it visible there; so is a sheet that is
    // only tablature (a tab, a lead sheet), which would show nothing without it.
    val tabSheet = source?.url?.let { u -> isTabVersion(io.github.batatinha.pestana.Version("", u)) } == true
    val showTabs = !chordsView && (settings.showTabs || (sec?.view == 0 && (usingBass || tabSheet)))

    // Monospace column count for the current width and font size.
    val measurer = rememberTextMeasurer()
    // No trimming: the sheet is drawn in blocks of lines, and the default style trims the space
    // above a text's first line and below its last, which glued a chord to its lyric wherever
    // a block ended between them.
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace, fontSize = settings.fontSize.sp,
        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
            androidx.compose.ui.text.style.LineHeightStyle.Alignment.Proportional,
            androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
        ),
    )
    val charW = remember(settings.fontSize) { measurer.measure("0".repeat(40), mono).size.width / 40f }
    var cols by remember { mutableStateOf(0) }

    LaunchedEffect(source, shapeShift, simplify, sec?.view, showTabs, settings.accidentals, cols) {
        val s = source ?: return@LaunchedEffect
        if (cols <= 0) return@LaunchedEffect
        rendered = withContext(Dispatchers.Default) {
            Rendered.parse(Native.render(s.text, s.key, shapeShift, simplify, sec?.view ?: 0, showTabs, settings.accidentals, cols))
        }
    }

    LaunchedEffect(prefs) { state.db.savePrefs(song.id, prefs) }

    // Keep the screen awake while reading.
    val view = LocalView.current
    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    val lineHeightPx = with(density) { (settings.fontSize * settings.lineSpacing).sp.toPx() }
    LaunchedEffect(auto, prefs.speed, lineHeightPx) {
        if (!auto) return@LaunchedEffect
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val dt = (now - last) / 1e9f
                    scroll.dispatchRawDelta(lineHeightPx * linesPerSecond(prefs.speed) * dt)
                }
                last = now
            }
            if (scroll.value >= scroll.maxValue && scroll.maxValue > 0) auto = false
        }
    }

    fun page(dir: Int) {
        scope.launch { scroll.animateScrollBy(dir * scroll.viewportSize * 0.8f) }
    }

    // On its side the phone has little height: the bars leave as the sheet is scrolled down, and a tap brings them back.
    val lying = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
    LaunchedEffect(lying) {
        if (!lying) return@LaunchedEffect
        var before = scroll.value
        androidx.compose.runtime.snapshotFlow { scroll.value to scroll.isScrollInProgress }.collect { (now, byHand) ->
            if (byHand && now > before && panel == Panel.NONE) chrome = false
            before = now
        }
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    // The sheet in blocks of lines: Android looks up a text's styles for every
    // line it lays out, so one text holding a whole long sheet costs a second.
    val blocks = remember(rendered, t, settings.fontSize) {
        val r = rendered ?: return@remember emptyList()
        r.lines.chunked(SHEET_BLOCK).map { lines -> buildAnnotatedString {
            lines.forEachIndexed { i, line ->
                for (sp in line.spans) {
                    when (sp.style) {
                        // A plain annotation, not a link: Compose measures the bounds of
                        // every link when laying out, seconds for a long sheet. The tap is
                        // resolved once, from the character touched (below).
                        Style.CHORD -> withAnnotation(CHORD_TAG, sp.text) {
                            withStyle(SpanStyle(color = t.chord, fontWeight = FontWeight.ExtraBold)) { append(sp.text) }
                        }
                        Style.HEADER -> withStyle(SpanStyle(color = t.header, fontWeight = FontWeight.SemiBold)) { append(sp.text) }
                        Style.TAB -> withStyle(SpanStyle(color = t.tab.copy(alpha = 0.75f))) { append(sp.text) }
                        Style.TAB_NOTE -> withStyle(SpanStyle(color = t.chord, fontWeight = FontWeight.Bold)) { append(sp.text) }
                        Style.TAB_TECH -> withStyle(SpanStyle(color = t.chord)) { append(sp.text) }
                        Style.NOTE -> withStyle(SpanStyle(color = t.muted, fontStyle = FontStyle.Italic)) { append(sp.text) }
                        else -> append(sp.text)
                    }
                }
                if (i < lines.lastIndex) append('\n')
            }
        } }
    }

    Box(
        Modifier.fillMaxSize().background(t.bg).focusRequester(focus).focusable().onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (e.nativeKeyEvent.keyCode) {
                AKeyEvent.KEYCODE_PAGE_DOWN, AKeyEvent.KEYCODE_DPAD_DOWN, AKeyEvent.KEYCODE_DPAD_RIGHT, AKeyEvent.KEYCODE_SPACE -> { page(1); true }
                AKeyEvent.KEYCODE_PAGE_UP, AKeyEvent.KEYCODE_DPAD_UP, AKeyEvent.KEYCODE_DPAD_LEFT -> { page(-1); true }
                AKeyEvent.KEYCODE_VOLUME_DOWN -> if (settings.volumeKeys) { page(1); true } else false
                AKeyEvent.KEYCODE_VOLUME_UP -> if (settings.volumeKeys) { page(-1); true } else false
                AKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AKeyEvent.KEYCODE_ENTER -> { auto = !auto; true }
                else -> false
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(chrome, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.background(t.bg)) {
                    TopBar(
                        m?.title?.ifBlank { null } ?: song.title,
                        m?.artist?.ifBlank { null } ?: song.artist,
                        onBack = { state.back() },
                        // The artist's name opens the artist's page (imports have none).
                        // The artist page is Cifra Club's: an Ultimate Guitar song goes
                        // there once its Cifra Club counterpart is found.
                        onSubtitle = ccArtist.takeIf { it.isNotBlank() }?.let { slug ->
                            { state.go(Screen.Artist(ArtistRef(slug, m?.artist?.ifBlank { null } ?: song.artist))) }
                        },
                    ) {
                        FavButton(fav) {
                            fav = state.toggleFavSong(if (homeFav) home else original.ref)
                        }
                    }
                    // Where the sheet comes from, the instrument and the recording, side by side.
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!song.isLocal) {
                            // The three sites, always: the song may be found on any of
                            // them, in this recording or in another one.
                            val sites = listOf(SheetSource.CIFRA_CLUB, SheetSource.ULTIMATE_GUITAR, SheetSource.SONGSTERR)
                            val siteValue = original.source.takeIf { it in sites } ?: SheetSource.CIFRA_CLUB
                            SelectChip(sites.map { it.name to it.label }, siteValue.name) { key ->
                                val target = SheetSource.valueOf(key)
                                val choices = currentRecording.filter { it.source == target }.ifEmpty {
                                    recordings.flatten().filter { it.source == target }
                                }
                                val choice = choices.firstOrNull { it.info.scope == original.info.scope &&
                                    it.info.acousticArrangement == original.info.acousticArrangement } ?: choices.firstOrNull()
                                if (choice != null) {
                                    settings.putSource(choice.source.preference)
                                    select(choice)
                                } else {
                                    scope.launch {
                                        val query = original.ref.artist + " " + original.info.baseTitle
                                        val pages = catalog.page(query, 1, setOf(target))
                                        val hits = catalog.forSong(original, pages)
                                        val options = hits.map(::Transcription)
                                        val next = options.firstOrNull { original.confirmedMatch(it) }
                                            ?: options.firstOrNull { it.info.kind == Recording.Kind.UNKNOWN && it.info.scope == Recording.Scope.FULL }
                                            ?: options.firstOrNull()
                                        if (next == null && Source.challenged(Source.Site.SONGSTERR) && target == SheetSource.SONGSTERR) Unit
                                        else if (next == null) state.toast = when {
                                            target == SheetSource.SONGSTERR && Source.refused(Source.Site.SONGSTERR) ->
                                                ctx.getString(R.string.error_search_unavailable, 429)
                                            pages.isEmpty() -> ctx.getString(R.string.error_search_offline)
                                            else -> ctx.getString(R.string.error_sheet_not_found)
                                        }
                                        else {
                                            settings.putSource(target.preference)
                                            // The live and other recordings found with it are offered next time too.
                                            withContext(Dispatchers.IO) { state.db.saveReferences(hits) }
                                            select(next, hits)
                                        }
                                    }
                                }
                            }
                        }
                        val instruments = io.github.batatinha.pestana.Instruments.all.map { (id, name) ->
                            id to stringResource(name)
                        }

                        // Bass picked and its page on its way: shown as picked meanwhile.
                        SelectChip(instruments, if (wantBass && !bassMissing) "bass" else instrument,
                            enabledOption = { id ->
                                when (id) {
                                    "bass" -> bassSheet != null || (!(bassMissing && bassTried == bassUrl) && !bassUrl.isNullOrEmpty())
                                    "ukulele", "cavaquinho" -> mainChords == true
                                    else -> true
                                }
                            }) { settings.putInstrument(it) }
                        // One recording only: nothing to choose.
                        if (!song.isLocal && siteRecordings.size > 1) {
                            val labels = siteRecordings.map { group ->
                                val item = group.first()
                                if (item.info.kind == Recording.Kind.UNKNOWN) stringResource(R.string.version_main)
                                else recordingLabel(item)
                            }
                            SelectChip(siteRecordings.mapIndexed { i, group ->
                                group.first().ref.id to distinguishLabel(labels, i)
                            }, song.id) { id ->
                                val group = siteRecordings.first { it.first().ref.id == id }
                                select(group.firstOrNull(::isPlainTranscription)
                                    ?: group.firstOrNull { it.info.scope == Recording.Scope.FULL } ?: group.first())
                            }
                        }
                    }
                    // On bass, the guitar's own sheets (tabs, a solo) are not offered: they would open the same bass tab.
                    val variants = siteRecordings.first().sortedBy { it.ref.id }.let { all ->
                        if (!usingBass) all else all.filter {
                            if (Source.isUg(it.ref.url)) isPlainTranscription(it) || (Source.ugKind(it.ref.url) == "bass" && it.ref.url != base?.url)
                            else it.info.scope != Recording.Scope.SOLO || it.ref.id == song.id
                        }.ifEmpty { listOf(original) }
                    }
                    if (sections.isNotEmpty() || variants.size > 1) {
                        val labels = variants.map { transcriptionLabel(it) }
                        fun pickSection(i: Int) {
                            selected = i; picked = true
                            prefs = prefs.copy(section = if (i == 0) "" else sections[i].label)
                        }
                        fun pickItem(item: Transcription) = if (item.ref.id == song.id) pickSection(0) else select(item)
                        fun isLeadSheet(item: Transcription) = Songsterr.parse(item.ref.url)?.lead == true ||
                            item.ref.variantLabel.equals("Lead sheet", true)
                        // Buttons: main, simplified (if any), solo (if any), riff (if any),
                        // lead sheet when Songsterr is selected. Everything else goes to "More...".
                        val mainItem = variants.firstOrNull { it.ref.id == song.id && isPlainTranscription(it) }
                            ?: variants.firstOrNull(::isPlainTranscription)
                            ?: variants.firstOrNull { it.info.scope == Recording.Scope.FULL && it.ref.variantLabel == "Cifra" }
                            ?: variants.firstOrNull { it.info.scope == Recording.Scope.FULL && it.ref.variantLabel == "Tab" }
                            ?: variants.firstOrNull { it.info.scope == Recording.Scope.FULL && !isLeadSheet(it) }
                            ?: variants.firstOrNull { it.ref.id == song.id }
                            ?: variants.firstOrNull()
                        val leadIndex = sections.indexOfFirst {
                            original.source == SheetSource.SONGSTERR && it.url?.let { url -> Songsterr.parse(url)?.lead } == true
                        }.takeIf { it > 0 }
                        val leadItem = variants.firstOrNull {
                            original.source == SheetSource.SONGSTERR && it !== mainItem && isLeadSheet(it)
                        }
                        val simpIndex = sections.indexOfFirst { it.simplified }.takeIf { it > 0 }
                        val solosIndex = sections.indexOfFirst { it.view == 2 }.takeIf { it > 0 }
                        val riffsIndex = sections.indexOfFirst { it.view == 3 }.takeIf { it > 0 }
                        // No solos section in the sheet: a solo-only transcription stands for it.
                        val soloItem = if (solosIndex != null || usingBass) null
                            else variants.firstOrNull { it !== mainItem && it !== leadItem && it.info.scope == Recording.Scope.SOLO }
                        val usedVariants = setOfNotNull(mainItem, leadItem, soloItem)
                        val rest = variants.mapIndexedNotNull { index, item ->
                            if (item in usedVariants) null
                            else VersionChoice(distinguishLabel(labels, index), item.ref.id == song.id && selected == 0) { pickItem(item) }
                        } + sections.indices.drop(1).filter { it != leadIndex && it != simpIndex && it != solosIndex && it != riffsIndex }.map { i ->
                            VersionChoice(versionLabel(sections[i].label), selected == i) { pickSection(i) }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (mainItem != null) {
                                // On bass the main one is what a guitar sheet left open shows too.
                                val here = mainItem.ref.id == song.id || (usingBass && variants.none { it.ref.id == song.id })
                                Pill(stringResource(R.string.version_main), here && selected == 0) { if (here) pickSection(0) else pickItem(mainItem) }
                            }
                            simpIndex?.let { i -> Pill(versionLabel(sections[i].label), selected == i) { pickSection(i) } }
                            when {
                                solosIndex != null -> Pill(stringResource(R.string.version_solos), selected == solosIndex) { pickSection(solosIndex) }
                                soloItem != null -> Pill(stringResource(R.string.version_solos), soloItem.ref.id == song.id && selected == 0) { pickItem(soloItem) }
                            }
                            riffsIndex?.let { i -> Pill(stringResource(R.string.version_riffs), selected == i) { pickSection(i) } }
                            if (leadIndex != null) {
                                Pill(stringResource(R.string.version_lead_sheet), selected == leadIndex) { pickSection(leadIndex) }
                            } else if (leadItem != null) {
                                Pill(stringResource(R.string.version_lead_sheet), leadItem.ref.id == song.id && selected == 0) { pickItem(leadItem) }
                            }
                            val parent = main
                            var checkedMenu by remember(parent?.url) { mutableStateOf(false) }
                            val discover = parent != null && original.source == SheetSource.CIFRA_CLUB &&
                                !checkedMenu && !usingBass && Source.isMainSheet(parent.url) &&
                                parent.versions.none { it.fromMenu }
                            VersionMenu(rest, discover) {
                                if (parent == null) return@VersionMenu
                                val links = io.github.batatinha.pestana.WebFetcher.versions(ctx, parent.url)
                                checkedMenu = links != null
                                if (links == null) {
                                    state.toast = ctx.getString(R.string.error_search_offline)
                                } else if (links.isEmpty()) {
                                    state.toast = ctx.getString(R.string.nothing_here)
                                } else {
                                    val current = main ?: return@VersionMenu
                                    val updated = current.copy(versions = (links + current.versions).distinctBy { it.url })
                                    state.db.saveSheet(updated)
                                    main = updated
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = t.line, thickness = 0.5.dp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (!chrome) Spacer(Modifier.statusBarsPadding())
            // Before there is a sheet, the page below has its own bar.
            if (m != null && (refreshing || loadingExact || source == null)) LinearProgressIndicator(Modifier.fillMaxWidth(), color = t.chord, trackColor = t.bg)

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val avail = with(density) { (maxWidth - 32.dp).toPx() }
                LaunchedEffect(avail, charW) { cols = (avail / charW).toInt().coerceAtLeast(12) }
                when {
                    error != null && m == null -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        EmptyState(stringResource(R.string.couldnt_open), error ?: "")
                        Pill(stringResource(R.string.try_again), false) { scope.launch { load(true) } }
                    }
                    m == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp), color = t.chord, trackColor = t.bg)
                    else -> Column(
                        Modifier.fillMaxSize().verticalScroll(scroll)
                            .pointerInput(Unit) { detectTapGestures(onTap = { chrome = !chrome; panel = Panel.NONE }) }
                            .padding(horizontal = 16.dp),
                    ) {
                        Spacer(Modifier.height(10.dp))
                        InfoLine(base ?: m, rendered, prefs, capo, playTuning.takeIf { tuningShift != 0 }) { chrome = true; panel = Panel.KEY }
                        val r = rendered
                        if (settings.showDiagrams && r != null && r.chords.isNotEmpty() && sec?.view != 2 && sec?.view != 3) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                r.chords.forEach { c ->
                                    Box(Modifier.clickable { chordPopup = c }) { ChordDiagram(c, 54.dp, settings.leftHanded, instrument = instrument, variant = prefs.shapeFor(instrument, c)) }
                                }
                            }
                        } else {
                            Spacer(Modifier.height(10.dp))
                        }
                        if (r != null && r.lines.isEmpty()) {
                            EmptyState(stringResource(R.string.nothing_here), stringResource(R.string.nothing_here_body))
                        }
                        blocks.forEach { block ->
                            var layout by remember(block) { mutableStateOf<TextLayoutResult?>(null) }
                            Text(
                                block,
                                style = mono.copy(color = t.text, lineHeight = (settings.fontSize * settings.lineSpacing).sp),
                                softWrap = false,
                                overflow = TextOverflow.Clip,
                                onTextLayout = { layout = it },
                                modifier = Modifier.pointerInput(block) {
                                    detectTapGestures { pos ->
                                        val chord = layout?.let { l ->
                                            val line = l.getLineForVerticalPosition(pos.y)
                                            val at = l.getOffsetForPosition(pos)
                                            // Only on the text itself, not past the end of the line.
                                            if (pos.x > l.getLineRight(line)) null
                                            else block.getStringAnnotations(CHORD_TAG, at, at).firstOrNull()?.item
                                        }
                                        if (chord != null) chordPopup = chord else { chrome = !chrome; panel = Panel.NONE }
                                    }
                                },
                            )
                        }
                        Footer(state, home, queue)
                        Spacer(Modifier.height(if (chrome) 160.dp else 80.dp))
                    }
                }
            }
        }

        // With the options open, a tap outside them only closes them: it must
        // not reach the chords underneath.
        if (chrome && panel != Panel.NONE) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { panel = Panel.NONE }) })
        }

        // Bottom controls
        AnimatedVisibility(
            chrome, Modifier.align(Alignment.BottomCenter),
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
        ) {
            Controls(
                state, prefs, rendered, auto, panel, songTuning, playTuning,
                onPrefs = { prefs = it },
                onAuto = { auto = !auto; if (auto) panel = Panel.NONE },
                onPanel = { panel = it; if (it != Panel.NONE) lastPanel = it },
                onOptions = { panel = if (panel == Panel.NONE) lastPanel else Panel.NONE },
                onAddToList = { addToList = true },
                onRefresh = {
                    refreshing = true
                    scope.launch { load(true); refreshing = false }
                },
                onOpenWeb = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sec?.url ?: song.url))) } },
                onDelete = { deleting = true },
                onDiagnostic = {
                    val s = source
                    if (s != null) {
                        clipboard.setText(AnnotatedString(diagnostic(s)))
                        state.toast = ctx.getString(R.string.toast_diagnostic_copied)
                    }
                },
                isLocal = song.isLocal,
            )
        }
        // Minimal floating pause button while reading full screen.
        if (!chrome && auto) {
            Box(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp)) {
                Box(
                    Modifier.size(52.dp).clip(CircleShape).background(t.surface2).clickable { auto = false },
                    contentAlignment = Alignment.Center,
                ) { Icon(Ic.Pause, stringResource(R.string.pause), tint = t.chord) }
            }
        }
    }

    chordPopup?.let { name ->
        Dialog(onDismissRequest = { chordPopup = null }) {
            Surface(shape = RoundedCornerShape(20.dp), color = t.surface) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Other diagrams of the chord, one chosen per song (the sheet's diagrams follow).
                    val count = remember(name, instrument) { io.github.batatinha.pestana.ChordShape.all(name, instrument).size }
                    val n = prefs.shapeFor(instrument, name).coerceIn(0, (count - 1).coerceAtLeast(0))
                    ChordDiagram(name, 170.dp, settings.leftHanded, instrument = instrument, variant = n)
                    if (count > 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { prefs = prefs.withShape(instrument, name, (n - 1 + count) % count) }) {
                                Icon(Ic.Back, stringResource(R.string.shape_previous), tint = t.text)
                            }
                            Text("${n + 1}/$count", color = t.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            IconButton(onClick = { prefs = prefs.withShape(instrument, name, (n + 1) % count) }) {
                                Icon(Ic.Forward, stringResource(R.string.shape_next), tint = t.text)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.tap_outside_to_close), color = t.muted, fontSize = 12.sp)
                }
            }
        }
    }
    if (addToList) {
        AddToPlaylistDialog(state, original.ref) { addToList = false }
    }
    // A sheet typed by hand cannot be downloaded again.
    if (deleting) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = false }, containerColor = t.surface,
            title = { Text(stringResource(R.string.delete_named_q, main?.title?.ifBlank { null } ?: song.title)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    deleting = false
                    state.db.deleteSong(song.id); state.changed(); state.back()
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun InfoLine(m: Sheet, r: Rendered?, prefs: SongPrefs, capo: Int, playTuning: Int? = null, onKey: () -> Unit) {
    val t = LocalReading.current
    val parts = buildList {
        if (r != null && r.key.isNotEmpty()) {
            val sounding = shiftKey(r.origKey, prefs.transpose)
            if (capo > 0) add(stringResource(R.string.info_capo_shapes, r.key, capo, sounding))
            else if (prefs.transpose != 0) add(stringResource(R.string.info_key_transposed, r.key, r.origKey))
            else add(stringResource(R.string.info_key, r.key))
        }
        if (m.capo > 0 && capo == 0) add(stringResource(R.string.info_capo, m.capo))
        // The tuning is the site's text ("Meio tom abaixo"), shown as it came.
        if (playTuning != null) add(stringResource(R.string.info_tuning, tuningName(playTuning)))
        else if (m.tuning.isNotBlank()) add(stringResource(R.string.info_tuning, m.tuning))
    }
    if (parts.isEmpty()) return
    Text(
        parts.joinToString("   ·   "), color = t.muted, fontSize = 13.sp,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onKey).padding(vertical = 4.dp),
    )
}

@Composable
private fun Footer(state: AppState, song: SongRef, queue: List<SongRef>) {
    val t = LocalReading.current
    val i = queue.indexOfFirst { it.id == song.id }
    if (i < 0 || queue.size < 2) return
    Spacer(Modifier.height(28.dp))
    HorizontalDivider(color = t.line)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (i > 0) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { state.replace(state.asLeft(queue[i - 1], queue)) }.padding(8.dp)) {
                Text(stringResource(R.string.previous), color = t.muted, fontSize = 12.sp)
                Text(queue[i - 1].title, color = t.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        Text("${i + 1}/${queue.size}", color = t.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
        if (i < queue.lastIndex) {
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { state.replace(state.asLeft(queue[i + 1], queue)) }.padding(8.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(stringResource(R.string.next), color = t.chord, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(queue[i + 1].title, color = t.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
    }
}

/**
 * Shows one of its children, always as tall as the tallest of them: the tabs of the
 * options stay under the finger. Those not shown are only measured: not drawn, not
 * touchable, unseen by screen readers. Scrolls where the screen is too low for it.
 */
@Composable
private fun SameHeight(shown: Int, content: @Composable () -> Unit) {
    val room = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp - 190).coerceAtLeast(120)
    androidx.compose.ui.layout.Layout(content, Modifier.heightIn(max = room.dp).verticalScroll(rememberScrollState())) { parts, limits ->
        val measured = parts.map { it.measure(limits.copy(minHeight = 0)) }
        layout(limits.maxWidth, measured.maxOf { it.height }) { measured[shown].place(0, 0) }
    }
}

@Composable
private fun Controls(
    state: AppState,
    prefs: SongPrefs,
    r: Rendered?,
    auto: Boolean,
    panel: Panel,
    songTuning: Int,
    playTuning: Int,
    onPrefs: (SongPrefs) -> Unit,
    onAuto: () -> Unit,
    onPanel: (Panel) -> Unit,
    onOptions: () -> Unit,
    onAddToList: () -> Unit,
    onRefresh: () -> Unit,
    onOpenWeb: () -> Unit,
    onDelete: () -> Unit,
    onDiagnostic: () -> Unit,
    isLocal: Boolean,
) {
    val t = LocalReading.current
    val s = state.settings
    Surface(color = t.surface, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), shadowElevation = 8.dp) {
        Column(Modifier.navigationBarsPadding()) {
            // One menu of options, in three parts.
            if (panel != Panel.NONE) {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(stringResource(R.string.key), panel == Panel.KEY) { onPanel(Panel.KEY) }
                    Pill(stringResource(R.string.panel_text), panel == Panel.TEXT) { onPanel(Panel.TEXT) }
                    Pill(stringResource(R.string.panel_sheet), panel == Panel.MORE) { onPanel(Panel.MORE) }
                }
            }
            if (panel != Panel.NONE) SameHeight(listOf(Panel.KEY, Panel.TEXT, Panel.MORE).indexOf(panel)) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Stepper(stringResource(R.string.key), if (r == null) "" else shiftKey(r.origKey, prefs.transpose).ifEmpty { "${prefs.transpose}" },
                        { onPrefs(prefs.copy(transpose = Math.floorMod(prefs.transpose + 11 + 6, 12) - 6)) },
                        { onPrefs(prefs.copy(transpose = Math.floorMod(prefs.transpose + 1 + 6, 12) - 6)) })
                    Stepper(stringResource(R.string.capo), if (prefs.capo <= 0) stringResource(R.string.capo_none) else stringResource(R.string.fret_position, prefs.capo),
                        { onPrefs(prefs.copy(capo = (prefs.capo - 1).coerceAtLeast(0))) },
                        { onPrefs(prefs.copy(capo = (prefs.capo.coerceAtLeast(0) + 1).coerceAtMost(11))) })
                    // A song in another tuning (Eb…): play it in yours, the chords move to sound the same.
                    if (songTuning != 0) {
                        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.tuning), color = t.text, modifier = Modifier.weight(1f))
                            val choices = (listOf(0, -1, -2, -3, -4, -5) + songTuning).distinct().sortedDescending().map { it.toString() to tuningName(it) }
                            SelectChip(choices, playTuning.toString()) { v ->
                                val o = v.toIntOrNull() ?: songTuning
                                onPrefs(prefs.copy(tuning = if (o == songTuning) 0 else o + 20))
                            }
                        }
                    }
                    ToggleRow(stringResource(R.string.simplify_chords), prefs.simplify) { onPrefs(prefs.copy(simplify = it)) }
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.accidentals), color = t.text, modifier = Modifier.weight(1f))
                        Pill(stringResource(R.string.auto), s.accidentals == 0) { s.putAccidentals(0) }
                        Pill("♯", s.accidentals == 1, SymbolSize) { s.putAccidentals(1) }
                        Pill("♭", s.accidentals == 2, FlatSize) { s.putAccidentals(2) }
                    }
                    // Always laid out: the panel grows upwards, so a row appearing after the
                    // first tap would move the steppers under the finger (the next tap on Key + hit Capo +).
                    val changed = prefs.transpose != 0 || prefs.capo > 0 || playTuning != songTuning
                    Spacer(Modifier.height(6.dp))
                    Box(if (changed) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}) {
                        Pill(stringResource(R.string.back_to_original), false) {
                            if (changed) onPrefs(prefs.copy(transpose = 0, capo = 0, tuning = 0))
                        }
                    }
                }
                Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Stepper(stringResource(R.string.size), "${s.fontSize.toInt()}", { s.putFontSize(s.fontSize - 1) }, { s.putFontSize(s.fontSize + 1) })
                    Stepper(stringResource(R.string.spacing), "%.2f".format(s.lineSpacing), { s.putLineSpacing(s.lineSpacing - 0.05f) }, { s.putLineSpacing(s.lineSpacing + 0.05f) })
                    Spacer(Modifier.height(6.dp))
                    OptionRow(stringResource(R.string.chords)) {
                        ChordColors.all.forEachIndexed { i, (name, _) -> Pill(stringResource(name), s.chordColor == i) { s.putChordColor(i) } }
                    }
                    OptionRow(stringResource(R.string.lyrics)) {
                        LyricColors.all.forEachIndexed { i, (name, _) -> Pill(stringResource(name), s.lyricColor == i) { s.putLyricColor(i) } }
                    }
                    OptionRow(stringResource(R.string.theme)) {
                        Pill(stringResource(R.string.theme_system_short), s.theme == "auto") { s.putTheme("auto") }
                        Themes.all.forEach { th -> Pill(stringResource(th.name), s.theme == th.id) { s.putTheme(th.id) } }
                    }
                }
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    ToggleRow(stringResource(R.string.left_handed), s.leftHanded) { s.putLeftHanded(it) }
                    ToggleRow(stringResource(R.string.tabs), s.showTabs) { s.putShowTabs(it) }
                    ToggleRow(stringResource(R.string.chord_diagrams), s.showDiagrams) { s.putShowDiagrams(it) }
                    ToggleRow(stringResource(R.string.metronome_bpm, state.settings.bpm), Metronome.playing) {
                        Metronome.bpm = s.bpm; Metronome.beats = s.beats; Metronome.subdivision = s.subdivision; Metronome.accent = s.accent
                        if (it) Metronome.start() else Metronome.stop()
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(stringResource(R.string.add_to_playlist), false, onAddToList)
                        if (!isLocal) Pill(stringResource(R.string.download_again), false, onRefresh)
                        if (!isLocal) Pill(stringResource(R.string.open_on_site), false, onOpenWeb)
                        if (isLocal) Pill(stringResource(R.string.delete_sheet), false, onDelete)
                        Pill(stringResource(R.string.copy_diagnostic), false, onDiagnostic)
                    }
                }
            }
            if (panel != Panel.NONE) HorizontalDivider(color = t.line, thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(t.chord).clickable(onClick = onAuto),
                    contentAlignment = Alignment.Center,
                ) { Icon(if (auto) Ic.Pause else Ic.Play, stringResource(if (auto) R.string.pause_scroll else R.string.auto_scroll), tint = t.bg) }
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.Slider(
                    value = prefs.speed.toFloat(),
                    onValueChange = { onPrefs(prefs.copy(speed = it.toInt().coerceIn(1, 40))) },
                    valueRange = 1f..40f,
                    modifier = Modifier.weight(1f),
                    colors = androidx.compose.material3.SliderDefaults.colors(
                        thumbColor = t.chord, activeTrackColor = t.chord, inactiveTrackColor = t.surface2,
                    ),
                )
                Text(
                    "${prefs.speed}", color = t.text, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    modifier = Modifier.widthIn(min = 26.dp).padding(start = 4.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                IconButton(onClick = onOptions) { Icon(if (panel == Panel.NONE) Ic.More else Ic.Close, stringResource(R.string.sheet_options), tint = if (panel == Panel.NONE) t.text else t.chord) }
            }
        }
    }
}

@Composable
fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    val t = LocalReading.current
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = t.text, modifier = Modifier.weight(1f))
        IconButton(onClick = onMinus) { Icon(Ic.Minus, stringResource(R.string.decrease), tint = t.text) }
        // At least as wide as a short value, wider for "440 Hz" rather than wrapping it onto two lines.
        Text(value, color = t.chord, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 56.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        IconButton(onClick = onPlus) { Icon(Ic.Plus, stringResource(R.string.increase), tint = t.text) }
    }
}

@Composable
fun ToggleRow(label: String, value: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) {
    val t = LocalReading.current
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, color = t.text, fontSize = 15.sp)
            if (sub != null) Text(sub, color = t.muted, fontSize = 12.sp)
        }
        Switch(value, onChange, colors = SwitchDefaults.colors(checkedTrackColor = t.chord, checkedThumbColor = t.bg, uncheckedTrackColor = t.surface2))
    }
}

/** The raw sheet with invisible characters spelled out, to debug parsing (for the developer: not translated). */
private fun diagnostic(s: Sheet): String = buildString {
    append("Pestana diagnóstico\n")
    append("url: ").append(s.url).append('\n')
    append("tom: ").append(s.key).append("  capo: ").append(s.capo).append('\n')
    append("versões: ").append(s.versions.joinToString { it.label + " " + it.url }).append("\n---\n")
    for (c in s.text) {
        val type = Character.getType(c).toByte()
        val odd = c != '\n' && (c.code < 32 || c.code in 0x7f..0xa0 || type == Character.FORMAT ||
            type == Character.SPACE_SEPARATOR && c != ' ')
        if (odd) append("<U+").append(c.code.toString(16).uppercase().padStart(4, '0')).append('>') else append(c)
    }
}

/**
 * How a version or section label is shown. Labels are data: they are saved with
 * the sheet and in the song's prefs and compared as text, so they stay in
 * Portuguese; only the known ones are translated here, when drawn. Versions named
 * by the site ("Versão 2") show as they came, apart from the number pattern.
 */
@Composable
private fun versionLabel(label: String): String {
    val res = when (label.trim().lowercase()) {
        "principal" -> R.string.version_main
        "simplificada" -> R.string.version_simplified
        "solos" -> R.string.version_solos
        "riffs" -> R.string.version_riffs
        "acústica", "acustica" -> R.string.version_acoustic
        "cifra" -> R.string.version_chords
        "tab" -> R.string.version_tab
        "baixo" -> R.string.version_bass
        else -> null
    }
    if (res != null) return stringResource(res)
    val n = Regex("^Versão (\\d+)$", RegexOption.IGNORE_CASE).find(label.trim())?.groupValues?.get(1)?.toIntOrNull()
    return if (n != null) stringResource(R.string.version_n, n) else label
}

private fun isAcousticVersion(v: io.github.batatinha.pestana.Version) =
    !Source.isOtherSite(v) && (v.label.contains("acústic", true) || v.label.contains("acustic", true) || v.url.contains("acustic", true))

/** A version that is tablature, not chords: Ultimate Guitar's tab, Songsterr's tab and lead sheet. */
private fun isTabVersion(v: io.github.batatinha.pestana.Version) =
    if (Source.isUg(v.url)) Source.ugKind(v.url) == "tab"
    else if (Songsterr.isSongsterr(v.url)) Songsterr.parse(v.url)?.kind != Songsterr.Kind.CHORDS
    else v.label.equals("Tab", true) || v.label.equals("Lead sheet", true) || v.label.startsWith("Tab (")

private fun isBassVersion(v: io.github.batatinha.pestana.Version) =
    // An Ultimate Guitar address names its kind ("-bass-718956"); the song's own name may say "bass" too.
    if (Source.isOtherSite(v)) false
    else if (Source.isUg(v.url)) Source.ugKind(v.url) == "bass"
    // Songsterr's bass tab; its lead sheet is a version of the bass one, offered in bass mode.
    else if (Songsterr.isSongsterr(v.url)) Songsterr.parse(v.url)?.let { it.kind == Songsterr.Kind.BASS && !it.lead } == true
    else v.label.contains("baixo", true) || v.url.contains("baixo", true) || v.url.contains("bass", true)

private const val CHORD_TAG = "chord"

/** Lines of the sheet per text (see blocks). */
private const val SHEET_BLOCK = 12

/** A tuning as semitones from standard: "E (standard)", "Eb", "D"… */
@Composable
private fun tuningName(offset: Int): String = when (offset) {
    0 -> stringResource(R.string.tuning_e_standard)
    1 -> "F"
    -1 -> "Eb"
    -2 -> "D"
    -3 -> "C#"
    -4 -> "C"
    -5 -> "B"
    else -> "Bb"
}

/** A pill that opens a short list of choices: "Cifra Club ▾". */
@Composable
private fun SelectChip(
    options: List<Pair<String, String>>, value: String,
    enabledOption: (String) -> Boolean = { true }, onSelect: (String) -> Unit,
) {
    val t = LocalReading.current
    var open by remember { mutableStateOf(false) }
    val choice = options.isNotEmpty()

    Box {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(t.surface).clickable(enabled = choice) { open = true }
                .padding(start = 14.dp, end = if (choice) 10.dp else 14.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(options.firstOrNull { it.first == value }?.second ?: options.firstOrNull()?.second.orEmpty(),
                modifier = Modifier.widthIn(max = 190.dp), color = t.text, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (choice) Text(" ▾", color = t.muted, fontSize = 13.sp)
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }, containerColor = t.surface) {
            options.forEach { (id, label) ->
                androidx.compose.material3.DropdownMenuItem(
                    enabled = enabledOption(id),
                    text = {
                        Text(if (enabledOption(id)) label else stringResource(R.string.option_not_in_song, label),
                            color = if (enabledOption(id)) t.text else t.muted, fontWeight = if (id == value) FontWeight.SemiBold else FontWeight.Normal)
                    },
                    trailingIcon = if (id == value) ({ Icon(Ic.Check, null, Modifier.size(18.dp), tint = t.chord) }) else null,
                    onClick = { open = false; if (id != value) onSelect(id) },
                )
            }
        }
    }
}

/** The transcription a song is read in by default: whole, not a tab, a bass or an acoustic arrangement of it. */
private fun isPlainTranscription(item: Transcription) =
    item.ref.variantLabel.isBlank() && item.info.scope == Recording.Scope.FULL && !item.info.acousticArrangement

/** A version offered in the reader's "More" list. */
private class VersionChoice(val label: String, val active: Boolean, val pick: () -> Unit)

/** "More ▾" with the other versions; it shows, marked like a picked button, the one chosen among them. */
@Composable
private fun VersionMenu(choices: List<VersionChoice>, discover: Boolean, load: suspend () -> Unit) {
    val t = LocalReading.current
    var open by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val enabled = choices.isNotEmpty() || discover
    val active = choices.firstOrNull { it.active }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(if (active != null) t.text else t.surface).clickable(enabled = enabled && !loading) {
                open = true
                if (discover) scope.launch {
                    loading = true
                    try { load() } finally { loading = false }
                }
            }
                .padding(start = 14.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(active?.label ?: stringResource(R.string.more), modifier = Modifier.widthIn(max = 190.dp),
                color = if (!enabled) t.muted else if (active != null) t.bg else t.text, fontSize = 14.sp,
                fontWeight = if (active != null) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (loading) " …" else " ▾", color = if (active != null) t.bg else t.muted, fontSize = 13.sp)
        }
        androidx.compose.material3.DropdownMenu(open && choices.isNotEmpty(), { open = false }, containerColor = t.surface) {
            choices.forEach { choice ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(choice.label, color = t.text, fontWeight = if (choice.active) FontWeight.SemiBold else FontWeight.Normal) },
                    trailingIcon = if (choice.active) ({ Icon(Ic.Check, null, Modifier.size(18.dp), tint = t.chord) }) else null,
                    onClick = { open = false; if (!choice.active) choice.pick() },
                )
            }
        }
    }
}

@Composable
internal fun recordingLabel(item: Transcription): String {
    val info = item.info
    val kind = stringResource(when (info.kind) {
        Recording.Kind.UNKNOWN -> R.string.recording_unknown
        Recording.Kind.STUDIO -> R.string.recording_studio
        Recording.Kind.LIVE -> if (info.acousticRecording) R.string.recording_live_acoustic else R.string.recording_live
        Recording.Kind.ACOUSTIC -> R.string.recording_acoustic
        Recording.Kind.DEMO -> R.string.recording_demo
        Recording.Kind.OTHER -> R.string.recording_other
    })
    return if (info.kind == Recording.Kind.OTHER) item.ref.title
        else listOfNotNull(kind, info.venue, info.date ?: info.year, info.take).joinToString(" · ")
}

@Composable
internal fun scopeLabel(scope: Recording.Scope): String = stringResource(when (scope) {
    Recording.Scope.FULL -> R.string.transcription_full
    Recording.Scope.INTRO -> R.string.transcription_intro
    Recording.Scope.SOLO -> R.string.transcription_solo
    Recording.Scope.OUTRO -> R.string.transcription_outro
    Recording.Scope.JAM -> R.string.transcription_jam
})

@Composable
private fun transcriptionLabel(item: Transcription): String {
    val format = item.ref.variantLabel.takeIf(String::isNotBlank)?.let { versionLabel(it) }
    val scope = scopeLabel(item.info.scope).takeUnless { item.info.scope == Recording.Scope.FULL }
    val arrangement = stringResource(R.string.transcription_acoustic_arrangement).takeIf { item.info.acousticArrangement }
    val suffix = item.ref.title.removePrefix(item.info.baseTitle).trim(' ', '-', '–', '—', '(', ')', '[', ']')
    return listOfNotNull(format, scope, arrangement).distinct().joinToString(" · ").ifBlank {
        if (item.info.kind == Recording.Kind.UNKNOWN && suffix.isNotBlank()) versionLabel(suffix)
        else stringResource(R.string.version_main)
    }
}

private fun distinguishLabel(labels: List<String>, index: Int): String {
    val label = labels[index]
    return if (labels.count { it == label } > 1) "$label · " + labels.take(index + 1).count { it == label } else label
}

/** A labelled, horizontally scrolling row of pills with room to breathe. */
@Composable
private fun OptionRow(label: String, content: @Composable () -> Unit) {
    val t = LocalReading.current
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = t.muted, fontSize = 13.sp, modifier = Modifier.width(64.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/**
 * Auto-scroll rate for the 1..40 slider. Up to 10 it grows evenly (lyrics with
 * chords); above that it grows faster, up to 20 lines a second, because a page
 * of tablature has many more lines for the same stretch of music.
 */
internal fun linesPerSecond(speed: Int): Float {
    val s = speed.coerceIn(1, 40)
    return if (s <= 10) s * 0.045f else 0.45f * Math.pow(20.0 / 0.45, (s - 10) / 30.0).toFloat()
}
