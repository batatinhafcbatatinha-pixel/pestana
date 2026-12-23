import SwiftUI
#if canImport(UIKit)
import UIKit
#else
import AppKit
#endif

private struct SheetSection: Hashable {
    var label: String
    var url: String?
    var view: Int
    var simplified = false
    /// When its page cannot be loaded, show the main sheet instead.
    var fallback = false
}

private enum Panel { case none, key, text, more }

/// The label of a version as shown. The labels this app gives versions
/// ("Principal", "Solos", "Baixo"…) are saved (the song's last version, the
/// sheet's versions) and compared as they are, so they are translated only
/// here; the site's own names ("Versão 2") show as they come.
private func versionTitle(_ label: String) -> String {
    ["Principal", "Simplificada", "Solos", "Riffs", "Acústica", "Cifra", "Tab", "Baixo"].contains(label) ? loc(label) : label
}

private let sharpKeys = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
private let flatKeys = ["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"]

/// Transpose a key name like "F#m" for display.
private func shiftKey(_ key: String, _ semis: Int) -> String {
    guard !key.isEmpty else { return key }
    let chars = Array(key)
    let two = chars.count > 1 && (chars[1] == "#" || chars[1] == "b")
    let root = String(chars.prefix(two ? 2 : 1))
    guard let idx = sharpKeys.firstIndex(of: root) ?? flatKeys.firstIndex(of: root) else { return key }
    let minor = key.hasSuffix("m")
    let n = ((idx + semis) % 12 + 12) % 12
    let majorPc = minor ? (n + 3) % 12 : n
    let flats = [5, 10, 3, 8, 1].contains(majorPc)
    return (flats ? flatKeys : sharpKeys)[n] + (minor ? "m" : "")
}

private func monoCharWidth(_ size: CGFloat) -> CGFloat {
    #if canImport(UIKit)
    let f = UIFont.monospacedSystemFont(ofSize: size, weight: .regular)
    #else
    let f = NSFont.monospacedSystemFont(ofSize: size, weight: .regular)
    #endif
    return ("0000000000" as NSString).size(withAttributes: [.font: f]).width / 10
}

struct SongView: View {
    let song: SongRef
    let queue: [SongRef]
    /// The version to open on (one added by its own link), instead of the last one used.
    var startSection: String? = nil

    @EnvironmentObject var model: AppModel
    @EnvironmentObject var settings: Settings
    @Environment(\.reading) private var t
    @Environment(\.dismiss) private var dismiss

    @State private var main: Sheet?
    @State private var error: String?
    @State private var prefs = SongPrefs()
    @State private var fav = false
    @State private var flags: Rendered?
    @State private var selected = 0
    /// A version chosen on this visit; until then, the song opens on the version last used.
    @State private var picked = false
    /// The site this song was last read on, or chosen now; nil: the preferred one.
    @State private var site: String?
    @State private var deleting = false
    @State private var extra: [String: Sheet] = [:]
    @State private var failed = Set<String>()
    @State private var rendered = Rendered()
    @State private var cols = 40
    @State private var auto = false
    @State private var panel: Panel = .none
    /// The part of the options last looked at: the options button opens there again.
    @State private var lastPanel: Panel = .key
    @State private var chordPopup: String?
    @State private var addToList = false
    @State private var visible = Set<Int>()
    @State private var loaded = false
    @State private var current: SongRef?
    @State private var bassSheet: Sheet?
    @State private var bassMissing = false
    /// An Ultimate Guitar song's other sheets were looked up (or need not be).
    @State private var ugChecked = false
    /// The same song on the other site, once looked for (nil: not there).
    @State private var otherURL: String?
    @State private var otherLooked = false
    @State private var otherNote: String?
    @State private var switching = false
    /// Versions of this song added by their own link ("…/versao-2.html").
    @State private var userVersions: [UserVersion] = []
    /// On its side the phone has little height: the bars leave as the sheet is scrolled down, and a tap brings them back.
    @State private var bars = true
    @State private var barsBack = Date.distantPast
    #if os(iOS)
    @Environment(\.verticalSizeClass) private var heightClass
    private var lying: Bool { heightClass == .compact }
    #else
    private var lying: Bool { false }
    #endif

    private var shown: SongRef { current ?? song }
    private var wantedSite: String { site ?? settings.source }

    // MARK: derived

    /// Bass is read only when the song has a bass version; ukulele and
    /// cavaquinho, whenever the sheet has chords (their diagrams are worked out
    /// here). Otherwise the sheet is read as a guitar one.
    private var wantBass: Bool { settings.instrument == "bass" }
    private var bass: Bool { wantBass && bassSheet != nil }
    private var usingBass: Bool { bass }
    private var instrument: String {
        if bass { return "bass" }
        if ["ukulele", "cavaquinho"].contains(settings.instrument) && flags?.hasChords != false { return settings.instrument }
        return "guitar"
    }

    /// Only what this song has: guitar, bass when it has a bass version,
    /// ukulele and cavaquinho when the sheet has chords.
    private var instrumentChoices: [(String, String)] {
        instruments.filter { i in
            switch i.0 {
            case "bass": return bassSheet != nil
            case "ukulele", "cavaquinho": return flags?.hasChords == true
            default: return true
            }
        }
    }

    private var ownUg: Bool { Source.isUg(shown.url) }
    /// The artist's Cifra Club address, for the artist page: its own, or its counterpart's on an Ultimate Guitar song.
    private var ccArtist: String {
        if shown.isLocal { return "" }
        if !ownUg { return shown.artistSlug }
        guard let u = otherURL, let url = URL(string: u) else { return "" }
        return url.pathComponents.first { $0 != "/" } ?? ""
    }

    /// Only the sites that have the song.
    private var siteChoices: [(String, String)] {
        var out: [(String, String)] = []
        if !ownUg || otherURL != nil { out.append(("cifraclub", "Cifra Club")) }
        if ownUg || otherURL != nil { out.append(("ug", "Ultimate Guitar")) }
        return out
    }

