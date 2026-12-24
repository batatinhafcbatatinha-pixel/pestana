import Foundation

/// A regular expression, written as Android's (both run on ICU).
struct Pattern {
    struct Match {
        var range: Range<String.Index>
        var value: String
        /// The groups, from the first; "" for one that took no part.
        var groups: [String]
    }

    private let re: NSRegularExpression

    init(_ pattern: String, ignoreCase: Bool = false) {
        // Only patterns written in this app: one that does not compile is a mistake here.
        re = try! NSRegularExpression(pattern: pattern, options: ignoreCase ? [.caseInsensitive] : [])
    }

    func all(_ s: String) -> [Match] {
        re.matches(in: s, range: NSRange(s.startIndex..., in: s)).compactMap { m in
            guard let r = Range(m.range, in: s) else { return nil }
            let groups = (1..<max(1, m.numberOfRanges)).map { i in Range(m.range(at: i), in: s).map { String(s[$0]) } ?? "" }
            return Match(range: r, value: String(s[r]), groups: groups)
        }
    }

    func first(_ s: String) -> Match? { all(s).first }
    func found(in s: String) -> Bool { re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil }
    /// The whole text matches.
    func matches(_ s: String) -> Bool { first(s)?.range == s.startIndex..<s.endIndex }
    func replace(_ s: String, with template: String) -> String {
        re.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: template)
    }
}

private extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

/// The song itself, whoever wrote its name down and whichever its recording.
struct SongIdentity: Hashable {
    var artist: String
    var title: String
}

/// The sites sheets are read from; the raw value is the setting's.
enum SheetSource: String, CaseIterable {
    case cifraClub = "cifraclub", ultimateGuitar = "ug", songsterr, local, web

    /// The three sites a song is searched on, in the order they are listed.
    static let providers: [SheetSource] = [.cifraClub, .ultimateGuitar, .songsterr]

    var label: String {
        switch self {
        case .cifraClub: return "Cifra Club"
        case .ultimateGuitar: return "Ultimate Guitar"
        case .songsterr: return "Songsterr"
        case .local, .web: return ""
        }
    }

    static func of(_ url: String) -> SheetSource {
        guard let u = URLComponents(string: url), let host = u.host?.lowercased() else { return .web }
        if host == "cifraclub.com.br" || host.hasSuffix(".cifraclub.com.br") { return .cifraClub }
        if host == "tabs.ultimate-guitar.com" && u.path.hasPrefix("/tab/") { return .ultimateGuitar }
        if host == "www.songsterr.com" && u.path.hasPrefix("/a/wsa/") { return .songsterr }
        return .web
    }
}

/// Which recording of a song a sheet was written from (same rules as Android's
/// Recording.kt): read out of its title and of what the site says about it.
enum Recording {
    enum Kind: Hashable { case unknown, studio, live, acoustic, demo, other }
    enum Scope: Hashable { case full, intro, solo, outro, jam }

    struct Identity: Hashable {
        var kind: Kind
        var venue: String?
        var date: String?
        var year: String?
        var take: String?
        /// The sheet itself, when nothing tells its recording from the others.
        var unidentified: String?
        var acoustic: Bool
    }

    struct Info: Hashable {
        var baseTitle: String
        var kind: Kind
        var venue: String?
        var date: String?
        var year: String?
        var take: String?
        var scope: Scope
        var acousticArrangement: Bool
        var acousticRecording: Bool

        func identity(_ reference: String) -> Identity {
            let known = kind == .studio || (venue != nil && kind != .unknown)
            return Identity(kind: kind, venue: venue.map(Recording.norm), date: date, year: year,
                            take: take.map { String($0.filter(\.isNumber).drop { $0 == "0" }) },
                            unidentified: known ? nil : reference, acoustic: acousticRecording)
        }
    }

