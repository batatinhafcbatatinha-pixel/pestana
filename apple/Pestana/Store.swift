import Foundation
import SQLite3

private let SQLITE_TRANSIENT = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

/// One small SQLite file with everything the app keeps (same schema as Android):
/// downloaded sheets, favorites, playlists, per-song settings, history and
/// picture URLs. No account, no server.
final class Store {
    private var db: OpaquePointer?

    init() {
        let fm = FileManager.default
        let dir = (try? fm.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))?
            .appendingPathComponent("Pestana", isDirectory: true) ?? fm.temporaryDirectory
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let path = dir.appendingPathComponent("pestana.db").path
        sqlite3_open_v2(path, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, nil)
        exec("PRAGMA journal_mode=WAL")
        exec("""
        CREATE TABLE IF NOT EXISTS sheets(url TEXT PRIMARY KEY, song_id TEXT NOT NULL, title TEXT, artist TEXT,
          key TEXT, capo INTEGER, tuning TEXT, text TEXT, versions TEXT, fetched INTEGER)
        """)
        exec("CREATE INDEX IF NOT EXISTS sheets_song ON sheets(song_id)")
        exec("CREATE TABLE IF NOT EXISTS favs(kind TEXT NOT NULL, id TEXT NOT NULL, title TEXT, sub TEXT, extra TEXT, ts INTEGER, PRIMARY KEY(kind, id))")
        exec("CREATE TABLE IF NOT EXISTS playlists(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created INTEGER)")
        exec("CREATE TABLE IF NOT EXISTS playlist_items(playlist INTEGER NOT NULL, pos INTEGER, song_id TEXT NOT NULL, title TEXT, artist TEXT, PRIMARY KEY(playlist, song_id))")
        exec("CREATE TABLE IF NOT EXISTS prefs(song_id TEXT PRIMARY KEY, transpose INTEGER, speed INTEGER, simplify INTEGER, capo INTEGER)")
        // The version (Principal, Simplificada…) last opened of each song; fails harmlessly once it exists.
        exec("ALTER TABLE prefs ADD COLUMN section TEXT")
        // The tuning chosen for the song (SongPrefs.tuning); fails harmlessly once it exists.
        exec("ALTER TABLE prefs ADD COLUMN tuning INTEGER")
        // The chord diagrams chosen for the song (SongPrefs.shapes); fails harmlessly once it exists.
        exec("ALTER TABLE prefs ADD COLUMN shapes TEXT")
        // The site the song was last read on, and when, to forget the ones long unused; fail harmlessly once they exist.
        exec("ALTER TABLE prefs ADD COLUMN site TEXT")
        exec("ALTER TABLE prefs ADD COLUMN used INTEGER")
        // The sheet the song was last read on, when not its own: an id in song_refs.
        exec("ALTER TABLE prefs ADD COLUMN opened TEXT")
        // Sheets of songs found on the sites (another site's, a live recording's), as Android keeps them.
        exec("""
        CREATE TABLE IF NOT EXISTS song_refs(id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL,
          artist_slug TEXT, album TEXT, album_slug TEXT, url TEXT, external_id TEXT, edition TEXT, variant_label TEXT,
          work_artist TEXT, work_title TEXT, seen INTEGER, kept INTEGER DEFAULT 0)
        """)
        exec("CREATE INDEX IF NOT EXISTS song_refs_work ON song_refs(work_artist, work_title)")
        exec("CREATE TABLE IF NOT EXISTS recents(song_id TEXT PRIMARY KEY, title TEXT, artist TEXT, ts INTEGER)")
        exec("CREATE TABLE IF NOT EXISTS images(key TEXT PRIMARY KEY, url TEXT NOT NULL)")
        // The album each song came out on, as the site's search tells it (list sorting).
        exec("CREATE TABLE IF NOT EXISTS song_info(song_id TEXT PRIMARY KEY, album TEXT, album_slug TEXT, year INTEGER)")
        // Tracks of each favorite album, so their sheets are kept (and dropped with the album).
        exec("CREATE TABLE IF NOT EXISTS album_songs(album TEXT NOT NULL, song_id TEXT NOT NULL, title TEXT, artist TEXT, PRIMARY KEY(album, song_id))")
        // Versions of a song added by their own link (UserVersion).
        exec("CREATE TABLE IF NOT EXISTS user_versions(song_id TEXT NOT NULL, url TEXT NOT NULL, label TEXT, title TEXT, artist TEXT, ts INTEGER, PRIMARY KEY(song_id, url))")
        // A playlist's picture, and the order and pins of playlists and favorite songs; fail harmlessly once they exist.
        exec("ALTER TABLE playlists ADD COLUMN image TEXT")
        exec("ALTER TABLE playlists ADD COLUMN pos INTEGER")
        exec("ALTER TABLE playlists ADD COLUMN pinned INTEGER")
        exec("ALTER TABLE favs ADD COLUMN pos INTEGER")
        exec("ALTER TABLE favs ADD COLUMN pinned INTEGER")
        // Where an imported playlist came from ("Spotify · Fulano"); fails harmlessly once it exists.
        exec("ALTER TABLE playlists ADD COLUMN source TEXT")
        // Sheets read by an older parser (key, tuning): shown as they are, read again when opened online.
        if (query("PRAGMA user_version") { $0.int(0) }.first ?? 0) < 1 {
            exec("UPDATE sheets SET fetched = 0 WHERE url NOT LIKE 'local:%'")
            exec("PRAGMA user_version = 1")
        }
        // Song names kept with the site's "(Cifra verificada)" badge, which is not part of them.
        if (query("PRAGMA user_version") { $0.int(0) }.first ?? 0) < 2 {
            for table in ["playlist_items", "recents", "favs", "sheets", "album_songs"] {
                exec("UPDATE \(table) SET title = RTRIM(SUBSTR(title, 1, LENGTH(title) - 18)) WHERE title LIKE '% (Cifra verificada)'")
            }
            exec("PRAGMA user_version = 2")
        }
        // When each playlist last changed, to order them by it.
        if (query("PRAGMA user_version") { $0.int(0) }.first ?? 0) < 3 {
            exec("ALTER TABLE playlists ADD COLUMN modified INTEGER")
            exec("UPDATE playlists SET modified = created")
            exec("PRAGMA user_version = 3")
        }
        if (query("PRAGMA user_version") { $0.int(0) }.first ?? 0) < 4 {
            cleanNames()
            exec("PRAGMA user_version = 4")
        }
    }

    /// Names kept as Ultimate Guitar writes them ("Legi&atilde;o") or with the site's badge, and
    /// sheets read with such letters in them: those are read again when opened.
    private func cleanNames() {
        for table in ["playlist_items", "recents", "favs", "sheets", "album_songs"] {
            exec("UPDATE \(table) SET title = RTRIM(SUBSTR(title, 1, LENGTH(title) - 18)) WHERE title LIKE '% (Cifra verificada)'")
        }
        let columns = [("playlist_items", "title"), ("playlist_items", "artist"), ("recents", "title"), ("recents", "artist"),
                       ("favs", "title"), ("favs", "sub"), ("sheets", "title"), ("sheets", "artist"), ("user_versions", "title"), ("user_versions", "artist")]
        for (table, column) in columns {
            for name in query("SELECT DISTINCT \(column) FROM \(table) WHERE \(column) LIKE '%&%;%'", [], { $0.str(0) }) {
                exec("UPDATE \(table) SET \(column) = ? WHERE \(column) = ?", [Store.plain(name), name])
            }
        }
        exec("UPDATE sheets SET fetched = 0 WHERE url NOT LIKE 'local:%' AND text GLOB '*&[a-zA-Z]*;*'")
    }

    /// The letters and marks HTML names, written as themselves (the core does it for what is read now).
    private static func plain(_ s: String) -> String {
        // U+00C0 to U+00FF, in order.
        let latin = """
        Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml \
        ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig \
        agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml \
        eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml
        """.split(separator: " ")
        var out = s
        for (i, name) in latin.enumerated() {
            guard let u = Unicode.Scalar(UInt32(0xC0 + i)) else { continue }
            out = out.replacingOccurrences(of: "&\(name);", with: String(Character(u)))
        }
        let marks = [("lsquo", "‘"), ("rsquo", "’"), ("ldquo", "“"), ("rdquo", "”"), ("acute", "´"), ("iexcl", "¡"), ("iquest", "¿"),
                     ("middot", "·"), ("bull", "•"), ("ndash", "–"), ("mdash", "—"), ("hellip", "…"), ("nbsp", " "),
                     ("quot", "\""), ("apos", "'"), ("lt", "<"), ("gt", ">"), ("amp", "&")]
        for (name, mark) in marks { out = out.replacingOccurrences(of: "&\(name);", with: mark) }
        return out
    }

    deinit { sqlite3_close(db) }

    // MARK: - plumbing

    struct Row {
        let stmt: OpaquePointer?
        func str(_ i: Int32) -> String {
            guard let c = sqlite3_column_text(stmt, i) else { return "" }
            return String(cString: c)
        }
        func int(_ i: Int32) -> Int { Int(sqlite3_column_int64(stmt, i)) }
        func int64(_ i: Int32) -> Int64 { sqlite3_column_int64(stmt, i) }
    }

    private func prepare(_ sql: String, _ args: [Any?]) -> OpaquePointer? {
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else { return nil }
        for (i, a) in args.enumerated() {
            let idx = Int32(i + 1)
            switch a {
            case let s as String: sqlite3_bind_text(stmt, idx, s, -1, SQLITE_TRANSIENT)
            case let n as Int: sqlite3_bind_int64(stmt, idx, Int64(n))
            case let n as Int64: sqlite3_bind_int64(stmt, idx, n)
            case let b as Bool: sqlite3_bind_int64(stmt, idx, b ? 1 : 0)
            default: sqlite3_bind_null(stmt, idx)
            }
        }
        return stmt
    }

    @discardableResult
    func exec(_ sql: String, _ args: [Any?] = []) -> Bool {
        let stmt = prepare(sql, args)
        defer { sqlite3_finalize(stmt) }
        let rc = sqlite3_step(stmt)
        return rc == SQLITE_DONE || rc == SQLITE_ROW
    }

    func query<T>(_ sql: String, _ args: [Any?] = [], _ map: (Row) -> T) -> [T] {
        let stmt = prepare(sql, args)
        defer { sqlite3_finalize(stmt) }
        var out: [T] = []
        while sqlite3_step(stmt) == SQLITE_ROW { out.append(map(Row(stmt: stmt))) }
        return out
    }

    private var now: Int { Int(Date().timeIntervalSince1970 * 1000) }

    // MARK: - sheets

    func sheet(_ url: String) -> Sheet? {
        query("SELECT url, song_id, title, artist, key, capo, tuning, text, versions FROM sheets WHERE url = ?", [url]) { r in
            Sheet(url: r.str(0), songId: r.str(1), title: r.str(2), artist: r.str(3), key: r.str(4), capo: r.int(5),
                  tuning: r.str(6), text: r.str(7), versions: Sheet.versions(from: r.str(8)))
        }.first
    }

    /// Read by an older version of the app: worth downloading again when opened.
    func isStale(_ url: String) -> Bool {
        !query("SELECT 1 FROM sheets WHERE url = ? AND fetched = 0", [url]) { _ in 1 }.isEmpty
    }

    /// Songs with a sheet on the device (their own, or the Ultimate Guitar one kept while it waits).
    func songsWithSheet() -> Set<String> { Set(query("SELECT DISTINCT song_id FROM sheets") { $0.str(0) }) }

    /// The address of every sheet on the device.
    func sheetUrls() -> Set<String> { Set(query("SELECT url FROM sheets") { $0.str(0) }) }

    /// Another site's sheet saved for the song (Ultimate Guitar's while Cifra Club's waits).
    func otherSheetFor(_ songId: String, except url: String) -> Sheet? {
        guard let other = query("SELECT url FROM sheets WHERE song_id = ? AND url != ? LIMIT 1", [songId, url], { $0.str(0) }).first else { return nil }
        return sheet(other)
    }

    /// Every sheet of the song on the device (its bass, its tab, the other site's).
    func linkedSheets(_ songId: String) -> [Sheet] {
        query("SELECT url FROM sheets WHERE song_id = ?", [songId]) { $0.str(0) }.compactMap { sheet($0) }
    }

    func hasSheet(_ url: String) -> Bool {
        !query("SELECT 1 FROM sheets WHERE url = ?", [url]) { _ in 1 }.isEmpty
    }

    func saveSheet(_ s: Sheet) {
        exec("INSERT OR REPLACE INTO sheets VALUES(?,?,?,?,?,?,?,?,?,?)",
             [s.url, s.songId, s.title, s.artist, s.key, s.capo, s.tuning, s.text, s.versionsJSON, now])
    }

    func nextLocalId() -> String {
        let n = query("SELECT COALESCE(MAX(CAST(SUBSTR(song_id, 7) AS INTEGER)), 0) FROM sheets WHERE song_id LIKE 'local/%'") { $0.int(0) }.first ?? 0
        return "local/\(n + 1)"
    }

    func localSongs() -> [SongRef] {
        query("SELECT song_id, title, artist FROM sheets WHERE url LIKE 'local:%' ORDER BY title COLLATE NOCASE") {
            SongRef(id: $0.str(0), title: $0.str(1), artist: $0.str(2))
        }
    }

    func deleteSong(_ id: String) {
        exec("DELETE FROM sheets WHERE song_id = ?", [id])
        exec("DELETE FROM user_versions WHERE song_id = ?", [id])
        exec("DELETE FROM favs WHERE kind = 'song' AND id = ?", [id])
        exec("DELETE FROM playlist_items WHERE song_id = ?", [id])
        exec("DELETE FROM recents WHERE song_id = ?", [id])
        exec("DELETE FROM prefs WHERE song_id = ?", [id])
    }

    func cachedCount() -> Int {
        query("SELECT COUNT(*) FROM sheets WHERE url NOT LIKE 'local:%'") { $0.int(0) }.first ?? 0
    }

    func clearCache() { exec("DELETE FROM sheets WHERE url NOT LIKE 'local:%'") }

    func updateSongMeta(_ id: String, title: String, artist: String) {
        guard !title.isEmpty else { return }
        exec("UPDATE playlist_items SET title = ?, artist = ? WHERE song_id = ?", [title, artist, id])
        exec("UPDATE recents SET title = ?, artist = ? WHERE song_id = ?", [title, artist, id])
        exec("UPDATE favs SET title = ?, sub = ? WHERE kind = 'song' AND id = ?", [title, artist, id])
    }

    // MARK: - favorites

    struct Fav: Hashable { var id, title, sub, extra: String }

    func isFav(_ kind: String, _ id: String) -> Bool {
        !query("SELECT 1 FROM favs WHERE kind = ? AND id = ?", [kind, id]) { _ in 1 }.isEmpty
    }

    func setFav(_ kind: String, _ id: String, title: String, sub: String = "", extra: String = "", on: Bool) {
        if on {
            exec("INSERT OR REPLACE INTO favs(kind, id, title, sub, extra, ts) VALUES(?,?,?,?,?,?)", [kind, id, title, sub, extra, now])
        } else {
            exec("DELETE FROM favs WHERE kind = ? AND id = ?", [kind, id])
            if kind == "album" { exec("DELETE FROM album_songs WHERE album = ?", [id]) }
        }
    }

    /// Songs in the order the user put them (new ones last); the rest by name.
    func favs(_ kind: String) -> [Fav] {
        let order = kind == "song" ? "pos IS NULL, pos, ts, " : ""
        return query("SELECT id, title, sub, extra FROM favs WHERE kind = ? ORDER BY \(order)title COLLATE NOCASE", [kind]) {
            Fav(id: $0.str(0), title: $0.str(1), sub: $0.str(2), extra: $0.str(3))
        }
    }

    /// Favorite songs in the order given.
    func reorderFavSongs(_ ids: [String]) {
        exec("BEGIN")
        for (i, id) in ids.enumerated() { exec("UPDATE favs SET pos = ? WHERE kind = 'song' AND id = ?", [i, id]) }
        exec("COMMIT")
    }

    func pinFavSong(_ id: String, _ on: Bool) { exec("UPDATE favs SET pinned = ? WHERE kind = 'song' AND id = ?", [on ? 1 : 0, id]) }

    /// When each favorite song was added.
    func favSongsAdded() -> [String: Int64] {
        Dictionary(query("SELECT id, COALESCE(ts, 0) FROM favs WHERE kind = 'song'") { ($0.str(0), $0.int64(1)) }, uniquingKeysWith: { a, _ in a })
    }

    func pinnedFavSongs() -> Set<String> {
        Set(query("SELECT id FROM favs WHERE kind = 'song' AND pinned = 1") { $0.str(0) })
    }

    /// The tracks of a favorite album, kept on the device with it.
    func setAlbumSongs(_ album: String, _ songs: [SongRef]) {
        exec("BEGIN")
        exec("DELETE FROM album_songs WHERE album = ?", [album])
        for s in songs { exec("INSERT OR REPLACE INTO album_songs VALUES(?,?,?,?)", [album, s.id, s.title, s.artist]) }
        exec("COMMIT")
    }

    // MARK: - playlists

    /// Pinned ones first, then in the order the user put them, then by name.
    func playlists() -> [Playlist] {
        query("""
        SELECT p.id, p.name, (SELECT COUNT(*) FROM playlist_items i WHERE i.playlist = p.id), COALESCE(p.image, ''),
          (SELECT group_concat(song_id, char(10)) FROM (SELECT song_id FROM playlist_items i WHERE i.playlist = p.id ORDER BY pos LIMIT 24)),
          COALESCE(p.pinned, 0), COALESCE(p.source, ''), COALESCE(p.modified, p.created, 0)
        FROM playlists p
        ORDER BY COALESCE(p.pinned, 0) DESC, p.pos IS NULL, p.pos, p.name COLLATE NOCASE
        """) { (r: Row) -> Playlist in
            var seen = Set<String>()
            let artists = r.str(4).split(separator: "\n").map { SongRef.artistOf(String($0)) }
                .filter { !$0.isEmpty && seen.insert($0).inserted }
            return Playlist(id: r.int64(0), name: r.str(1), count: r.int(2), image: r.str(3), artists: artists, pinned: r.int(5) == 1, source: r.str(6), modified: r.int64(7))
        }
    }

    func playlist(_ id: Int64) -> Playlist? { playlists().first { $0.id == id } }

    @discardableResult
    func createPlaylist(_ name: String, image: String = "", source: String = "") -> Int64 {
        exec("INSERT INTO playlists(name, created, modified, image, source) VALUES(?, ?, ?, ?, ?)", [name, now, now, image.isEmpty ? nil : image, source.isEmpty ? nil : source])
        return sqlite3_last_insert_rowid(db)
    }

    /// Playlists in the order given (pinned ones first, as the list shows them).
    func reorderPlaylists(_ ids: [Int64]) {
        exec("BEGIN")
        for (i, id) in ids.enumerated() { exec("UPDATE playlists SET pos = ? WHERE id = ?", [i, id]) }
        exec("COMMIT")
    }

    func setPlaylistImage(_ id: Int64, _ image: String) {
        exec("UPDATE playlists SET image = ? WHERE id = ?", [image.isEmpty ? nil : image, id])
        touchPlaylist(id)
    }

    /// The playlist changed now (its songs, their order, its name or picture).
    private func touchPlaylist(_ id: Int64) { exec("UPDATE playlists SET modified = ? WHERE id = ?", [now, id]) }

    func pinPlaylist(_ id: Int64, _ on: Bool) { exec("UPDATE playlists SET pinned = ? WHERE id = ?", [on ? 1 : 0, id]) }

    // MARK: - versions added by link

    func addUserVersion(_ v: UserVersion) {
        exec("INSERT OR REPLACE INTO user_versions VALUES(?,?,?,?,?,?)", [v.songId, v.url, v.label, v.title, v.artist, now])
    }

    func userVersions(_ songId: String? = nil) -> [UserVersion] {
        let sql = "SELECT song_id, url, label, title, artist FROM user_versions" + (songId != nil ? " WHERE song_id = ?" : "") + " ORDER BY title COLLATE NOCASE, label"
        return query(sql, songId.map { [$0 as Any?] } ?? []) {
            UserVersion(songId: $0.str(0), url: $0.str(1), label: $0.str(2), title: $0.str(3), artist: $0.str(4))
        }
    }

    func deleteUserVersion(_ songId: String, _ url: String) {
        exec("DELETE FROM user_versions WHERE song_id = ? AND url = ?", [songId, url])
        exec("DELETE FROM sheets WHERE url = ?", [url])
    }

    func renamePlaylist(_ id: Int64, _ name: String) { exec("UPDATE playlists SET name = ? WHERE id = ?", [name, id]); touchPlaylist(id) }

    func deletePlaylist(_ id: Int64) {
        Covers.drop(playlist(id)?.image)
        exec("DELETE FROM playlist_items WHERE playlist = ?", [id])
        exec("DELETE FROM playlists WHERE id = ?", [id])
    }

    func playlistSongs(_ id: Int64) -> [SongRef] {
        query("SELECT song_id, title, artist FROM playlist_items WHERE playlist = ? ORDER BY pos", [id]) {
            SongRef(id: $0.str(0), title: $0.str(1), artist: $0.str(2))
        }
    }

    func addToPlaylist(_ id: Int64, _ s: SongRef) {
        let pos = query("SELECT COALESCE(MAX(pos), -1) + 1 FROM playlist_items WHERE playlist = ?", [id]) { $0.int(0) }.first ?? 0
        exec("INSERT OR IGNORE INTO playlist_items VALUES(?,?,?,?,?)", [id, pos, s.id, s.title, s.artist])
        touchPlaylist(id)
    }

    /// Which of `songIds` each playlist already has (playlists with none are left out).
    func playlistsHaving(_ songIds: [String]) -> [Int64: Set<String>] {
        guard !songIds.isEmpty else { return [:] }
        let marks = songIds.map { _ in "?" }.joined(separator: ",")
        var out: [Int64: Set<String>] = [:]
        let rows = query("SELECT playlist, song_id FROM playlist_items WHERE song_id IN (\(marks))", songIds.map { $0 as Any? }) {
            ($0.int64(0), $0.str(1))
        }
        for (p, s) in rows { out[p, default: []].insert(s) }
        return out
    }

    private let keptIds = """
    SELECT id FROM favs WHERE kind = 'song'
    UNION SELECT song_id FROM playlist_items
    UNION SELECT song_id FROM album_songs WHERE album IN (SELECT id FROM favs WHERE kind = 'album')
    UNION SELECT song_id FROM user_versions
    """

    /// Songs that should always be on the device: favorites, playlists (as the library
    /// lists them, each in its own order), favorite albums, versions added by link.
    func keptSongs() -> [SongRef] {
        var seen = Set<String>()
        return query("""
        SELECT id, title, sub, 0, 0, 0, '', 0, 0 FROM favs WHERE kind = 'song'
        UNION ALL SELECT i.song_id, i.title, i.artist, 1, -COALESCE(p.pinned, 0), COALESCE(p.pos, 1e9), p.name, p.id, i.pos
          FROM playlist_items i JOIN playlists p ON p.id = i.playlist
        UNION ALL SELECT song_id, title, artist, 2, 0, 0, '', 0, 0 FROM album_songs WHERE album IN (SELECT id FROM favs WHERE kind = 'album')
        UNION ALL SELECT song_id, title, artist, 3, 0, 0, '', 0, 0 FROM user_versions
        ORDER BY 4, 5, 6, 7 COLLATE NOCASE, 8, 9
        """) { SongRef(id: $0.str(0), title: $0.str(1), artist: $0.str(2)) }.filter { seen.insert($0.id).inserted }
    }

    /// Downloaded sheets stay only for the library's songs and the last few opened;
    /// everything else is dropped. Sheets typed or pasted by the user are never touched.
    func pruneCache() {
        exec("""
        DELETE FROM sheets WHERE url NOT LIKE 'local:%' AND song_id NOT IN (\(keptIds)
          UNION SELECT song_id FROM (SELECT song_id FROM recents ORDER BY ts DESC LIMIT 10))
        """)
    }

    /// Forgets the key, capo, tuning and version of songs not opened for three
    /// months. The library's songs stay as they were left, however long ago.
    func forgetUnused() {
        // Kept by a release that did not note when: counted from today.
        exec("UPDATE prefs SET used = ? WHERE used IS NULL", [now])
        exec("DELETE FROM prefs WHERE used < ? AND song_id NOT LIKE 'local/%' AND song_id NOT IN (\(keptIds)) " +
             // What a favorite was left on is as kept as the favorite.
             "AND song_id NOT IN (SELECT opened FROM prefs WHERE opened <> '' AND song_id IN (\(keptIds)))",
             [now - 90 * 24 * 60 * 60 * 1000])
    }

    func removeFromPlaylist(_ id: Int64, _ songId: String) {
        exec("DELETE FROM playlist_items WHERE playlist = ? AND song_id = ?", [id, songId])
        touchPlaylist(id)
    }

    func reorderPlaylist(_ id: Int64, _ songs: [SongRef]) {
        exec("BEGIN")
        for (i, s) in songs.enumerated() {
            exec("UPDATE playlist_items SET pos = ? WHERE playlist = ? AND song_id = ?", [i, id, s.id])
        }
        exec("COMMIT")
        touchPlaylist(id)
    }

    // MARK: - per-song settings

    func prefs(_ id: String) -> SongPrefs {
        query("SELECT transpose, speed, simplify, capo, section, tuning, shapes FROM prefs WHERE song_id = ?", [id]) {
            SongPrefs(transpose: $0.int(0), speed: max(1, $0.int(1)), simplify: $0.int(2) != 0, capo: $0.int(3), section: $0.str(4), tuning: $0.int(5), shapes: $0.str(6))
        }.first ?? SongPrefs()
    }

    func savePrefs(_ id: String, _ p: SongPrefs) {
        exec("INSERT OR IGNORE INTO prefs(song_id) VALUES(?)", [id])
        exec("UPDATE prefs SET transpose = ?, speed = ?, simplify = ?, capo = ?, section = ?, tuning = ?, shapes = ?, used = ? WHERE song_id = ?",
             [p.transpose, p.speed, p.simplify, p.capo, p.section, p.tuning, p.shapes, now, id])
    }

    /// The site ("cifraclub", "ug") the song was last read on, as noted before `opened` was.
    func site(_ id: String) -> String? {
        query("SELECT site FROM prefs WHERE song_id = ? AND site <> ''", [id]) { $0.str(0) }.first
    }

    func hasPrefs(_ id: String) -> Bool { !query("SELECT 1 FROM prefs WHERE song_id = ?", [id]) { _ in 1 }.isEmpty }

    /// The sheet the song was last read on: "" its own, nil when not known.
    func openedId(_ id: String) -> String? {
        query("SELECT opened FROM prefs WHERE song_id = ? AND opened IS NOT NULL", [id]) { $0.str(0) }.first
    }

    func saveOpened(_ id: String, _ sheetId: String) {
        exec("INSERT OR IGNORE INTO prefs(song_id) VALUES(?)", [id])
        exec("UPDATE prefs SET opened = ?, used = ? WHERE song_id = ?", [sheetId == id ? "" : sheetId, now, id])
    }

    // MARK: - sheets found on the sites

    /// `keep`: a sheet that was opened, never dropped to make room for newer ones.
    func saveReferences(_ songs: [SongRef], keep: Bool = false) {
        let list = Transcriptions.distinct(songs).filter { !$0.isLocal && !$0.title.isEmpty && !$0.artist.isEmpty }
        guard !list.isEmpty else { return }
        exec("BEGIN")
        for s in list {
            let work = Transcription.of(s).song
            exec("""
            INSERT INTO song_refs(id, title, artist, artist_slug, album, album_slug, url, external_id, edition, variant_label, work_artist, work_title, seen, kept)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            ON CONFLICT(id) DO UPDATE SET title = excluded.title, artist = excluded.artist, artist_slug = excluded.artist_slug,
              album = excluded.album, album_slug = excluded.album_slug, url = excluded.url, external_id = excluded.external_id,
              edition = excluded.edition, variant_label = excluded.variant_label, work_artist = excluded.work_artist,
              work_title = excluded.work_title, seen = excluded.seen, kept = MAX(COALESCE(kept, 0), excluded.kept)
            """, [s.id, s.title, s.artist, s.artistSlug, s.album, s.albumSlug, s.url, s.externalId, s.edition, s.variantLabel,
                  work.artist, work.title, now, keep ? 1 : 0])
        }
        exec("DELETE FROM song_refs WHERE id IN (SELECT id FROM song_refs WHERE COALESCE(kept, 0) = 0 ORDER BY seen DESC LIMIT -1 OFFSET 2000)")
        exec("COMMIT")
    }

    private func references(_ filter: String, _ args: [Any?]) -> [SongRef] {
        query("SELECT id, title, artist, album, album_slug, external_id, edition, variant_label FROM song_refs WHERE \(filter) ORDER BY seen DESC, rowid LIMIT 250", args) {
            SongRef(id: $0.str(0), title: $0.str(1), artist: $0.str(2), album: $0.str(3), albumSlug: $0.str(4),
                    providerId: $0.str(5), edition: $0.str(6), variantLabel: $0.str(7))
        }
    }

    func reference(_ id: String) -> SongRef? { references("id = ?", [id]).first }
    /// Every sheet known of a song, on any site.
    func references(_ work: SongIdentity) -> [SongRef] {
        references("work_artist = ? AND work_title = ?", [work.artist, work.title])
    }

    // MARK: - history

    func touchRecent(_ s: SongRef) {
        exec("INSERT OR REPLACE INTO recents VALUES(?,?,?,?)", [s.id, s.title, s.artist, now])
        // Long enough a memory to sort a big playlist by when each song was last played.
        exec("DELETE FROM recents WHERE song_id NOT IN (SELECT song_id FROM recents ORDER BY ts DESC LIMIT 1000)")
        pruneCache()
    }

    /// The same song opened from both sites shows once (the latest).
    func recents(limit: Int = 20) -> [SongRef] {
        var seen = Set<String>()
        return query("SELECT song_id, title, artist FROM recents ORDER BY ts DESC LIMIT ?", [limit * 2]) {
            SongRef(id: $0.str(0), title: $0.str(1), artist: $0.str(2))
        }.filter { seen.insert(Source.loose($0.artist) + "|" + Source.loose($0.title)).inserted }.prefix(limit).map { $0 }
    }

    func clearRecents() { exec("DELETE FROM recents") }

    /// When each song was last opened (milliseconds), for the ones still remembered.
    func lastPlayed() -> [String: Int] {
        var m: [String: Int] = [:]
        for (k, v) in query("SELECT song_id, ts FROM recents", [], { ($0.str(0), $0.int(1)) }) { m[k] = v }
        return m
    }

    /// A song's album; all blank when the search was asked and knew none.
    struct SongInfo {
        var album: String
        var albumSlug: String
        var year: Int
    }

    func songInfo() -> [String: SongInfo] {
        var m: [String: SongInfo] = [:]
        let rows = query("SELECT song_id, album, album_slug, year FROM song_info", [], {
            ($0.str(0), SongInfo(album: $0.str(1), albumSlug: $0.str(2), year: $0.int(3)))
        })
        for (k, v) in rows { m[k] = v }
        return m
    }

    func saveSongInfo(_ songId: String, _ i: SongInfo) {
        exec("INSERT OR REPLACE INTO song_info VALUES(?,?,?,?)", [songId, i.album, i.albumSlug, i.year])
    }

    // MARK: - picture URLs

    func allImages() -> [String: String] {
        var m: [String: String] = [:]
        for (k, v) in query("SELECT key, url FROM images", [], { ($0.str(0), $0.str(1)) }) { m[k] = v }
        return m
    }

    func saveImages(_ map: [String: String]) {
        exec("BEGIN")
        for (k, v) in map { exec("INSERT OR REPLACE INTO images VALUES(?, ?)", [k, v]) }
        exec("COMMIT")
    }

    // MARK: - backup (the same file as Android's)

    private func dump(_ sql: String) -> [[String: Any]] {
        let stmt = prepare(sql, [])
        defer { sqlite3_finalize(stmt) }
        var out: [[String: Any]] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            var o: [String: Any] = [:]
            for i in 0..<sqlite3_column_count(stmt) {
                let name = String(cString: sqlite3_column_name(stmt, i))
                switch sqlite3_column_type(stmt, i) {
                case SQLITE_INTEGER: o[name] = sqlite3_column_int64(stmt, i)
                case SQLITE_NULL: break
                default: o[name] = sqlite3_column_text(stmt, i).map { String(cString: $0) } ?? ""
                }
            }
            out.append(o)
        }
        return out
    }

    func exportJSON() -> Data {
        let o: [String: Any] = [
            "app": "pestana", "version": 1,
            "favs": dump("SELECT * FROM favs"),
            "playlists": dump("SELECT * FROM playlists"),
            "playlist_items": dump("SELECT * FROM playlist_items"),
            "prefs": dump("SELECT * FROM prefs"),
            "album_songs": dump("SELECT * FROM album_songs"),
            "user_versions": dump("SELECT * FROM user_versions"),
            "song_refs": dump("SELECT * FROM song_refs WHERE kept = 1"),
            "local": dump("SELECT * FROM sheets WHERE url LIKE 'local:%'"),
        ]
        return (try? JSONSerialization.data(withJSONObject: o)) ?? Data()
    }

    struct NotBackup: Error {}

    /// The columns a table has, so a backup from another version loads what fits.
    private func columns(_ table: String) -> Set<String> {
        Set(query("PRAGMA table_info(\(table))") { $0.str(1) })
    }

    /// Merges a backup into the current data. Returns how many rows were read.
    func importJSON(_ data: Data) throws -> Int {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any], o["app"] as? String == "pestana" else { throw NotBackup() }
        var n = 0
        func value(_ v: Any) -> Any? {
            switch v {
            case let s as String: return s
            case let b as Bool: return b ? 1 : 0
            case let x as NSNumber: return x.int64Value
            default: return nil
            }
        }
        func load(_ table: String, _ key: String, change: (inout [String: Any]) -> Void = { _ in }) {
            let cols = columns(table)
            for var r in o[key] as? [[String: Any]] ?? [] {
                change(&r)
                let keys = r.keys.filter { cols.contains($0) }.sorted()
                guard !keys.isEmpty else { continue }
                let sql = "INSERT OR REPLACE INTO \(table)(\(keys.joined(separator: ","))) VALUES(\(keys.map { _ in "?" }.joined(separator: ",")))"
                exec(sql, keys.map { value(r[$0]!) })
                n += 1
            }
        }
        exec("BEGIN")
        // Playlist ids may clash with existing ones: remap them.
        var idMap: [Int64: Int64] = [:]
        for r in o["playlists"] as? [[String: Any]] ?? [] {
            guard let name = r["name"] as? String else { continue }
            exec("INSERT INTO playlists(name, created, image, pos, pinned, source) VALUES(?,?,?,?,?,?)",
                 [name, (r["created"] as? NSNumber)?.int64Value ?? Int64(now), r["image"] as? String,
                  (r["pos"] as? NSNumber)?.intValue, (r["pinned"] as? NSNumber)?.intValue, r["source"] as? String])
            if let old = (r["id"] as? NSNumber)?.int64Value { idMap[old] = sqlite3_last_insert_rowid(db) }
            n += 1
        }
        load("favs", "favs")
        load("prefs", "prefs")
        load("album_songs", "album_songs")
        load("user_versions", "user_versions")
        load("song_refs", "song_refs")
        load("sheets", "local")
        load("playlist_items", "playlist_items") { r in
            if let old = (r["playlist"] as? NSNumber)?.int64Value, let new = idMap[old] { r["playlist"] = new }
        }
        exec("COMMIT")
        return n
    }
}