    /// The sheet every tab derives from: the song's bass version in bass mode, the main page otherwise.
    private var base: Sheet? {
        if !wantBass || bassMissing { return main }
        return bassSheet
    }

    private static func isAcousticVersion(_ v: Version) -> Bool {
        if Source.isOtherSite(v) { return false }
        let l = v.label.lowercased()
        return l.contains("acústic") || l.contains("acustic") || v.url.lowercased().contains("acustic")
    }

    private static func isBassVersion(_ v: Version) -> Bool {
        // An Ultimate Guitar address names its kind ("-bass-718956"); the song's own name may say "bass" too.
        if Source.isOtherSite(v) { return false }
        if Source.isUg(v.url) { return Source.ugKind(v.url) == "bass" }
        return v.label.lowercased().contains("baixo") || v.url.contains("baixo") || v.url.contains("bass")
    }

    private var sections: [SheetSection] {
        guard let m = base else { return [] }
        var out = [SheetSection(label: "Principal", url: m.url, view: 0)]
        // Only when the song has one ("Simplificar acordes" covers the rest).
        if let simp = m.versions.first(where: { $0.label.lowercased().contains("simplif") || $0.url.contains("simplificada") }) {
            out.append(SheetSection(label: "Simplificada", url: simp.url, view: 0, simplified: true, fallback: true))
        }
        if let f = flags {
            if f.hasSolos { out.append(SheetSection(label: "Solos", url: m.url, view: 2)) }
            if f.hasRiffs { out.append(SheetSection(label: "Riffs", url: m.url, view: 3)) }
        }
        for v in m.versions where !v.label.lowercased().contains("simplif") && !v.url.contains("simplificada") && !v.label.lowercased().contains("principal") && !SongView.isBassVersion(v) && !Source.isOtherSite(v) {
            out.append(SheetSection(label: v.label.prefix(1).uppercased() + v.label.dropFirst(), url: v.url, view: 0))
        }
        for v in userVersions where !out.contains(where: { $0.url == v.url || $0.label == v.label }) {
            out.append(SheetSection(label: v.label, url: v.url, view: 0))
        }
        return out
    }

    private var section: SheetSection? { sections.indices.contains(selected) ? sections[selected] : sections.first }

    private var derived: Bool {
        guard let s = section, s.fallback else { return false }
        return s.url == nil || failed.contains(s.url ?? "")
    }

    private var source: Sheet? {
        guard let m = base, let s = section else { return nil }
        if derived || s.url == m.url { return m }
        return s.url.flatMap { extra[$0] }
    }

    private var capo: Int { max(0, prefs.capo) }

    /// The song's tuning as semitones from standard when every string moves
    /// alike (Eb = -1); 0 when standard or not one of those.
    /// Only a sheet with chords: a tab's fret numbers do not move (a bass tab, a solo).
    private var songTuning: Int { flags?.hasChords == true ? Core.tuningOffset((base ?? main)?.tuning ?? "") : 0 }
    /// The tuning the player is in: the song's own unless another was chosen.
    private var playTuning: Int { songTuning == 0 || prefs.tuning == 0 ? songTuning : prefs.tuning - 20 }
    /// Semitones the chords move so they sound the same in the player's tuning (Eb song, D C G → Db B Gb in E).
    private var tuningShift: Int { songTuning - playTuning }

    private static func tuningName(_ offset: Int) -> String {
        switch offset {
        case 0: return String(localized: "E (padrão)")
        case 1: return "F"
        case -1: return "Eb"
        case -2: return "D"
        case -3: return "C#"
        case -4: return "C"
        case -5: return "B"
        default: return "Bb"
        }
    }

    private var tuningChoices: [(String, String)] {
        Array(Set([0, -1, -2, -3, -4, -5, songTuning])).sorted(by: >).map { (String($0), SongView.tuningName($0)) }
    }

    /// A bass version is mostly tablature: keep it visible there.
    private var showTabs: Bool { settings.showTabs || (usingBass && (section?.view ?? 0) == 0) }

    private var renderKey: String {
        "\(source?.url ?? "")|\(source?.text.count ?? 0)|\(prefs.transpose - capo + tuningShift)|\(prefs.simplify || (derived && section?.simplified == true))|\(section?.view ?? 0)|\(derived)|\(showTabs)|\(settings.accidentals)|\(cols)"
    }

    // MARK: body

