package io.github.batatinha.pestana

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Songsterr: chords, tabs and lead sheets of a song, as more versions of it.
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

    /** Labels of its versions on a song; they all start with the site's name. */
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
        if (code != 200 || body.isBlank()) error(ctx.getString(R.string.error_open_sheet))
        body
    }

    /** A song's meta, kept for the run: a song opened again, or a second version of it, does not ask again. */
    private val metas = HashMap<Long, JSONObject>()

    private suspend fun meta(ctx: Context, id: Long): JSONObject =
        metas[id] ?: JSONObject(text(ctx, "$SITE/api/meta/$id")).also { metas[id] = it }

    suspend fun sheet(ctx: Context, url: String, songId: String, title: String, artist: String): Sheet {
        val ref = parse(url) ?: error(ctx.getString(R.string.error_open_sheet))
        val meta = meta(ctx, ref.id)
        val name = meta.optString("title").ifBlank { title }
        val by = meta.optString("artist").ifBlank { artist }
        val json = if (ref.kind == Kind.CHORDS) {
            val c = JSONObject(text(ctx, "$SITE/api/chords/${ref.id}"))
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
        return sheet
    }

    private fun firstTrack(tracks: JSONArray, kind: String): Int? =
        (0 until tracks.length()).firstOrNull { i ->
            val t = tracks.getJSONObject(i)
            !t.optBoolean("isVocalTrack") && !t.optBoolean("isEmpty") && t.optString("instrument").contains(kind, ignoreCase = true)
        }

    /** Songs whose Songsterr versions were looked up on this run, found or not. */
    private val looked = HashSet<String>()

    fun looked(songId: String) = songId in looked

    fun isVersion(v: Version) = v.label.startsWith(LABEL) && isSongsterr(v.url)

    /**
     * The song's sheets on Songsterr, found by its name: chords (when the site
     * has them), the tab and lead sheet of its most played guitar track, and
     * the same for the bass when the song has a bass track.
     */
    suspend fun versions(ctx: Context, songId: String, title: String, artist: String): List<Version> {
        looked += songId
        val name = title.replace(Regex("\\s*\\((Tab|Baixo)\\)$"), "")
        val body = runCatching {
            text(ctx, "$SITE/api/songs?size=20&pattern=" + URLEncoder.encode("$artist $name", "UTF-8"))
        }.getOrNull() ?: return emptyList()
        val found = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
        val song = (0 until found.length()).map { found.getJSONObject(it) }.firstOrNull { s ->
            Source.sameSong(s.optString("title"), name) && Source.sameArtistName(s.optString("artist"), artist)
        } ?: return emptyList()
        val id = song.optLong("songId")
        val slug = slug(song.optString("artist"), song.optString("title"))
        val tracks = song.optJSONArray("tracks") ?: JSONArray()
        val hasBass = firstTrack(tracks, "bass") != null
        val hasGuitar = firstTrack(tracks, "guitar") != null
        return buildList {
            if (song.optBoolean("hasChords")) add(Version("$LABEL: Acordes", "$SITE/a/wsa/$slug-chords-s$id"))
            if (hasGuitar) {
                add(Version("$LABEL: Tab", "$SITE/a/wsa/$slug-tab-s$id"))
                add(Version("$LABEL: Lead sheet", "$SITE/a/wsa/$slug-tab-s$id?leadSheet=true"))
            }
            if (hasBass) {
                add(Version("$LABEL: Baixo", "$SITE/a/wsa/$slug-bass-tab-s$id"))
                add(Version("$LABEL: Baixo (lead sheet)", "$SITE/a/wsa/$slug-bass-tab-s$id?leadSheet=true"))
            }
        }
    }
}
