package io.github.batatinha.pestana

import java.text.Normalizer
import java.time.LocalDate

data class SongIdentity(val artist: String, val title: String)

enum class SheetSource(val preference: String, val label: String) {
    CIFRA_CLUB("cifraclub", "Cifra Club"), ULTIMATE_GUITAR("ug", "Ultimate Guitar"),
    SONGSTERR("songsterr", "Songsterr"), LOCAL("local", ""), WEB("web", "");

    companion object {
        fun forUrl(url: String): SheetSource {
            val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return WEB
            val host = uri.host?.lowercase() ?: return WEB
            return when {
                host == "cifraclub.com.br" || host.endsWith(".cifraclub.com.br") -> CIFRA_CLUB
                host == "tabs.ultimate-guitar.com" && uri.path.startsWith("/tab/") -> ULTIMATE_GUITAR
                host == "www.songsterr.com" && uri.path.startsWith("/a/wsa/") -> SONGSTERR
                else -> WEB
            }
        }
    }
}

object Recording {
    enum class Kind { UNKNOWN, STUDIO, LIVE, ACOUSTIC, DEMO, OTHER }
    enum class Scope { FULL, INTRO, SOLO, OUTRO, JAM }

    data class Identity(
        val kind: Kind,
        val venue: String?,
        val date: String?,
        val year: String?,
        val take: String?,
        val unidentified: String?,
        val acoustic: Boolean,
    )

    data class Info(
        val baseTitle: String,
        val kind: Kind,
        val venue: String?,
        val date: String?,
        val year: String?,
        val take: String?,
        val scope: Scope,
        val acousticArrangement: Boolean,
        val acousticRecording: Boolean,
    ) {
        fun identity(reference: String) = Identity(
            kind, venue?.let(::norm), date, year, take?.filter(Char::isDigit)?.trimStart('0'),
            reference.takeUnless { kind == Kind.STUDIO || venue != null && kind != Kind.UNKNOWN },
            acousticRecording,
        )
    }

    private val dash = Regex("""\s+[-–—|]\s+|:\s+""")
    private val live = Regex("""\b(live|ao vivo|en vivo|en directo|concert recording)\b""")
    private val acoustic = Regex("""\b(acoustic|acustic[oa]|unplugged)\b""")
    private val acousticSession = Regex("""\b(mtv unplugged|acoustic (session|recording|take|performance)|(?:sessao|gravacao|apresentacao) acustica|unplugged session)\b""")
    private val arrangement = Regex("""\b(arrangement|arranjo|cover|fingerstyle|simplificad[oa]|simplified|easy|beginner|viola[oa])\b""")
    private val studio = Regex("""\b(studio (version|recording|take)|(?:versao|gravacao) de estudio)\b|^(studio|estudio)$""")
    private val demo = Regex("""\b(demo|rehearsal|ensaio|soundcheck)\b""")
    private val other = Regex("""\b(remix|remaster(?:ed|izado|izada)?|alternate take|radio edit)\b""")
    private val descriptor = Regex("""^(?:cifra verificada|tab|tablatura|baixo|bass|chords|full|complete|complet[oa]|version|versao|simplificad[oa]|simplified)(?:\s+\d+)?$""")
    private val scopes = listOf(
        Scope.INTRO to Regex("""\b(intro|introduction|introducao)\b"""),
        Scope.OUTRO to Regex("""\b(outro)\b"""),
        Scope.JAM to Regex("""\bjam\b"""),
        Scope.SOLO to Regex("""\bsolos?\b"""),
    )
    private val namedPlace = Regex("""\b(castle|stadium|arena|theatre|theater|festival|hall|auditorium|park|estadio|teatro)\b""")
    private val where = Regex("""^(?:(?:at|in|from|em|no|na|en|desde)\s+|@\s*)""", RegexOption.IGNORE_CASE)
    private val separator = Regex("""^[\s,;:–—@()\[\]\-]+|[\s,;:–—@()\[\]\-]+$""")
    private val fullDate = Regex("""\b(?:(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})|(\d{1,2})[-/.](\d{1,2})[-/.](\d{4}|\d{2}))\b""")
    private val year = Regex("""\b(?:19|20)\d{2}\b""")
    private val take = Regex("""\btake\s+#?(\d+)\b""", RegexOption.IGNORE_CASE)
    private val guest = Regex("""^(?:(?:feat|ft)\.?|part\.|featuring|participa[çc][ãa]o)\s+""", RegexOption.IGNORE_CASE)
    private val bareScope = Regex("""\s+((?:intro|outro)\s+jam|(?:guitar|bass)\s+solo|intro|outro|solo|solos|jam)$""", RegexOption.IGNORE_CASE)
    private val bareEdition = Regex("""\s+(live(?:\s+(?:(?:at|in|from)\s+.+|\d{4}))?|ao vivo(?:\s+(?:em|no|na)\s+.+)?|acoustic(?:\s+(?:session|recording|version))?|ac[uú]stic[ao]|(?:mtv )?unplugged|studio version|demo version)$""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""\s+""")
    private val marks = Regex("""\p{M}+""")
    private val punctuation = Regex("""[^\p{L}\p{N}]+""")

