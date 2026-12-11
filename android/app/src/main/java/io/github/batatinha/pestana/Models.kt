package io.github.batatinha.pestana

import org.json.JSONArray
import org.json.JSONObject

/** Navigable sheet reference. The legacy id also keys favorites, history and playlists. */
data class SongRef(
    val id: String,
    val title: String,
    val artist: String,
    val artistSlug: String = artistOf(id),
    val album: String = "",
    val albumSlug: String = "",
    val originalUrl: String? = null,
    val providerId: String? = null,
    val edition: String = "",
    val variantLabel: String = "",
) {
    val isLocal get() = id.startsWith("local/")
    val url
        get() = originalUrl ?: when {
            isLocal -> "local:$id"
            id.startsWith("web/") -> "https://" + id.removePrefix("web/")
            else -> "${Source.SITE}/$id/"
        }

    val sheetSource get() = if (isLocal) SheetSource.LOCAL else SheetSource.forUrl(url)
    val externalId get() = providerId ?: when (sheetSource) {
        SheetSource.SONGSTERR -> Songsterr.parse(url)?.id?.toString() ?: id
        SheetSource.ULTIMATE_GUITAR -> Regex("""-(\d+)/?$""").find(url.substringBefore('?').substringBefore('#'))?.groupValues?.get(1) ?: id
        else -> id
    }

    companion object {
        /** The artist's address out of a song id; a version kept by its own link ("web/host/artist/song/x.html") has it too. */
        fun artistOf(id: String): String {
            if (!id.startsWith("web/")) return id.substringBefore('/')
            val parts = id.split('/')
            return when {
                parts.size == 5 && parts[1].endsWith("cifraclub.com.br") && parts[4].endsWith(".html") -> parts[2]
                // Ultimate Guitar: "web/tabs.ultimate-guitar.com/tab/artist/song-chords-1": the
                // same slug as Cifra Club's for most artists (their photo).
                parts.size == 5 && parts[1].endsWith("ultimate-guitar.com") && parts[2] == "tab" -> parts[3]
                else -> ""
            }
        }

        /** A song imported from any chord page link. */
        fun fromLink(link: String, title: String, artist: String): SongRef {
            val u = link.substringAfter("://").substringBefore('#').substringBefore('?')
            val host = u.substringBefore('/')
            val path = u.substringAfter('/', "").trim('/')
            return if (SheetSource.forUrl(link) == SheetSource.CIFRA_CLUB && path.count { it == '/' } == 1) {
                SongRef(path, title, artist, originalUrl = link)
            } else {
                // One version of a song ("/artist/song/sjgsmzp.html") is kept as a song of its own, under its artist.
                val track = if (host == "www.songsterr.com" && Songsterr.parse(link)?.lead == true) "?leadSheet=true" else ""
                SongRef("web/$u$track", title, artist, originalUrl = link)
            }
        }
    }
}

data class ArtistRef(val slug: String, val name: String, val img: String = "")

data class AlbumRef(
    val slug: String,
    val name: String,
    val artist: String,
    val artistSlug: String,
    val year: String,
    val img: String = "",
    /** "album" or "single" when the discography says which; "" otherwise. */
    val kind: String = "",
) {
    val key get() = "$artistSlug/$slug"
}

data class SearchResults(
    val artists: List<ArtistRef> = emptyList(),
    val songs: List<SongRef> = emptyList(),
    val albums: List<AlbumRef> = emptyList(),
    val total: Int? = null,
) {
    val isEmpty get() = artists.isEmpty() && songs.isEmpty() && albums.isEmpty()
}

data class Version(val label: String, val url: String, val fromMenu: Boolean = false)

/** A downloaded (or imported) chord sheet. */
data class Sheet(
    val url: String,
    val songId: String,
    val title: String,
    val artist: String,
    val key: String,
    val capo: Int,
    val tuning: String,
    val text: String,
    val versions: List<Version>,
) {
    companion object {
        fun fromExtract(json: String, url: String, songId: String, fallbackTitle: String, fallbackArtist: String): Sheet {
            val o = JSONObject(json)
            val vs = o.optJSONArray("versions") ?: JSONArray()
            // A version imported by its own link says which one it is: "I Miss You (Versão 7)".
            val version = o.optString("version").takeIf { songId.startsWith("web/") && it.isNotBlank() }
            val title = o.optString("title").ifBlank { fallbackTitle }
            return Sheet(
                url = url,
                songId = songId,
                title = if (version != null && title.isNotBlank() && !title.endsWith("($version)")) "$title ($version)" else title,
                artist = o.optString("artist").ifBlank { fallbackArtist },
                key = o.optString("key"),
                capo = o.optInt("capo"),
                tuning = o.optString("tuning"),
                text = o.optString("text"),
                versions = (0 until vs.length()).map { vs.getJSONObject(it).let { v -> Version(v.getString("label"), v.getString("url")) } },
            )
        }
    }

    fun versionsJson(): String = JSONArray().apply {
        versions.forEach { put(JSONObject().put("label", it.label).put("url", it.url).put("fromMenu", it.fromMenu)) }
    }.toString()
}

/** Styles and kinds mirror core/src/sheet.rs. */
object Style {
    const val LYRIC = 0
    const val CHORD = 1
    const val HEADER = 2
    const val TAB = 3
    const val NOTE = 4
    const val TAB_NOTE = 5
    const val TAB_TECH = 6
}

object Kind {
    const val TEXT = 0
    const val CHORDS = 1
    const val PAIR_CHORDS = 2
    const val PAIR_LYRIC = 3
    const val HEADER = 4
    const val TAB = 5
    const val BLANK = 6
    const val NOTE = 7
}

