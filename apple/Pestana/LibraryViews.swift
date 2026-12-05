import PhotosUI
import SwiftUI

struct LibraryView: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var images: Images
    @Environment(\.reading) private var t
    @State private var tab = 0
    @State private var newList = false
    @State private var newName = ""
    /// The playlist whose deletion is being confirmed (held, then "Apagar playlist").
    @State private var deletingList: Playlist?
    /// Putting playlists or favorite songs in order, and pinning them.
    @State private var editing = false
    @StateObject private var favOrder = SongOrder(key: "favs", firstLabel: String(localized: "Ordem personalizada"), sorts: SongSort.allCases)
    @StateObject private var listOrder = PlaylistOrder()

    private let tabs = [String(localized: "Playlists"), String(localized: "Músicas"), String(localized: "Artistas"),
                        String(localized: "Álbuns"), String(localized: "Minhas cifras")]

    var body: some View {
        let _ = model.version
        let _ = model.savedVersion
        List {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(tabs.indices, id: \.self) { i in Pill(text: tabs[i], selected: tab == i) { tab = i } }
                }
            }.rowBackground(t)
            DownloadBanner().rowBackground(t)
            switch tab {
            case 0:
                let lists = listOrder.arrange(model.store.playlists())
                if lists.isEmpty { EmptyStateView(title: String(localized: "Nenhuma playlist"), message: String(localized: "Crie listas para ensaios, shows ou estudo.")).rowBackground(t) }
                if lists.count > 1 && !editing { PlaylistOrderBar(order: listOrder).rowBackground(t) }
                ForEach(Array(lists.enumerated()), id: \.element.id) { i, p in
                    if editing {
                        // Pinned ones stay on top; each moves among its own group. Moving one keeps
                        // the order seen as the custom one.
                        HStack(spacing: 14) {
                            PlaylistCover(playlist: p)
                            Row(title: p.name)
                            ReorderButtons(
                                pinned: p.pinned,
                                canUp: i > 0 && lists[i - 1].pinned == p.pinned,
                                canDown: i < lists.count - 1 && lists[i + 1].pinned == p.pinned,
                                onPin: {
                                    // The custom order stays as the user left it, to come back to.
                                    if listOrder.sort == .custom { model.store.reorderPlaylists(lists.map(\.id)) }
                                    model.store.pinPlaylist(p.id, !p.pinned); model.changed()
                                },
                                onUp: { movePlaylist(lists, i, -1) },
                                onDown: { movePlaylist(lists, i, 1) }
                            )
                        }
                        .rowBackground(t)
                    } else {
                        NavigationLink(value: Route.playlist(p.id, p.name)) {
                            HStack(spacing: 14) {
                                PlaylistCover(playlist: p)
                                // "%lld músicas" is a plural in Localizable.stringsdict ("1 música").
                                Row(title: p.name, subtitle: String(localized: "\(p.count) músicas"))
                                if p.pinned { PinnedMark() }
                            }
                        }
                        // Holding a playlist offers to delete it.
                        .contextMenu {
                            Button { model.store.pinPlaylist(p.id, !p.pinned); model.changed() } label: {
                                Label(p.pinned ? LocalizedStringKey("Desafixar") : LocalizedStringKey("Fixar"), systemImage: p.pinned ? "pin.slash" : "pin")
                            }
                            Button(role: .destructive) { deletingList = p } label: { Label("Apagar playlist", systemImage: "trash") }
                        }
                        .rowBackground(t)
                    }
                }
            case 1:
                let all = model.store.favs("song").map { SongRef(id: $0.id, title: $0.title, artist: $0.sub) }
                let pinned = model.store.pinnedFavSongs()
                let _ = { favOrder.added = model.store.favSongsAdded() }()
                if editing {
                    // The list as it was shown, pinned songs first, each moving among its own group;
                    // moving a song keeps it as the custom order.
                    let list = favOrder.arranged(all, pinned: pinned)
                    ForEach(Array(list.enumerated()), id: \.element.id) { i, s in
                        let on = pinned.contains(s.id)
                        HStack(spacing: 14) {
                            SongThumb(song: s)
                            Row(title: s.title, subtitle: s.artist)
                            ReorderButtons(
                                pinned: on,
                                canUp: i > 0 && pinned.contains(list[i - 1].id) == on,
                                canDown: i < list.count - 1 && pinned.contains(list[i + 1].id) == on,
                                onPin: {
                                    if favOrder.sort == .manual { model.store.reorderFavSongs(list.map(\.id)) }
                                    model.store.pinFavSong(s.id, !on); model.changed()
                                },
                                onUp: { moveFav(list, i, -1) },
                                onDown: { moveFav(list, i, 1) }
                            )
                        }
                        .rowBackground(t)
                    }
                } else {
                    let songs = favOrder.shown(all, pinned: pinned)
                    if all.isEmpty {
                        EmptyStateView(title: String(localized: "Nenhuma música favorita"), message: String(localized: "Toque no coração ao abrir uma cifra.")).rowBackground(t)
                    } else {
                        SongOrderBar(order: favOrder, songs: all).rowBackground(t)
                        if songs.isEmpty {
                            EmptyStateView(title: String(localized: "Nenhuma música com esses filtros"), message: String(localized: "Os filtros olham as cifras salvas no aparelho.")).rowBackground(t)
                        }
                    }
                    let waiting = model.waiting(all)
                    ForEach(songs) { s in
                        HStack {
                            SongRowLink(song: s, queue: songs, subtitle: favOrder.subtitle(s), waiting: waiting.contains(s.id))
                            if pinned.contains(s.id) { PinnedMark() }
                        }
                        .contextMenu {
                            let on = pinned.contains(s.id)
                            Button { model.store.pinFavSong(s.id, !on); model.changed() } label: {
                                Label(on ? LocalizedStringKey("Desafixar") : LocalizedStringKey("Fixar"), systemImage: on ? "pin.slash" : "pin")
                            }
                        }
                        .rowBackground(t)
                    }
                }
            case 2:
                let artists = model.store.favs("artist")
                if artists.isEmpty { EmptyStateView(title: String(localized: "Nenhum artista favorito"), message: String(localized: "Favorite artistas pela busca.")).rowBackground(t) }
                ForEach(artists, id: \.id) { a in
                    NavigationLink(value: Route.artist(ArtistRef(slug: a.id, name: a.title))) {
                        HStack(spacing: 14) { Thumb(text: a.title, url: images.artist(a.id)); Row(title: a.title) }
                    }.rowBackground(t)
                }
            case 3:
                let albums = model.store.favs("album")
                if albums.isEmpty { EmptyStateView(title: String(localized: "Nenhum álbum favorito"), message: String(localized: "Favorite álbuns pela busca ou na página do artista.")).rowBackground(t) }
                ForEach(albums, id: \.id) { a in
                    let parts = a.id.split(separator: "/").map(String.init)
                    NavigationLink(value: Route.album(AlbumRef(slug: parts.count > 1 ? parts[1] : "", name: a.title, artist: a.sub, artistSlug: parts.first ?? "", year: a.extra))) {
                        HStack(spacing: 14) {
                            Thumb(text: a.title, symbol: "opticaldisc", url: images.album(a.id), round: false)
                            Row(title: a.title, subtitle: [a.sub, a.extra].filter { !$0.isEmpty }.joined(separator: " · "))
                        }
                    }.rowBackground(t)
                }
            default:
                let local = model.store.localSongs()
                let versions = model.store.userVersions()
                if local.isEmpty && versions.isEmpty { EmptyStateView(title: String(localized: "Nenhuma cifra própria"), message: String(localized: "Importe colando o texto de uma cifra ou um link.")).rowBackground(t) }
                ForEach(local) { SongRowLink(song: $0, queue: local).rowBackground(t) }
                // Versions added by their own link: they open on the song, on that version.
                ForEach(versions, id: \.url) { v in
                    let song = SongRef(id: v.songId, title: v.title, artist: v.artist)
                    HStack {
                        NavigationLink(value: Route.version(song, v.label)) {
                            HStack(spacing: 14) {
                                SongThumb(song: song)
                                Row(title: "\(v.title) (\(v.label))", subtitle: v.artist)
                            }
                        }
                        Button { model.store.deleteUserVersion(v.songId, v.url); model.changed() } label: {
                            Image(systemName: "trash").foregroundColor(t.muted).frame(width: 36, height: 36)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(Text("Remover"))
                    }
                    .rowBackground(t)
                }
            }
        }
        .themedList(t)
        .navigationTitle("Biblioteca")
        .onChange(of: tab) { _ in editing = false }
        .toolbar {
            if tab <= 1 {
                ToolbarItem(placement: .primaryAction) {
                    Button { editing.toggle() } label: {
                        if editing { Image(systemName: "checkmark") } else { Image(systemName: "pencil") }
                    }
                    .accessibilityLabel(Text(editing ? LocalizedStringKey("Concluído") : LocalizedStringKey("Editar")))
                }
            }
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button { newName = ""; newList = true } label: { Label("Nova playlist", systemImage: "plus") }
                    NavigationLink(value: Route.importPlaylist("")) { Label("Importar playlist da Cifra Club ou do Spotify", systemImage: "music.note.list") }
                    NavigationLink(value: Route.importSheet("")) { Label("Importar cifra", systemImage: "square.and.arrow.down") }
                } label: { Image(systemName: "plus") }
            }
        }
        .alert("Nova playlist", isPresented: $newList) {
            TextField("Nome", text: $newName)
            Button("Criar") {
                let n = newName.trimmingCharacters(in: .whitespaces)
                if !n.isEmpty { model.store.createPlaylist(n); model.changed(); tab = 0 }
            }
            Button("Cancelar", role: .cancel) {}
        }
        .confirmationDialog(
            "Apagar \"\(deletingList?.name ?? "")\"? As cifras continuam salvas.",
            isPresented: Binding(get: { deletingList != nil }, set: { if !$0 { deletingList = nil } }),
            titleVisibility: .visible
        ) {
            Button("Apagar", role: .destructive) {
                if let p = deletingList { model.store.deletePlaylist(p.id); model.changed() }
                deletingList = nil
            }
        }
    }

    private func movePlaylist(_ lists: [Playlist], _ i: Int, _ by: Int) {
        var ids = lists.map(\.id)
        guard ids.indices.contains(i + by) else { return }
        ids.swapAt(i, i + by)
        model.store.reorderPlaylists(ids)
        listOrder.custom()
        model.changed()
    }

    private func moveFav(_ list: [SongRef], _ i: Int, _ by: Int) {
        var ids = list.map(\.id)
        guard ids.indices.contains(i + by) else { return }
        ids.swapAt(i, i + by)
        model.store.reorderFavSongs(ids)
        favOrder.custom()
        model.changed()
    }
}

