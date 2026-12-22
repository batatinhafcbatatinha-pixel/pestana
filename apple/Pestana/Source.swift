import Foundation
import WebKit

enum SourceError: LocalizedError {
    case message(String)
    var errorDescription: String? {
        switch self { case .message(let m): return m }
    }
}

/// Where chord sheets come from (same logic as Android): Cifra Club's public
/// search endpoint, and song pages read like a browser would — plain HTTP first,
/// WebKit as a fallback. Sheets are cached in the local database.
@MainActor
enum Source {
    private static let searchURL = "https://solr.sscdn.co/cc/c7/?q="

    private static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 15
        c.timeoutIntervalForResource = 20
        c.httpAdditionalHeaders = ["Accept-Language": "pt-BR,pt;q=0.9,en;q=0.6"]
        return URLSession(configuration: c)
    }()

    // Cifra Club sits behind a bot wall that refuses a plain HTTP client (403)
    // and, after many pages in a short time, refuses every page from the
    // connection for a while, even in a browser ("Access Denied").
    /// A plain request to Cifra Club was refused: its pages go straight to WebKit from then on.
    private static var ccPlainRefused = false
    /// Until when Cifra Club refuses every page (kept across launches): it is not asked for any until then.
    private static var ccBlockedUntil = Date(timeIntervalSince1970: UserDefaults.standard.double(forKey: "ccBlockedUntil"))
    private static var ccTimeouts = 0
    /// Refusals in a row, kept across launches: each doubles the pause (10 min up to 2 h).
    private static var ccStrikes = UserDefaults.standard.integer(forKey: "ccStrikes")
    private static var ccAnsweredRun = 0

    /// Cifra Club refuses this connection for now.
    static var ccBlocked: Bool { Date() < ccBlockedUntil }
    /// How long Cifra Club still refuses this connection, in seconds.
    static var ccBlockedFor: Double { max(0, ccBlockedUntil.timeIntervalSinceNow) }
    static func noteCcBlocked() {
        let pause = min(Double(10 * 60 << min(ccStrikes, 4)), 2 * 60 * 60)
        ccStrikes += 1
        ccAnsweredRun = 0
        ccBlockedUntil = Date().addingTimeInterval(pause)
        UserDefaults.standard.set(ccBlockedUntil.timeIntervalSince1970, forKey: "ccBlockedUntil")
        UserDefaults.standard.set(ccStrikes, forKey: "ccStrikes")
        UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: "ccLastBlock")
    }
    /// A page of the site came through. A few right after a pause prove little (the site
    /// still remembers the connection): only a long run brings the pause back to the first one.
    static func noteCcAnswered() {
        ccTimeouts = 0
        ccAnsweredRun += 1
        if ccStrikes != 0 && ccAnsweredRun >= 10 { ccStrikes = 0; UserDefaults.standard.set(0, forKey: "ccStrikes") }
    }
    /// A page of the site that never finished: two in a row are taken for the site holding the connection back.
    static func noteCcTimeout(_ timedOut: Bool) {
        ccTimeouts = timedOut ? ccTimeouts + 1 : 0
        if ccTimeouts >= 2 { ccTimeouts = 0; noteCcBlocked() }
    }

    /// How hard each site may be asked, so that none has a reason to start refusing:
    /// downloads of many pages wait at least `bulkGap` seconds (give or take a random
    /// part, as a person reading would) between two pages, and never ask more than
    /// `perWindow` pages in 10 minutes. Any request waits `minGap` after the one before
    /// it on the same site, which a person never notices.
    enum Site: String, CaseIterable {
        case cc, ug, spotify, search
        var bulkGap: Double { switch self { case .cc: 15; case .ug: 8; case .spotify: 3; case .search: 0 } }
        var perWindow: Int { switch self { case .cc: 20; case .ug: 40; case .spotify: 30; case .search: Int.max } }
        var minGap: Double { switch self { case .cc: 1; case .ug, .spotify: 0.5; case .search: 0.15 } }
    }
    private static let window: Double = 10 * 60
    private static var asked: [Site: [Date]] = [:]

    static func siteOf(_ url: String) -> Site? {
        guard let host = URL(string: url)?.host else { return nil }
        if host.hasSuffix("cifraclub.com.br") { return .cc }
        if host.hasSuffix("ultimate-guitar.com") { return .ug }
        if host.hasSuffix("spotify.com") { return .spotify }
        if host.hasSuffix("sscdn.co") { return .search }
        return nil
    }
    /// After a refusal, for a day, Cifra Club is asked at half the pace.
    private static func careful(_ site: Site) -> Bool {
        site == .cc && (ccStrikes > 0 || Date().timeIntervalSince1970 - UserDefaults.standard.double(forKey: "ccLastBlock") < 24 * 3600)
    }
    /// How long a request to `site` should still wait, in seconds (0: go).
    private static func waitFor(_ site: Site, gap: Double) -> Double {
        let now = Date()
        let times = (asked[site] ?? []).filter { now.timeIntervalSince($0) <= window }
        asked[site] = times
        let cap = careful(site) ? site.perWindow / 2 : site.perWindow
        let byGap = times.last.map { $0.timeIntervalSince(now) + gap } ?? 0
        let byWindow = times.count >= cap ? times[0].timeIntervalSince(now) + window : 0
        return max(0, byGap, byWindow)
    }
    /// Every request to a known site is counted.
    static func noteAsked(_ url: String) {
        guard let site = siteOf(url) else { return }
        asked[site, default: []].append(Date())
    }
    /// Waits until `site` may be asked for the next page of a download of many.
    static func pace(_ site: Site) async {
        let gap = site.bulkGap * (careful(site) ? 2 : 1) * Double.random(in: 0.8...1.4)
        while true {
            let w = waitFor(site, gap: gap)
            if w <= 0 { return }
            try? await Task.sleep(nanoseconds: UInt64(w * 1_000_000_000))
            if Task.isCancelled { return }
        }
    }
    static func pace(_ url: String) async { if let s = siteOf(url) { await pace(s) } }

    /// Until when Ultimate Guitar or Spotify refuse this connection (kept across launches): not asked before then.
    static func refused(_ site: Site) -> Bool {
        Date().timeIntervalSince1970 < UserDefaults.standard.double(forKey: "refused.\(site.rawValue)")
    }
    private static func noteRefused(_ site: Site) {
        UserDefaults.standard.set(Date().timeIntervalSince1970 + 15 * 60, forKey: "refused.\(site.rawValue)")
    }

    /// Each song once: the same address, or the same name by the same artist
    /// (a list can hold one song twice, under two addresses).
    static func distinctSongs(_ songs: [SongRef]) -> [SongRef] {
        var ids = Set<String>(), names = Set<String>()
        return songs.filter { s in
            let a = loose(s.artist)
            return ids.insert(s.id).inserted && names.insert(loose(s.title) + "\u{0}" + (a.isEmpty ? s.id : a)).inserted
        }
    }
    static func isCc(_ url: String) -> Bool { URL(string: url)?.host?.hasSuffix("cifraclub.com.br") ?? false }
    static var siteBusy: String { String(localized: "O Cifra Club está recusando pedidos por alguns minutos (muitas páginas seguidas). Tente de novo mais tarde.") }

    private static func get(_ url: String, agent: String? = nil) async throws -> (Int, String) {
        guard let u = URL(string: url) else { throw SourceError.message(String(localized: "Link inválido")) }
        // Not asked again what it refused: no request at all.
        if (ccPlainRefused || ccBlocked) && isCc(url) { return (403, "") }
        let site = siteOf(url)
        if let site, refused(site) { return (429, "") }
        // Never two requests to the same site at once or right after each other.
        if let site { let w = waitFor(site, gap: site.minGap); if w > 0 { try? await Task.sleep(nanoseconds: UInt64(w * 1_000_000_000)) } }
        noteAsked(url)
        var req = URLRequest(url: u)
        if let agent { req.setValue(agent, forHTTPHeaderField: "User-Agent") }
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 403 && isCc(url) { ccPlainRefused = true }
        // Too many requests (or, there, refused outright): the site is left alone for a while.
        if let site, site != .cc, code == 429 || (code == 403 && site != .search) { noteRefused(site) }
        return (code, String(decoding: data, as: UTF8.self))
    }

    /// `limit` is how many results (artists, songs and albums together) the endpoint sends; it sends 10 by default.
    static func search(_ query: String, limit: Int = 10) async throws -> SearchResults {
        let q = query.trimmingCharacters(in: .whitespaces).addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? ""
        let (code, body) = try await get(searchURL + q + "&limit=\(limit)")
        if code == 200 { return parseSearch(body) }
        // The search itself is broken there: the site's suggestions still answer. Not when it refuses this connection.
        if code != 403, code != 429, let found = await suggestions(query) { return found }
        throw SourceError.message(String(localized: "Busca indisponível (\(code))"))
    }

    // What the site's own search box suggests: fewer answers (about ten), and no albums, which Letras has at the same address.
    private static let suggestionsURL = "https://solr.sscdn.co/cc/h2/?q="
    private static let photosURL = "https://akamai.sscdn.co/letras/250x250/fotos/"

    private static func suggestions(_ query: String) async -> SearchResults? {
        let q = query.trimmingCharacters(in: .whitespaces).addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        guard let r = try? await get(suggestionsURL + q), r.0 == 200,
              let a = r.1.firstIndex(of: "{"), let b = r.1.lastIndex(of: "}"), a < b,
              let o = (try? JSONSerialization.jsonObject(with: Data(String(r.1[a...b]).utf8))) as? [String: Any],
              let docs = (o["response"] as? [String: Any])?["docs"] as? [[String: Any]] else { return nil }
        var out = SearchResults()
        var pics: [String: String] = [:]
        for d in docs {
            let dns = field(d, "d")
            if dns.isEmpty { continue }
            switch field(d, "t") {
            case "1":
                if out.artists.contains(where: { $0.slug == dns }) { continue }
                let photo = field(d, "i")
                let img = photo.isEmpty ? "" : photosURL + photo.replacingOccurrences(of: "-tb.", with: ".")
                out.artists.append(ArtistRef(slug: dns, name: field(d, "a").isEmpty ? field(d, "m") : field(d, "a"), img: img))
                if !img.isEmpty { pics[dns] = img }
            case "2":
                let id = "\(dns)/\(field(d, "u"))"
                if field(d, "u").isEmpty || out.songs.contains(where: { $0.id == id }) { continue }
                out.songs.append(SongRef(id: id, title: field(d, "m"), artist: field(d, "a")))
            default: break
            }
        }
        for d in await letrasDocs(query) where field(d, "t") == "3" && !field(d, "urlal").isEmpty {
            let al = AlbumRef(slug: field(d, "urlal"), name: field(d, "txt").trimmingCharacters(in: .whitespaces), artist: field(d, "art"),
                              artistSlug: field(d, "dns"), year: field(d, "lanc"), img: field(d, "imgm"))
            if !out.albums.contains(where: { $0.key == al.key }) { out.albums.append(al) }
        }
        Images.shared.remember(pics)
        return out
    }

    static func parseSearch(_ body: String) -> SearchResults {
        guard let a = body.firstIndex(of: "{"), let b = body.lastIndex(of: "}") else { return SearchResults() }
        let json = String(body[a...b])
        guard let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any],
              let docs = (o["response"] as? [String: Any])?["docs"] as? [[String: Any]] else { return SearchResults() }
        var r = SearchResults()
        var pics: [String: String] = [:]
        for d in docs {
            func s(_ k: String) -> String {
                if let v = d[k] as? String { return v }
                if let v = d[k] as? Int { return String(v) }
                return ""
            }
            let dns = s("dns")
            if dns.isEmpty { continue }
            let img = s("imgm")
            switch s("tipo") {
            case "1":
                r.artists.append(ArtistRef(slug: dns, name: s("art").isEmpty ? s("txt") : s("art"), img: img))
                if !img.isEmpty { pics[dns] = img }
            case "2":
                let url = s("url")
                if !url.isEmpty {
                    r.songs.append(SongRef(id: "\(dns)/\(url)", title: s("txt"), artist: s("art"), album: s("album_name"), albumSlug: s("url_album")))
                }
                if !img.isEmpty && pics[dns] == nil { pics[dns] = img }
            case "6":
                let a = AlbumRef(slug: s("url_album"), name: s("txt").trimmingCharacters(in: .whitespaces), artist: s("art"), artistSlug: dns, year: s("ano"), img: img)
                r.albums.append(a)
                if !img.isEmpty { pics[a.key] = img }
            default: break
            }
        }
        Images.shared.remember(pics)
        return r
    }

    // Lists already loaded stay in memory, so going back is instant (as in Spotifast).
    private static var artistCache: [String: ([SongRef], [AlbumRef])] = [:]
    private static var albumCache: [String: [SongRef]] = [:]

    static func cachedArtist(_ slug: String) -> ([SongRef], [AlbumRef])? { artistCache[slug] }
    static func cachedAlbum(_ key: String) -> [SongRef]? { albumCache[key] }

    /// Merges several queries and reports each partial result as it arrives.
    static func artistSongs(_ a: ArtistRef, onUpdate: ([SongRef], [AlbumRef]) -> Void) async {
        if let c = artistCache[a.slug] { onUpdate(c.0, c.1); return }
        var songs: [SongRef] = []
        var albums: [AlbumRef] = []
        for q in [a.name, "\(a.name) cifra", "\(a.name) ao vivo", "\(a.name) acústico"] {
            guard let r = try? await search(q) else { continue }
            for s in r.songs where s.artistSlug == a.slug && !songs.contains(where: { $0.id == s.id }) { songs.append(s) }
            for al in r.albums where al.artistSlug == a.slug && !albums.contains(where: { $0.slug == al.slug }) { albums.append(al) }
            onUpdate(songs, albums.sorted { $0.year > $1.year })
        }
        if !songs.isEmpty { artistCache[a.slug] = (songs, albums.sorted { $0.year > $1.year }) }
        onUpdate(songs, albums.sorted { $0.year > $1.year })
    }

    /// The most played songs of an artist, in the site's order, and every album.
    struct ArtistPage {
        var top: [SongRef]
        var albums: [AlbumRef]
    }

    private static var artistPages: [String: ArtistPage] = [:]

    static func cachedArtistPage(_ slug: String) -> ArtistPage? { artistPages[slug] }

    /// An artist, discography or album page of the site, as the core reads it.
    private static func sitePage(_ url: String) async -> [String: Any]? {
        var html: String?
        if let r = try? await get(url) {
            if r.0 == 404 { return nil }
            if r.0 == 200 { html = r.1 }
        }
        if html == nil { html = await WebFetcher.fetch(url, wait: .links) }
        guard let page = html else { return nil }
        let json = await Task.detached { Core.artistPage(page, url: url) }.value
        return (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any]
    }

    private static func rows(_ o: [String: Any], _ key: String) -> [[String: String]] {
        o[key] as? [[String: String]] ?? []
    }

    /// Reads the artist's page (its most played songs) and the discography page
    /// (every album and single). Nil when neither could be read.
    static func artistPage(_ a: ArtistRef, top: Int = 15) async -> ArtistPage? {
        if let c = artistPages[a.slug] { return c }
        let base = "\(siteURL)/\(a.slug)/"
        guard let main = await sitePage(base) else { return nil }
        let name = a.name.isEmpty ? (main["name"] as? String ?? "") : a.name
        func albums(_ o: [String: Any]) -> [AlbumRef] {
            rows(o, "albums").compactMap { d -> AlbumRef? in
                guard let slug = d["slug"], let title = d["name"] else { return nil }
                return AlbumRef(slug: slug, name: title, artist: name, artistSlug: a.slug, year: d["year"] ?? "", kind: d["kind"] ?? "")
            }
        }
        var songs: [SongRef] = []
        for d in rows(main, "songs") {
            guard let id = d["id"], id.hasPrefix(a.slug + "/"), songs.count < top else { continue }
            songs.append(SongRef(id: id, title: d["label"] ?? id, artist: name))
        }
        // The artist's page shows only the latest albums; the discography has them all.
        var all: [AlbumRef] = []
        if let disc = await sitePage(base + "discografia.html") { all = albums(disc) }
        if all.isEmpty { all = albums(main) }
        if songs.isEmpty && all.isEmpty { return nil }
        let page = ArtistPage(top: songs, albums: all)
        artistPages[a.slug] = page
        return page
    }

    /// The tracks of an album, in order, from its page on the site.
    private static func albumTracks(_ a: AlbumRef) async -> [SongRef] {
        if a.slug.isEmpty || a.artistSlug.isEmpty { return [] }
        guard let page = await sitePage("\(siteURL)/\(a.artistSlug)/discografia/\(a.slug)/") else { return [] }
        return rows(page, "songs").compactMap { d -> SongRef? in
            guard let id = d["id"] else { return nil }
            let artist = id.hasPrefix(a.artistSlug + "/") ? a.artist : prettySlug(String(id.split(separator: "/").first ?? ""))
            return SongRef(id: id, title: d["label"] ?? id, artist: artist, album: a.name, albumSlug: a.slug)
        }
    }

    /// The album a song came out on, as the search knows it. Blank fields when
    /// the search answered and knew none; nil when it could not be asked.
    static func songAlbum(_ s: SongRef) async -> Store.SongInfo? {
        let q = "\(s.artist) \(s.title)".trimmingCharacters(in: .whitespaces).addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? ""
        guard let r = try? await get(searchURL + q), r.0 == 200 else { return nil }
        let body = r.1
        guard let a = body.firstIndex(of: "{"), let b = body.lastIndex(of: "}"), a < b else { return nil }
        let json = String(body[a...b])
        guard let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any],
              let docs = (o["response"] as? [String: Any])?["docs"] as? [[String: Any]] else { return nil }
        for d in docs {
            func str(_ k: String) -> String {
                if let v = d[k] as? String { return v }
                if let v = d[k] as? Int { return String(v) }
                return ""
            }
            if str("tipo") != "2" || "\(str("dns"))/\(str("url"))" != s.id { continue }
            let slug = str("url_album")
            // Album addresses end with the year: "by-the-way-2002".
            let tail = slug.split(separator: "-").last.map(String.init) ?? ""
            let year = tail.count == 4 ? (Int(tail) ?? 0) : 0
            return Store.SongInfo(album: str("album_name"), albumSlug: slug, year: year)
        }
        return Store.SongInfo(album: "", albumSlug: "", year: 0)
    }

    static func albumSongs(_ a: AlbumRef, onUpdate: ([SongRef]) -> Void) async {
        if let c = albumCache[a.key] { onUpdate(c); return }
        // The album's own page has every track, in order; the search is the fallback.
        let tracks = await albumTracks(a)
        if !tracks.isEmpty {
            albumCache[a.key] = tracks
            onUpdate(tracks)
            return
        }
        var songs: [SongRef] = []
        for q in ["\(a.artist) \(a.name)", a.name] {
            guard let r = try? await search(q) else { continue }
            for s in r.songs where s.artistSlug == a.artistSlug && s.albumSlug == a.slug && !songs.contains(where: { $0.id == s.id }) {
                songs.append(s)
            }
            onUpdate(songs)
        }
        if !songs.isEmpty { albumCache[a.key] = songs }
        onUpdate(songs)
    }

    /// Version pages the site answered with another page: not asked for again.
    private static var missingVersions = Set<String>()

    private static func samePage(_ a: String, _ b: String) -> Bool {
        func path(_ u: String) -> String {
            var p = URLComponents(string: u)?.path.lowercased() ?? u.lowercased()
            while p.hasSuffix("/") { p.removeLast() }
            return p
        }
        return path(a) == path(b)
    }

    /// `version`: the page is one version of a song (simplified, acoustic, bass).
    /// Cifra Club answers a version the song does not have with the main sheet;
    /// that is a failure here, not the main sheet under another name.
    static func fetchSheet(_ url: String, songId: String, title: String, artist: String, version: Bool = false) async throws -> Sheet {
        if version && missingVersions.contains(url) { throw SourceError.message(String(localized: "A música não tem essa versão.")) }
        if ccBlocked && isCc(url) { throw SourceError.message(siteBusy) }
        var html: String?
        if let r = try? await get(url), r.0 == 200, r.1.range(of: "<pre", options: .caseInsensitive) != nil || r.1.contains("wiki_tab") {
            html = r.1
        }
        if html == nil { html = await WebFetcher.fetch(url, wait: .chords) }
        guard let page = html else { throw SourceError.message(String(localized: "Não consegui abrir a cifra. Verifique a conexão.")) }
        let json = await Task.detached { Core.extractPage(page, url: url) }.value
        if version {
            let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] ?? [:]
            let own = o["canonical"] as? String ?? ""
            if !own.isEmpty && !samePage(own, url) {
                missingVersions.insert(url)
                throw SourceError.message(String(localized: "A música não tem essa versão."))
            }
        }
        let sheet = Sheet.fromExtract(json, url: url, songId: songId, title: title, artist: artist)
        if sheet.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            throw SourceError.message(String(localized: "A página não tem cifra para violão/guitarra."))
        }
        return sheet
    }

    struct PlaylistPage {
        var title: String
        var songs: [SongRef]
        var playlists: [ListRef]
        /// The playlist's cover (Spotify's).
        var image = ""
        /// Tracks of a Spotify playlist found on neither site: "Artist – Title".
        var missing: [String] = []
        /// Where the list came from, kept with it ("Spotify · Fulano").
        var source = ""
    }

    /// One playlist on a profile: its cover (or one of its albums') and size (-1 when unknown).
    struct ListRef: Hashable {
        var label: String
        var url: String
        var image = ""
        var tracks = -1
    }

    /// "Site · Person", or the site alone when the page does not name its owner.
    static func sourceOf(_ site: String, _ owner: String) -> String {
        let o = owner.trimmingCharacters(in: .whitespaces)
        return o.isEmpty ? site : "\(site) · \(o)"
    }

    /// A playlist shared on Ultimate Guitar ("/user/playlist/shared?h=…").
    static func isUgPlaylist(_ link: String) -> Bool {
        let l = link.lowercased()
        return l.contains("ultimate-guitar.com") && l.contains("/playlist")
    }

    /// Embed pages any visitor can open, for the anonymous session a profile is read with.
    private static let spotifyTokenPages = [
        "https://open.spotify.com/embed/playlist/37i9dQZF1DXcBWIGoYBM5M",
        "https://open.spotify.com/embed/album/0ETFjACtuP2ADo6LFhL6HN",
    ]

    /// A Spotify profile's public playlists: the profile page is drawn by
    /// JavaScript, but the Web API lists them with the anonymous session of
    /// any embed page (no account).
    private static func readSpotifyProfile(_ user: String) async throws -> PlaylistPage {
        var token = ""
        for page in spotifyTokenPages where token.isEmpty {
            guard let r = try? await get(page, agent: desktopUA), r.0 == 200 else { continue }
            let o = (try? JSONSerialization.jsonObject(with: Data(Core.spotifyEmbed(r.1).utf8))) as? [String: Any] ?? [:]
            token = o["token"] as? String ?? ""
        }
        guard !token.isEmpty else { throw SourceError.message(String(localized: "Não consegui abrir o link. Verifique a conexão.")) }
        var lists: [ListRef] = []
        var owner = ""
        let encoded = user.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? user
        var next = "https://api.spotify.com/v1/users/\(encoded)/playlists?limit=50"
        while !next.isEmpty && lists.count < 1000 {
            let data = try await spotifyGet(next, token: token)
            let json = Core.spotifyUserPlaylists(String(decoding: data, as: UTF8.self), user: user)
            let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] ?? [:]
            for p in o["playlists"] as? [[String: Any]] ?? [] {
                guard let l = p["label"] as? String, let u = p["url"] as? String else { continue }
                lists.append(ListRef(label: l, url: u, image: p["image"] as? String ?? "", tracks: (p["tracks"] as? NSNumber)?.intValue ?? -1))
            }
            if owner.isEmpty { owner = o["owner"] as? String ?? "" }
            next = o["next"] as? String ?? ""
        }
        var seen = Set<String>()
        lists = lists.filter { seen.insert($0.url).inserted }
        if lists.isEmpty { throw SourceError.message(String(localized: "Esse perfil não tem playlists públicas.")) }
        let shown = owner.isEmpty ? user : owner
        return PlaylistPage(title: shown, songs: [], playlists: lists, source: sourceOf("Spotify", shown))
    }

    /// A playlist shared on Ultimate Guitar: its sheets, each opened like a link to it.
    private static func readUgPlaylist(_ url: String) async throws -> PlaylistPage {
        guard let r = try? await get(url, agent: desktopUA) else {
            throw SourceError.message(String(localized: "Não consegui abrir o link. Verifique a conexão."))
        }
        let failed = String(localized: "Não consegui ler essa playlist do Ultimate Guitar. O link de compartilhamento está ativado?")
        guard r.0 == 200 else { throw SourceError.message(failed) }
        let html = r.1
        let json = await Task.detached { Core.ugPlaylist(html) }.value
        let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] ?? [:]
        var seen = Set<String>()
        let songs = (o["songs"] as? [[String: Any]] ?? []).compactMap { s -> SongRef? in
            guard let u = s["url"] as? String, let t = s["title"] as? String else { return nil }
            return SongRef.fromLink(u, title: t, artist: s["artist"] as? String ?? "")
        }.filter { seen.insert($0.id).inserted }
        if songs.isEmpty { throw SourceError.message(failed) }
        return PlaylistPage(title: o["title"] as? String ?? "", songs: songs, playlists: [], source: ugLabel)
    }

    /// A playlist (its songs) or a profile (its playlists): Cifra Club, Spotify
    /// or a playlist shared on Ultimate Guitar. `onProgress(done, total, reading)` for Spotify.
    static func readPlaylistPage(_ url: String, onProgress: @escaping (Int, Int, Bool) -> Void = { _, _, _ in }) async throws -> PlaylistPage {
        let spotify = Core.spotifyTarget(url)
        if spotify.hasPrefix("user/") { return try await readSpotifyProfile(String(spotify.dropFirst(5))) }
        if !spotify.isEmpty { return try await readSpotify(url, onProgress: onProgress) }
        if isUgPlaylist(url) { return try await readUgPlaylist(url) }
        if ccBlocked && isCc(url) { throw SourceError.message(siteBusy) }
        func parse(_ html: String) -> PlaylistPage {
            let o = (try? JSONSerialization.jsonObject(with: Data(Core.playlistLinks(html, url: url).utf8))) as? [String: Any] ?? [:]
            let songs = (o["songs"] as? [[String: String]] ?? []).compactMap { s -> SongRef? in
                guard let id = s["id"] else { return nil }
                let artist = s["artist"] ?? ""
                return SongRef(id: id, title: s["label"] ?? id, artist: artist.isEmpty ? prettySlug(String(id.split(separator: "/").first ?? "")) : artist)
            }
            let lists = (o["playlists"] as? [[String: String]] ?? []).compactMap { p -> ListRef? in
                guard let l = p["label"], let u = p["url"] else { return nil }
                return ListRef(label: l, url: u, image: p["image"] ?? "")
            }
            return PlaylistPage(title: o["title"] as? String ?? "", songs: songs, playlists: lists,
                                source: sourceOf(ccLabel, o["owner"] as? String ?? ""))
        }
        if let r = try? await get(url), r.0 == 200 {
            let p = parse(r.1)
            if !p.songs.isEmpty || !p.playlists.isEmpty { return p }
        }
        guard let html = await WebFetcher.fetch(url, wait: .links) else {
            throw SourceError.message(String(localized: "Não consegui abrir o link. Verifique a conexão."))
        }
        let p = parse(html)
        if p.songs.isEmpty && p.playlists.isEmpty {
            throw SourceError.message(String(localized: "Não achei músicas nem playlists nessa página. A playlist é pública?"))
        }
        return p
    }

    // Ultimate Guitar. Its search page carries the results in its data only
    // when asked by a desktop browser; a phone gets a page drawn later.
    private static let ugSearchURL = "https://www.ultimate-guitar.com/search.php?search_type=title&value="
    private static let desktopUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    /// One sheet on Ultimate Guitar. `kind` is "chords", "tab" or "bass".
    struct UgTab {
        var title: String
        var artist: String
        var kind: String
        var url: String
        var votes: Int
    }

    static func isUg(_ url: String) -> Bool { url.contains("ultimate-guitar.com/tab/") }

    /// "chords", "tab" or "bass" out of an address such as ".../wonderwall-chords-27596".
    static func ugKind(_ url: String) -> String {
        var u = url
        while u.hasSuffix("/") { u.removeLast() }
        let parts = u.split(separator: "-")
        guard parts.count >= 3, Int(parts[parts.count - 1]) != nil else { return "" }
        switch parts[parts.count - 2] {
        case "chords": return "chords"
        case "tabs": return "tab"
        case "bass": return "bass"
        default: return ""
        }
    }

    /// The site's codes for a kind of sheet, to search only for it.
    private static let ugTypes = ["tab": 200, "chords": 300, "bass": 400]

    /// `kind` ("chords", "tab", "bass") searches only that kind: a song's bass tabs are seldom on the first page of all.
    static func ugSearch(_ query: String, kind: String? = nil) async throws -> [UgTab] {
        let q = query.trimmingCharacters(in: .whitespaces).addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        let type = kind.flatMap { ugTypes[$0] }.map { "&type=\($0)" } ?? ""
        let (code, body) = try await get(ugSearchURL + q + type, agent: desktopUA)
        // With nothing found the site answers its page, empty, as a 404.
        guard code == 200 || (code == 404 && body.contains("js-store")) else {
            throw SourceError.message(String(localized: "Busca do Ultimate Guitar indisponível (\(code))"))
        }
        let json = await Task.detached { Core.ugSearch(body) }.value
        let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] ?? [:]
        return (o["results"] as? [[String: Any]] ?? []).compactMap { r in
            guard let url = r["url"] as? String, let kind = r["kind"] as? String else { return nil }
            return UgTab(title: r["title"] as? String ?? "", artist: r["artist"] as? String ?? "", kind: kind, url: url, votes: r["votes"] as? Int ?? 0)
        }
    }

    /// Ultimate Guitar's songs for a search, one entry per song: its best voted
    /// chord sheet (a tab or bass tab when the song has no chords).
    static func ugSongs(_ query: String, limit: Int = 10) async throws -> [SongRef] {
        let order = ["chords", "tab", "bass"]
        var best: [String: UgTab] = [:]
        var keys: [String] = []
        for t in try await ugSearch(query) {
            let k = t.artist.lowercased() + "\u{1}" + t.title.lowercased()
            guard let cur = best[k] else { best[k] = t; keys.append(k); continue }
            let (a, b) = (order.firstIndex(of: t.kind) ?? 9, order.firstIndex(of: cur.kind) ?? 9)
            if a < b || (a == b && t.votes > cur.votes) { best[k] = t }
        }
        return keys.prefix(limit).compactMap { best[$0] }.map { SongRef.fromLink($0.url, title: $0.title, artist: $0.artist) }
    }

    // The same song on the other site is kept among a sheet's versions under these labels.
    static let ugLabel = "Ultimate Guitar"
    static let ccLabel = "Cifra Club"

    static func isOtherSite(_ v: Version) -> Bool { v.label == ugLabel || v.label == ccLabel }

    /// A sheet downloaded again keeps what was found for it before and its page
    /// does not name: the song on the other site and, on Ultimate Guitar, its versions.
    static func keepFound(_ fresh: Sheet, old: Sheet?) -> Sheet {
        guard let old else { return fresh }
        let kept = old.versions.filter { v in
            (isOtherSite(v) || (isUg(fresh.url) && isUg(v.url))) && !fresh.versions.contains { $0.url == v.url || $0.label == v.label }
        }
        var s = fresh
        s.versions += kept
        return s
    }

    /// A name compared loosely: no accents, case, punctuation or spaces ("Legião Urbana" = "legiaourbana").
    nonisolated static func loose(_ s: String) -> String {
        String(s.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).lowercased().unicodeScalars
            .filter { CharacterSet.alphanumerics.contains($0) }.map(Character.init))
    }

    /// Songs looked for on the other site and not found there, on this run.
    private static var notOnOther = Set<String>()

    /// The same song on the other site: Ultimate Guitar's best voted chord sheet
    /// (a tab when it has no chords) when `ug`, Cifra Club's song page otherwise.
    /// Matched by artist and title. Nil when the site does not have it.
    private static func withoutGuests(_ title: String) -> String {
        let t = title.replacingOccurrences(of: #"\s*[(\[][^)\]]*[)\]]"#, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
        return t.isEmpty ? title : t
    }
    /// The same artist, written either way ("Zezé Di Camargo E Luciano", "Zeze Di Camargo & Luciano").
    private static func sameArtist(_ a: String, _ b: String) -> Bool {
        func key(_ s: String) -> String {
            loose(s.replacingOccurrences(of: #"(?i)\s+(e|&|and|y)\s+"#, with: " ", options: .regularExpression))
        }
        let (x, y) = (key(a), key(b))
        return x == y || (min(x.count, y.count) >= 5 && (x.contains(y) || y.contains(x)))
    }

    static func counterpart(artist: String, title: String, ug: Bool) async throws -> String? {
        var name = title
        for suffix in [" (Tab)", " (Baixo)"] where name.hasSuffix(suffix) { name.removeLast(suffix.count) }
        let key = "\(ug)|\(loose(artist))|\(loose(name))"
        if notOnOther.contains(key) { return nil }
        var url: String?
        if ug {
            let order = ["chords", "tab"]
            // Ultimate Guitar names a song without its guests ("(part. ...)") and a
            // pair of artists with "&" where Cifra Club writes "E".
            let bare = withoutGuests(name)
            url = try await ugSearch("\(artist) \(bare)")
                .filter { order.contains($0.kind) && loose(withoutGuests($0.title)) == loose(bare) && sameArtist($0.artist, artist) }
                .min { a, b in
                    let (x, y) = (order.firstIndex(of: a.kind)!, order.firstIndex(of: b.kind)!)
                    return x != y ? x < y : a.votes > b.votes
                }?.url
        } else {
            url = try await search("\(artist) \(name)", limit: 30).songs
                .first { loose($0.title) == loose(name) && loose($0.artist) == loose(artist) }?.url
        }
        if url == nil { notOnOther.insert(key) }
        return url
    }

    /// One list of songs for a search: Cifra Club's, then those only Ultimate
    /// Guitar has. A song on both sites shows once; it opens on the site chosen in the sheet.
    static func mergeSongs(_ cc: [SongRef], _ ug: [SongRef], extra: Int = 5) -> [SongRef] {
        let known = Set(cc.map { loose($0.artist) + "\u{1}" + loose($0.title) })
        return cc + ug.filter { !known.contains(loose($0.artist) + "\u{1}" + loose($0.title)) }.prefix(extra)
    }

    /// Songs whose versions were looked up on this run, found or not.
    private static var ugLooked = Set<String>()

    static func ugVersionsLooked(_ url: String) -> Bool { ugLooked.contains(url) }

    /// The song's other sheets on Ultimate Guitar, few as on Cifra Club: the
    /// best voted tab ("Tab") and bass tab ("Baixo", read in bass mode), and the
    /// chords ("Cifra") when the sheet open is not a chord sheet.
    static func ugVersions(_ sheet: Sheet) async -> [Version] {
        // A version's title reads "Song (Tab)": the search knows the song's own name.
        var title = sheet.title
        for suffix in [" (Tab)", " (Baixo)"] where title.hasSuffix(suffix) { title.removeLast(suffix.count) }
        let found = try? await ugSearch("\(sheet.artist) \(title)")
        // A search that failed is asked again the next time the song opens.
        guard let found else { return [] }
        ugLooked.insert(sheet.url)
        func same(_ a: String, _ b: String) -> Bool {
            a.trimmingCharacters(in: .whitespaces).caseInsensitiveCompare(b.trimmingCharacters(in: .whitespaces)) == .orderedSame
        }
        let own = ugKind(sheet.url)
        let names = ["chords": "Cifra", "tab": "Tab", "bass": "Baixo"]
        var out: [Version] = []
        for kind in ["chords", "tab", "bass"] where kind != own && !sheet.versions.contains(where: { isUg($0.url) && ugKind($0.url) == kind }) {
            func best(_ tabs: [UgTab]) -> UgTab? {
                tabs.filter { $0.kind == kind && same($0.title, title) && same($0.artist, sheet.artist) }.max { $0.votes < $1.votes }
            }
            // Not on the first page of all kinds: search that kind alone.
            var tab = best(found)
            if tab == nil, let more = try? await ugSearch("\(sheet.artist) \(title)", kind: kind) { tab = best(more) }
            if let tab { out.append(Version(label: names[kind]!, url: tab.url)) }
        }
        return out
    }

    // MARK: - Letras (same company and artist addresses as Cifra Club)

    private static let letrasSearchURL = "https://solr.sscdn.co/letras/m1/?q="

    private static func field(_ d: [String: Any], _ k: String) -> String {
        if let v = d[k] as? String { return v }
        if let v = d[k] as? Int { return String(v) }
        return ""
    }

    /// Docs of Letras' search, or none.
    private static func letrasDocs(_ query: String) async -> [[String: Any]] {
        let q = query.trimmingCharacters(in: .whitespaces).addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? ""
        guard let r = try? await get(letrasSearchURL + q), r.0 == 200,
              let a = r.1.firstIndex(of: "{"), let b = r.1.lastIndex(of: "}"), a < b,
              let o = (try? JSONSerialization.jsonObject(with: Data(String(r.1[a...b]).utf8))) as? [String: Any] else { return [] }
        return (o["response"] as? [String: Any])?["docs"] as? [[String: Any]] ?? []
    }

    /// Up to `max` artists for a search: the search's own, then those Letras
    /// knows by that name, then the artists of the songs and albums it found.
    static func moreArtists(_ query: String, _ r: SearchResults, max: Int = 10) async -> [ArtistRef] {
        var out: [ArtistRef] = []
        func add(_ a: ArtistRef) {
            if out.count < max && !a.slug.isEmpty && !a.name.isEmpty && !out.contains(where: { $0.slug == a.slug }) { out.append(a) }
        }
        r.artists.forEach(add)
        if out.count < max {
            var pics: [String: String] = [:]
            for d in await letrasDocs(query) where field(d, "t") == "1" {
                let slug = field(d, "dns")
                let img = field(d, "imgm")
                if !img.isEmpty && Images.shared.artist(slug) == nil { pics[slug] = img }
                let name = (field(d, "art").isEmpty ? field(d, "txt") : field(d, "art")).trimmingCharacters(in: .whitespaces)
                add(ArtistRef(slug: slug, name: name, img: img))
            }
            Images.shared.remember(pics)
        }
        for s in r.songs { add(ArtistRef(slug: s.artistSlug, name: s.artist, img: Images.shared.artist(s.artistSlug) ?? "")) }
        for a in r.albums { add(ArtistRef(slug: a.artistSlug, name: a.artist, img: Images.shared.artist(a.artistSlug) ?? "")) }
        return out.map { a in
            var a = a
            if a.img.isEmpty { a.img = Images.shared.artist(a.slug) ?? "" }
            return a
        }
    }

    /// An artist's photo when Cifra Club's search has none (Eagles, for one):
    /// Letras has the same artists, by the same address, often with a photo.
    static func letrasArtistPhoto(_ slug: String, name: String) async -> String? {
        let d = await letrasDocs(name).first { field($0, "t") == "1" && field($0, "dns") == slug }
        let img = d.map { field($0, "imgm") } ?? ""
        return img.isEmpty ? nil : img
    }

    // MARK: - Spotify

    static func isSpotify(_ link: String) -> Bool { !Core.spotifyTarget(link).isEmpty }

    private static let spclient = "https://spclient.wg.spotify.com"

    private static let spotifySession: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 20
        c.timeoutIntervalForResource = 40
        return URLSession(configuration: c)
    }()

    /// An answer of Spotify's own service, with the embed page's anonymous session.
    private static func spotifyGet(_ url: String, token: String) async throws -> Data {
        guard let u = URL(string: url) else { throw SourceError.message("spotify") }
        var req = URLRequest(url: u)
        req.setValue(desktopUA, forHTTPHeaderField: "User-Agent")
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, resp) = try await spotifySession.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard code == 200 else { throw SourceError.message("spotify \(code)") }
        return data
    }

    private static func spotifyJSON(_ url: String, token: String) async throws -> [String: Any] {
        let data = try await spotifyGet(url, token: token)
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { throw SourceError.message("spotify") }
        return o
    }

    /// Every track of a Spotify playlist or album, in order, as "spotify:track:<id>"
    /// (no limit: a playlist is read in pages; episodes and local files are left out).
    private static func spotifyUris(_ target: String, token: String) async throws -> [String] {
        let parts = target.split(separator: "/", maxSplits: 1).map(String.init)
        let kind = parts.first ?? ""
        let id = parts.count > 1 ? parts[1] : ""
        var out: [String] = []
        if kind == "album" {
            let a = try await spotifyJSON("\(spclient)/metadata/4/album/\(Core.spotifyGid(id))?market=from_token", token: token)
            for d in a["disc"] as? [[String: Any]] ?? [] {
                for t in d["track"] as? [[String: Any]] ?? [] {
                    if let g = t["gid"] as? String, !g.isEmpty { out.append("gid:" + g) }
                }
            }
            return out
        }
        var from = 0
        while true {
            let p = try await spotifyJSON("\(spclient)/playlist/v2/playlist/\(id)?decorate=length&from=\(from)&length=1000", token: token)
            guard let items = (p["contents"] as? [String: Any])?["items"] as? [[String: Any]] else { break }
            for i in items {
                if let uri = i["uri"] as? String, uri.hasPrefix("spotify:track:") { out.append(uri) }
            }
            from += items.count
            let length = (p["length"] as? Int) ?? from
            if items.isEmpty || from >= length { break }
        }
        return out
    }

    /// A track's name and first artist, from its metadata ("spotify:track:<id>" or "gid:<hex>").
    private static func spotifyTrack(_ uri: String, token: String) async -> (String, String)? {
        let gid = uri.hasPrefix("gid:") ? String(uri.dropFirst(4)) : Core.spotifyGid(String(uri.split(separator: ":").last ?? ""))
        guard !gid.isEmpty, let data = try? await spotifyGet("\(spclient)/metadata/4/track/\(gid)?market=from_token", token: token) else { return nil }
        let json = String(decoding: data, as: UTF8.self)
        let o = (try? JSONSerialization.jsonObject(with: Data(Core.spotifyTrack(json).utf8))) as? [String: Any] ?? [:]
        let title = o["title"] as? String ?? ""
        return title.isEmpty ? nil : (title, o["artist"] as? String ?? "")
    }

    /// Runs `body(0..<count)`, at most `limit` at a time.
    private static func forEachLimited(_ count: Int, limit: Int, _ body: @escaping @MainActor (Int) async -> Void) async {
        await withTaskGroup(of: Void.self) { g in
            var next = 0
            while next < min(limit, count) {
                let i = next
                g.addTask { await body(i) }
                next += 1
            }
            while await g.next() != nil {
                if next < count {
                    let i = next
                    g.addTask { await body(i) }
                    next += 1
                }
            }
        }
    }

    private final class Box<T> {
        var value: T
        init(_ value: T) { self.value = value }
    }

    /// A Spotify playlist or album: its name, cover and tracks come from the
    /// public embed page (no account); the tracks past its first 100 are read
    /// with the page's anonymous session, so there is no limit. Each track is
    /// then looked for on Cifra Club, and on Ultimate Guitar when Cifra Club
    /// does not have it. `onProgress(done, total, reading)` as it goes.
    private static func readSpotify(_ link: String, onProgress: @escaping (Int, Int, Bool) -> Void) async throws -> PlaylistPage {
        let target = Core.spotifyTarget(link)
        guard let r = try? await get("https://open.spotify.com/embed/\(target)", agent: desktopUA), r.0 == 200 else {
            throw SourceError.message(String(localized: "Não consegui abrir o link. Verifique a conexão."))
        }
        let html = r.1
        let json = await Task.detached { Core.spotifyEmbed(html) }.value
        let o = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any] ?? [:]
        // The embed page names the first 100 tracks; the rest are read with its session.
        var named: [String: (String, String)] = [:]
        var embedOrder: [String] = []
        for (i, t) in (o["tracks"] as? [[String: Any]] ?? []).enumerated() {
            var uri = t["uri"] as? String ?? ""
            if uri.isEmpty { uri = "embed:\(i)" }
            named[uri] = (t["title"] as? String ?? "", t["artist"] as? String ?? "")
            embedOrder.append(uri)
        }
        let token = o["token"] as? String ?? ""
        var all = embedOrder
        if !token.isEmpty, let uris = try? await spotifyUris(target, token: token), uris.count > embedOrder.count { all = uris }
        let unnamed = all.filter { named[$0] == nil }
        if !unnamed.isEmpty {
            let got = Box([String: (String, String)]())
            let read = Box(0)
            onProgress(0, unnamed.count, true)
            await forEachLimited(unnamed.count, limit: 8) { i in
                if let t = await Source.spotifyTrack(unnamed[i], token: token) { got.value[unnamed[i]] = t }
                read.value += 1
                onProgress(read.value, unnamed.count, true)
            }
            named.merge(got.value) { _, new in new }
        }
        let tracks = all.compactMap { named[$0] }.filter { !$0.0.isEmpty }
        if tracks.isEmpty { throw SourceError.message(String(localized: "Não achei músicas nem playlists nessa página. A playlist é pública?")) }
        let found = Box([SongRef?](repeating: nil, count: tracks.count))
        let done = Box(0)
        onProgress(0, tracks.count, false)
        await forEachLimited(tracks.count, limit: 4) { i in
            found.value[i] = await Source.matchTrack(title: tracks[i].0, artist: tracks[i].1)
            done.value += 1
            onProgress(done.value, tracks.count, false)
        }
        var seen = Set<String>()
        let songs = found.value.compactMap { $0 }.filter { seen.insert($0.id).inserted }
        let missing = tracks.indices.filter { found.value[$0] == nil }.map { "\(tracks[$0].1) – \(tracks[$0].0)" }
        return PlaylistPage(title: o["title"] as? String ?? "", songs: songs, playlists: [], image: o["image"] as? String ?? "", missing: missing,
                            source: sourceOf("Spotify", o["owner"] as? String ?? ""))
    }

    /// Words a chord site may leave out of a name: "The Beatles" is "Beatles" there sometimes.
    private static func bare(_ s: String) -> String {
        loose(s.replacingOccurrences(of: "^(the|os|as|o|a)\\s+", with: "", options: [.regularExpression, .caseInsensitive]))
    }

    /// A Spotify track on Cifra Club (or Ultimate Guitar): matched by artist and title.
    private static func matchTrack(title: String, artist: String) async -> SongRef? {
        let t = loose(title)
        let a = bare(artist)
        if t.isEmpty { return nil }
        func sameArtist(_ x: String) -> Bool {
            let b = bare(x)
            return b == a || (a.count >= 4 && (b.contains(a) || a.contains(b)))
        }
        let cc = (try? await search("\(artist) \(title)", limit: 30).songs) ?? []
        if let s = cc.first(where: { loose($0.title) == t && sameArtist($0.artist) }) { return s }
        // "Song (Remastered)" on Spotify is "Song" there, or the other way round.
        if let s = cc.first(where: { s in
            let l = loose(s.title)
            return sameArtist(s.artist) && (l.hasPrefix(t) || t.hasPrefix(l)) && l.count >= 3
        }) { return s }
        let order = ["chords", "tab", "bass"]
        let ug = (try? await ugSearch("\(artist) \(title)")) ?? []
        return ug.filter { loose($0.title) == t && sameArtist($0.artist) && order.contains($0.kind) }
            .min { x, y in
                let (i, j) = (order.firstIndex(of: x.kind) ?? 9, order.firstIndex(of: y.kind) ?? 9)
                return i != j ? i < j : x.votes > y.votes
            }
            .map { SongRef.fromLink($0.url, title: $0.title, artist: $0.artist) }
    }

    // MARK: - versions added by link

    /// A version's name out of its sheet's title: "Dosed (Versão 2)" -> "Versão 2".
    static func versionNameOf(_ title: String) -> String {
        guard let r = title.range(of: "\\(([^()]+)\\)\\s*$", options: .regularExpression) else { return "" }
        return title[r].trimmingCharacters(in: CharacterSet(charactersIn: "() ").union(.whitespaces))
    }

    /// A version's name out of its Cifra Club link: "…/dosed/versao-2.html" -> "versão 2".
    static func versionNameOfLink(_ link: String) -> String {
        let path = String(link.split(separator: "?").first ?? "").split(separator: "#").first.map(String.init) ?? ""
        guard path.hasSuffix(".html") else { return "" }
        var slug = String(path.split(separator: "/").last ?? "")
        slug.removeLast(5)
        return slug.replacingOccurrences(of: "versao", with: "versão").replacingOccurrences(of: "-", with: " ").trimmingCharacters(in: .whitespaces)
    }

    /// The song a version link belongs to, when the link is one version of a
    /// song and not the song itself: Cifra Club's "/artist/song/versao-2.html"
    /// belongs to "/artist/song/"; an Ultimate Guitar sheet to the same song on
    /// Cifra Club, found by artist and title. Nil otherwise.
    static func mainSongOf(_ link: String, sheet: Sheet) async -> SongRef? {
        var u = link
        if let r = u.range(of: "://") { u = String(u[r.upperBound...]) }
        u = String(u.split(separator: "#").first ?? "")
        u = String(u.split(separator: "?").first ?? "")
        let host = String(u.split(separator: "/").first ?? "")
        let segs = u.split(separator: "/").dropFirst().map(String.init)
        let name = sheet.title.replacingOccurrences(of: "\\s*\\([^()]*\\)\\s*$", with: "", options: .regularExpression).trimmingCharacters(in: .whitespaces)
        if host.hasSuffix("cifraclub.com.br") {
            if segs.count == 3 && segs[2].hasSuffix(".html") { return SongRef(id: "\(segs[0])/\(segs[1])", title: name, artist: sheet.artist) }
            return nil
        }
        guard isUg(link), !name.isEmpty, !sheet.artist.isEmpty,
              let cc = try? await counterpart(artist: sheet.artist, title: name, ug: false) else { return nil }
        let ref = SongRef.fromLink(cc, title: name, artist: sheet.artist)
        return ref.id.hasPrefix("web/") ? nil : ref
    }

    static func prettySlug(_ slug: String) -> String {
        slug.split(separator: "-").map { $0.prefix(1).uppercased() + $0.dropFirst() }.joined(separator: " ")
    }

    static func isPlaylistLink(_ link: String) -> Bool {
        let l = link.lowercased()
        return isSpotify(link) || isUgPlaylist(link) || l.contains("cifraclub") && (l.contains("playlist") || l.contains("/musico/") || l.contains("/repertorio/") || l.contains("/@"))
    }

    /// Cifra Club keeps the bass version at <song>/tabs-baixo/.
    static func bassURL(_ songURL: String) -> String {
        (songURL.hasSuffix("/") ? String(songURL.dropLast()) : songURL) + "/tabs-baixo/"
    }

    /// The acoustic version, which the song page does not link to.
    static func acousticURL(_ songURL: String) -> String {
        (songURL.hasSuffix("/") ? String(songURL.dropLast()) : songURL) + "/acustica.html"
    }
}

