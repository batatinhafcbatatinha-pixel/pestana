package io.github.batatinha.pestana

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    @Test fun dosedNumberedTabsStayInTheMainRecording() {
        val song = Transcription(SongRef("red-hot-chili-peppers/dosed", "Dosed", "Red Hot Chili Peppers"))
        assertTrue(nativeVariant(song, "https://www.cifraclub.com.br/red-hot-chili-peppers/dosed/abc.html", "Versão 2"))
        assertTrue(nativeVariant(song, "https://www.cifraclub.com.br/red-hot-chili-peppers/dosed/xyz.html", "Versão 3"))
        assertFalse(nativeVariant(song, "https://www.cifraclub.com.br/red-hot-chili-peppers/otherside/xyz.html", "Versão 3"))
    }

    @Test fun dontForgetMeLaCigale() {
        val artist = "Red Hot Chili Peppers"
        val main = Transcription(cc("Don't Forget Me", artist = artist))
        val intro = Transcription(Source.UgTab(
            "Dont Forget Me", artist, "tab",
            "https://tabs.ultimate-guitar.com/tab/red-hot-chili-peppers/dont-forget-me-tabs-4426868",
            0f, 0, 1, "4426868", "La Cigale", "intro",
        ).ref())
        assertTrue(main.sameSong(intro))
        assertEquals("La Cigale", intro.info.venue)
        assertEquals(Recording.Kind.LIVE, intro.info.kind)
        assertEquals(Recording.Scope.INTRO, intro.info.scope)
        assertEquals(2, readerGroups(listOf(main, intro)).size)
    }

    @Test fun californicationSlaneCastle() {
        fun tab(id: String, show: String, part: String = "") = Transcription(Source.UgTab(
            "Californication", "Red Hot Chili Peppers", "tab",
            "https://tabs.ultimate-guitar.com/tab/red-hot-chili-peppers/californication-tabs-$id",
            0f, 0, 1, id, show, part,
        ).ref())
        val main = tab("202766", "")
        val live = tab("844926", "Slane Castle 2003")
        val solo = tab("1444473", "Slane Castle 2003", "solo")
        assertEquals("Slane Castle", live.info.venue)
        assertEquals(Recording.Kind.LIVE, live.info.kind)
        assertEquals(Recording.Scope.SOLO, solo.info.scope)
        assertEquals(listOf(listOf(main), listOf(live, solo)), readerGroups(listOf(main, live, solo)))
    }

    @Test fun cifraClubSuggestionsStandInForItsSearch() {
        val body = """({"response":{"numFound":148,"docs":[
            {"t":"1","m":"Legião Urbana","a":"Legião Urbana","i":"a/4/x-tb.jpg","d":"legiao-urbana"},
            {"t":"2","m":"Tempo Perdido","a":"Legião Urbana","i":"","d":"legiao-urbana","u":"tempo-perdido"},
            {"t":"2","m":"Sem endereço","a":"X","d":"x"}]}})"""
        val found = Suggestions.parse(body)
        assertEquals(listOf(ArtistRef("legiao-urbana", "Legião Urbana", "https://akamai.sscdn.co/letras/250x250/fotos/a/4/x.jpg")), found.artists)
        assertEquals(listOf("legiao-urbana/tempo-perdido"), found.songs.map { it.id })
        assertTrue(Suggestions.parse("""({"response":{"numFound":0,"docs":[]}})""").isEmpty)
    }

    private fun cc(title: String, id: String = "one", artist: String = "Banda Exemplo") =
        SongRef("banda/$id", title, artist)

    private fun ug(title: String, id: Int = 205) =
        SongRef.fromLink("https://tabs.ultimate-guitar.com/tab/banda/title-chords-$id", title, "Banda Exemplo")

    private fun ss(title: String, id: Int = 40) =
        SongRef.fromLink("https://www.songsterr.com/a/wsa/example-tab-s$id", title, "Banda Exemplo")

    @Test fun scopesBelongToOneNamedPerformance() {
        val refs = listOf(
            cc("Canção (Live at Slane Castle 2003)"),
            ug("Canção - Slane Castle 2003 Intro"),
            ss("Canção (Ao vivo no Slane Castle (2003)) (Solo)"),
            ss("Canção (Slane Castle 2003 Outro)", 41),
            ug("Canção (Live at Slane Castle 2003) Jam", 206),
        )
        val work = searchSongGroups(refs).single()
        assertEquals(refs, work)
        val recording = recordingGroups(work.map(::Transcription)).single()
        assertEquals(Recording.Scope.entries.toSet(), recording.map { it.info.scope }.toSet())
        assertEquals(CatalogSearch.providers, recording.map { it.source }.toSet())
        assertTrue(recording[0].confirmedMatch(recording[1]))
        assertNull(preferredTranscription(recording[0], recording, "ug"))
    }

    @Test fun keepsDifferentPlacesDatesAndYearsSeparate() {
        val refs = listOf(
            cc("Luz (Live at Arena Nova 2003-05-07)"),
            ug("Luz (Live at Arena Nova 2003-05-08)"),
            ss("Luz (Ao vivo na Arena Nova 2004)"),
            ss("Luz (Live at Arena Sul 2003-05-07)", 41),
            ug("Luz (Live at Arena Nova 2003)", 206),
            ug("Luz (Live at Arena Nova)", 207),
            ug("Luz (Live at Arena Nova 2003–2004)", 208),
        ).map(::Transcription)
        assertEquals(refs.size, recordingGroups(refs).size)
        assertTrue(Transcription(cc("Luz (Live at Arena Nova 2003-05-23)"))
            .confirmedMatch(Transcription(ug("Luz - Ao vivo na Arena Nova 23/05/2003 Solo"))))
    }

    @Test fun unidentifiedPerformancesAreDistinctEvenWithIdenticalTitles() {
        val refs = listOf(
            cc("Melodia (Live 2024) (Version 2)"), ug("Melodia (Live 2024) (Version 2)"),
            ss("Melodia (Live 2024) (Version 2)"), ss("Melodia (Live 2024) (Version 2)", 41),
        ).map(::Transcription)
        assertTrue(refs.all { it.info.venue == null && it.info.kind == Recording.Kind.LIVE })
        assertEquals(refs.size, recordingGroups(refs).size)
        assertNull(preferredTranscription(refs.first(), refs, "songsterr"))
        assertNull(Recording.parse("Melodia (Live 2024 Guitar Only)").venue)
    }

    @Test fun acousticArrangementAndRecordingAreIndependent() {
        val plain = Transcription(cc("Água (Simplificada)"))
        val arr = Transcription(ug("Água (Acoustic Arrangement)"))
        val session = Transcription(ss("Água (Acoustic Session at Studio 8)"))
        val live = Transcription(ug("Água (Live Acoustic at Teatro Azul)"))
        val studio = Transcription(ug("Água (Studio Version)", 206))
        assertEquals(Recording.Kind.UNKNOWN, plain.info.kind)
        assertEquals(Recording.Kind.UNKNOWN, arr.info.kind)
        assertTrue(arr.info.acousticArrangement)
        assertEquals(Recording.Kind.ACOUSTIC, session.info.kind)
        assertTrue(session.info.acousticRecording)
        assertFalse(session.info.acousticArrangement)
        assertEquals(Recording.Kind.LIVE, live.info.kind)
        assertTrue(live.info.acousticRecording)
        assertEquals(Recording.Kind.STUDIO, studio.info.kind)
        assertNull(preferredTranscription(plain, listOf(arr, studio, session), "ug"))
        assertFalse(Transcription(ug("Água (Studio Take 2)")).confirmedMatch(Transcription(ss("Água (Studio Take 3)"))))
    }

    @Test fun realTitleWordsAndNonLatinNamesStillIdentifyTheWork() {
        assertEquals("Everybody (Backstreet's Back)", Recording.parse("Everybody (Backstreet's Back)").baseTitle)
        assertEquals("Live Forever", Recording.parse("Live Forever").baseTitle)
        assertEquals("Song (Castle in the Snow)", Recording.parse("Song (Castle in the Snow)").baseTitle)
        assertEquals("Suite - Part One", Recording.parse("Suite - Part One - Live at La Cigale").baseTitle)
        assertEquals("1979", Recording.parse("1979 (Solo)").baseTitle)
        assertTrue(Transcription(cc("夜 (ソナタ)", artist = "日本")).song.title.isNotBlank())
        assertFalse(Transcription(cc("X", artist = "Banda Exemplo")).sameSong(Transcription(cc("X", artist = "Banda Exemplo Tribute"))))
    }

    @Test fun automaticPreferenceRequiresSameConfirmedRecordingAndScope() {
        val original = Transcription(cc("Música (Live at Teatro Azul 2005)"))
        val good = Transcription(ug("Música (Ao vivo no Teatro Azul 2005)"))
        val different = Transcription(ug("Música (Live at Teatro Azul 2006)", 206))
        val solo = Transcription(ug("Música (Live at Teatro Azul 2005 Solo)", 207))
        assertEquals(good, preferredTranscription(original, listOf(different, solo, good), "ug"))
        assertNull(preferredTranscription(original, listOf(different, solo), "ug"))
    }

    @Test fun retainsOriginalLinkAndProviderKeyWithoutChangingLegacyIds() {
        val url = "https://www.cifraclub.com.br/banda/song/?ref=test#intro"
        val ref = SongRef.fromLink(url, "Song (Intro)", "Banda").copy(providerId = "904")
        assertEquals("banda/song", ref.id)
        assertEquals(url, ref.url)
        assertEquals("904", ref.externalId)
        assertEquals("Song (Intro)", ref.title)
        val hits = Songsterr.parseSearch("""
            [{"songId":40,"title":"Canção (Live at Teatro Azul)","artist":"Banda Exemplo","hasChords":true,
              "url":"https://www.songsterr.com/a/wsa/original-slug-chords-s40"},
             {"songId":41,"title":"Canção (Live at Teatro Azul)","artist":"Banda Exemplo","hasChords":false}]
        """.trimIndent())
        assertEquals(listOf("40", "41"), hits.map { it.externalId })
        assertEquals("https://www.songsterr.com/a/wsa/original-slug-chords-s40", hits.first().url)
        assertEquals("205", ug("Canção").externalId)
        assertEquals(SheetSource.CIFRA_CLUB, cc("Canção").sheetSource)
    }

    @Test fun nativeVariantsOnlyUseTheSameParentOrSongsterrId() {
        val parent = Transcription(cc("Vento"))
        assertTrue(nativeVariant(parent, parent.ref.url + "acustica.html", "Acústica"))
        assertFalse(nativeVariant(parent, parent.ref.url + "ao-vivo.html", "Versão 2"))
        assertFalse(nativeVariant(parent, ug("Vento").url, "Cifra"))
        assertFalse(nativeVariant(parent, cc("Vento", "two").url + "versao-2.html", "Versão 2"))
        val tab = Transcription(ss("Vento"))
        assertTrue(nativeVariant(tab, "https://www.songsterr.com/a/wsa/example-bass-tab-s40t3", "Baixo"))
        assertFalse(nativeVariant(tab, ss("Vento", 41).url, "Baixo"))
    }

    @Test fun sourcesRunConcurrentlyAndPartialFailureKeepsResults() = runBlocking {
        val entered = CatalogSearch.providers.associateWith { CompletableDeferred<Unit>() }
        val release = CompletableDeferred<Unit>()
        val search = CatalogSearch { source, _, page ->
            entered.getValue(source).complete(Unit)
            release.await()
            assertEquals(2, page)
            if (source == SheetSource.ULTIMATE_GUITAR) error("offline")
            val result = if (source == SheetSource.CIFRA_CLUB) cc("Local") else ss("Exclusiva")
            ProviderPage(SearchResults(songs = listOf(result)), false)
        }
        val task = async { search.page(" test ", 2) }
        withTimeout(2_000) { entered.values.toList().awaitAll() }
        release.complete(Unit)
        assertEquals(setOf(SheetSource.CIFRA_CLUB, SheetSource.SONGSTERR), task.await().keys)
        assertTrue(search.page("test", CatalogSearch.MAX_PAGES + 1).isEmpty())
    }

    @Test fun cacheCoalescesMissesExpiresAndRetriesFailedRequests() = runBlocking {
        var now = 0L
        val cache = SearchCache<Int>(now = { now }, ttl = 10)
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        var calls = 0
        suspend fun load(): Int = cache.get("query|20") {
            entered.complete(Unit)
            release.await()
            ++calls
        }
        val one = async { load() }
        entered.await()
        val two = async { load() }
        release.complete(Unit)
        assertEquals(listOf(1, 1), awaitAll(one, two))
        assertEquals(7, cache.get("query|40") { 7 })
        now = 10
        assertEquals(2, load())
        assertNull(searchOrNull { cache.get("fail") { error("offline") } })
        assertEquals(9, cache.get("fail") { 9 })
        val started = CompletableDeferred<Unit>()
        val cancel = async {
            searchOrNull {
                cache.get("cancel") {
                    started.complete(Unit)
                    CompletableDeferred<Int>().await()
                }
            }
        }
        started.await()
        cancel.cancelAndJoin()
        assertTrue(cancel.isCancelled)
        assertEquals(8, cache.get("cancel") { 8 })
    }
}