struct PlaylistView: View {
    let id: Int64
    @State var name: String
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t
    @Environment(\.dismiss) private var dismiss
    @State private var songs: [SongRef] = []
    @State private var renaming = false
    @State private var newName = ""
    @State private var deleting = false
    /// Songs picked to add to another playlist or take out (held, then "Selecionar").
    @State private var selecting = false
    @State private var picked = Set<String>()
    @State private var copyingPicked = false
    @State private var removingPicked = false
    @StateObject private var order: SongOrder
    /// A picture of the user's own for the playlist, instead of its artists' photos.
    @State private var choosingCover = false
    @State private var coverItem: PhotosPickerItem?

    init(id: Int64, name: String) {
        self.id = id
        _name = State(initialValue: name)
        _order = StateObject(wrappedValue: SongOrder(key: "playlist\(id)", firstLabel: String(localized: "Ordem da lista")))
    }

    var body: some View {
        let shown = order.shown(songs)
        // Songs are moved by hand from the order shown (with no filter on), which becomes the custom one.
        let untouched = order.untouched(songs)
        // The songs not on the device yet are faded, with a download mark.
        let _ = model.savedVersion
        let waiting = model.waiting(songs)
        return List {
            DownloadBanner().rowBackground(t)
            if let p = model.store.playlist(id), !p.image.isEmpty || !p.artists.isEmpty {
                PlaylistCover(playlist: p, size: 180)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .listRowSeparator(.hidden)
                    .rowBackground(t)
            }
            // Where an imported playlist came from, kept out of the way.
            if let p = model.store.playlist(id), !p.source.isEmpty {
                Text(p.source)
                    .font(.caption2).foregroundColor(t.muted.opacity(0.7)).lineLimit(1)
                    .frame(maxWidth: .infinity)
                    .listRowSeparator(.hidden)
                    .rowBackground(t)
            }
            if !songs.isEmpty {
                SongOrderBar(order: order, songs: songs).rowBackground(t)
                if shown.isEmpty {
                    EmptyStateView(title: String(localized: "Nenhuma música com esses filtros"), message: String(localized: "Os filtros olham as cifras salvas no aparelho.")).rowBackground(t)
                }
            } else {
                EmptyStateView(title: String(localized: "Playlist vazia"), message: String(localized: "Abra uma cifra e use ⋯ › Adicionar à playlist.")).rowBackground(t)
            }
            ForEach(shown) { s in
                if selecting {
                    Button { if picked.contains(s.id) { picked.remove(s.id) } else { picked.insert(s.id) } } label: {
                        HStack(spacing: 14) {
                            Image(systemName: picked.contains(s.id) ? "checkmark.circle.fill" : "circle")
                                .font(.title3).foregroundColor(picked.contains(s.id) ? t.chord : t.muted)
                            SongThumb(song: s)
                            Row(title: s.title, subtitle: order.subtitle(s))
                            Spacer()
                        }.contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .rowBackground(t)
                } else {
                    SongRowLink(song: s, queue: shown, subtitle: order.subtitle(s), waiting: waiting.contains(s.id))
                        .contextMenu {
                            Button { picked = [s.id]; selecting = true } label: { Label("Selecionar", systemImage: "checkmark.circle") }
                        }
                        .rowBackground(t)
                }
            }
            .onDelete { idx in
                let gone = idx.map { shown[$0].id }
                for g in gone { model.store.removeFromPlaylist(id, g) }
                songs.removeAll { gone.contains($0.id) }
                model.changed()
            }
            .onMove(perform: untouched ? { from, to in
                var list = order.arranged(songs)
                list.move(fromOffsets: from, toOffset: to)
                songs = list
                model.store.reorderPlaylist(id, songs)
                order.custom()
            } : nil)
        }
        .themedList(t)
        // "%lld músicas selecionadas" is a plural in Localizable.stringsdict ("1 música selecionada").
        .navigationTitle(selecting ? String(localized: "\(picked.count) músicas selecionadas") : name)
        .toolbar {
            if selecting {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancelar") { selecting = false; picked = [] }
                }
                ToolbarItem(placement: .primaryAction) {
                    Button { copyingPicked = true } label: { Label("Adicionar a outra playlist", systemImage: "text.badge.plus") }
                        .disabled(picked.isEmpty)
                }
                ToolbarItem(placement: .primaryAction) {
                    Button(role: .destructive) { removingPicked = true } label: { Label("Remover da playlist", systemImage: "trash") }
                        .disabled(picked.isEmpty)
                }
            } else {
                ToolbarItem(placement: .primaryAction) { playlistMenu }
                #if os(iOS)
                ToolbarItem(placement: .primaryAction) { EditButton() }
                #endif
            }
        }
        .sheet(isPresented: $copyingPicked) {
            AddToPlaylistSheet(songs: songs.filter { picked.contains($0.id) }, exclude: id) { selecting = false; picked = [] }
        }
        .confirmationDialog(
            picked.count == 1 ? String(localized: "Remover a música selecionada desta playlist?")
                              : String(localized: "Remover as \(picked.count) músicas selecionadas desta playlist?"),
            isPresented: $removingPicked, titleVisibility: .visible
        ) {
            Button("Remover", role: .destructive) {
                for g in picked { model.store.removeFromPlaylist(id, g) }
                songs.removeAll { picked.contains($0.id) }
                selecting = false; picked = []
                model.changed()
            }
        }
        .alert("Renomear", isPresented: $renaming) {
            TextField("Nome", text: $newName)
            Button("Salvar") {
                let n = newName.trimmingCharacters(in: .whitespaces)
                if !n.isEmpty { model.store.renamePlaylist(id, n); name = n; model.changed() }
            }
            Button("Cancelar", role: .cancel) {}
        }
        .confirmationDialog("Apagar \"\(name)\"? As cifras continuam salvas.", isPresented: $deleting, titleVisibility: .visible) {
            Button("Apagar", role: .destructive) { model.store.deletePlaylist(id); model.changed(); dismiss() }
        }
        .onAppear { songs = model.store.playlistSongs(id) }
        .onChange(of: model.version) { _ in songs = model.store.playlistSongs(id) }
        .photosPicker(isPresented: $choosingCover, selection: $coverItem, matching: .images)
        .onChange(of: coverItem) { item in
            guard let item else { return }
            Task {
                if let data = try? await item.loadTransferable(type: Data.self), let saved = Covers.save(data, id: id) {
                    Covers.drop(model.store.playlist(id)?.image)
                    model.store.setPlaylistImage(id, saved)
                    model.changed()
                } else {
                    model.say(String(localized: "Arquivo inválido"))
                }
                coverItem = nil
            }
        }
    }

