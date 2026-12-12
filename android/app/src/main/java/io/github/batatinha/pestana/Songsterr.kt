package io.github.batatinha.pestana

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Songsterr, the third site sheets are read from (with Cifra Club and
 * Ultimate Guitar): a song's chords, with its tab and lead sheet as versions,
 * and its bass tab for bass mode.
 * Its pages ask a browser to prove itself, but the data they show comes from
 * an open API, read here with plain requests (no WebView, nothing of Cifra
 * Club's share of pages): the song's tracks from `/api/meta`, a track's notes
 * from its CDN, the chords from a ChordPro file. The text the app reads is
 * made out of them in core/src/songsterr.rs.
 *
 * A sheet is known by the address the site gives it, so a link to it opens
 * the same thing on the site:
 * - chords: `…/a/wsa/<slug>-chords-s<id>`
 * - tab: `…/a/wsa/<slug>-tab-s<id>` (the most played guitar track), `…-tab-s<id>t<n>` (track n)
 * - bass: `…/a/wsa/<slug>-bass-tab-s<id>`
 * - lead sheet: any tab with `?leadSheet=true` (the tab, with the lyrics and chords over it)
 */
object Songsterr {
    private const val SITE = "https://www.songsterr.com"
    const val CDN_HOST = "dqsljvtekg760.cloudfront.net"
    private const val CHORDPRO = "https://chordpro2.songsterr.com"

    /** The site's name; also the label the song's address there is kept under, with its own sheet. */
    const val LABEL = "Songsterr"

    fun isSongsterr(url: String) = url.startsWith("$SITE/a/wsa/")

    enum class Kind { CHORDS, TAB, BASS }

    class Ref(val id: Long, val kind: Kind, val track: Int?, val lead: Boolean)

    private val pattern = Regex("""-(chords|bass-tab|tab|sheet)-s(\d+)(?:t(\d+))?/?$""")

    fun parse(url: String): Ref? {
        val path = url.substringBefore('#').substringBefore('?')
        val m = pattern.find(path) ?: return null
        val kind = when (m.groupValues[1]) {
            "chords" -> Kind.CHORDS
            "bass-tab" -> Kind.BASS
            "tab" -> Kind.TAB
            else -> return null // sheet music: not read here
        }
        val lead = Regex("""[?&]leadSheet=true""").containsMatchIn(url)
        return Ref(m.groupValues[2].toLong(), kind, m.groupValues[3].toIntOrNull(), lead)
    }

    /** "Guns N' Roses", "Sweet Child O' Mine" -> "guns-n-roses-sweet-child-o-mine", as the site writes it. */
    fun slug(artist: String, title: String): String =
        java.text.Normalizer.normalize("$artist $title".lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace("'", "")
            .replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private suspend fun text(ctx: Context, url: String): String = withContext(Dispatchers.IO) {
        val (code, body) = withTimeout(20_000) { runInterruptible { Source.get(ctx, url, timeout = 15_000) } }
        if (code != 200 || body.isBlank()) error(Source.failure(ctx, url, ctx.getString(R.string.error_open_sheet)))
        body
    }

    /** A song's meta, kept for the run: a song opened again, or a second version of it, does not ask again. */
    private val metas = HashMap<Long, JSONObject>()

    private suspend fun meta(ctx: Context, id: Long): JSONObject =
        metas[id] ?: JSONObject(text(ctx, "$SITE/api/meta/$id")).also { metas[id] = it }

    suspend fun sheet(ctx: Context, url: String, songId: String, title: String, artist: String): Sheet {
        val ref = parse(url) ?: error(ctx.getString(R.string.error_open_sheet))
        // The chords' address does not wait for the song's tracks: both at once.
        val chords = if (ref.kind == Kind.CHORDS) kotlinx.coroutines.coroutineScope {
            val c = async { JSONObject(text(ctx, "$SITE/api/chords/${ref.id}")) }
            meta(ctx, ref.id) to c.await()
        } else null
        val meta = chords?.first ?: meta(ctx, ref.id)
        val name = meta.optString("title").ifBlank { title }
        val by = meta.optString("artist").ifBlank { artist }
        val json = if (ref.kind == Kind.CHORDS) {
            val c = chords!!.second
            val hash = c.optString("chordpro")
            if (hash.isBlank()) error(ctx.getString(R.string.error_no_such_version))
            val pro = text(ctx, "$CHORDPRO/${ref.id}/${c.optLong("chordsRevisionId")}/$hash.chordpro")
            withContext(Dispatchers.Default) { Native.songsterrChords(pro, name, by) }
        } else {
            val tracks = meta.optJSONArray("tracks") ?: JSONArray()
            val part = ref.track ?: when (ref.kind) {
                Kind.BASS -> meta.optInt("popularTrackBass", -1).takeIf { it >= 0 } ?: firstTrack(tracks, "bass")
                else -> meta.optInt("popularTrackGuitar", -1).takeIf { it >= 0 } ?: firstTrack(tracks, "guitar")
                    ?: meta.optInt("defaultTrack", 0)
            } ?: error(ctx.getString(R.string.error_no_such_version))
            val vocals = if (ref.lead) meta.optInt("popularTrackVocals", -1).takeIf { it >= 0 && it != part } else null
            val base = "https://$CDN_HOST/${ref.id}/${meta.optLong("revisionId")}/${meta.optString("image")}"
            val notes = text(ctx, "$base/$part.json")
            val sung = vocals?.let { runCatching { text(ctx, "$base/$it.json") }.getOrNull() }.orEmpty()
            withContext(Dispatchers.Default) { Native.songsterrTab(notes, sung, name, by) }
        }
        val sheet = withContext(Dispatchers.Default) { Sheet.fromExtract(json, url, songId, name, by) }
        if (sheet.text.isBlank()) error(ctx.getString(R.string.error_no_sheet_on_page))
        return sheet.copy(versions = versionsOf(ref, meta))
    }

    /** The labels of a song's two guitars, when its solos are played by a guitar of their own. */
    const val TAB_BASE = "Tab (base)"
    const val TAB_SOLO = "Tab (solo)"

    /** The other sheets a Songsterr sheet offers, read again for one saved with an older list (null: not one, or not known). */
    suspend fun versions(ctx: Context, url: String): List<Version>? {
        val ref = parse(url) ?: return null
        return runCatching { versionsOf(ref, meta(ctx, ref.id)) }.getOrNull()
    }

    /**
     * The other sheets of the song a sheet offers, as on the other sites: a
     * chord sheet its tab and lead sheet, a tab its lead sheet, and the bass
     * tab (read in bass mode, which offers its own lead sheet).
     *
     * A song whose solos are played by a guitar of their own ("Guitar Solo"
     * beside "Rhythm Guitar") offers both: "Tab (base)", the most played one,
     * and "Tab (solo)", which the song's Solos are read from. The lead sheet
     * stays on the most played one, the part played while singing.
     */
    private fun versionsOf(ref: Ref, meta: JSONObject): List<Version> {
        if (ref.lead) return emptyList()
        val tracks = meta.optJSONArray("tracks") ?: JSONArray()
        val slug = slug(meta.optString("artist"), meta.optString("title"))
        val popular = meta.optInt("popularTrackGuitar", -1).takeIf { it >= 0 } ?: firstTrack(tracks, "guitar")
        val guitar = popular != null
        val bass = meta.optInt("popularTrackBass", -1) >= 0 || firstTrack(tracks, "bass") != null
        val tab = "$SITE/a/wsa/$slug-tab-s${ref.id}"
        val bassTab = "$SITE/a/wsa/$slug-bass-tab-s${ref.id}"
        val solo = popular?.let { soloTrack(tracks, it) }
        return when (ref.kind) {
            Kind.CHORDS -> buildList {
                if (guitar) {
                    if (solo != null) { add(Version(TAB_BASE, "${tab}t$popular")); add(Version(TAB_SOLO, "${tab}t$solo")) }
                    else add(Version("Tab", tab))
                    add(Version("Lead sheet", "$tab?leadSheet=true"))
                }
                if (bass) add(Version("Baixo", bassTab))
            }
            Kind.TAB -> buildList {
                if (solo != null && ref.track != solo) add(Version(TAB_SOLO, "${tab}t$solo"))
                add(Version("Lead sheet", (ref.track?.let { "${tab}t$it" } ?: tab) + "?leadSheet=true"))
                if (bass) add(Version("Baixo", bassTab))
            }
            Kind.BASS -> listOf(Version("Lead sheet", "$bassTab?leadSheet=true"))
        }
    }

    /** What a track plays: the last part of its name ("John Frusciante | Gretsch White Falcon | Guitar Solo"). */
    private fun role(t: JSONObject) = t.optString("name").substringAfterLast('|').trim().lowercase()

    /**
     * The guitar the song's solos are played on, when it is not the most
     * played one: a guitar track named for them ("Guitar Solo", "Solo Guitar",
     * "Lead Guitar"), the most viewed of them. None when the most played
     * guitar is already the lead one (Sweet Child O' Mine's "Lead Guitar").
     */
    private fun soloTrack(tracks: JSONArray, popular: Int): Int? {
        fun leads(t: JSONObject) = role(t).let { "solo" in it || "lead" in it }
        if (popular in 0 until tracks.length() && leads(tracks.getJSONObject(popular))) return null
        return (0 until tracks.length()).filter { i ->
            val t = tracks.getJSONObject(i)
            i != popular && !t.optBoolean("isVocalTrack") && !t.optBoolean("isEmpty") &&
                t.optInt("instrumentId", -1) in 24..31 && leads(t)
        }.maxByOrNull { tracks.getJSONObject(it).optLong("views") }
    }

    private fun firstTrack(tracks: JSONArray, kind: String): Int? =
        (0 until tracks.length()).firstOrNull { i ->
            val t = tracks.getJSONObject(i)
            !t.optBoolean("isVocalTrack") && !t.optBoolean("isEmpty") && t.optString("instrument").contains(kind, ignoreCase = true)
        }

    private val searches = SearchCache<List<SongRef>>()

    suspend fun searchSongs(ctx: Context, query: String, limit: Int = 20): List<SongRef> {
        val url = "$SITE/api/songs?size=$limit&pattern=" + URLEncoder.encode(query.trim(), "UTF-8")
        return searches.get(url) {
            val (status, body) = Source.searchRequest(ctx, url)
            if (status != 200) error(Source.failure(ctx, url, ctx.getString(R.string.error_search_unavailable, status)))
            parseSearch(body)
        }
    }

    internal fun parseSearch(body: String): List<SongRef> {
        val results = JSONArray(body)
        return (0 until results.length()).mapNotNull { i ->
            val hit = results.optJSONObject(i) ?: return@mapNotNull null
            val id = hit.optLong("songId").takeIf { it > 0 } ?: return@mapNotNull null
            val title = hit.optString("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val artist = hit.optString("artist")
            val kind = if (hit.optBoolean("hasChords")) "chords" else "tab"
            val url = hit.optString("url").takeIf { isSongsterr(it) && parse(it)?.id == id }
                ?: "$SITE/a/wsa/${slug(artist, title)}-$kind-s$id"
            SongRef.fromLink(url, title, artist).copy(providerId = id.toString())
        }.distinctBy { it.externalId }
    }
}
