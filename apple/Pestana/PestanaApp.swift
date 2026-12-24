import SwiftUI

@main
struct PestanaApp: App {
    @StateObject private var model = AppModel()

    var body: some Scene {
        WindowGroup {
            ThemedRoot()
                .environmentObject(model)
                .environmentObject(model.settings)
                .environmentObject(Images.shared)
        }
        #if os(macOS)
        .defaultSize(width: 1000, height: 760)
        #endif
    }
}

/// Resolves the reading theme and applies it to the whole app.
struct ThemedRoot: View {
    @EnvironmentObject var settings: Settings
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let t = Themes.resolve(settings.theme, systemDark: scheme == .dark, chordColor: settings.chordColor, lyricColor: settings.lyricColor)
        RootView()
            .environment(\.reading, t)
            .tint(t.chord)
            .preferredColorScheme(settings.theme == "auto" ? nil : (t.dark ? .dark : .light))
    }
}

enum AppTab: Hashable { case search, library, tuner, metronome, settings }

struct RootView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t
    @State private var tab: AppTab = .search

    var body: some View {
        ZStack(alignment: .bottom) {
            #if os(macOS)
            NavigationSplitView {
                List(selection: Binding<AppTab?>(get: { tab }, set: { if let v = $0 { tab = v } })) {
                    Label("Buscar", systemImage: "magnifyingglass").tag(AppTab.search)
                    Label("Biblioteca", systemImage: "books.vertical").tag(AppTab.library)
                    Label("Afinador", systemImage: "tuningfork").tag(AppTab.tuner)
                    Label("Metrônomo", systemImage: "metronome").tag(AppTab.metronome)
                    Label("Ajustes", systemImage: "gearshape").tag(AppTab.settings)
                }
                .navigationSplitViewColumnWidth(min: 180, ideal: 200)
            } detail: {
                screen(tab).id(tab)
            }
            #else
            TabView(selection: $tab) {
                screen(.search).tabItem { Label("Buscar", systemImage: "magnifyingglass") }.tag(AppTab.search)
                screen(.library).tabItem { Label("Biblioteca", systemImage: "books.vertical") }.tag(AppTab.library)
                screen(.tuner).tabItem { Label("Afinador", systemImage: "tuningfork") }.tag(AppTab.tuner)
                screen(.metronome).tabItem { Label("Metrônomo", systemImage: "metronome") }.tag(AppTab.metronome)
            }
            #endif
            if let msg = model.toast {
                Text(msg)
                    .font(.subheadline)
                    .foregroundColor(t.bg)
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .background(RoundedRectangle(cornerRadius: 12).fill(t.text))
                    .padding(.bottom, 90)
                    .transition(.opacity)
            }
        }
        .background(t.bg.ignoresSafeArea())
        .modifier(SiteCheckHost())
    }

    @ViewBuilder
    private func screen(_ tab: AppTab) -> some View {
        NavigationStack {
            Group {
                switch tab {
                case .search: SearchView()
                case .library: LibraryView()
                case .tuner: TunerView()
                case .metronome: MetronomeView()
                case .settings: SettingsView()
                }
            }
            .navigationDestination(for: Route.self) { route in
                switch route {
                case .artist(let a): ArtistView(artist: a)
                case .album(let a): AlbumView(album: a)
                case .song(let s, let q): SongView(song: s, queue: q)
                case .found(let s, let m): SongView(song: s, queue: [], matches: m)
                case .version(let s, let label): SongView(song: s, queue: [], startSection: label)
                case .playlist(let id, let name): PlaylistView(id: id, name: name)
                case .importSheet(let text): ImportView(initialText: text)
                case .importPlaylist(let link): ImportPlaylistView(initialLink: link)
                case .settings: SettingsView()
                }
            }
        }
    }
}

// MARK: - Shared pieces

/// Photo (artist or album) with a letter/icon placeholder underneath. Pictures
/// come from URLCache, which this app keeps in memory only.
struct Thumb: View {
    var text: String
    var symbol: String? = nil
    var url: String? = nil
    var round = true
    var size: CGFloat = 42
    @Environment(\.reading) private var t