    private fun bracketedTail(value: String): Pair<String, String>? {
        val close = value.lastOrNull() ?: return null
        val open = when (close) {
            ')' -> '('
            ']' -> '['
            else -> return null
        }
        var depth = 1
        for (index in value.lastIndex - 1 downTo 0) {
            when (value[index]) {
                close -> depth++
                open -> if (--depth == 0) return value.substring(0, index).trim() to value.substring(index + 1, value.lastIndex).trim()
            }
        }
        return null
    }

    fun norm(value: String): String = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        .replace(marks, "").replace(punctuation, " ").trim()

    fun isRecordingCredit(value: String): Boolean {
        val n = norm(value)
        return n in setOf("live", "ao vivo", "en vivo", "en directo") ||
            Regex("""^(?:live (?:at|in|from)|ao vivo (?:em|no|na)|en vivo en)\s+""").containsMatchIn(n) ||
            acousticSession.containsMatchIn(n)
    }

    private fun isPlaceMarker(value: String): Boolean {
        val n = norm(value)
        return where.containsMatchIn(value) || namedPlace.containsMatchIn(n) &&
            (year.containsMatchIn(value) || scopes.any { (_, pattern) -> pattern.containsMatchIn(n) })
    }

    private fun marker(value: String): Boolean {
        val n = norm(value)
        return live.containsMatchIn(n) || acoustic.containsMatchIn(n) || arrangement.containsMatchIn(n) ||
            studio.containsMatchIn(n) || demo.containsMatchIn(n) || other.containsMatchIn(n) ||
            scopes.any { (_, pattern) -> pattern.containsMatchIn(n) } || descriptor.matches(n) ||
            guest.containsMatchIn(value) || isPlaceMarker(value)
    }

