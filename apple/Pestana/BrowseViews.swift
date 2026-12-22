import SwiftUI

struct SearchView: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var images: Images
    @Environment(\.reading) private var t
    @State private var query = ""
    @State private var results = SearchResults()
    @State private var loading = false
    @State private var error: String?
    @State private var ugSongs: [SongRef] = []
    @State private var ugLoading = false
    /// The query each site's results answer: not asked again on the way back from one of them.
    @State private var ccAnswered: String?
    @State private var ugAnswered: String?
    /// The site did not answer the search shown.
    @State private var ccSilent = false
    @State private var ugSilent = false

    @ViewBuilder
    private var artistRows: some View {
        if !results.artists.isEmpty {
            Section("Artistas") {
                ForEach(results.artists, id: \.slug) { a in
                    NavigationLink(value: Route.artist(a)) {
                        HStack(spacing: 14) {
                            Thumb(text: a.name, url: a.img.isEmpty ? images.artist(a.slug) : a.img)
                            Row(title: a.name)
                        }
                    }.rowBackground(t)
                }
            }
        }
    }

    var body: some View {
        let recents = model.version >= 0 ? model.store.recents() : []
        List {
            UpdateNotice().rowBackground(t)
            if query.trimmingCharacters(in: .whitespaces).isEmpty {
                if recents.isEmpty {
                    EmptyStateView(title: String(localized: "Comece buscando uma música"),
                                   message: String(localized: "As cifras que você abrir ficam salvas no aparelho e funcionam sem internet."))
                        .rowBackground(t)
                } else {
                    Section("Abertas recentemente") {
                        ForEach(recents) { SongRowLink(song: $0).rowBackground(t) }
                    }
                }
            } else {
                // One list of songs from both sites; each opens on the site chosen in the sheet.
                let songs = Source.mergeSongs(results.songs, ugSongs)
                // The artist searched by name comes before the songs.
                let artistFirst = results.artists.first.map { Source.loose($0.name) == Source.loose(query) } ?? false
                let silent = [ccSilent ? Source.ccLabel : "", ugSilent ? Source.ugLabel : ""].filter { !$0.isEmpty }.joined(separator: ", ")
                if let error, songs.isEmpty { EmptyStateView(title: String(localized: "Ops"), message: error).rowBackground(t) }
                if error == nil && !loading && !ugLoading && !silent.isEmpty {
                    Text("\(silent) não respondeu: podem faltar resultados.").font(.footnote).foregroundColor(t.muted).rowBackground(t)
                }
                if artistFirst { artistRows }
                if !songs.isEmpty {
                    Section("Músicas") {
                        ForEach(songs) { SongRowLink(song: $0).rowBackground(t) }
                    }
                }
                if !artistFirst { artistRows }
                if !results.albums.isEmpty {
                    Section("Álbuns") {
                        ForEach(results.albums, id: \.key) { a in
                            NavigationLink(value: Route.album(a)) {
                                HStack(spacing: 14) {
                                    Thumb(text: a.name, symbol: "opticaldisc", url: a.img.isEmpty ? images.album(a.key) : a.img, round: false)
                                    Row(title: a.name, subtitle: [a.artist, a.year].filter { !$0.isEmpty }.joined(separator: " · "))
                                }
                            }.rowBackground(t)
                        }
                    }
                }
                if !loading && !ugLoading && error == nil && results.isEmpty && songs.isEmpty {
                    EmptyStateView(title: String(localized: "Nada encontrado"), message: String(localized: "Tente outro nome, ou importe a cifra colando o texto.")).rowBackground(t)
                }
            }
        }
        .themedList(t)
        .overlay(alignment: .top) { if loading || ugLoading { ProgressView().padding(.top, 8) } }
        .searchable(text: $query, prompt: "Música, artista ou álbum")
        .navigationTitle("Pestana")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    NavigationLink(value: Route.importSheet("")) { Label("Importar cifra", systemImage: "square.and.arrow.down") }
                    NavigationLink(value: Route.importPlaylist("")) { Label("Importar playlist", systemImage: "music.note.list") }
                    #if os(iOS)
                    NavigationLink(value: Route.settings) { Label("Ajustes", systemImage: "gearshape") }
                    #endif
                } label: { Image(systemName: "ellipsis.circle") }
            }
        }
        .task(id: query) {
            let q = query.trimmingCharacters(in: .whitespaces)
            guard !q.isEmpty else { results = SearchResults(); error = nil; loading = false; ccAnswered = nil; ccSilent = false; return }
            // Back from a result: the list is still here.
            if ccAnswered == q { loading = false; return }
            try? await Task.sleep(nanoseconds: 280_000_000)
            if Task.isCancelled { return }
            loading = true
            error = nil
            ccSilent = false
            // Asked for more than shown, so songs and albums each reach 10 even when the other kind fills the answer.
            do {
                var r = try await Source.search(q, limit: 50)
                r.songs = Array(r.songs.prefix(10))
                r.albums = Array(r.albums.prefix(10))
                if Task.isCancelled { return }
                results = r
                ccAnswered = q
                loading = false
                // The search names few artists: up to 10, with Letras' and those of the songs and albums found.
                let more = await Source.moreArtists(q, r)
                if !Task.isCancelled && more.count > results.artists.count { results.artists = more }
            } catch {
                if Task.isCancelled { return }
                results = SearchResults()
                ccAnswered = nil
                ccSilent = true
                if ugSilent { self.error = String(localized: "Sem conexão com a busca.") }
            }
            loading = false
        }
        // Ultimate Guitar answers on its own, usually a little later; a failure there only leaves its songs out.
        .task(id: query) {
            let q = query.trimmingCharacters(in: .whitespaces)
            if !q.isEmpty && ugAnswered == q { ugLoading = false; return }
            ugSongs = []
            ugAnswered = nil
            ugSilent = false
            guard !q.isEmpty else { ugLoading = false; return }
            try? await Task.sleep(nanoseconds: 280_000_000)
            if Task.isCancelled { return }
            ugLoading = true
            let found = try? await Source.ugSongs(q)
            if Task.isCancelled { return }
            ugSongs = found ?? []
            if found != nil { ugAnswered = q }
            ugSilent = found == nil
            // Neither site answered.
            if ugSilent && ccSilent { error = String(localized: "Sem conexão com a busca.") }
            ugLoading = false
        }
    }
}