class Span(val style: Int, val text: String)
class Line(val kind: Int, val spans: List<Span>)

class Rendered(
    val key: String,
    val origKey: String,
    val hasTabs: Boolean,
    val hasSolos: Boolean,
    val hasRiffs: Boolean,
    val hasChords: Boolean,
    val chords: List<String>,
    val lines: List<Line>,
) {
    companion object {
        fun parse(json: String): Rendered {
            val o = JSONObject(json)
            val ls = o.getJSONArray("lines")
            val lines = ArrayList<Line>(ls.length())
            for (i in 0 until ls.length()) {
                val a = ls.getJSONArray(i)
                val spans = ArrayList<Span>((a.length() - 1) / 2)
                var k = 1
                while (k + 1 < a.length()) {
                    spans += Span(a.getInt(k), a.getString(k + 1))
                    k += 2
                }
                lines += Line(a.getInt(0), spans)
            }
            val cs = o.getJSONArray("chords")
            return Rendered(
                key = o.optString("key"),
                origKey = o.optString("origKey"),
                hasTabs = o.optBoolean("hasTabs"),
                hasSolos = o.optBoolean("hasSolos"),
                hasRiffs = o.optBoolean("hasRiffs"),
                hasChords = o.optBoolean("hasChords"),
                chords = (0 until cs.length()).map { cs.getString(it) },
                lines = lines,
            )
        }
    }
}

/** Frets per string (low string first); `root` marks the bass box's root string, -1 otherwise. */
class ChordShape(val frets: IntArray, val barre: Int, val barreFrom: Int, val root: Int = -1) {
    companion object {
        private val cache = HashMap<String, ChordShape?>()

        private val choices = HashMap<String, List<ChordShape>>()

        /** Every diagram offered for the chord, the usual one (of) first. */
        fun all(name: String, instrument: String = "guitar"): List<ChordShape> = synchronized(choices) {
            choices.getOrPut("$instrument:$name") {
                val a = JSONObject(Native.instrumentShapes(name, instrument)).optJSONArray("shapes") ?: return@getOrPut emptyList()
                (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    val f = o.getJSONArray("frets")
                    ChordShape(IntArray(f.length()) { f.getInt(it) }, o.optInt("barre"), o.optInt("barreFrom"), o.optInt("root", -1))
                }
            }
        }

        /** The diagram number `variant` of the chord (0 = the usual one). */
        fun pick(name: String, instrument: String, variant: Int): ChordShape? =
            if (variant <= 0) of(name, instrument) else all(name, instrument).getOrNull(variant) ?: of(name, instrument)

        /** `instrument`: "guitar", "bass", "ukulele" or "cavaquinho". */
        fun of(name: String, instrument: String = "guitar"): ChordShape? = synchronized(cache) {
            cache.getOrPut("$instrument:$name") {
                val o = JSONObject(Native.instrumentShape(name, instrument))
                val f = o.optJSONArray("frets") ?: return@getOrPut null
                ChordShape(IntArray(f.length()) { f.getInt(it) }, o.optInt("barre"), o.optInt("barreFrom"), o.optInt("root", -1))
            }
        }
    }
}

/** Instruments the app adapts to (diagrams, preferred version, tuner). */
object Instruments {
    /** Setting value to display name (a string resource). */
    val all = listOf(
        "guitar" to R.string.instrument_guitar, "bass" to R.string.instrument_bass,
        "ukulele" to R.string.instrument_ukulele, "cavaquinho" to R.string.instrument_cavaquinho,
    )

    /** The tuner's tuning for each instrument. */
    fun tuning(instrument: String) = when (instrument) {
        "bass" -> "bass_4"
        "ukulele" -> "ukulele"
        "cavaquinho" -> "cavaco"
        else -> "guitar_std"
    }
}

/** Per-song reader settings, remembered locally. */
data class SongPrefs(
    val transpose: Int = 0,
    val speed: Int = 8,
    val simplify: Boolean = false,
    val capo: Int = -1,
    /** The version last opened ("Simplificada", "Solos"…); blank is Principal. */
    val section: String = "",
    /**
     * The tuning the player is in, as semitones from standard plus 20 (19 =
     * Eb); 0 = the song's own. The chords move to sound the same.
     */
    val tuning: Int = 0,
    /**
     * Diagrams chosen for this song's chords, other than the usual one:
     * "guitar:D=2;ukulele:C=1" (instrument, chord as shown, its number).
     */
    val shapes: String = "",
) {
    private fun shapeMap(): Map<String, Int> = shapes.split(';').mapNotNull {
        val k = it.substringBeforeLast('=', "")
        it.substringAfterLast('=').toIntOrNull()?.takeIf { k.isNotEmpty() }?.let { n -> k to n }
    }.toMap()

    fun shapeFor(instrument: String, chord: String): Int = shapeMap()["$instrument:$chord"] ?: 0

    fun withShape(instrument: String, chord: String, n: Int): SongPrefs {
        val m = shapeMap().toMutableMap()
        if (n <= 0) m.remove("$instrument:$chord") else m["$instrument:$chord"] = n
        return copy(shapes = m.entries.joinToString(";") { "${it.key}=${it.value}" })
    }
}

/** `image`: the playlist's own picture (a Spotify cover); `artists`: its first songs' artists, for a picture otherwise. */
/** `source`: where an imported playlist came from, such as "Spotify · Fulano" (empty for one made here). */
data class Playlist(val id: Long, val name: String, val count: Int, val image: String = "", val artists: List<String> = emptyList(), val pinned: Boolean = false, val source: String = "", val modified: Long = 0)