    fun parse(title: String, detail: String = "", acousticVersion: Boolean = false): Info {
        var base = title.trim()
        val suffixes = mutableListOf<String>()
        while (true) {
            val tail = bracketedTail(base)
            if (tail != null) {
                val (prefix, value) = tail
                val dateAfterEdition = (year.matches(value) || fullDate.matches(value)) &&
                    (bracketedTail(prefix)?.let { marker(it.second) } == true ||
                        bareEdition.containsMatchIn(prefix) ||
                        dash.find(prefix)?.let { marker(prefix.substring(it.range.last + 1)) } == true)
                if (prefix.isNotBlank() && (marker(value) || dateAfterEdition)) {
                    suffixes.add(0, value)
                    base = prefix.trim()
                    continue
                }
            }
            val cut = dash.findAll(base).lastOrNull {
                val value = base.substring(it.range.last + 1)
                marker(value) || (year.matches(value) || fullDate.matches(value)) &&
                    bracketedTail(base.substring(0, it.range.first))?.let { (_, label) -> marker(label) } == true
            }
            if (cut != null && cut.range.first > 0) {
                suffixes.add(0, base.substring(cut.range.last + 1).trim())
                base = base.substring(0, cut.range.first).trim()
                continue
            }
            val suffix = bareEdition.find(base) ?: bareScope.find(base) ?: break
            suffixes.add(0, suffix.groupValues[1])
            base = base.substring(0, suffix.range.first).trim()
        }
        val parts = (suffixes + detail).filter { it.isNotBlank() && !guest.containsMatchIn(it) }
        val joined = parts.joinToString(" ")
        val n = norm(joined)
        val hasPlace = parts.any(::isPlaceMarker)
        val acousticRecording = acousticSession.containsMatchIn(n) ||
            (acoustic.containsMatchIn(n) && live.containsMatchIn(n) && !arrangement.containsMatchIn(n))
        val kind = when {
            live.containsMatchIn(n) || hasPlace && !acousticRecording && !demo.containsMatchIn(n) -> Kind.LIVE
            acousticRecording -> Kind.ACOUSTIC
            parts.any { studio.containsMatchIn(norm(it)) } -> Kind.STUDIO
            demo.containsMatchIn(n) -> Kind.DEMO
            other.containsMatchIn(n) -> Kind.OTHER
            else -> Kind.UNKNOWN
        }
        val date = fullDate.findAll(joined).map { match ->
            val (y, m, d, a, b, last) = match.destructured
            val numbers = when {
                y.isNotEmpty() -> Triple(y.toInt(), m.toInt(), d.toInt())
                last.length == 4 && a.toInt() > 12 -> Triple(last.toInt(), b.toInt(), a.toInt())
                last.length == 4 && b.toInt() > 12 -> Triple(last.toInt(), a.toInt(), b.toInt())
                else -> null
            }
            numbers?.let { (yy, mm, dd) -> runCatching { LocalDate.of(yy, mm, dd).toString() }.getOrNull() }
                ?: match.value.replace(Regex("[/.]"), "-")
        }.distinct().joinToString(" · ").ifBlank { null }
        val years = year.findAll(joined).map { it.value }.distinct().joinToString(" · ").ifBlank { null }
        val scope = scopes.firstOrNull { (_, pattern) -> pattern.containsMatchIn(n) }?.first ?: Scope.FULL
        val venue = if (kind in setOf(Kind.LIVE, Kind.ACOUSTIC, Kind.DEMO)) {
            parts.filterNot { descriptor.matches(norm(it)) }.mapNotNull { part ->
                var value = year.replace(fullDate.replace(take.replace(part, " "), " "), " ").trim()
                value = value.replace(
                    Regex("""\b(ao\s+vivo|en\s+(?:vivo|directo)|live|acoustic\s+(?:session|recording|take|performance)|demo|rehearsal|ensaio|soundcheck)\b""", RegexOption.IGNORE_CASE), " ",
                )
                value = value.replace(Regex("""(?:^|\s)(?:(?:guitar|bass)\s+)?(?:intro(?:duction)?|introdução|outro|jam|solos?|full|complete|version|versão|official|hd|tab|chords|acoustic|acústic[oa])(?=\s|$|[,;:–—])""", RegexOption.IGNORE_CASE), " ")
                val location = value.trim().trimStart('-', '—', '–', '(').trim()
                val identified = where.containsMatchIn(location) || namedPlace.containsMatchIn(norm(location)) ||
                    norm(location) == "mtv unplugged"
                value = separator.replace(where.replace(location, ""), "").trim().replace(spaces, " ")
                val normalized = norm(value)
                value.takeIf { identified && normalized.any(Char::isLetter) &&
                    normalized !in setOf("guitar", "bass", "unplugged", "session", "concert", "performance", "recording") &&
                    !descriptor.matches(normalized) && !arrangement.containsMatchIn(normalized) }
            }.distinctBy(::norm).joinToString(" ").ifBlank { null }
        } else null
        return Info(
            base.ifBlank { title }, kind, venue, date, years, take.find(joined)?.value, scope,
            acousticVersion || acoustic.containsMatchIn(n) && !acousticRecording, acousticRecording,
        )
    }
}

data class Transcription(val ref: SongRef) {
    val info = Recording.parse(
        ref.title, ref.edition.ifBlank { ref.album.takeIf(Recording::isRecordingCredit).orEmpty() },
        ref.url.substringBefore('?').endsWith("/acustica.html"),
    )
    val source = ref.sheetSource
    val song = SongIdentity(
        Recording.norm(ref.artist).replace(Regex("""\s+(e|and|y)\s+"""), " ").replace(" ", ""),
        Recording.norm(info.baseTitle).replace(" ", ""),
    )
    val recording = info.identity(source.name + ":" + ref.externalId)

    fun sameSong(other: Transcription): Boolean =
        song.artist.isNotBlank() && song.title.isNotBlank() && song == other.song

    fun confirmedMatch(other: Transcription): Boolean =
        sameSong(other) && recording.unidentified == null && recording == other.recording
}
