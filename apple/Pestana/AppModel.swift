import Foundation
import ImageIO
import SwiftUI
import UniformTypeIdentifiers

/// Picture URLs by artist slug or "artist/album". Only URLs are stored; the
/// pictures stay in memory (URLCache with no disk), as in Spotifast.
@MainActor
final class Images: ObservableObject {
    static let shared = Images()
    @Published private(set) var urls: [String: String] = [:]
    var store: Store?
    private var tried = Set<String>()

    func load(_ store: Store) {
        self.store = store
        urls = store.allImages()
    }

    func artist(_ slug: String) -> String? { urls[slug] }
    func album(_ key: String) -> String? { urls[key] }

    func remember(_ map: [String: String]) {
        let fresh = map.filter { !$0.value.isEmpty && urls[$0.key] != $0.value }
        guard !fresh.isEmpty else { return }
        urls.merge(fresh) { _, new in new }
        store?.saveImages(fresh)
    }

    /// Looks up an artist's photo once (songs imported from a playlist, for example).
    func ensureArtist(_ slug: String) {
        guard !slug.isEmpty, urls[slug] == nil, !tried.contains(slug) else { return }
        tried.insert(slug)
        Task {
            _ = try? await Source.search(Source.prettySlug(slug))
            // Cifra Club's search has no photo for some artists (Eagles): Letras has them, by the same address.
            if urls[slug] == nil, let p = await Source.letrasArtistPhoto(slug, name: Source.prettySlug(slug)) {
                remember([slug: p])
            }
        }
    }
}

/// App-wide settings stored in UserDefaults.
@MainActor
final class Settings: ObservableObject {
    private let d = UserDefaults.standard

    @Published var theme: String { didSet { d.set(theme, forKey: "theme") } }
    @Published var fontSize: Double { didSet { d.set(fontSize, forKey: "fontSize") } }
    @Published var lineSpacing: Double { didSet { d.set(lineSpacing, forKey: "lineSpacing") } }
    @Published var showTabs: Bool { didSet { d.set(showTabs, forKey: "showTabs") } }
    @Published var showDiagrams: Bool { didSet { d.set(showDiagrams, forKey: "showDiagrams") } }
    @Published var accidentals: Int { didSet { d.set(accidentals, forKey: "accidentals") } }
    @Published var a4: Double { didSet { d.set(a4, forKey: "a4") } }
    @Published var keepScreenOn: Bool { didSet { d.set(keepScreenOn, forKey: "keepScreenOn") } }
    @Published var leftHanded: Bool { didSet { d.set(leftHanded, forKey: "leftHanded") } }
    @Published var tuning: String { didSet { d.set(tuning, forKey: "tuning") } }
    @Published var bpm: Int { didSet { d.set(bpm, forKey: "bpm") } }
    @Published var beats: Int { didSet { d.set(beats, forKey: "beats") } }
    @Published var subdivision: Int { didSet { d.set(subdivision, forKey: "subdivision") } }
    @Published var accent: Bool { didSet { d.set(accent, forKey: "accent") } }
    @Published var chordColor: Int { didSet { d.set(chordColor, forKey: "chordColor") } }
    @Published var lyricColor: Int { didSet { d.set(lyricColor, forKey: "lyricColor") } }
    /// Where sheets are read from: "cifraclub" or "ug" (Ultimate Guitar). Chosen inside a sheet, kept for the next ones.
    @Published var source: String { didSet { d.set(source, forKey: "source") } }
    /// "guitar", "bass", "ukulele" or "cavaquinho": diagrams, preferred version and tuner follow it.
    @Published var instrument: String {
        didSet {
            d.set(instrument, forKey: "instrument")
            if oldValue != instrument { tuning = instrumentTuning(instrument) }
        }
    }