    var body: some View {
        ZStack {
            Rectangle().fill(t.surface2)
            if let symbol {
                Image(systemName: symbol).font(.system(size: size * 0.4)).foregroundColor(t.muted)
            } else {
                Text(String(text.trimmingCharacters(in: .whitespaces).prefix(1)).uppercased())
                    .font(.system(size: size * 0.4, weight: .bold)).foregroundColor(t.chord)
            }
            if let u = Covers.resolve(url) {
                AsyncImage(url: u) { img in img.resizable().scaledToFill() } placeholder: { Color.clear }
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: round ? size / 2 : (size > 60 ? 16 : 10)))
    }
}

struct SongThumb: View {
    var song: SongRef
    var size: CGFloat = 42
    @EnvironmentObject var images: Images

    var body: some View {
        Thumb(text: song.title, symbol: "music.note", url: images.artist(song.photoSlug), round: false, size: size)
            .onAppear { if !song.isLocal { images.ensureArtist(song.photoSlug) } }
    }
}

/// A playlist's picture: its own (a Spotify cover), else a mosaic of its
/// artists' photos when there are four, else one photo, else an icon.
struct PlaylistCover: View {
    var playlist: Playlist
    var size: CGFloat = 42
    @EnvironmentObject var images: Images
    @Environment(\.reading) private var t

    var body: some View {
        let pics = playlist.artists.compactMap { images.artist($0) }
        Group {
            if !playlist.image.isEmpty {
                Thumb(text: playlist.name, symbol: "music.note.list", url: playlist.image, round: false, size: size)
            } else if pics.count >= 4 {
                VStack(spacing: 0) {
                    HStack(spacing: 0) { tile(pics[0]); tile(pics[1]) }
                    HStack(spacing: 0) { tile(pics[2]); tile(pics[3]) }
                }
                .frame(width: size, height: size)
                .clipShape(RoundedRectangle(cornerRadius: size > 60 ? 16 : 10))
            } else {
                Thumb(text: playlist.name, symbol: "music.note.list", url: pics.first, round: false, size: size)
            }
        }
        .onAppear {
            if playlist.image.isEmpty { for a in playlist.artists.prefix(6) { images.ensureArtist(a) } }
        }
    }

    private func tile(_ url: String) -> some View {
        AsyncImage(url: URL(string: url)) { img in img.resizable().scaledToFill() } placeholder: { Rectangle().fill(t.surface2) }
            .frame(width: size / 2, height: size / 2)
            .clipped()
    }
}

/// Pin, move up and move down, for a list being put in order.
struct ReorderButtons: View {
    var pinned: Bool
    var canUp: Bool
    var canDown: Bool
    var onPin: () -> Void
    var onUp: () -> Void
    var onDown: () -> Void
    @Environment(\.reading) private var t

    var body: some View {
        HStack(spacing: 2) {
            Button(action: onPin) {
                Image(systemName: pinned ? "pin.fill" : "pin").foregroundColor(pinned ? t.chord : t.muted).frame(width: 36, height: 36)
            }
            .accessibilityLabel(Text(pinned ? LocalizedStringKey("Desafixar") : LocalizedStringKey("Fixar")))
            Button(action: onUp) { Image(systemName: "chevron.up").frame(width: 36, height: 36) }
                .disabled(!canUp)
                .accessibilityLabel(Text("Subir"))
            Button(action: onDown) { Image(systemName: "chevron.down").frame(width: 36, height: 36) }
                .disabled(!canDown)
                .accessibilityLabel(Text("Descer"))
        }
        .buttonStyle(.borderless)
        .foregroundColor(t.text)
    }
}

/// Marks a pinned playlist or song in a list.
struct PinnedMark: View {
    @Environment(\.reading) private var t

    var body: some View {
        Image(systemName: "pin.fill").font(.caption).foregroundColor(t.muted).accessibilityLabel(Text("Fixada"))
    }
}

struct Row: View {
    var title: String
    var subtitle: String? = nil
    @Environment(\.reading) private var t

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).foregroundColor(t.text).lineLimit(1)
            if let subtitle, !subtitle.isEmpty {
                Text(subtitle).font(.subheadline).foregroundColor(t.muted).lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A small line when a newer version is out, which the user can hide.
struct UpdateNotice: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t

    var body: some View {
        if let u = model.update, u.version != model.updateHidden {
            HStack(spacing: 10) {
                Text("Uma nova versão (\(u.version)) está disponível").font(.footnote).foregroundColor(t.muted)
                Spacer()
                Link("Atualizar", destination: u.page).font(.footnote.weight(.semibold)).foregroundColor(t.chord)
                Button("Esconder") { model.hideUpdate() }.font(.footnote).foregroundColor(t.muted).buttonStyle(.borderless)
            }
        }
    }
}

