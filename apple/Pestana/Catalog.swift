import Foundation

/// Keeps successful answers for a quarter of an hour: switching site and coming
/// back, or the reader asking what the search just asked, costs no request.
@MainActor
final class AnswerCache<T> {
    private var kept: [String: (at: Date, value: T)] = [:]

    func get(_ key: String, _ fetch: () async throws -> T) async throws -> T {
        if let k = kept[key], Date().timeIntervalSince(k.at) < 15 * 60 { return k.value }
        let value = try await fetch()
        if kept.count >= 64, let oldest = kept.min(by: { $0.value.at < $1.value.at })?.key { kept[oldest] = nil }
        kept[key] = (Date(), value)
        return value
    }
}

/// The search over the three sites (same logic as Android's Catalog.kt).
@MainActor
enum Catalog {
    static let maxPages = 3

    struct Page {
        var results: SearchResults
        var hasMore: Bool
    }

    /// One page of a search on each site, all asked at once. A site that did not answer is left out.
    static func page(_ query: String, _ page: Int = 1, on sources: [SheetSource]) async -> [SheetSource: Page] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty, (1...maxPages).contains(page) else { return [:] }
        return await withTaskGroup(of: (SheetSource, Page?).self) { g in
            for s in sources { g.addTask { (s, await Catalog.ask(s, q, page)) } }
            var out: [SheetSource: Page] = [:]
            for await (s, p) in g { if let p { out[s] = p } }
            return out
        }
    }

    private static func ask(_ source: SheetSource, _ query: String, _ page: Int) async -> Page? {
        do {
            switch source {
            case .cifraClub:
                let size = 50 * page
                let r = try await Source.search(query, limit: size)
                return Page(results: r, hasMore: r.total.map { $0 > size } ?? (r.songs.count + r.artists.count + r.albums.count >= size))
            case .ultimateGuitar:
                let songs = try await Source.ugSongs(query, page: page)
                return Page(results: SearchResults(songs: songs), hasMore: !songs.isEmpty)
            case .songsterr:
                let size = 20 * page
                let songs = try await Songsterr.search(query, limit: size)
                return Page(results: SearchResults(songs: songs), hasMore: songs.count >= size)
            case .local, .web: return nil
            }
        } catch {
            return nil
        }
    }

    /// The same song as `song` among what the sites answered, in the sites' order.
    static func matches(of song: Transcription, in pages: [SheetSource: Page]) -> [SongRef] {
        SheetSource.providers.flatMap { pages[$0]?.results.songs ?? [] }.filter { song.sameSong(Transcription.of($0)) }
    }
}