    init() {
        d.register(defaults: [
            "theme": "auto", "fontSize": 15.0, "lineSpacing": 1.25, "showTabs": true, "showDiagrams": true,
            "accidentals": 0, "a4": 440.0, "keepScreenOn": true, "leftHanded": false, "tuning": "guitar_std",
            "bpm": 90, "beats": 4, "subdivision": 1, "accent": true, "chordColor": 0, "lyricColor": 0, "instrument": "guitar", "source": "cifraclub",
        ])
        theme = d.string(forKey: "theme") ?? "auto"
        fontSize = d.double(forKey: "fontSize")
        lineSpacing = d.double(forKey: "lineSpacing")
        showTabs = d.bool(forKey: "showTabs")
        showDiagrams = d.bool(forKey: "showDiagrams")
        accidentals = d.integer(forKey: "accidentals")
        a4 = d.double(forKey: "a4")
        keepScreenOn = d.bool(forKey: "keepScreenOn")
        leftHanded = d.bool(forKey: "leftHanded")
        tuning = d.string(forKey: "tuning") ?? "guitar_std"
        bpm = d.integer(forKey: "bpm")
        beats = d.integer(forKey: "beats")
        subdivision = d.integer(forKey: "subdivision")
        accent = d.bool(forKey: "accent")
        chordColor = d.integer(forKey: "chordColor")
        lyricColor = d.integer(forKey: "lyricColor")
        instrument = d.string(forKey: "instrument") ?? "guitar"
        source = d.string(forKey: "source") ?? "cifraclub"
    }
}

/// The instruments, by the setting's value and the name shown.
let instruments = [("guitar", String(localized: "Violão / Guitarra")), ("bass", String(localized: "Baixo")),
                   ("ukulele", String(localized: "Ukulele")), ("cavaquinho", String(localized: "Cavaquinho"))]

/// A Portuguese text kept as data (a tuning's name, a version's label) in the
/// language the app shows when Localizable.strings has it, as it is otherwise.
func loc(_ key: String) -> String { NSLocalizedString(key, comment: "") }

/// The tuner's tuning for each instrument.
func instrumentTuning(_ instrument: String) -> String {
    switch instrument {
    case "bass": return "bass_4"
    case "ukulele": return "ukulele"
    case "cavaquinho": return "cavaco"
    default: return "guitar_std"
    }
}

enum Route: Hashable {
    case artist(ArtistRef)
    case album(AlbumRef)
    case song(SongRef, [SongRef])
    /// A song opened on one of its versions (a version added by link).
    case version(SongRef, String)
    case playlist(Int64, String)
    case importSheet(String)
    case importPlaylist(String)
    case settings
}

@MainActor
final class AppModel: ObservableObject {
    let store = Store()
    let settings = Settings()

    /// Bumped after any change to favorites/playlists so lists reload.
    @Published var version = 0
    @Published var toast: String?
    /// Offline download progress (done, total).
    @Published var download: (Int, Int)?
    /// Bumped each time a download saves a sheet, so lists can show which songs are on the device.
    @Published var savedVersion = 0
    /// A profile's playlists being imported: what is being read now, or nil when idle.
    @Published var importing: String?
    private var importTask: Task<Void, Never>?

    /// A new playlist with `songs`, each once.
    @discardableResult
    func savePlaylist(_ name: String, songs: [SongRef], image: String = "", source: String = "") -> Int64 {
        let id = store.createPlaylist(name, image: image, source: source)
        Source.distinctSongs(songs).forEach { store.addToPlaylist(id, $0) }
        return id
    }