/// What is being imported or saved for offline use, with how far it got; nothing when idle.
struct DownloadBanner: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t

    var body: some View {
        if let importing = model.importing {
            VStack(alignment: .leading, spacing: 4) {
                Text(importing).font(.footnote).foregroundColor(t.muted)
                ProgressView().progressViewStyle(.linear).tint(t.chord)
            }
        } else if let d = model.download {
            VStack(alignment: .leading, spacing: 4) {
                Text("Salvando cifras para usar offline: \(d.0) de \(d.1)").font(.footnote).foregroundColor(t.muted)
                ProgressView(value: Double(d.0), total: Double(max(d.1, 1))).tint(t.chord)
            }
        } else if let until = model.pausedUntil {
            let at = until.formatted(date: .omitted, time: .shortened)
            Text("O Cifra Club pausou os downloads até \(at); eles continuam sozinhos.").font(.footnote).foregroundColor(t.muted)
        }
    }
}

struct SongRowLink: View {
    var song: SongRef
    var queue: [SongRef] = []
    /// What goes under the title instead of the artist.
    var subtitle: String? = nil
    /// Its sheet is still on its way: faded, with a download mark.
    var waiting = false
    /// Its number on the album, instead of a picture.
    var track: Int? = nil
    /// Out of a search: the song's sheets on every site, and the row says which one this is.
    var matches: [SongRef] = []
    @EnvironmentObject var model: AppModel
    @Environment(\.reading) private var t

    /// "Artist · Ultimate Guitar · Ao vivo · Slane Castle".
    private var detail: String {
        if matches.isEmpty { return subtitle ?? song.artist }
        let c = Transcription.of(song)
        return [song.artist, c.source.label, c.info.kind == .unknown ? "" : c.recordingLabel, c.scopeLabel].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    private var row: some View {
        HStack(spacing: 14) {
            if let track {
                Text(verbatim: "\(track)").font(.subheadline).foregroundColor(t.muted).lineLimit(1).frame(width: 28, height: 42)
            } else {
                SongThumb(song: song)
            }
            Row(title: matches.isEmpty ? song.title : Transcription.of(song).info.baseTitle, subtitle: detail)
            if waiting {
                Image(systemName: "arrow.down.circle").font(.subheadline).foregroundColor(t.muted)
                    .accessibilityLabel(Text("Esta cifra ainda está sendo baixada"))
            }
        }
        .opacity(waiting ? 0.45 : 1)
    }

    var body: some View {
        // A sheet that cannot load now (Cifra Club holding back, nothing saved) says so instead of opening.
        if waiting && model.unreachable(song) {
            Button { _ = model.canOpen(song) } label: { row.contentShape(Rectangle()) }.buttonStyle(.plain)
        } else {
            NavigationLink(value: matches.isEmpty ? Route.song(song, queue) : Route.found(song, matches)) { row }
        }
    }
}

/// `text` is shown as it is: callers pass it translated (String(localized:)).
struct Pill: View {
    var text: String
    var selected: Bool
    /// Musical symbols (♯, ♪) are small in the font (♭ the most): drawn larger, in a pill of the same height.
    var symbol = false
    var action: () -> Void
    @Environment(\.reading) private var t
    @ScaledMetric(relativeTo: .subheadline) private var symbolSize: CGFloat = 20

    var body: some View {
        Button(action: action) {
            Text(text)
                .font(symbol ? .system(size: text == "♭" ? symbolSize * 1.4 : symbolSize, weight: selected ? .semibold : .regular) : .subheadline.weight(selected ? .semibold : .regular))
                .frame(height: symbol ? symbolSize : nil)
                .foregroundColor(selected ? t.bg : t.text)
                .padding(.horizontal, 14).padding(.vertical, 7)
                .background(Capsule().fill(selected ? t.text : t.surface))
        }
        .buttonStyle(.plain)
    }
}

/// A pill that opens a short list of choices: "Cifra Club ▾".
struct SelectChip: View {
    var options: [(String, String)]
    var value: String
    /// Choices this song does not have: listed, saying so, and not to be picked.
    var missing: Set<String> = []
    var onSelect: (String) -> Void
    @Environment(\.reading) private var t

