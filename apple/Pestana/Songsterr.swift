import Foundation

/// Songsterr, the third site sheets are read from (same logic as Android's
/// Songsterr.kt): a song's chords, with its tab and lead sheet as versions, and
/// its bass tab for bass mode. The data its pages show comes from an open API,
/// read with plain requests; core/src/songsterr.rs makes the text out of it.
///
/// A sheet is known by the address the site gives it:
/// - chords: `…/a/wsa/<slug>-chords-s<id>`
/// - tab: `…-tab-s<id>` (the most played guitar track), `…-tab-s<id>t<n>` (track n)
/// - bass: `…-bass-tab-s<id>`
/// - lead sheet: any tab with `?leadSheet=true`
enum Songsterr {
    static let site = "https://www.songsterr.com"
    static let cdnHost = "dqsljvtekg760.cloudfront.net"
    private static let chordPro = "https://chordpro2.songsterr.com"

    enum Kind { case chords, tab, bass }

    struct Ref {
        var id: Int
        var kind: Kind
        var track: Int?
        var lead: Bool
    }

    /// The labels of a song's two guitars, when its solos are played by a guitar of their own.
    static let tabBase = "Tab (base)"
    static let tabSolo = "Tab (solo)"
    static let leadSheet = "Lead sheet"

    static func isSongsterr(_ url: String) -> Bool { url.hasPrefix("\(site)/a/wsa/") }