    var body: some View {
        VStack(spacing: 0) {
            if bars { topBar }
            GeometryReader { geo in
                content(width: geo.size.width)
                    .onAppear { updateCols(geo.size.width) }
                    .onChange(of: geo.size.width) { updateCols($0) }
                    .onChange(of: settings.fontSize) { _ in updateCols(geo.size.width) }
                    .onChange(of: lying) { _ in showBars() }
            }
            // With the options open, a tap outside them only closes them: it must
            // not reach the chords underneath.
            .overlay {
                if panel != .none {
                    Color.clear.contentShape(Rectangle()).onTapGesture { withAnimation { panel = .none } }
                }
            }
            if bars { controls }
        }
        .background(t.bg.ignoresSafeArea())
        .modifier(SystemBars(hidden: !bars))
        .navigationTitle(main?.title ?? shown.title)
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                FavButton(on: fav) {
                    fav = model.toggleFav(song: SongRef(id: shown.id, title: main?.title ?? shown.title, artist: main?.artist ?? shown.artist))
                }
            }
        }
        .task(id: "\(shown.id)|\(wantedSite)") { await load(force: false) }
        // Reading the song's own site: look for it on the other one too, to offer it.
        .task(id: main?.url) {
            if let m = main, m.url == shown.url { await lookOther(title: m.title, artist: m.artist) }
        }
        // Found only once its own page told the song's name: read it on the chosen site now.
        .task(id: otherURL) {
            if otherURL != nil, ownUg != (wantedSite == "ug"), main?.url == shown.url, otherNote == nil { await load(force: false) }
        }
        .task(id: main?.url) { await findUgVersions() }
        .task(id: "\(main?.url ?? "")|\(ugChecked)") { await loadBass() }
        .task(id: "\(main?.url ?? "")|\(main?.versions.count ?? 0)") { await findAcoustic() }
        .onChange(of: bass) { _ in selected = 0; restoreSection() }
        // The versions show up one by one (solos and riffs once read, the acoustic one once found).
        .onChange(of: sections.map(\.label)) { _ in restoreSection() }
        .task(id: base?.url) {
            guard let m = base else { return }
            let r = await Task.detached { Rendered.parse(Core.render(m.text, key: m.key, transpose: 0, simplify: false, view: 0, showTabs: true, accidentals: 0, cols: 1000)) }.value
            flags = r
        }
        .task(id: section?.url) { await loadSection() }
        .task(id: renderKey) { await render() }
        .onChange(of: prefs) { model.store.savePrefs(shown.id, $0) }
        .onAppear { keepAwake(settings.keepScreenOn); showBars() }
        .onDisappear { keepAwake(false); auto = false }
        // A sheet typed by hand cannot be downloaded again.
        .alert("Apagar \"\(main?.title ?? shown.title)\"?", isPresented: $deleting) {
            Button("Apagar", role: .destructive) { model.store.deleteSong(shown.id); model.changed(); dismiss() }
            Button("Cancelar", role: .cancel) {}
        }
        .sheet(isPresented: $addToList) {
            AddToPlaylistSheet(song: SongRef(id: shown.id, title: main?.title ?? shown.title, artist: main?.artist ?? shown.artist))
        }
        .sheet(item: Binding(get: { chordPopup.map { ChordName(name: $0) } }, set: { chordPopup = $0?.name })) { c in
            VStack(spacing: 12) {
                // Other diagrams of the chord, one chosen per song (the sheet's diagrams follow).
                let count = ChordShape.all(c.name, instrument: instrument).count
                let n = min(prefs.shapeFor(instrument, c.name), max(0, count - 1))
                ChordDiagramView(name: c.name, width: 170, leftHanded: settings.leftHanded, instrument: instrument, variant: n)
                if count > 1 {
                    HStack(spacing: 18) {
                        Button { prefs.setShape(instrument, c.name, (n - 1 + count) % count) } label: {
                            Image(systemName: "chevron.left").frame(width: 36, height: 36)
                        }
                        .accessibilityLabel(Text("Desenho anterior"))
                        Text(verbatim: "\(n + 1)/\(count)").font(.headline).foregroundColor(t.text)
                        Button { prefs.setShape(instrument, c.name, (n + 1) % count) } label: {
                            Image(systemName: "chevron.right").frame(width: 36, height: 36)
                        }
                        .accessibilityLabel(Text("Próximo desenho"))
                    }
                    .buttonStyle(.plain).foregroundColor(t.text)
                }
                Button("Fechar") { chordPopup = nil }
            }
            .padding(28)
            .background(t.surface)
            .environment(\.reading, t)
        }
    }

    private var topBar: some View {
        VStack(spacing: 0) {
            // Where the sheet comes from and the instrument, for this sheet and the next ones.
            HStack(spacing: 8) {
                if !shown.isLocal, let m = main {
                    SelectChip(options: siteChoices, value: Source.isUg(m.url) ? "ug" : "cifraclub") { settings.source = $0; site = $0 }
                }
                SelectChip(options: instrumentChoices, value: instrument) { settings.instrument = $0 }
                Spacer()
                if switching { ProgressView().controlSize(.small) }
            }
            .padding(.horizontal, 16).padding(.top, 6)
            if sections.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(sections.indices, id: \.self) { i in
                            Pill(text: versionTitle(sections[i].label), selected: i == selected) {
                                selected = i
                                picked = true
                                prefs.section = i == 0 ? "" : sections[i].label
                            }
                        }
                    }
                    .padding(.horizontal, 16).padding(.vertical, 6)
                }
                Divider().overlay(t.line)
            }
        }
    }

    @ViewBuilder
    private func content(width: CGFloat) -> some View {
        if main == nil {
            if let error {
                VStack(spacing: 12) {
                    EmptyStateView(title: String(localized: "Não deu para abrir"), message: error)
                    Button("Tentar de novo") { Task { await load(force: true) } }
                }
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        } else {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        // The artist's name opens the artist's page (imports have none).
                        // The artist page is Cifra Club's: an Ultimate Guitar song goes
                        // there once its Cifra Club counterpart is found.
                        if !ccArtist.isEmpty {
                            NavigationLink(value: Route.artist(ArtistRef(slug: ccArtist, name: main?.artist.isEmpty == false ? main!.artist : shown.artist))) {
                                Text(main?.artist.isEmpty == false ? main!.artist : shown.artist)
                                    .font(.subheadline.weight(.semibold)).foregroundColor(t.chord)
                            }
                            .buttonStyle(.plain)
                            .padding(.top, 10)
                            .id(-4)
                        }
                        infoLine.id(-3)
                        if let otherNote {
                            Text(otherNote).font(.caption).foregroundColor(t.muted).padding(.top, 4)
                        }
                        if settings.showDiagrams && !rendered.chords.isEmpty && (section?.view ?? 0) < 2 {
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 14) {
                                    ForEach(rendered.chords, id: \.self) { c in
                                        ChordDiagramView(name: c, width: 54, leftHanded: settings.leftHanded, instrument: instrument, variant: prefs.shapeFor(instrument, c))
                                            .onTapGesture { chordPopup = c }
                                    }
                                }
                                .padding(.vertical, 10)
                            }
                            .id(-2)
                        }
                        if source == nil { ProgressView().padding() }
                        if source != nil && rendered.lines.isEmpty {
                            EmptyStateView(title: String(localized: "Nada aqui"), message: String(localized: "Esta parte não existe nesta versão da cifra."))
                        }
                        ForEach(rendered.lines.indices, id: \.self) { i in
                            lineView(rendered.lines[i])
                                .id(i)
                                .onAppear { visible.insert(i) }
                                .onDisappear { lineLeft(i) }
                        }
                        footer.id(-1)
                        Spacer().frame(height: 120)
                    }
                    .padding(.horizontal, 16)
                }
                .environment(\.openURL, OpenURLAction { url in
                    if url.scheme == "pestana-chord" {
                        chordPopup = url.host?.removingPercentEncoding ?? url.lastPathComponent
                        return .handled
                    }
                    return .systemAction
                })
                .task(id: auto) { await autoscroll(proxy) }
                .modifier(PageKeys(onPage: { dir in page(proxy, dir) }, onToggle: { auto.toggle() }))
            }
        }
    }

    private func lineView(_ line: Line) -> some View {
        let fs = CGFloat(settings.fontSize)
        var a = AttributedString()
        for sp in line.spans {
            var p = AttributedString(sp.text)
            p.font = .system(size: fs, design: .monospaced)
            switch sp.style {
            case .chord:
                p.foregroundColor = t.chord
                p.font = .system(size: fs, weight: .heavy, design: .monospaced)
                let enc = sp.text.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
                p.link = URL(string: "pestana-chord://\(enc)")
            case .header:
                p.foregroundColor = t.header
                p.font = .system(size: fs, weight: .semibold, design: .monospaced)
            case .tab: p.foregroundColor = t.tab.opacity(0.75)
            case .tabNote:
                p.foregroundColor = t.chord
                p.font = .system(size: fs, weight: .bold, design: .monospaced)
            case .tabTech: p.foregroundColor = t.chord
            case .note:
                p.foregroundColor = t.muted
                p.font = .system(size: fs, design: .monospaced).italic()
            case .lyric: p.foregroundColor = t.text
            }
            a.append(p)
        }
        if line.spans.isEmpty { a = AttributedString(" ") ; a.font = .system(size: fs, design: .monospaced) }
        let extra = max(0, (settings.lineSpacing - 1) * fs)
        return Text(a)
            .tint(t.chord)
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)
            .padding(.vertical, extra / 2)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .onTapGesture { withAnimation { panel = .none; showBars() } }
    }

    private func showBars() {
        bars = true
        barsBack = Date()
    }

    /// A line left the screen; by the top, the sheet is being scrolled down.
    private func lineLeft(_ i: Int) {
        visible.remove(i)
        // The bars coming back push lines out too: not a scroll.
        guard lying, bars, !auto, panel == .none, Date().timeIntervalSince(barsBack) > 0.6, i < (visible.min() ?? 0) else { return }
        withAnimation { bars = false }
    }

    private var infoLine: some View {
        var parts: [String] = []
        if !rendered.key.isEmpty {
            let sounding = shiftKey(rendered.origKey, prefs.transpose)
            if capo > 0 { parts.append(String(localized: "Formas em \(rendered.key) · capo \(capo)ª casa (soa \(sounding))")) }
            else if prefs.transpose != 0 { parts.append(String(localized: "Tom: \(rendered.key) (original \(rendered.origKey))")) }
            else { parts.append(String(localized: "Tom: \(rendered.key)")) }
        }
        if let m = main {
            if m.capo > 0 && capo == 0 { parts.append(String(localized: "Capotraste na \(m.capo)ª casa")) }
            if tuningShift != 0 { parts.append(String(localized: "Afinação: \(SongView.tuningName(playTuning))")) }
            else if !m.tuning.isEmpty { parts.append(String(localized: "Afinação: \(m.tuning)")) }
        }
        return Text(parts.joined(separator: "   ·   "))
            .font(.footnote).foregroundColor(t.muted)
            .padding(.top, 10)
            .onTapGesture { show(.key) }
    }

    @ViewBuilder
    private var footer: some View {
        if let i = queue.firstIndex(where: { $0.id == shown.id }), queue.count > 1 {
            Divider().overlay(t.line).padding(.top, 28)
            HStack {
                if i > 0 {
                    Button { switchTo(queue[i - 1]) } label: {
                        VStack(alignment: .leading) {
                            Text("‹ Anterior").font(.caption).foregroundColor(t.muted)
                            Text(queue[i - 1].title).foregroundColor(t.text).lineLimit(1)
                        }
                    }.buttonStyle(.plain)
                }
                Spacer()
                Text(verbatim: "\(i + 1)/\(queue.count)").font(.caption).foregroundColor(t.muted)
                Spacer()
                if i < queue.count - 1 {
                    Button { switchTo(queue[i + 1]) } label: {
                        VStack(alignment: .trailing) {
                            Text("Próxima ›").font(.caption.weight(.semibold)).foregroundColor(t.chord)
                            Text(queue[i + 1].title).foregroundColor(t.text).lineLimit(1)
                        }
                    }.buttonStyle(.plain)
                }
            }
            .padding(.vertical, 12)
        }
    }

    // MARK: controls

    private func show(_ p: Panel) {
        panel = p
        lastPanel = p
    }

    private var controls: some View {
        VStack(spacing: 0) {
            // One menu of options, in three parts.
            if panel != .none {
                HStack(spacing: 8) {
                    Pill(text: String(localized: "Tom"), selected: panel == .key) { show(.key) }
                    Pill(text: String(localized: "Texto"), selected: panel == .text) { show(.text) }
                    // Its own key: "Cifra" alone is also a version's label (the chords), translated otherwise.
                    Pill(text: String(localized: "panel.sheet", defaultValue: "Cifra"), selected: panel == .more) { show(.more) }
                    Spacer()
                }
                .padding(.horizontal, 16).padding(.top, 12)
            }
            if panel != .none {
                // The three parts keep one height, the tallest one's, so that nothing jumps from one to the other.
                ZStack(alignment: .top) {
                    part(.key) { keyPanel }
                    part(.text) { textPanel }
                    part(.more) { morePanel }
                }
                Divider().overlay(t.line)
            }
            HStack(spacing: 10) {
                Button { auto.toggle(); if auto { panel = .none } } label: {
                    Image(systemName: auto ? "pause.fill" : "play.fill")
                        .foregroundColor(t.bg)
                        .frame(width: 44, height: 44)
                        .background(Circle().fill(t.chord))
                }
                .buttonStyle(.plain)
                .help("Rolagem automática")
                Slider(value: Binding(get: { Double(prefs.speed) }, set: { prefs.speed = Int($0) }), in: 1...40)
                Text(verbatim: "\(prefs.speed)").font(.subheadline.bold()).foregroundColor(t.text).frame(minWidth: 24)
                Button { panel = panel == .none ? lastPanel : .none } label: {
                    Image(systemName: panel == .none ? "ellipsis" : "xmark")
                        .foregroundColor(panel == .none ? t.text : t.chord).frame(width: 36, height: 36)
                }
                .buttonStyle(.plain)
                .help("Opções da cifra")
            }
            .padding(.horizontal, 12).frame(height: 60)
        }
        .background(t.surface.ignoresSafeArea(edges: .bottom))
    }

    /// One part of the options: the others are laid out unseen, except on a phone on its side, which has no height to spare.
    @ViewBuilder
    private func part(_ p: Panel, @ViewBuilder _ view: () -> some View) -> some View {
        if panel == p || !lying {
            view().opacity(panel == p ? 1 : 0).disabled(panel != p).accessibilityHidden(panel != p)
        }
    }

    private func stepper(_ label: LocalizedStringKey, _ value: String, minus: @escaping () -> Void, plus: @escaping () -> Void) -> some View {
        HStack {
            Text(label).foregroundColor(t.text)
            Spacer()
            Button(action: minus) { Image(systemName: "minus").frame(width: 36, height: 36) }.buttonStyle(.plain).foregroundColor(t.text)
            Text(value).font(.headline).foregroundColor(t.chord).frame(width: 60)
            Button(action: plus) { Image(systemName: "plus").frame(width: 36, height: 36) }.buttonStyle(.plain).foregroundColor(t.text)
        }
    }

    private var keyPanel: some View {
        VStack(spacing: 6) {
            stepper("Tom", shiftKey(rendered.origKey, prefs.transpose),
                    minus: { prefs.transpose = ((prefs.transpose + 11 + 6) % 12) - 6 },
                    plus: { prefs.transpose = ((prefs.transpose + 1 + 6) % 12 + 12) % 12 - 6 })
            stepper("Capotraste", prefs.capo <= 0 ? String(localized: "sem") : String(localized: "\(prefs.capo)ª"),
                    minus: { prefs.capo = max(0, prefs.capo - 1) },
                    plus: { prefs.capo = min(11, max(0, prefs.capo) + 1) })
            // A song in another tuning (Eb…): play it in yours, the chords move to sound the same.
            if songTuning != 0 {
                HStack {
                    Text("Afinação").foregroundColor(t.text)
                    Spacer()
                    SelectChip(options: tuningChoices, value: String(playTuning)) { v in
                        let o = Int(v) ?? songTuning
                        prefs.tuning = o == songTuning ? 0 : o + 20
                    }
                }
            }
            Toggle("Simplificar acordes", isOn: $prefs.simplify).foregroundColor(t.text)
            HStack(spacing: 8) {
                Text("Acidentes").foregroundColor(t.text)
                Spacer()
                Pill(text: String(localized: "Auto"), selected: settings.accidentals == 0) { settings.accidentals = 0 }
                Pill(text: "♯", selected: settings.accidentals == 1, symbol: true) { settings.accidentals = 1 }
                Pill(text: "♭", selected: settings.accidentals == 2, symbol: true) { settings.accidentals = 2 }
            }
            if prefs.transpose != 0 || prefs.capo > 0 || tuningShift != 0 {
                HStack { Pill(text: String(localized: "Voltar ao original"), selected: false) { prefs.transpose = 0; prefs.capo = 0; prefs.tuning = 0 }; Spacer() }
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 12)
    }

    private var textPanel: some View {
        VStack(alignment: .leading, spacing: 8) {
            stepper("Tamanho", "\(Int(settings.fontSize))",
                    minus: { settings.fontSize = max(10, settings.fontSize - 1) },
                    plus: { settings.fontSize = min(32, settings.fontSize + 1) })
            stepper("Espaçamento", String(format: "%.2f", settings.lineSpacing),
                    minus: { settings.lineSpacing = max(1, settings.lineSpacing - 0.05) },
                    plus: { settings.lineSpacing = min(2, settings.lineSpacing + 0.05) })
            colorRow("Acordes", Themes.chordColors.map(\.0), selected: settings.chordColor) { settings.chordColor = $0 }
            colorRow("Letra", Themes.lyricColors.map(\.0), selected: settings.lyricColor) { settings.lyricColor = $0 }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    Pill(text: String(localized: "Sistema"), selected: settings.theme == "auto") { settings.theme = "auto" }
                    ForEach(Themes.all, id: \.id) { th in Pill(text: th.name, selected: settings.theme == th.id) { settings.theme = th.id } }
                }
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 12)
    }

    private func colorRow(_ label: LocalizedStringKey, _ names: [String], selected: Int, set: @escaping (Int) -> Void) -> some View {
        HStack(spacing: 8) {
            Text(label).font(.footnote).foregroundColor(t.muted).frame(width: 64, alignment: .leading)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(names.indices, id: \.self) { i in Pill(text: names[i], selected: selected == i) { set(i) } }
                }
            }
        }
        .padding(.vertical, 6)
    }

    private var morePanel: some View {
        VStack(alignment: .leading, spacing: 6) {
            Toggle("Canhoto", isOn: $settings.leftHanded).foregroundColor(t.text)
            Toggle("Tablaturas", isOn: $settings.showTabs).foregroundColor(t.text)
            Toggle("Diagramas dos acordes", isOn: $settings.showDiagrams).foregroundColor(t.text)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    Pill(text: String(localized: "Adicionar à playlist"), selected: false) { addToList = true }
                    Pill(text: Metronome.shared.playing ? String(localized: "Parar metrônomo") : String(localized: "Metrônomo (\(settings.bpm))"), selected: false) {
                        let m = Metronome.shared
                        m.bpm = settings.bpm; m.beats = settings.beats; m.subdivision = settings.subdivision; m.accent = settings.accent
                        m.toggle()
                    }
                    if !shown.isLocal {
                        Pill(text: String(localized: "Baixar de novo"), selected: false) { Task { await load(force: true) } }
                        if let u = URL(string: section?.url ?? shown.url) { Link(destination: u) { Text("Abrir no site").font(.subheadline).padding(.horizontal, 14).padding(.vertical, 7).background(Capsule().fill(t.surface2)) } }
                    } else {
                        Pill(text: String(localized: "Apagar cifra"), selected: false) { deleting = true }
                    }
                }
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 10)
    }

    // MARK: actions

    private func updateCols(_ width: CGFloat) {
        let w = monoCharWidth(CGFloat(settings.fontSize))
        let c = max(12, Int((width - 32) / max(1, w)))
        if c != cols { cols = c }
    }

    private func load(force: Bool) async {
        error = nil
        if !loaded {
            prefs = model.store.prefs(shown.id)
            if let s = startSection, current == nil { prefs.section = s }
            userVersions = model.store.userVersions(shown.id)
            fav = model.store.isFav("song", shown.id)
            loaded = true
            // Read last on another site than the preferred one: this runs again for that one.
            if !shown.isLocal, startSection == nil || current != nil,
               let last = model.store.site(shown.id), last != wantedSite {
                site = last
                return
            }
        }
        otherNote = nil
        let wantUg = wantedSite == "ug"
        let wantsOther = !shown.isLocal && ownUg != wantUg
        let known = model.store.sheet(shown.url)
        var sheet: Sheet?
        if wantsOther {
            await lookOther(title: known?.title ?? shown.title, artist: known?.artist ?? shown.artist)
            if let u = otherURL {
                switching = true
                sheet = try? await sheetAt(u, force: force, title: known?.title ?? shown.title, artist: known?.artist ?? shown.artist)
                switching = false
                let site = wantUg ? "Ultimate Guitar" : "Cifra Club"
                if sheet == nil { otherNote = String(localized: "Não consegui abrir no \(site). Mostrando a outra fonte.") }
            }
        }
        if sheet == nil {
            if shown.isLocal && known == nil { error = String(localized: "Cifra não encontrada."); return }
            do {
                var own = try await sheetAt(shown.url, force: force && !shown.isLocal, title: shown.title, artist: shown.artist)
                let label = ownUg ? Source.ccLabel : Source.ugLabel
                if let u = otherURL, !own.versions.contains(where: { $0.label == label }) {
                    own.versions.append(Version(label: label, url: u))
                    model.store.saveSheet(own)
                }
                sheet = own
            } catch {
                // Cifra Club's page did not open (timed out, no connection, or the site holding
                // this one back for a while): the song's Ultimate Guitar sheet instead of an error,
                // the one saved meanwhile or looked up now. Cifra Club's is still downloaded later.
                var ug: Sheet? = nil
                if !ownUg && !shown.isLocal {
                    ug = model.store.otherSheetFor(shown.id, except: shown.url)
                    if ug == nil {
                        await lookOther(title: known?.title ?? shown.title, artist: known?.artist ?? shown.artist)
                        if let u = otherURL { ug = try? await sheetAt(u, force: false, title: shown.title, artist: shown.artist) }
                    }
                }
                guard let ug else {
                    self.error = error.localizedDescription
                    return
                }
                otherNote = Source.ccBlocked
                    ? String(localized: "O Cifra Club está recusando pedidos por alguns minutos: mostrando a cifra do Ultimate Guitar. A do Cifra Club é salva depois.")
                    : { let site = "Cifra Club"; return String(localized: "Não consegui abrir no \(site). Mostrando a outra fonte.") }()
                sheet = ug
            }
        }
        guard let s = sheet, wantedSite == (wantUg ? "ug" : "cifraclub") else { return }
        if force || main?.url != s.url {
            extra = [:]; failed = []; bassSheet = nil; bassMissing = false; ugChecked = false
            if !picked { selected = 0 }
        }
        main = s
        let ref = SongRef(id: shown.id, title: s.title.isEmpty ? shown.title : s.title, artist: s.artist.isEmpty ? shown.artist : s.artist)
        model.store.touchRecent(ref)
        model.store.savePrefs(shown.id, prefs)
        if !shown.isLocal, Source.isUg(s.url) == wantUg { model.store.saveSite(shown.id, wantUg ? "ug" : "cifraclub") }
        model.store.updateSongMeta(shown.id, title: ref.title, artist: ref.artist)
        // A sheet saved by an older version of the app: read the page again quietly, keep the old one offline.
        if !force, !shown.isLocal, model.store.isStale(s.url),
           let fresh = try? await sheetAt(s.url, force: true, title: s.title, artist: s.artist), main?.url == fresh.url {
            main = fresh
        }
    }

    /// A sheet from the database, or downloaded (always, when `force`).
    private func sheetAt(_ url: String, force: Bool, title: String, artist: String) async throws -> Sheet {
        if !force, let s = model.store.sheet(url) { return s }
        // The page does not name what was found for it before (the other site, Ultimate Guitar's versions): keep it.
        let s = Source.keepFound(try await Source.fetchSheet(url, songId: shown.id, title: title, artist: artist), old: model.store.sheet(url))
        model.store.saveSheet(s)
        return s
    }

    /// Looks for the song on the other site once, and keeps the answer with its own sheet when that is saved.
    private func lookOther(title: String, artist: String) async {
        if otherLooked || shown.isLocal || title.isEmpty { return }
        let label = ownUg ? Source.ccLabel : Source.ugLabel
        let cur = model.store.sheet(shown.url)
        if let u = cur?.versions.first(where: { $0.label == label })?.url {
            otherURL = u
        } else if let u = try? await Source.counterpart(artist: artist, title: title, ug: !ownUg) {
            otherURL = u
            if var c = cur {
                c.versions.append(Version(label: label, url: u))
                model.store.saveSheet(c)
            }
        }
        otherLooked = true
    }

    private func loadBass() async {
        // Looked for as the song opens, since bass is offered only when the song has a bass version.
        guard let m = main, bassSheet == nil, !bassMissing else { return }
        // Wait for an Ultimate Guitar song's versions: its bass tab is one of them.
        if Source.isUg(m.url) && !ugChecked { return }
        let url = m.versions.first(where: SongView.isBassVersion)?.url ?? (m.url.hasPrefix(siteURL) ? Source.bassURL(m.url) : nil)
        guard let url else { bassMissing = true; return }
        if let s = model.store.sheet(url) { bassSheet = s; return }
        let s = try? await Source.fetchSheet(url, songId: shown.id, title: m.title, artist: m.artist, version: true)
        guard main?.url == m.url else { return }
        if let s {
            model.store.saveSheet(s)
            bassSheet = s
        } else {
            bassMissing = true
        }
    }

    /// Cifra Club does not link a song's acoustic version on its page: ask for
    /// it once, and keep it with the song's other versions when it exists.
    private func findAcoustic() async {
        guard let m = main, m.url.hasPrefix(siteURL), !m.versions.contains(where: SongView.isAcousticVersion) else { return }
        let url = Source.acousticURL(m.url)
        var found = model.store.sheet(url)
        if found == nil, let s = try? await Source.fetchSheet(url, songId: shown.id, title: m.title, artist: m.artist, version: true) {
            model.store.saveSheet(s)
            found = s
        }
        guard let s = found, main?.url == m.url else { return }
        extra[url] = s
        var known = m
        known.versions.append(Version(label: "Acústica", url: url))
        model.store.saveSheet(known)
        main = known
    }

    /// Ultimate Guitar: the song's other sheets (chords, tab, bass) come from the
    /// site's search; looked up once and kept with the sheet.
    private func findUgVersions() async {
        guard let m = main, !ugChecked else { return }
        // Looked up once per run while the song lacks one of its kinds (a bass tab most often).
        let own = Source.ugKind(m.url)
        let missing = ["chords", "tab", "bass"].filter { k in k != own && !m.versions.contains(where: { Source.isUg($0.url) && Source.ugKind($0.url) == k }) }
        if !Source.isUg(m.url) || missing.isEmpty || Source.ugVersionsLooked(m.url) { ugChecked = true; return }
        let found = await Source.ugVersions(m)
        // The sheet may have been read again meanwhile (the other site's link added): add to the current one.
        guard let now = main, now.url == m.url else { return }
        let new = found.filter { v in !now.versions.contains(where: { $0.url == v.url }) }
        if !new.isEmpty {
            var known = now
            known.versions += new
            model.store.saveSheet(known)
            main = known
        }
        ugChecked = true
    }

    /// The song opens on the version last used, once that version is known.
    private func restoreSection() {
        guard !picked, !prefs.section.isEmpty,
              let i = sections.firstIndex(where: { $0.label == prefs.section }) else { return }
        selected = i
    }

    private func loadSection() async {
        guard let m = base, let url = section?.url, url != m.url, extra[url] == nil, !failed.contains(url) else { return }
        if let s = model.store.sheet(url) { extra[url] = s; return }
        if let s = try? await Source.fetchSheet(url, songId: shown.id, title: m.title, artist: m.artist, version: true) {
            model.store.saveSheet(s)
            extra[url] = s
        } else {
            failed.insert(url)
        }
    }

    private func render() async {
        guard let s = source else { return }
        let (text, key) = (s.text, s.key)
        let (tr, simp, view, tabs, acc, c) = (prefs.transpose - capo + tuningShift, prefs.simplify || (derived && section?.simplified == true), section?.view ?? 0, showTabs, settings.accidentals, cols)
        let r = await Task.detached {
            Rendered.parse(Core.render(text, key: key, transpose: tr, simplify: simp, view: view, showTabs: tabs, accidentals: acc, cols: c))
        }.value
        rendered = r
    }

    private func switchTo(_ s: SongRef) {
        auto = false
        main = nil
        flags = nil
        selected = 0
        picked = false
        extra = [:]
        failed = []
        rendered = Rendered()
        loaded = false
        site = nil
        bassSheet = nil
        bassMissing = false
        ugChecked = false
        otherURL = nil
        otherLooked = false
        otherNote = nil
        userVersions = []
        showBars()
        current = s
    }

    /// Continuous linear scroll, one line per step, at `speed` (same scale as Android).
    private func autoscroll(_ proxy: ScrollViewProxy) async {
        guard auto, !rendered.lines.isEmpty else { return }
        var line = visible.filter { $0 >= 0 }.min() ?? 0
        while auto && !Task.isCancelled {
            // Even growth up to 10; faster above it, up to 20 lines a second (tablature).
            let sp = Double(min(40, max(1, prefs.speed)))
            let perLine = 1.0 / (sp <= 10 ? sp * 0.045 : 0.45 * pow(20.0 / 0.45, (sp - 10) / 30))
            line += 1
            if line >= rendered.lines.count { auto = false; break }
            withAnimation(.linear(duration: perLine)) { proxy.scrollTo(line, anchor: .top) }
            try? await Task.sleep(nanoseconds: UInt64(perLine * 1_000_000_000))
        }
    }

    private func page(_ proxy: ScrollViewProxy, _ dir: Int) {
        let vis = visible.filter { $0 >= 0 }
        guard let lo = vis.min(), let hi = vis.max() else { return }
        let step = max(1, Int(Double(hi - lo) * 0.8))
        let target = max(0, min(rendered.lines.count - 1, (dir > 0 ? lo : lo) + dir * step))
        withAnimation(.easeInOut(duration: 0.25)) { proxy.scrollTo(target, anchor: .top) }
    }

    private func keepAwake(_ on: Bool) {
        #if os(iOS)
        UIApplication.shared.isIdleTimerDisabled = on
        #else
        if on {
            SongView.activity = ProcessInfo.processInfo.beginActivity(options: [.idleDisplaySleepDisabled], reason: "Lendo uma cifra")
        } else if let a = SongView.activity {
            ProcessInfo.processInfo.endActivity(a)
            SongView.activity = nil
        }
        #endif
    }

    #if os(macOS)
    private static var activity: NSObjectProtocol?
    #endif
}