    var body: some View {
        Menu {
            ForEach(options, id: \.0) { o in
                Button {
                    if o.0 != value { onSelect(o.0) }
                } label: {
                    if missing.contains(o.0) { Text("\(o.1) · não há nesta música") }
                    else if o.0 == value { Label(o.1, systemImage: "checkmark") } else { Text(o.1) }
                }
                .disabled(missing.contains(o.0))
            }
        } label: {
            HStack(spacing: 4) {
                Text(options.first(where: { $0.0 == value })?.1 ?? options.first?.1 ?? "")
                    .font(.subheadline.weight(.semibold))
                    .foregroundColor(t.text)
                    .lineLimit(1)
                Image(systemName: "chevron.down").font(.caption2.weight(.semibold)).foregroundColor(t.muted)
            }
            .padding(.leading, 14).padding(.trailing, 10).padding(.vertical, 7)
            .background(Capsule().fill(t.surface))
        }
        .menuStyle(.borderlessButton)
        .fixedSize()
    }
}

/// One of the other versions in the reader's "Mais...".
struct VersionChoice: Identifiable {
    var id: String
    var label: String
    var active: Bool
    var pick: () -> Void
}

/// "Mais... ▾" with the other versions; it shows, marked like a picked button, the one chosen among them.
struct VersionMenu: View {
    var choices: [VersionChoice]
    /// The site's page may list more than is known: read it when asked.
    var discover: Bool
    var loading: Bool
    var onDiscover: () -> Void
    @Environment(\.reading) private var t

    private var active: VersionChoice? { choices.first(where: \.active) }

    private var label: some View {
        HStack(spacing: 4) {
            Text(active?.label ?? String(localized: "Mais..."))
                .font(.subheadline.weight(active == nil ? .regular : .semibold)).lineLimit(1)
            if loading { ProgressView().controlSize(.mini) } else { Image(systemName: "chevron.down").font(.caption2.weight(.semibold)) }
        }
        .foregroundColor(active != nil ? t.bg : choices.isEmpty && !discover ? t.muted : t.text)
        .padding(.leading, 14).padding(.trailing, 10).padding(.vertical, 7)
        .background(Capsule().fill(active == nil ? t.surface : t.text))
    }

    var body: some View {
        if choices.isEmpty {
            Button(action: onDiscover) { label }.buttonStyle(.plain).disabled(!discover || loading)
        } else {
            Menu {
                ForEach(choices) { c in
                    Button { if !c.active { c.pick() } } label: {
                        if c.active { Label(c.label, systemImage: "checkmark") } else { Text(c.label) }
                    }
                }
                if discover {
                    Divider()
                    Button("Procurar outras versões", action: onDiscover).disabled(loading)
                }
            } label: { label }
            .menuStyle(.borderlessButton)
            .fixedSize()
        }
    }
}

/// Texts are shown as they are: callers pass them translated (String(localized:)).
struct EmptyStateView: View {
    var title: String
    var message: String
    @Environment(\.reading) private var t

    var body: some View {
        VStack(spacing: 6) {
            Text(title).font(.headline).foregroundColor(t.text)
            Text(message).font(.subheadline).foregroundColor(t.muted).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 40).padding(.horizontal, 24)
    }
}

struct FavButton: View {
    var on: Bool
    var action: () -> Void
    @Environment(\.reading) private var t

    var body: some View {
        Button(action: action) {
            Image(systemName: on ? "heart.fill" : "heart").foregroundColor(on ? t.chord : t.muted)
        }
        .help(on ? String(localized: "Remover dos favoritos") : String(localized: "Favoritar"))
    }
}

/// List styling shared by the screens: theme background, no separators fuss.
extension View {
    func themedList(_ t: ReadingTheme) -> some View {
        self.listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(t.bg)
    }

    func rowBackground(_ t: ReadingTheme) -> some View {
        self.listRowBackground(t.bg)
    }
}