    /// Imports a profile's playlists one after another, away from the sheet that
    /// started it: each shows up in the library as soon as it is read, and their
    /// sheets are downloaded after, in the same order.
    func importPlaylists(_ lists: [Source.ListRef], source: String, offline: Bool) {
        guard importTask == nil else { say(String(localized: "Já estou baixando outras cifras")); return }
        importTask = Task {
            var all: [SongRef] = []
            var done = 0
            for pl in lists {
                // Spaced out: many pages in a row get the connection refused by the site.
                if done > 0 { try? await Task.sleep(nanoseconds: Source.bulkGap) }
                if Source.ccBlocked && Source.isCc(pl.url) { break }
                let head = String(localized: "Importando \(pl.label) (\(done + 1)/\(lists.count))…")
                importing = head
                // A Spotify list's tracks are looked for one by one: say how far it got.
                let sub = try? await Source.readPlaylistPage(pl.url) { n, total, reading in
                    self.importing = head + "\n" + (reading ? String(localized: "Lendo a playlist: \(n) de \(total)…")
                                                             : String(localized: "Procurando as músicas: \(n) de \(total)…"))
                }
                if let sub, !sub.songs.isEmpty {
                    // The profile names the owner; the list's own page may not.
                    savePlaylist(pl.label, songs: sub.songs, image: sub.image, source: source.isEmpty ? sub.source : source)
                    all += sub.songs
                    version += 1
                }
                done += 1
            }
            importing = nil
            importTask = nil
            changed()
            say(done < lists.count ? Source.siteBusy : String(localized: "Playlist importada"))
            if offline && !all.isEmpty {
                var seen = Set<String>()
                downloadForOffline(all.filter { seen.insert($0.id).inserted })
            }
        }
    }

    /// Once the site lets this connection in again, the quiet download carries on.
    private func resumeAfterBlock() {
        Task {
            try? await Task.sleep(nanoseconds: UInt64(Source.ccBlockedFor * 1_000_000_000) + 1_000_000_000)
            syncSaved()
        }
    }

    init() {
        // Pictures in memory only.
        URLCache.shared = URLCache(memoryCapacity: 48 * 1024 * 1024, diskCapacity: 0)
        Images.shared.load(store)
        seedIfEmpty()
        syncSaved()
    }

    func changed() {
        version += 1
        syncSaved()
    }

    private var saving: [SongRef] = []
    private var savingTask: Task<Void, Never>?
    private var saveFailed = Set<String>()

    /// Keeps the device's copy of the sheets in line with the library: drops the
    /// ones nothing refers to any more and quietly downloads the ones missing
    /// for favorites, playlists, favorite albums and versions added by link.
    func syncSaved() {
        store.pruneCache()
        for s in store.keptSongs() where !s.isLocal && !saveFailed.contains(s.id) && !saving.contains(where: { $0.id == s.id }) && !store.hasSheet(s.url) {
            saving.append(s)
        }
        guard !saving.isEmpty, savingTask == nil, download == nil, importTask == nil else { return }
        savingTask = Task {
            var first = true
            while !saving.isEmpty {
                let s = saving.removeFirst()
                if store.hasSheet(s.url) { continue }
                // One page at a time, spaced out: many in a row get the connection refused by the site.
                if !first { try? await Task.sleep(nanoseconds: Source.bulkGap) }
                first = false
                // Refused for now: the rest waits for the next time the library changes or the app starts.
                if Source.ccBlocked && Source.isCc(s.url) { saving.removeAll(); resumeAfterBlock(); break }
                if let sheet = try? await Source.fetchSheet(s.url, songId: s.id, title: s.title, artist: s.artist) {
                    store.saveSheet(sheet)
                    store.updateSongMeta(s.id, title: sheet.title, artist: sheet.artist)
                    savedVersion += 1
                } else if !(Source.ccBlocked && Source.isCc(s.url)) {
                    // Not tried again until the app starts again (page gone, no connection), unless the site refused it.
                    saveFailed.insert(s.id)
                }
            }
            // Whatever stopped being wanted while this ran goes away.
            store.pruneCache()
            savingTask = nil
            version += 1
        }
    }

    func say(_ msg: String) {
        toast = msg
        Task {
            try? await Task.sleep(nanoseconds: 2_200_000_000)
            if toast == msg { toast = nil }
        }
    }

    func toggleFav(song s: SongRef) -> Bool {
        let on = !store.isFav("song", s.id)
        store.setFav("song", s.id, title: s.title, sub: s.artist, on: on)
        changed()
        return on
    }

    func toggleFav(artist a: ArtistRef) -> Bool {
        let on = !store.isFav("artist", a.slug)
        store.setFav("artist", a.slug, title: a.name, on: on)
        changed()
        return on
    }