/// Big photo + name header.
struct HeaderView: View {
    var title: String
    var subtitle: String
    var url: String?
    var round: Bool
    var symbol: String?
    /// Where tapping the subtitle goes (the artist's page, on an album).
    var subtitleRoute: Route? = nil
    @Environment(\.reading) private var t

    var body: some View {
        HStack(spacing: 16) {
            Thumb(text: title, symbol: symbol, url: url, round: round, size: 96)
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.title2.bold()).foregroundColor(t.text).lineLimit(2)
                if !subtitle.isEmpty {
                    if let r = subtitleRoute {
                        NavigationLink(value: r) { Text(subtitle).foregroundColor(t.muted).lineLimit(1) }.buttonStyle(.plain)
                    } else {
                        Text(subtitle).foregroundColor(t.muted).lineLimit(1)
                    }
                }
            }
            Spacer()
        }
        .padding(.vertical, 8)
    }
}

struct ArtistView: View {
    let artist: ArtistRef
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var images: Images
    @Environment(\.reading) private var t
    @State private var songs: [SongRef] = []
    @State private var albums: [AlbumRef] = []
    /// The artist's page on the site: the most played songs and the whole discography.
    @State private var page: Source.ArtistPage?
    @State private var loading = true
    @State private var fav = false

    var body: some View {
        let img = artist.img.isEmpty ? images.artist(artist.slug) : artist.img
        let top = page?.top ?? []
        // Every album the site lists; what the search found until that arrives.
        let listed = page?.albums ?? []
        let discs = listed.isEmpty ? albums : listed
        // The search's songs that are not among the most played already.
        let others = songs.filter { s in !top.contains(where: { $0.id == s.id }) }
        return List {
            HeaderView(title: artist.name, subtitle: String(localized: "Artista"), url: img, round: true, symbol: nil)
                // No photo yet (Eagles has none on the search): look for one.
                .onAppear { if img == nil || img?.isEmpty == true { images.ensureArtist(artist.slug) } }
                .rowBackground(t)
            if loading { ProgressView().frame(maxWidth: .infinity).rowBackground(t) }
            if top.isEmpty && others.isEmpty && !loading {
                EmptyStateView(title: String(localized: "Sem músicas"), message: String(localized: "Não encontrei cifras desse artista agora.")).rowBackground(t)
            }
            if !top.isEmpty {
                Section("Mais tocadas") { ForEach(top) { SongRowLink(song: $0, queue: top).rowBackground(t) } }
            }
            if !discs.isEmpty {
                // "%lld álbuns" is a plural in Localizable.stringsdict ("1 álbum").
                Section(String(localized: "\(discs.count) álbuns")) {
                    ForEach(discs, id: \.key) { a in
                        NavigationLink(value: Route.album(a)) {
                            HStack(spacing: 14) {
                                Thumb(text: a.name, symbol: "opticaldisc", url: a.img.isEmpty ? images.album(a.key) : a.img, round: false)
                                Row(title: a.name, subtitle: [a.year, a.kind == "single" ? "Single/EP" : ""].filter { !$0.isEmpty }.joined(separator: " · "))
                            }
                        }.rowBackground(t)
                    }
                }
            }
            if !others.isEmpty {
                Section(top.isEmpty ? String(localized: "Músicas") : String(localized: "Outras músicas")) { ForEach(others) { SongRowLink(song: $0, queue: others).rowBackground(t) } }
            }
        }
        .themedList(t)
        .navigationTitle(artist.name)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                FavButton(on: fav) { fav = model.toggleFav(artist: artist) }
            }
        }
        .task {
            if let cached = Source.cachedArtistPage(artist.slug) {
                page = cached
            } else {
                page = await Source.artistPage(artist)
            }
        }
        .task {
            fav = model.store.isFav("artist", artist.slug)
            await Source.artistSongs(artist) { s, a in
                if !s.isEmpty { songs = s }
                albums = a
            }
            loading = false
        }
    }
}