/// The title and the tabs leave with the reader's own bars.
private struct SystemBars: ViewModifier {
    var hidden: Bool

    func body(content: Content) -> some View {
        #if os(iOS)
        content.toolbar(hidden ? .hidden : .automatic, for: .navigationBar, .tabBar)
        #else
        content
        #endif
    }
}

private struct ChordName: Identifiable {
    var name: String
    var id: String { name }
}

/// Page turner keys (Bluetooth pedals send these): Page Down/Up, arrows, space.
private struct PageKeys: ViewModifier {
    var onPage: (Int) -> Void
    var onToggle: () -> Void

    func body(content: Content) -> some View {
        if #available(iOS 17.0, macOS 14.0, *) {
            content
                .focusable()
                .focusEffectDisabled()
                .onKeyPress(keys: [.pageDown, .downArrow, .rightArrow, .space]) { _ in onPage(1); return .handled }
                .onKeyPress(keys: [.pageUp, .upArrow, .leftArrow]) { _ in onPage(-1); return .handled }
                .onKeyPress(keys: [.return]) { _ in onToggle(); return .handled }
        } else {
            content
        }
    }
}

// MARK: - Chord diagram

/// Guitar chord box: strings vertical (low E on the left), 5 frets.
struct ChordDiagramView: View {
    var name: String
    var width: CGFloat = 64
    var leftHanded = false
    /// "guitar", "bass", "ukulele" or "cavaquinho".
    var instrument = "guitar"
    /// Which of the chord's diagrams (0 = the usual one).
    var variant = 0
    @Environment(\.reading) private var t