/// Loads a page in an off-screen WKWebView (Safari's engine, like opening it in
/// the browser) and returns the HTML once the chords — or the list — are there.
@MainActor
enum WebFetcher {
    enum Wait { case chords, links }

    private static var rules: WKContentRuleList?

    /// Blocks third-party requests (ads, trackers) except the site's CDN and challenge pages.
    private static func ruleList() async -> WKContentRuleList? {
        if let rules { return rules }
        let json = """
        [{"trigger":{"url-filter":".*","load-type":["third-party"]},"action":{"type":"block"}},
         {"trigger":{"url-filter":"(sscdn|cloudflare|akamai|gstatic|googleapis|cifraclub|ultimate-guitar|ugstatic)"},"action":{"type":"ignore-previous-rules"}}]
        """
        rules = try? await WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "pestana-block", encodedContentRuleList: json)
        return rules
    }

    private static func eval(_ web: WKWebView, _ js: String) async -> Any? {
        await withCheckedContinuation { c in
            web.evaluateJavaScript(js) { r, _ in c.resume(returning: r) }
        }
    }

    static func fetch(_ url: String, wait: Wait, timeout: TimeInterval = 25) async -> String? {
        guard let u = URL(string: url) else { return nil }
        let cc = Source.isCc(url)
        if cc && Source.ccBlocked { return nil }
        Source.noteAsked(url)
        let cfg = WKWebViewConfiguration()
        if let r = await ruleList() { cfg.userContentController.add(r) }
        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 400, height: 800), configuration: cfg)
        defer { web.stopLoading() }
        web.load(URLRequest(url: u))
        let deadline = Date().addingTimeInterval(timeout)
        var lastCount = -1
        var steady = 0
        var bare = 0
        while Date() < deadline {
            try? await Task.sleep(nanoseconds: 700_000_000)
            // The bot wall's refusal ("Access Denied") never turns into the page: stop
            // now, and leave the site alone for a while.
            if let title = await eval(web, "document.title") as? String, title.hasPrefix("Access Denied") {
                if cc { Source.noteCcBlocked() }
                return nil
            }
            switch wait {
            case .chords:
                // "done": the page finished loading without chords (a song taken down by the site).
                if let html = await eval(web, "(function(){var h=document.documentElement.outerHTML;return (document.querySelector('pre')||h.indexOf('wiki_tab')>=0)?h:(document.readyState=='complete'?'done':null)})()") as? String {
                    if html != "done" { if cc { Source.noteCcAnswered() }; return html }
                    // Loaded, and still no chords a few seconds later: there are none.
                    bare += 1
                    if bare >= 5 { return nil }
                }
            case .links:
                // Lists render late, after the page says it is complete: wait
                // until the number of links has stopped changing for a while.
                if let n = await eval(web, "document.readyState == 'complete' ? document.querySelectorAll('a[href]').length : -1") as? Int {
                    steady = n > 0 && n == lastCount ? steady + 1 : 0
                    if steady >= 3 {
                        if cc { Source.noteCcAnswered() }
                        return await eval(web, "document.documentElement.outerHTML") as? String
                    }
                    lastCount = n
                }
            }
        }
        if cc && wait == .chords { Source.noteCcTimeout(true) }
        return nil
    }
}