struct AlbumView: View {
    let album: AlbumRef
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var images: Images
    @Environment(\.reading) private var t
    @State private var songs: [SongRef] = []
    @State private var loading = true
    @State private var fav = false
    // Inside one album, ordering by artist, album or release says nothing.
    @StateObject private var order = SongOrder(key: "album", firstLabel: String(localized: "Faixas"), sorts: [.manual, .played, .title])

    var body: some View {
        let shown = order.shown(songs)
        return List {
            HeaderView(title: album.name, subtitle: [album.artist, album.year].filter { !$0.isEmpty }.joined(separator: " · "),
                       url: album.img.isEmpty ? images.album(album.key) : album.img, round: false, symbol: "opticaldisc",
                       // The artist's name opens the artist's page.
                       subtitleRoute: album.artistSlug.isEmpty ? nil : Route.artist(ArtistRef(slug: album.artistSlug, name: album.artist))).rowBackground(t)
            if loading { ProgressView().frame(maxWidth: .infinity).rowBackground(t) }
            if !songs.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        Pill(text: String(localized: "Baixar offline"), selected: false) { model.downloadForOffline(songs) }
                    }
                }.rowBackground(t)
                SongOrderBar(order: order, songs: songs).rowBackground(t)
                if shown.isEmpty {
                    EmptyStateView(title: String(localized: "Nenhuma música com esses filtros"), message: String(localized: "Os filtros olham as cifras salvas no aparelho.")).rowBackground(t)
                }
                // The cover and the artist are at the top: each row has its track number, and only another artist's name.
                let tracks = Dictionary(songs.enumerated().map { ($0.element.id, $0.offset + 1) }, uniquingKeysWith: { a, _ in a })
                ForEach(shown) { s in
                    SongRowLink(song: s, queue: shown, subtitle: Source.loose(s.artist) == Source.loose(album.artist) ? "" : s.artist, track: tracks[s.id])
                        .rowBackground(t)
                }
            } else if !loading {
                EmptyStateView(title: String(localized: "Sem músicas"), message: String(localized: "A busca não trouxe as faixas deste álbum.")).rowBackground(t)
            }
        }
        .themedList(t)
        .navigationTitle(album.name)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                FavButton(on: fav) { fav = model.toggleFav(album: album) }
            }
        }
        .task {
            fav = model.store.isFav("album", album.key)
            await Source.albumSongs(album) { songs = $0 }
            loading = false
        }
    }
}
