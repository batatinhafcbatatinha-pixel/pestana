package io.github.batatinha.pestana

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal suspend fun <T> searchOrNull(block: suspend () -> T): T? = try {
    block()
} catch (_: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    null
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** Cache only successful answers. Concurrent requests for a key share one miss. */
internal class SearchCache<T : Any>(
    private val now: () -> Long = System::currentTimeMillis,
    private val ttl: Long = 15 * 60_000L,
    private val capacity: Int = 64,
) {
    private val locks = List(16) { Mutex() }
    private val entries = object : LinkedHashMap<String, Pair<Long, T>>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, T>>?) = size > capacity
    }

    suspend fun get(key: String, fetch: suspend () -> T): T =
        locks[Math.floorMod(key.hashCode(), locks.size)].withLock {
            synchronized(entries) { entries[key] }?.let { (time, value) ->
                if (now() - time in 0 until ttl) return@withLock value
            }
            fetch().also { synchronized(entries) { entries[key] = now() to it } }
        }
}

internal data class ProviderPage(val results: SearchResults, val hasMore: Boolean)

internal class CatalogSearch(
    private val request: suspend (SheetSource, String, Int) -> ProviderPage,
) {
    constructor(ctx: Context) : this({ source, query, page ->
        when (source) {
            SheetSource.CIFRA_CLUB -> {
                val size = 50 * page
                val results = Source.search(ctx, query, size)
                val more = results.total?.let { it > size }
                    ?: (results.songs.size + results.artists.size + results.albums.size >= size)
                ProviderPage(results, more)
            }
            SheetSource.ULTIMATE_GUITAR -> {
                val results = Source.ugSongs(ctx, query, page)
                ProviderPage(SearchResults(songs = results), results.isNotEmpty())
            }
            SheetSource.SONGSTERR -> {
                val size = 20 * page
                val results = Songsterr.searchSongs(ctx, query, size)
                ProviderPage(SearchResults(songs = results), results.size >= size)
            }
            else -> error("Not a search provider")
        }
    })

    suspend fun page(query: String, page: Int, sources: Set<SheetSource> = providers): Map<SheetSource, ProviderPage> =
        coroutineScope {
            if (page !in 1..MAX_PAGES || query.isBlank()) return@coroutineScope emptyMap()
            sources.map { source ->
                async { searchOrNull { source to request(source, query.trim(), page) } }
            }.awaitAll().filterNotNull().toMap()
        }

    fun forSong(anchor: Transcription, pages: Map<SheetSource, ProviderPage>): List<SongRef> =
        pages.values.flatMap { it.results.songs }.filter { anchor.sameSong(Transcription(it)) }

    /**
     * At most three supplemental searches per provider, in sequence. Each provider
     * gets a chance to contribute results even if another already has both kinds.
     */
    suspend fun supplement(anchor: Transcription, primary: List<SongRef>): List<SongRef> = coroutineScope {
        val query = anchor.ref.artist + " " + anchor.info.baseTitle
        providers.map { source ->
            async {
                val known = primary.map(::Transcription).filter { it.source == source && anchor.sameSong(it) }
                val results = mutableListOf<SongRef>()
                suspend fun add(term: String): Boolean {
                    val page = searchOrNull { request(source, "$query $term", 1) } ?: return false
                    results += page.results.songs.filter { anchor.sameSong(Transcription(it)) }
                    return true
                }
                if (known.none { it.info.kind == Recording.Kind.LIVE && it.info.venue != null }) {
                    if (source == SheetSource.CIFRA_CLUB) {
                        if (!add("ao vivo")) return@async results
                        if (results.none { Transcription(it).info.kind == Recording.Kind.LIVE } && !add("live")) return@async results
                    } else {
                        if (!add("live")) return@async results
                        if (results.none { Transcription(it).info.kind == Recording.Kind.LIVE } && !add("ao vivo")) return@async results
                    }
                }
                if ((known + results.map(::Transcription)).none { it.info.acousticRecording || it.info.acousticArrangement }) {
                    add("acoustic")
                }
                results
            }
        }.awaitAll().flatten().distinctBy { it.id }
    }

    companion object {
        const val MAX_PAGES = 3
        val providers = setOf(SheetSource.CIFRA_CLUB, SheetSource.ULTIMATE_GUITAR, SheetSource.SONGSTERR)
    }
}