    private static let dash = Pattern(#"\s+[-–—|]\s+|:\s+"#)
    private static let live = Pattern(#"\b(live|ao vivo|en vivo|en directo|concert recording)\b"#)
    private static let acoustic = Pattern(#"\b(acoustic|acustic[oa]|unplugged)\b"#)
    private static let acousticSession = Pattern(#"\b(mtv unplugged|acoustic (session|recording|take|performance)|(?:sessao|gravacao|apresentacao) acustica|unplugged session)\b"#)
    private static let arrangement = Pattern(#"\b(arrangement|arranjo|cover|fingerstyle|simplificad[oa]|simplified|easy|beginner|viola[oa])\b"#)
    private static let studio = Pattern(#"\b(studio (version|recording|take)|(?:versao|gravacao) de estudio)\b|^(studio|estudio)$"#)
    private static let demo = Pattern(#"\b(demo|rehearsal|ensaio|soundcheck)\b"#)
    private static let other = Pattern(#"\b(remix|remaster(?:ed|izado|izada)?|alternate take|radio edit)\b"#)
    private static let descriptor = Pattern(#"^(?:cifra verificada|tab|tablatura|baixo|bass|chords|full|complete|complet[oa]|version|versao|simplificad[oa]|simplified)(?:\s+\d+)?$"#)
    private static let scopes: [(Scope, Pattern)] = [
        (.intro, Pattern(#"\b(intro|introduction|introducao)\b"#)),
        (.outro, Pattern(#"\b(outro)\b"#)),
        (.jam, Pattern(#"\bjam\b"#)),
        (.solo, Pattern(#"\bsolos?\b"#)),
    ]
    private static let namedPlace = Pattern(#"\b(castle|stadium|arena|theatre|theater|festival|hall|auditorium|park|estadio|teatro)\b"#)
    private static let place = Pattern(#"^(?:(?:at|in|from|em|no|na|en|desde)\s+|@\s*)"#, ignoreCase: true)
    private static let separator = Pattern(#"^[\s,;:–—@()\[\]\-]+|[\s,;:–—@()\[\]\-]+$"#)
    private static let fullDate = Pattern(#"\b(?:(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})|(\d{1,2})[-/.](\d{1,2})[-/.](\d{4}|\d{2}))\b"#)
    private static let year = Pattern(#"\b(?:19|20)\d{2}\b"#)
    private static let take = Pattern(#"\btake\s+#?(\d+)\b"#, ignoreCase: true)
    private static let guest = Pattern(#"^(?:(?:feat|ft)\.?|part\.|featuring|participa[çc][ãa]o)\s+"#, ignoreCase: true)
    private static let bareScope = Pattern(#"\s+((?:intro|outro)\s+jam|(?:guitar|bass)\s+solo|intro|outro|solo|solos|jam)$"#, ignoreCase: true)
    private static let bareEdition = Pattern(#"\s+(live(?:\s+(?:(?:at|in|from)\s+.+|\d{4}))?|ao vivo(?:\s+(?:em|no|na)\s+.+)?|acoustic(?:\s+(?:session|recording|version))?|ac[uú]stic[ao]|(?:mtv )?unplugged|studio version|demo version)$"#, ignoreCase: true)
    private static let credit = Pattern(#"^(?:live (?:at|in|from)|ao vivo (?:em|no|na)|en vivo en)\s+"#)
    private static let editionWords = Pattern(#"\b(ao\s+vivo|en\s+(?:vivo|directo)|live|acoustic\s+(?:session|recording|take|performance)|demo|rehearsal|ensaio|soundcheck)\b"#, ignoreCase: true)
    private static let partWords = Pattern(#"(?:^|\s)(?:(?:guitar|bass)\s+)?(?:intro(?:duction)?|introdução|outro|jam|solos?|full|complete|version|versão|official|hd|tab|chords|acoustic|acústic[oa])(?=\s|$|[,;:–—])"#, ignoreCase: true)
    private static let opening = Pattern(#"^[-—–(]+"#)
    private static let spaces = Pattern(#"\s+"#)
    private static let marks = Pattern(#"\p{M}+"#)
    private static let punctuation = Pattern(#"[^\p{L}\p{N}]+"#)

    static func norm(_ value: String) -> String {
        let plain = marks.replace(value.lowercased().decomposedStringWithCanonicalMapping, with: "")
        return punctuation.replace(plain, with: " ").trimmed
    }

    /// "Song (Live (2003))" -> ("Song", "Live (2003)").
    private static func bracketedTail(_ value: String) -> (String, String)? {
        let c = Array(value)
        guard let close = c.last, close == ")" || close == "]" else { return nil }
        let open: Character = close == ")" ? "(" : "["
        var depth = 1
        var i = c.count - 2
        while i >= 0 {
            if c[i] == close {
                depth += 1
            } else if c[i] == open {
                depth -= 1
                if depth == 0 { return (String(c[..<i]).trimmed, String(c[(i + 1)..<(c.count - 1)]).trimmed) }
            }
            i -= 1
        }
        return nil
    }

    static func isRecordingCredit(_ value: String) -> Bool {
        let n = norm(value)
        return ["live", "ao vivo", "en vivo", "en directo"].contains(n) || credit.found(in: n) || acousticSession.found(in: n)
    }

    private static func isPlaceMarker(_ value: String) -> Bool {
        if place.found(in: value) { return true }
        let n = norm(value)
        return namedPlace.found(in: n) && (year.found(in: value) || scopes.contains { $0.1.found(in: n) })
    }

    private static func marker(_ value: String) -> Bool {
        let n = norm(value)
        return live.found(in: n) || acoustic.found(in: n) || arrangement.found(in: n) || studio.found(in: n) ||
            demo.found(in: n) || other.found(in: n) || scopes.contains { $0.1.found(in: n) } || descriptor.matches(n) ||
            guest.found(in: value) || isPlaceMarker(value)
    }

    private static func isDate(_ value: String) -> Bool { year.matches(value) || fullDate.matches(value) }

    static func parse(_ title: String, detail: String = "", acousticVersion: Bool = false) -> Info {
        var base = title.trimmed
        var suffixes: [String] = []
        while true {
            if let (prefix, value) = bracketedTail(base), !prefix.isEmpty {
                let dated = isDate(value) && (
                    bracketedTail(prefix).map { marker($0.1) } == true || bareEdition.found(in: prefix) ||
                    dash.first(prefix).map { marker(String(prefix[$0.range.upperBound...])) } == true)
                if marker(value) || dated {
                    suffixes.insert(value, at: 0)
                    base = prefix
                    continue
                }
            }
            let cut = dash.all(base).last { m in
                let value = String(base[m.range.upperBound...])
                return marker(value) || (isDate(value) && bracketedTail(String(base[..<m.range.lowerBound])).map { marker($0.1) } == true)
            }
            if let cut, cut.range.lowerBound > base.startIndex {
                suffixes.insert(String(base[cut.range.upperBound...]).trimmed, at: 0)
                base = String(base[..<cut.range.lowerBound]).trimmed
                continue
            }
            guard let suffix = bareEdition.first(base) ?? bareScope.first(base) else { break }
            suffixes.insert(suffix.groups[0], at: 0)
            base = String(base[..<suffix.range.lowerBound]).trimmed
        }
        let parts = (suffixes + [detail]).filter { !$0.trimmed.isEmpty && !guest.found(in: $0) }
        let joined = parts.joined(separator: " ")
        let n = norm(joined)
        let isLive = live.found(in: n), isDemo = demo.found(in: n), isAcoustic = acoustic.found(in: n)
        let acousticRecording = acousticSession.found(in: n) || (isAcoustic && isLive && !arrangement.found(in: n))
        let kind: Kind
        if isLive || (parts.contains(where: isPlaceMarker) && !acousticRecording && !isDemo) { kind = .live }
        else if acousticRecording { kind = .acoustic }
        else if parts.contains(where: { studio.found(in: norm($0)) }) { kind = .studio }
        else if isDemo { kind = .demo }
        else if other.found(in: n) { kind = .other }
        else { kind = .unknown }
        var venue: String?
        if [.live, .acoustic, .demo].contains(kind) { venue = whereabouts(parts) }
        return Info(
            baseTitle: base.isEmpty ? title : base, kind: kind, venue: venue,
            date: list(fullDate.all(joined).map(isoDate)), year: list(year.all(joined).map(\.value)),
            take: take.first(joined)?.value, scope: scopes.first { $0.1.found(in: n) }?.0 ?? .full,
            acousticArrangement: acousticVersion || (isAcoustic && !acousticRecording), acousticRecording: acousticRecording)
    }

    /// Each once, "a · b"; nil when there are none.
    private static func list(_ values: [String]) -> String? {
        var seen = Set<String>()
        let out = values.filter { seen.insert($0).inserted }.joined(separator: " · ")
        return out.isEmpty ? nil : out
    }

    /// "23/05/2003" -> "2003-05-23" when day and month cannot be mistaken; as written otherwise.
    private static func isoDate(_ m: Pattern.Match) -> String {
        let g = m.groups.map { Int($0) ?? 0 }
        var ymd: (Int, Int, Int)?
        if !m.groups[0].isEmpty { ymd = (g[0], g[1], g[2]) }
        else if m.groups[5].count == 4 && g[3] > 12 { ymd = (g[5], g[4], g[3]) }
        else if m.groups[5].count == 4 && g[4] > 12 { ymd = (g[5], g[3], g[4]) }
        if let (y, mo, d) = ymd, (1...12).contains(mo) {
            let leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
            let days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][mo - 1]
            if (1...days).contains(d) { return String(format: "%04d-%02d-%02d", y, mo, d) }
        }
        return m.value.replacingOccurrences(of: "/", with: "-").replacingOccurrences(of: ".", with: "-")
    }

    /// Where it was played, out of what is said of the recording.
    private static func whereabouts(_ parts: [String]) -> String? {
        var seen = Set<String>()
        let found = parts.filter { !descriptor.matches(norm($0)) }.compactMap { part -> String? in
            var value = year.replace(fullDate.replace(take.replace(part, with: " "), with: " "), with: " ").trimmed
            value = partWords.replace(editionWords.replace(value, with: " "), with: " ")
            let location = opening.replace(value.trimmed, with: "").trimmed
            let identified = place.found(in: location) || namedPlace.found(in: norm(location)) || norm(location) == "mtv unplugged"
            value = spaces.replace(separator.replace(place.replace(location, with: ""), with: "").trimmed, with: " ")
            let plain = norm(value)
            let vague = ["guitar", "bass", "unplugged", "session", "concert", "performance", "recording"]
            guard identified, plain.contains(where: \.isLetter), !vague.contains(plain),
                  !descriptor.matches(plain), !arrangement.found(in: plain) else { return nil }
            return value
        }.filter { seen.insert(norm($0)).inserted }.joined(separator: " ")
        return found.isEmpty ? nil : found
    }
}

/// A sheet of a song on a site, with the recording it was written from.
struct Transcription: Hashable {
    let ref: SongRef
    let info: Recording.Info
    let source: SheetSource
    let song: SongIdentity
    let recording: Recording.Identity

    private static let and = Pattern(#"\s+(e|and|y)\s+"#)
    private static let lock = NSLock()
    private static var known: [SongRef: Transcription] = [:]

    /// Worked out once for each reference: lists ask for it at every redraw.
    static func of(_ ref: SongRef) -> Transcription {
        lock.lock(); defer { lock.unlock() }
        if let t = known[ref] { return t }
        if known.count > 3000 { known = [:] }
        let t = Transcription(ref)
        known[ref] = t
        return t
    }

    private init(_ ref: SongRef) {
        self.ref = ref
        let credit = Recording.isRecordingCredit(ref.album) ? ref.album : ""
        info = Recording.parse(ref.title, detail: ref.edition.isEmpty ? credit : ref.edition,
                               acousticVersion: ref.url.split(separator: "?").first?.hasSuffix("/acustica.html") == true)
        source = ref.sheetSource
        song = SongIdentity(
            artist: Transcription.and.replace(Recording.norm(ref.artist), with: " ").replacingOccurrences(of: " ", with: ""),
            title: Recording.norm(info.baseTitle).replacingOccurrences(of: " ", with: ""))
        recording = info.identity(source.rawValue + ":" + ref.externalId)
    }

    func sameSong(_ other: Transcription) -> Bool { !song.artist.isEmpty && !song.title.isEmpty && song == other.song }

    func confirmedMatch(_ other: Transcription) -> Bool {
        sameSong(other) && recording.unidentified == nil && recording == other.recording
    }

    /// What a song is read in by default: whole, not a tab, a bass or an acoustic arrangement of it.
    var isPlain: Bool { ref.variantLabel.isEmpty && info.scope == .full && !info.acousticArrangement }

    /// "Ao vivo · Slane Castle · 2003".
    var recordingLabel: String {
        let kind: String
        switch info.kind {
        case .unknown: kind = loc("Principal")
        case .studio: kind = String(localized: "Estúdio")
        case .live: kind = info.acousticRecording ? String(localized: "Acústica ao vivo") : String(localized: "Ao vivo")
        case .acoustic: kind = String(localized: "Gravação acústica")
        case .demo: kind = String(localized: "Demo")
        case .other: return ref.title
        }
        return ([kind] + [info.venue, info.date ?? info.year, info.take].compactMap { $0 }).joined(separator: " · ")
    }

    /// The part of the song the sheet has; "" when it is all of it.
    var scopeLabel: String {
        switch info.scope {
        case .full: return ""
        case .intro: return String(localized: "Introdução")
        case .solo: return String(localized: "Solo")
        case .outro: return String(localized: "Final")
        case .jam: return String(localized: "Jam")
        }
    }

    /// Another version its page offers that is this same recording, read under
    /// it; one marked as another recording is a transcription of its own.
    func hasVariant(_ url: String, label: String) -> Bool {
        guard SheetSource.of(url) == source else { return false }
        switch source {
        case .songsterr:
            guard let own = Songsterr.parse(ref.url)?.id else { return false }
            return Songsterr.parse(url)?.id == own
        case .cifraClub:
            func path(_ u: String) -> [String] { (URLComponents(string: u)?.path ?? "").split(separator: "/").map(String.init) }
            let base = Array(path(ref.url).prefix(2)), child = path(url)
            guard base.count == 2, child.count > 2, Array(child.prefix(2)) == base else { return false }
            let slug = child[child.count - 1].replacingOccurrences(of: ".html", with: "").replacingOccurrences(of: "-", with: " ")
            let probe = SongRef(id: ref.id, title: info.baseTitle, artist: ref.artist, edition: "\(label) \(slug)")
            return Transcription.of(probe).info.kind == .unknown
        case .ultimateGuitar: return recording.unidentified == nil
        case .local, .web: return false
        }
    }
}

/// What the lists and the reader do with the transcriptions of several sites.
enum Transcriptions {
    /// Each reference once.
    static func distinct(_ songs: [SongRef]) -> [SongRef] {
        var seen = Set<String>()
        return songs.filter { seen.insert($0.id).inserted }
    }

    private static func grouped<K: Hashable, T>(_ items: [T], by key: (T) -> K) -> [[T]] {
        var at: [K: Int] = [:]
        var out: [[T]] = []
        for i in items {
            let k = key(i)
            if let n = at[k] { out[n].append(i) } else { at[k] = out.count; out.append([i]) }
        }
        return out
    }

    /// Search results, those of one song together.
    static func songs(_ songs: [SongRef]) -> [[SongRef]] {
        grouped(distinct(songs)) { ref in
            let s = Transcription.of(ref).song
            return s.artist.isEmpty || s.title.isEmpty ? SongIdentity(artist: ref.id, title: "") : s
        }
    }

    private struct ReaderKey: Hashable {
        var song: SongIdentity
        var recording: Recording.Identity?
    }

    /// The recordings the reader offers. Sheets that say nothing of theirs share one place.
    static func recordings(_ refs: [SongRef]) -> [[Transcription]] {
        grouped(distinct(refs).map(Transcription.of)) { ReaderKey(song: $0.song, recording: $0.recording.kind == .unknown ? nil : $0.recording) }
    }

    /// The same recording on the site preferred, when it is known for sure.
    static func preferred(_ original: Transcription, _ choices: [Transcription], on source: String) -> Transcription? {
        choices.first {
            $0.source.rawValue == source && original.confirmedMatch($0) &&
                original.info.scope == $0.info.scope && original.info.acousticArrangement == $0.info.acousticArrangement
        }
    }

    private static let askedLive = Pattern(#"\b(live|ao vivo|en vivo)\b"#)
    private static let askedAcoustic = Pattern(#"\b(acoustic|acustic[oa]|unplugged)\b"#)

    /// The one a search shows for a song: what was typed, else the whole song as recorded.
    static func representative(_ choices: [Transcription], query: String) -> Transcription {
        let text = Recording.norm(query)
        let live = askedLive.found(in: text), acoustic = askedAcoustic.found(in: text)
        func named(_ c: Transcription) -> Bool {
            let title = Recording.norm(c.ref.title), artist = Recording.norm(c.ref.artist)
            return text == title || text == "\(artist) \(title)" || text == "\(title) \(artist)"
        }
        func placed(_ c: Transcription) -> Bool { c.info.venue.map { " \(text) ".contains(" \(Recording.norm($0)) ") } ?? false }
        func asked(_ c: Transcription) -> Bool {
            (live && c.info.kind == .live) || (acoustic && (c.info.acousticRecording || c.info.acousticArrangement))
        }
        func usual(_ c: Transcription) -> Bool { c.info.scope == .full && (c.info.kind == .unknown || c.info.kind == .studio) }
        if let c = choices.first(where: named) { return c }
        if let c = choices.first(where: placed) { return c }
        if let c = choices.first(where: asked) { return c }
        if let c = choices.first(where: usual) { return c }
        return choices.first { $0.info.scope == .full } ?? choices[0]
    }

    /// "Tab", "Tab · 2": labels that repeat are numbered.
    static func numbered(_ labels: [String]) -> [String] {
        labels.indices.map { i in
            labels.filter { $0 == labels[i] }.count > 1 ? "\(labels[i]) · \(labels[...i].filter { $0 == labels[i] }.count)" : labels[i]
        }
    }
}