    var body: some View {
        let shape = ChordShape.pick(name, instrument: instrument, variant: variant)
        VStack(spacing: 2) {
            Text(name).font(.system(size: width / 4.6, weight: .bold)).foregroundColor(t.chord).lineLimit(1)
            Canvas { ctx, size in
                let w = size.width, h = size.height
                let left = w * 0.16, right = w * 0.9, top = h * 0.16, bottom = h * 0.97
                let n = max(2, shape?.frets.count ?? 6)
                let sx = (right - left) / CGFloat(n - 1), fy = (bottom - top) / 5
                let lineColor = t.text.opacity(0.55)
                guard let shape else {
                    ctx.draw(Text(verbatim: "?").foregroundColor(t.muted), at: CGPoint(x: w / 2, y: h / 2))
                    return
                }
                let fretted = shape.frets.filter { $0 > 0 }
                let maxF = fretted.max() ?? 0
                let base = maxF <= 5 ? 1 : (fretted.min() ?? 1)
                func x(_ s: Int) -> CGFloat { leftHanded ? right - CGFloat(s) * sx : left + CGFloat(s) * sx }
                for f in 0...5 {
                    let y = top + CGFloat(f) * fy
                    var p = Path(); p.move(to: CGPoint(x: left, y: y)); p.addLine(to: CGPoint(x: right, y: y))
                    ctx.stroke(p, with: .color(lineColor), lineWidth: f == 0 && base == 1 ? w * 0.045 : w * 0.012)
                }
                for s in 0..<n {
                    var p = Path(); p.move(to: CGPoint(x: x(s), y: top)); p.addLine(to: CGPoint(x: x(s), y: bottom))
                    ctx.stroke(p, with: .color(lineColor), lineWidth: w * (0.01 + CGFloat(n - 1 - s) * 0.003))
                }
                if base > 1 {
                    ctx.draw(Text(String(localized: "\(base)ª")).font(.system(size: w / 7.5)).foregroundColor(t.muted), at: CGPoint(x: w * 0.06, y: top + fy * 0.5))
                }
                let r = sx * 0.36
                if shape.barre > 0 {
                    let y = top + (CGFloat(shape.barre - base) + 0.5) * fy
                    let x1 = x(shape.barreFrom), x2 = x(n - 1)
                    let rect = CGRect(x: min(x1, x2) - r, y: y - r, width: abs(x2 - x1) + 2 * r, height: 2 * r)
                    ctx.fill(Path(roundedRect: rect, cornerRadius: r), with: .color(t.chord))
                }
                for (s, f) in shape.frets.enumerated() {
                    let cx = x(s)
                    if f < 0 {
                        let m = r * 0.7, y = top - fy * 0.45
                        var p = Path()
                        p.move(to: CGPoint(x: cx - m, y: y - m)); p.addLine(to: CGPoint(x: cx + m, y: y + m))
                        p.move(to: CGPoint(x: cx - m, y: y + m)); p.addLine(to: CGPoint(x: cx + m, y: y - m))
                        ctx.stroke(p, with: .color(t.muted), lineWidth: w * 0.02)
                    } else if f == 0 {
                        let c = CGPoint(x: cx, y: top - fy * 0.45)
                        ctx.stroke(Path(ellipseIn: CGRect(x: c.x - r * 0.7, y: c.y - r * 0.7, width: r * 1.4, height: r * 1.4)), with: .color(t.muted), lineWidth: w * 0.018)
                    } else if shape.root >= 0 && s != shape.root {
                        let c = CGPoint(x: cx, y: top + (CGFloat(f - base) + 0.5) * fy)
                        ctx.stroke(Path(ellipseIn: CGRect(x: c.x - r * 0.85, y: c.y - r * 0.85, width: r * 1.7, height: r * 1.7)), with: .color(t.chord), lineWidth: w * 0.03)
                    } else if f != shape.barre || s < shape.barreFrom {
                        let c = CGPoint(x: cx, y: top + (CGFloat(f - base) + 0.5) * fy)
                        ctx.fill(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r)), with: .color(t.chord))
                    }
                }
            }
            .frame(width: width, height: width * 1.15)
        }
    }
}