internal fun searchSongGroups(songs: List<SongRef>): List<List<SongRef>> =
    songs.distinctBy { it.id }.groupBy { Transcription(it).let { item ->
        if (item.song.artist.isBlank() || item.song.title.isBlank()) SongIdentity(it.id, "") else item.song
    } }.values.toList()

internal fun recordingGroups(transcriptions: List<Transcription>): List<List<Transcription>> =
    transcriptions.distinctBy { it.ref.id }.groupBy { it.song to it.recording }.values.toList()

internal fun preferredTranscription(
    original: Transcription, choices: List<Transcription>, preference: String,
): Transcription? = choices.firstOrNull {
    it.source.preference == preference && original.confirmedMatch(it) &&
        original.info.scope == it.info.scope && original.info.acousticArrangement == it.info.acousticArrangement
}

internal fun searchRepresentative(choices: List<Transcription>, query: String): Transcription {
    val text = Recording.norm(query)
    val live = Regex("""\b(live|ao vivo|en vivo)\b""").containsMatchIn(text)
    val acoustic = Regex("""\b(acoustic|acustic[oa]|unplugged)\b""").containsMatchIn(text)
    return choices.firstOrNull {
        val title = Recording.norm(it.ref.title)
        val artist = Recording.norm(it.ref.artist)
        text == title || text == "$artist $title" || text == "$title $artist"
    }
        ?: choices.firstOrNull { it.info.venue?.let { venue -> " $text ".contains(" " + Recording.norm(venue) + " ") } == true }
        ?: choices.firstOrNull { live && it.info.kind == Recording.Kind.LIVE ||
            acoustic && (it.info.acousticRecording || it.info.acousticArrangement) }
        ?: choices.firstOrNull { it.info.scope == Recording.Scope.FULL && it.info.kind in setOf(Recording.Kind.UNKNOWN, Recording.Kind.STUDIO) }
        ?: choices.firstOrNull { it.info.scope == Recording.Scope.FULL }
        ?: choices.first()
}

/** Same-page tracks and arrangements describe the parent unless explicitly marked as another recording. */
internal fun nativeVariant(parent: Transcription, url: String, label: String): Boolean {
    val ref = SongRef.fromLink(url, parent.info.baseTitle, parent.ref.artist)
    if (ref.sheetSource != parent.source) return false
    return when (parent.source) {
        SheetSource.SONGSTERR -> Songsterr.parse(url)?.id == Songsterr.parse(parent.ref.url)?.id
        SheetSource.CIFRA_CLUB -> {
            val base = java.net.URI(parent.ref.url).path.trim('/').split('/').take(2)
            val child = java.net.URI(url).path.trim('/').split('/')
            val slug = child.last().removeSuffix(".html").replace('-', ' ')
            base.size == 2 && child.size > 2 && child.take(2) == base &&
                Recording.parse(parent.info.baseTitle, "$label $slug").kind == Recording.Kind.UNKNOWN
        }
        SheetSource.ULTIMATE_GUITAR -> parent.recording.unidentified == null
        else -> false
    }
}

// Uncredited sheets share a place in the reader's source and variant controls.
// Their recording identities remain independent for automatic matching.
internal fun readerGroups(items: List<Transcription>): List<List<Transcription>> =
    items.distinctBy { it.ref.id }.groupBy {
        it.song to it.recording.takeUnless { recording -> recording.kind == Recording.Kind.UNKNOWN }
    }.values.toList()