    private var playlistMenu: some View {
        Menu {
            Button { picked = []; selecting = true } label: { Label("Selecionar músicas", systemImage: "checkmark.circle") }
            Button { model.downloadForOffline(songs) } label: { Label("Baixar para usar offline", systemImage: "arrow.down.circle") }
            Button { newName = name; renaming = true } label: { Label("Renomear", systemImage: "pencil") }
            Button { choosingCover = true } label: { Label("Escolher capa", systemImage: "photo") }
            if model.store.playlist(id)?.image.isEmpty == false {
                Button {
                    Covers.drop(model.store.playlist(id)?.image)
                    model.store.setPlaylistImage(id, "")
                    model.changed()
                } label: { Label("Remover capa", systemImage: "xmark.circle") }
            }
            Button(role: .destructive) { deleting = true } label: { Label("Apagar playlist", systemImage: "trash") }
        } label: { Image(systemName: "ellipsis.circle") }
    }
}

/// Choose (or create) a playlist and add the songs to it. A song goes into a
/// playlist only once; `exclude` (the playlist they come from) is left out.
struct AddToPlaylistSheet: View {
    let songs: [SongRef]
    var exclude: Int64? = nil
    var onAdded: () -> Void = {}
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""

    init(song: SongRef) { songs = [song] }