    private static let address = Pattern(#"-(chords|bass-tab|tab|sheet)-s(\d+)(?:t(\d+))?/?$"#)

    static func parse(_ url: String) -> Ref? {
        let path = url.split(whereSeparator: { $0 == "?" || $0 == "#" }).first.map(String.init) ?? ""
        guard let m = address.first(path), let id = Int(m.groups[1]) else { return nil }
        let kind: Kind
        switch m.groups[0] {
        case "chords": kind = .chords
        case "bass-tab": kind = .bass
        case "tab": kind = .tab
        default: return nil // sheet music: not read here
        }
        return Ref(id: id, kind: kind, track: Int(m.groups[2]), lead: url.contains("?leadSheet=true") || url.contains("&leadSheet=true"))
    }

    private static let marks = Pattern(#"\p{M}+"#)
    private static let notSlug = Pattern(#"[^a-z0-9]+"#)

    /// "Guns N' Roses", "Sweet Child O' Mine" -> "guns-n-roses-sweet-child-o-mine", as the site writes it.
    static func slug(_ artist: String, _ title: String) -> String {
        let plain = marks.replace("\(artist) \(title)".lowercased().decomposedStringWithCanonicalMapping, with: "")
        return notSlug.replace(plain.replacingOccurrences(of: "'", with: ""), with: "-").trimmingCharacters(in: CharacterSet(charactersIn: "-"))
    }

    private static func object(_ json: String) -> [String: Any]? {
        (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any]
    }
    private static func text(_ o: [String: Any], _ key: String) -> String { o[key] as? String ?? "" }
    private static func number(_ o: [String: Any], _ key: String) -> Int? { (o[key] as? NSNumber)?.intValue }
    private static func track(_ o: [String: Any], _ key: String) -> Int? { number(o, key).flatMap { $0 >= 0 ? $0 : nil } }
    private static func tracks(_ meta: [String: Any]) -> [[String: Any]] { meta["tracks"] as? [[String: Any]] ?? [] }

    /// A song's meta, kept for the run: a second version of it does not ask again.
    @MainActor private static var metas: [Int: [String: Any]] = [:]

    @MainActor private static func meta(_ id: Int) async throws -> [String: Any] {
        if let m = metas[id] { return m }
        guard let m = object(try await Source.text("\(site)/api/meta/\(id)")) else {
            throw SourceError.message(String(localized: "Não consegui abrir a cifra. Verifique a conexão."))
        }
        metas[id] = m
        return m
    }

    @MainActor static func sheet(_ url: String, songId: String, title: String, artist: String) async throws -> Sheet {
        let missing = SourceError.message(String(localized: "A música não tem essa versão."))
        guard let ref = parse(url) else { throw missing }
        let meta = try await Songsterr.meta(ref.id)
        let name = text(meta, "title").isEmpty ? title : text(meta, "title")
        let by = text(meta, "artist").isEmpty ? artist : text(meta, "artist")
        let json: String
        if ref.kind == .chords {
            let c = object(try await Source.text("\(site)/api/chords/\(ref.id)")) ?? [:]
            let hash = text(c, "chordpro")
            guard !hash.isEmpty, let revision = number(c, "chordsRevisionId") else { throw missing }
            let pro = try await Source.text("\(chordPro)/\(ref.id)/\(revision)/\(hash).chordpro")
            json = await Task.detached { Core.songsterrChords(pro, title: name, artist: by) }.value
        } else {
            let all = tracks(meta)
            let part: Int?
            if let n = ref.track { part = n }
            else if ref.kind == .bass { part = track(meta, "popularTrackBass") ?? firstTrack(all, "bass") }
            else { part = track(meta, "popularTrackGuitar") ?? firstTrack(all, "guitar") ?? number(meta, "defaultTrack") ?? 0 }
            guard let part else { throw missing }
            let base = "https://\(cdnHost)/\(ref.id)/\(number(meta, "revisionId") ?? 0)/\(text(meta, "image"))"
            let notes = try await Source.text("\(base)/\(part).json")
            var sung = ""
            if ref.lead, let v = track(meta, "popularTrackVocals"), v != part { sung = (try? await Source.text("\(base)/\(v).json")) ?? "" }
            let vocals = sung
            json = await Task.detached { Core.songsterrTab(notes, vocals: vocals, title: name, artist: by) }.value
        }
        var sheet = Sheet.fromExtract(json, url: url, songId: songId, title: name, artist: by)
        if sheet.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            throw SourceError.message(String(localized: "A página não tem cifra para violão/guitarra."))
        }
        sheet.versions = versions(of: ref, meta)
        return sheet
    }

    /// The other sheets a Songsterr sheet offers, read again for one saved with an older list (nil: not known).
    @MainActor static func versions(_ url: String) async -> [Version]? {
        guard let ref = parse(url), let m = try? await meta(ref.id) else { return nil }
        return versions(of: ref, m)
    }

    /// As on the other sites: a chord sheet its tab and lead sheet, a tab its lead
    /// sheet, and the bass tab (read in bass mode, which offers its own lead
    /// sheet). A song whose solos are played by a guitar of their own offers both guitars.
    private static func versions(of ref: Ref, _ meta: [String: Any]) -> [Version] {
        if ref.lead { return [] }
        let all = tracks(meta)
        let name = slug(text(meta, "artist"), text(meta, "title"))
        let popular = track(meta, "popularTrackGuitar") ?? firstTrack(all, "guitar")
        let bass = track(meta, "popularTrackBass") ?? firstTrack(all, "bass")
        let tab = "\(site)/a/wsa/\(name)-tab-s\(ref.id)"
        let bassTab = "\(site)/a/wsa/\(name)-bass-tab-s\(ref.id)"
        let solo = popular.flatMap { soloTrack(all, $0) }
        var out: [Version] = []
        switch ref.kind {
        case .chords:
            if let popular {
                if let solo {
                    out.append(Version(label: tabBase, url: "\(tab)t\(popular)"))
                    out.append(Version(label: tabSolo, url: "\(tab)t\(solo)"))
                } else {
                    out.append(Version(label: "Tab", url: tab))
                }
                out.append(Version(label: leadSheet, url: "\(tab)?leadSheet=true"))
            }
            if bass != nil { out.append(Version(label: "Baixo", url: bassTab)) }
        case .tab:
            if let solo, ref.track != solo { out.append(Version(label: tabSolo, url: "\(tab)t\(solo)")) }
            out.append(Version(label: leadSheet, url: (ref.track.map { "\(tab)t\($0)" } ?? tab) + "?leadSheet=true"))
            if bass != nil { out.append(Version(label: "Baixo", url: bassTab)) }
        case .bass:
            out.append(Version(label: leadSheet, url: "\(bassTab)?leadSheet=true"))
        }
        return out
    }

    private static func flag(_ t: [String: Any], _ key: String) -> Bool { t[key] as? Bool ?? false }

    /// The guitar the solos are played on, when it is not the most played one: a
    /// guitar track named for them ("… | Guitar Solo", "Lead Guitar"), the most viewed.
    private static func soloTrack(_ all: [[String: Any]], _ popular: Int) -> Int? {
        func leads(_ t: [String: Any]) -> Bool {
            let role = (text(t, "name").split(separator: "|").last.map(String.init) ?? "").lowercased()
            return role.contains("solo") || role.contains("lead")
        }
        if let p = all[safe: popular], leads(p) { return nil }
        return all.indices.filter { i in
            i != popular && !flag(all[i], "isVocalTrack") && !flag(all[i], "isEmpty") &&
                (24...31).contains(number(all[i], "instrumentId") ?? -1) && leads(all[i])
        }.max { (number(all[$0], "views") ?? 0) < (number(all[$1], "views") ?? 0) }
    }

    private static func firstTrack(_ all: [[String: Any]], _ kind: String) -> Int? {
        all.firstIndex { !flag($0, "isVocalTrack") && !flag($0, "isEmpty") && text($0, "instrument").lowercased().contains(kind) }
    }

    @MainActor static func search(_ query: String, limit: Int = 20) async throws -> [SongRef] {
        let q = query.trimmingCharacters(in: .whitespaces).addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        return parseSearch(try await Source.searchText("\(site)/api/songs?size=\(limit)&pattern=\(q)"))
    }

    static func parseSearch(_ body: String) -> [SongRef] {
        let hits = (try? JSONSerialization.jsonObject(with: Data(body.utf8))) as? [[String: Any]] ?? []
        var seen = Set<Int>()
        return hits.compactMap { hit in
            let title = text(hit, "title"), artist = text(hit, "artist")
            guard let id = number(hit, "songId"), id > 0, !title.isEmpty, seen.insert(id).inserted else { return nil }
            var url = text(hit, "url")
            if !isSongsterr(url) || parse(url)?.id != id {
                url = "\(site)/a/wsa/\(slug(artist, title))-\(flag(hit, "hasChords") ? "chords" : "tab")-s\(id)"
            }
            var ref = SongRef.fromLink(url, title: title, artist: artist)
            ref.providerId = String(id)
            return ref
        }
    }
}