    func toggleFav(album a: AlbumRef) -> Bool {
        let on = !store.isFav("album", a.key)
        store.setFav("album", a.key, title: a.name, sub: a.artist, extra: a.year, on: on)
        changed()
        // A favorite album keeps all its tracks on the device.
        if on {
            Task {
                var songs = Source.cachedAlbum(a.key) ?? []
                if songs.isEmpty { await Source.albumSongs(a) { songs = $0 } }
                if !songs.isEmpty && store.isFav("album", a.key) {
                    store.setAlbumSongs(a.key, songs)
                    changed()
                }
            }
        }
        return on
    }

    /// Saves every sheet of `songs` that is not on the device yet.
    func downloadForOffline(_ songs: [SongRef]) {
        guard download == nil else { say(String(localized: "Já estou baixando outras cifras")); return }
        let todo = songs.filter { !$0.isLocal && !store.hasSheet($0.url) }
        guard !todo.isEmpty else { say(String(localized: "Tudo já está salvo para usar offline")); return }
        // The visible download takes over from the quiet one: one page at a time.
        saving.removeAll()
        download = (0, todo.count)
        Task {
            var ok = 0
            for (i, s) in todo.enumerated() {
                if i > 0 { try? await Task.sleep(nanoseconds: Source.bulkGap) }
                // The site refuses this connection for now: the rest waits for another time.
                if Source.ccBlocked && Source.isCc(s.url) { break }
                if let sheet = try? await Source.fetchSheet(s.url, songId: s.id, title: s.title, artist: s.artist) {
                    store.saveSheet(sheet)
                    store.updateSongMeta(s.id, title: sheet.title, artist: sheet.artist)
                    savedVersion += 1
                    ok += 1
                }
                download = (i + 1, todo.count)
            }
            download = nil
            changed()
            if Source.ccBlocked { resumeAfterBlock() }
            say(Source.ccBlocked && ok < todo.count ? Source.siteBusy : ok == todo.count ? String(localized: "\(ok) cifras salvas para offline") : String(localized: "\(ok) de \(todo.count) cifras salvas"))
        }
    }

    private func seedIfEmpty() {
        guard !UserDefaults.standard.bool(forKey: "seeded") else { return }
        Samples.all.forEach(store.saveSheet)
        UserDefaults.standard.set(true, forKey: "seeded")
    }
}

/// Covers the user picks for their playlists: kept, made smaller, in the app's
/// own folder. Saved as "cover:<file>" (the folder's path changes between installs).
enum Covers {
    private static var dir: URL? {
        guard let base = try? FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true) else { return nil }
        let d = base.appendingPathComponent("Pestana/covers", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    /// Saves a picture as playlist `id`'s cover; nil when it is not a picture.
    static func save(_ data: Data, id: Int64) -> String? {
        guard let dir, let jpeg = shrink(data) else { return nil }
        // A new name each time, so no cached copy of the old one is shown.
        let name = "\(id)-\(Int(Date().timeIntervalSince1970 * 1000)).jpg"
        guard (try? jpeg.write(to: dir.appendingPathComponent(name))) != nil else { return nil }
        return "cover:" + name
    }

    /// Where a picture is: a picked cover's file, or a web address.
    static func resolve(_ image: String?) -> URL? {
        guard let image, !image.isEmpty else { return nil }
        if image.hasPrefix("cover:") { return dir?.appendingPathComponent(String(image.dropFirst(6))) }
        return URL(string: image)
    }

    /// Deletes a picked cover (a Spotify cover is only an address).
    static func drop(_ image: String?) {
        guard let image, image.hasPrefix("cover:"), let u = resolve(image) else { return }
        try? FileManager.default.removeItem(at: u)
    }

    private static func shrink(_ data: Data) -> Data? {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: 800,
            kCGImageSourceCreateThumbnailWithTransform: true,
        ]
        guard let img = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, img, [kCGImageDestinationLossyCompressionQuality: 0.88] as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return out as Data
    }
}