    init(songs: [SongRef], exclude: Int64? = nil, onAdded: @escaping () -> Void = {}) {
        self.songs = songs
        self.exclude = exclude
        self.onAdded = onAdded
    }

    var body: some View {
        let _ = model.version
        let having = model.store.playlistsHaving(songs.map(\.id))
        let wanted = Set(songs.map(\.id)).count
        NavigationStack {
            List {
                Section("Nova playlist") {
                    HStack {
                        TextField("Nome (ex.: Ensaio sábado)", text: $name)
                        Button("Criar") {
                            let n = name.trimmingCharacters(in: .whitespaces)
                            guard !n.isEmpty else { return }
                            add(to: model.store.createPlaylist(n), named: n, having: [])
                        }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
                Section("Suas playlists") {
                    ForEach(model.store.playlists().filter { $0.id != exclude }) { p in
                        let has = having[p.id] ?? []
                        let full = has.count >= wanted
                        Button { add(to: p.id, named: p.name, having: has) } label: {
                            HStack {
                                Row(title: p.name, subtitle: full ? (songs.count == 1 ? String(localized: "Já está nesta playlist") : String(localized: "Já estão todas nesta playlist"))
                                                                  : String(localized: "\(p.count) músicas"))
                                if full { Spacer(); Image(systemName: "checkmark").foregroundColor(t.muted) }
                            }
                        }
                        .disabled(full)
                        .opacity(full ? 0.5 : 1)
                    }
                }
            }
            .navigationTitle("Adicionar à playlist")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancelar") { dismiss() } } }
        }
        .frame(minWidth: 320, minHeight: 360)
    }

    private func add(to id: Int64, named listName: String, having has: Set<String>) {
        let missing = songs.filter { !has.contains($0.id) }
        missing.forEach { model.store.addToPlaylist(id, $0) }
        model.changed()
        let already = songs.count - missing.count
        if already > 0 {
            model.say(String(localized: "\(missing.count) adicionadas a \(listName) (\(already) já estavam)"))
        } else if missing.count == 1 {
            model.say(String(localized: "Adicionada a \(listName)"))
        } else {
            model.say(String(localized: "\(missing.count) músicas adicionadas a \(listName)"))
        }
        onAdded()
        dismiss()
    }
}

/// Paste a chord sheet, or a link to one, and keep it locally.
struct ImportView: View {
    var initialText: String
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t
    @State private var link = ""
    @State private var title = ""
    @State private var artist = ""
    @State private var key = ""
    @State private var text = ""
    @State private var busy = false
    @State private var error: String?
    @State private var openedSong: SongRef?
    @State private var showSong = false
    @State private var playlistLink: String?
    @State private var showPlaylist = false

    var body: some View {
        Form {
            Section("De um link (Cifra Club, Ultimate Guitar…)") {
                HStack {
                    TextField("https://…", text: $link)
                    Button("Abrir") { fetchLink() }.disabled(busy)
                }
                if busy { ProgressView() }
                if let error { Text(error).foregroundColor(t.chord).font(.footnote) }
                NavigationLink(value: Route.importPlaylist("")) { Text("Importar playlist da Cifra Club ou do Spotify") }
            }
            Section("Ou cole o texto") {
                TextField("Título", text: $title)
                TextField("Artista", text: $artist)
                TextField("Tom (opcional)", text: $key)
                TextEditor(text: $text)
                    .font(.system(size: 13, design: .monospaced))
                    .frame(minHeight: 260)
                Button("Salvar e abrir") {
                    let id = model.store.nextLocalId()
                    let s = Sheet(url: "local:\(id)", songId: id, title: title.isEmpty ? String(localized: "Sem título") : title, artist: artist,
                                  key: key, capo: 0, tuning: "", text: text, versions: [])
                    model.store.saveSheet(s)
                    model.changed()
                    openedSong = SongRef(id: id, title: s.title, artist: s.artist)
                    showSong = true
                }.disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .background(t.bg)
        .navigationTitle("Importar cifra")
        .navigationDestination(isPresented: $showSong) {
            if let s = openedSong { SongView(song: s, queue: []) }
        }
        .navigationDestination(isPresented: $showPlaylist) {
            ImportPlaylistView(initialLink: playlistLink ?? "")
        }
        .onAppear { if text.isEmpty { text = initialText } }
    }

    private func fetchLink() {
        let l = link.trimmingCharacters(in: .whitespaces)
        guard l.hasPrefix("http") else { error = String(localized: "Cole um link começando com http"); return }
        if Source.isPlaylistLink(l) { playlistLink = l; showPlaylist = true; return }
        busy = true
        error = nil
        Task {
            do {
                let ref = SongRef.fromLink(l, title: "", artist: "")
                let s = try await Source.fetchSheet(l, songId: ref.id, title: "", artist: "")
                // One version of a song ("…/dosed/versao-2.html"): kept with the song, among
                // its versions, and opened there; listed in "Minhas cifras".
                if let main = await Source.mainSongOf(l, sheet: s) {
                    var label = Source.versionNameOf(s.title)
                    if label.isEmpty && !Source.isUg(l) { label = Source.versionNameOfLink(l) }
                    if label.isEmpty {
                        let kind = Source.ugKind(l)
                        label = Source.isUg(l) ? "\(Source.ugLabel) \(kind.isEmpty ? "chords" : kind)" : String(localized: "Minha versão")
                    }
                    label = label.prefix(1).uppercased() + label.dropFirst()
                    var kept = s
                    kept.songId = main.id
                    if !main.title.isEmpty { kept.title = main.title }
                    let artist = main.artist.isEmpty ? s.artist : main.artist
                    model.store.saveSheet(kept)
                    model.store.addUserVersion(UserVersion(songId: main.id, url: s.url, label: label, title: kept.title, artist: artist))
                    var prefs = model.store.prefs(main.id)
                    prefs.section = label
                    model.store.savePrefs(main.id, prefs)
                    model.changed()
                    openedSong = SongRef(id: main.id, title: kept.title, artist: artist)
                    showSong = true
                    busy = false
                    return
                }
                model.store.saveSheet(s)
                openedSong = SongRef.fromLink(l, title: s.title.isEmpty ? String(localized: "Sem título") : s.title, artist: s.artist)
                showSong = true
            } catch {
                self.error = error.localizedDescription
            }
            busy = false
        }
    }
}

/// Imports playlists: the link of one playlist (Cifra Club, Spotify, or shared on
/// Ultimate Guitar), of a Spotify album, or of a Cifra Club or Spotify profile to
/// pick several. Each playlist keeps where it came from.
struct ImportPlaylistView: View {
    var initialLink: String
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t
    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var busy = false
    @State private var status: String?
    @State private var page: Source.PlaylistPage?
    @State private var name = ""
    @State private var offline = true
    @State private var picked = Set<String>()

    var body: some View {
        Form {
            Section {
                Text("Cole o link de uma playlist pública (Cifra Club ou Spotify), de um álbum do Spotify, de uma playlist compartilhada no Ultimate Guitar, ou de um perfil da Cifra Club ou do Spotify para escolher várias. Não precisa entrar na conta. As músicas do Spotify são procuradas na Cifra Club e no Ultimate Guitar, e a playlist fica com a capa dela.")
                    .font(.footnote).foregroundColor(t.muted)
                HStack {
                    TextField("cifraclub.com.br/… · open.spotify.com/…", text: $link)
                    Button("Ler") { read() }.disabled(busy)
                }
                if busy { ProgressView() }
                if let status { Text(status).font(.footnote).foregroundColor(t.muted) }
            }
            if let p = page {
                Section {
                    Toggle("Baixar cifras para usar offline", isOn: $offline)
                }
                if !p.image.isEmpty {
                    Section {
                        Thumb(text: p.title, symbol: "music.note.list", url: p.image, round: false, size: 160)
                            .frame(maxWidth: .infinity)
                    }
                }
                if !p.songs.isEmpty {
                    Section(String(localized: "\(p.songs.count) músicas")) {
                        TextField("Nome da playlist", text: $name)
                        ForEach(p.songs) { s in HStack(spacing: 12) { SongThumb(song: s, size: 34); Row(title: s.title, subtitle: s.artist) } }
                    }
                } else {
                    Section {
                        ForEach(p.playlists, id: \.url) { pl in
                            Toggle(isOn: Binding(
                                get: { picked.contains(pl.url) },
                                set: { on in if on { picked.insert(pl.url) } else { picked.remove(pl.url) } }
                            )) {
                                HStack(spacing: 12) {
                                    Thumb(text: pl.label, symbol: "music.note.list", url: pl.image.isEmpty ? nil : pl.image, round: false, size: 40)
                                    Row(title: pl.label, subtitle: pl.tracks >= 0 ? String(localized: "\(pl.tracks) músicas") : nil)
                                }
                            }
                        }
                    } header: {
                        HStack {
                            Text(String(localized: "\(p.playlists.count) playlists neste perfil"))
                            Spacer()
                            let every = picked.count == p.playlists.count
                            Button(every ? String(localized: "Desmarcar todas") : String(localized: "Selecionar todas")) {
                                picked = every ? [] : Set(p.playlists.map(\.url))
                            }
                            .font(.footnote).textCase(nil)
                        }
                    }
                }
                Section {
                    Button(p.songs.isEmpty ? String(localized: "Importar \(picked.count) playlists") : String(localized: "Importar \(p.songs.count) músicas")) { importAll() }
                        .disabled(busy || (p.songs.isEmpty && picked.isEmpty))
                }
                // Spotify tracks neither site has.
                if !p.missing.isEmpty {
                    Section(String(localized: "\(p.missing.count) músicas não encontradas nos sites de cifra")) {
                        ForEach(Array(p.missing.enumerated()), id: \.offset) { _, m in
                            Text(m).font(.footnote).foregroundColor(t.muted)
                        }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .background(t.bg)
        .navigationTitle("Importar playlist")
        .onAppear {
            if link.isEmpty && !initialLink.isEmpty { link = initialLink; read() }
        }
    }

    private func read() {
        let l = link.trimmingCharacters(in: .whitespaces)
        guard l.hasPrefix("http") else { status = String(localized: "Cole o link da playlist ou do perfil"); return }
        busy = true
        status = String(localized: "Lendo a página…")
        page = nil
        Task {
            do {
                let p = try await Source.readPlaylistPage(l) { done, total, reading in
                    // A Spotify playlist: its tracks are read, then looked for on the chord sites.
                    status = reading ? String(localized: "Lendo a playlist: \(done) de \(total)…")
                                     : String(localized: "Procurando as músicas: \(done) de \(total)…")
                }
                page = p
                name = p.title.isEmpty ? String(localized: "Playlist importada") : p.title
                picked = Set(p.playlists.map(\.url))
                status = nil
            } catch {
                status = error.localizedDescription
            }
            busy = false
        }
    }

    private func importAll() {
        guard let p = page else { return }
        if !p.songs.isEmpty {
            let all = Source.distinctSongs(p.songs)
            model.savePlaylist(name.isEmpty ? String(localized: "Playlist importada") : name, songs: all, image: p.image, source: p.source)
            model.changed()
            model.say(String(localized: "Playlist importada"))
            if offline { model.downloadForOffline(all) }
        } else {
            // Read in the background: each list shows up in the library as it is read.
            model.importPlaylists(p.playlists.filter { picked.contains($0.url) }, source: p.source, offline: offline)
        }
        dismiss()
    }
}
