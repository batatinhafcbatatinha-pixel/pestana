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
    let known = ["Principal", "Simplificada", "Solos", "Riffs", "Acústica", "Cifra", "Tab", "Baixo", "Lead sheet"]
    if let k = known.first(where: { $0.lowercased() == label.lowercased() }) { return loc(k) }
    if label.lowercased().hasPrefix("versão "), let n = Int(label.dropFirst(7)) { return String(localized: "Versão \(n)") }
    return label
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
    /// Its sheets on every site, when it comes out of a search.
    var matches: [SongRef] = []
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
    /// The sheet of the song being read, when not its own: another site's, another recording's.
    @State private var ref: SongRef?
    /// It was not chosen now: the one last used, or on the site preferred. When it does not open, the song's own does.
    @State private var restored = false
    /// What is open only stands for a sheet that did not open: not kept as the one last used.
    @State private var standing = false
    @State private var stoodIn = false
    /// The sheet being read, with the name its site gives it.
    @State private var named: SongRef?
    /// The song's other sheets, on any site.
    @State private var found: [SongRef] = []
    @State private var recordings: [[Transcription]] = []
    /// The sheet `prefs` are of: each one keeps its own key and capo.
    @State private var prefsFor = ""
    /// The page's "Mais" was read, or does not open.
    @State private var menuLooked = Set<String>()
    @State private var discovering = false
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
    @State private var bassTried: String?
    /// The main sheet has chords (ukulele, cavaquinho): on bass the base is a tab.
    @State private var mainChords = false
    /// What Songsterr's tab has (solos), for its chords.
    @State private var tabFlags: Rendered?
    @ObservedObject var checks = SiteChecks.shared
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
    private var here: SongRef { ref ?? shown }
    private var original: Transcription { Transcription.of(named?.id == here.id ? named! : here) }
    /// The song as lists and favorites name it.
    private var listed: SongRef {
        if let n = named, n.id == shown.id { return SongRef(id: shown.id, title: n.title, artist: n.artist) }
        return SongRef(id: shown.id, title: shown.title.isEmpty ? main?.title ?? "" : shown.title,
                       artist: shown.artist.isEmpty ? main?.artist ?? "" : shown.artist)
    }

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

    /// Ukulele and cavaquinho read a song's chords: a guitar's tablature (solos, riffs, tabs) is not theirs.
    private var chordsView: Bool { ["ukulele", "cavaquinho"].contains(instrument) }

    /// What this song does not have: bass without a bass version, ukulele and cavaquinho without chords.
    private var missingInstruments: Set<String> {
        var out = Set<String>()
        if bassSheet == nil && (bassMissing || (main != nil && bassAddress == nil)) { out.insert("bass") }
        if main != nil && !mainChords { out.formUnion(["ukulele", "cavaquinho"]) }
        return out
    }

    /// The artist's Cifra Club address, for the artist page: its own, or that of the song's sheet there.
    private var ccArtist: String {
        if here.isLocal { return "" }
        if original.source == .cifraClub { return here.artistSlug }
        return found.first { $0.sheetSource == .cifraClub && original.sameSong(Transcription.of($0)) }?.artistSlug ?? ""
    }

    // MARK: sites and recordings

    /// Other sheets its page and the person's own links name, which are not versions of this recording.
    private var linked: [SongRef] {
        let o = original
        let pages = (main?.versions ?? []).filter { !o.hasVariant($0.url, label: $0.label) }.map { v -> SongRef in
            var r = SongRef.fromLink(v.url, title: o.info.baseTitle, artist: o.ref.artist)
            // The same song on another site, as kept by older versions of the app.
            if Source.isOtherSite(v) { return r }
            r.edition = v.label + " " + Source.versionNameOfLink(v.url)
            r.variantLabel = v.label
            return r
        }
        return pages + userVersions.filter { !o.hasVariant($0.url, label: $0.label) }.map { v -> SongRef in
            var r = SongRef.fromLink(v.url, title: v.title, artist: v.artist)
            r.variantLabel = v.label
            return r
        }
    }

    private struct RecordingsKey: Equatable {
        var here: SongRef
        var named: SongRef?
        var found: [SongRef]
        var versions: [Version]
        var user: [String]
    }

    private var recordingsKey: RecordingsKey {
        RecordingsKey(here: here, named: named, found: found, versions: main?.versions ?? [], user: userVersions.map(\.url))
    }

    private func groupRecordings() {
        let o = original, links = linked
        let ids = Set(links.map(\.id))
        recordings = Transcriptions.recordings([o.ref] + (found + links).filter { ids.contains($0.id) || o.sameSong(Transcription.of($0)) })
    }

    /// The first one is the recording being read.
    private var allRecordings: [[Transcription]] {
        recordings.first?.first?.ref.id == here.id ? recordings : [[original]]
    }

    /// The recordings of the song on this site.
    private var siteRecordings: [[Transcription]] {
        let source = original.source
        return allRecordings.map { $0.filter { $0.source == source } }.filter { !$0.isEmpty }
    }

    private static let siteChoices = SheetSource.providers.map { ($0.rawValue, $0.label) }

    private var recordingChoices: [(String, String)] {
        let groups = siteRecordings
        let labels = Transcriptions.numbered(groups.map { $0[0].recordingLabel })
        return groups.indices.map { (groups[$0][0].ref.id, labels[$0]) }
    }

    private static func isLead(_ item: Transcription) -> Bool {
        Songsterr.parse(item.ref.url)?.lead == true || item.ref.variantLabel.lowercased() == "lead sheet"
    }

    private static func transcriptionLabel(_ item: Transcription) -> String {
        var parts: [String] = []
        if !item.ref.variantLabel.isEmpty { parts.append(versionTitle(item.ref.variantLabel)) }
        if !item.scopeLabel.isEmpty && !parts.contains(item.scopeLabel) { parts.append(item.scopeLabel) }
        if item.info.acousticArrangement { parts.append(String(localized: "Arranjo acústico")) }
        if !parts.isEmpty { return parts.joined(separator: " · ") }
        if item.info.kind == .unknown, item.ref.title.hasPrefix(item.info.baseTitle) {
            let rest = item.ref.title.dropFirst(item.info.baseTitle.count).trimmingCharacters(in: CharacterSet(charactersIn: " -–—()[]"))
            if !rest.isEmpty { return versionTitle(rest) }
        }
        return loc("Principal")
    }

    /// The recording's sheets offered as versions. On bass, the guitar's own (tabs, a solo)
    /// are not: they would open the same bass tab.
    private var variants: [Transcription] {
        let all = (siteRecordings.first ?? [original]).sorted { $0.ref.id < $1.ref.id }
        guard usingBass else { return all }
        let some = all.filter { v in
            if Source.isUg(v.ref.url) { return v.isPlain || (Source.ugKind(v.ref.url) == "bass" && v.ref.url != base?.url) }
            return v.info.scope != .solo || v.ref.id == here.id
        }
        return some.isEmpty ? [original] : some
    }

    /// Where the song's bass tab is; "" while an Ultimate Guitar song's versions (it is one of them) are on their way.
    private var bassAddress: String? {
        guard let m = main else { return nil }
        if Source.isUg(m.url) && Source.ugKind(m.url) == "bass" { return m.url }
        if Songsterr.parse(m.url)?.kind == .bass { return m.url }
        if Source.isUg(m.url) && !ugChecked { return "" }
        let o = original
        if let v = m.versions.first(where: { v in
            SongView.isBassVersion(v) && (o.hasVariant(v.url, label: v.label) ||
                (o.source == .ultimateGuitar && o.info.kind == .unknown && Source.isUg(v.url)))
        }) { return v.url }
        if o.source == .ultimateGuitar {
            // The best voted of the bass tabs the search found.
            return found.first { f in
                guard Source.isUg(f.url), Source.ugKind(f.url) == "bass" else { return false }
                let c = Transcription.of(f)
                return o.sameSong(c) && c.info.kind == o.info.kind && c.info.scope == .full
            }?.url
        }
        return o.source == .cifraClub && Source.isMainSheet(m.url) ? Source.bassURL(m.url) : nil
    }

    /// Songsterr: the solo guitar's tab, when the song has one of its own.
    private var soloTab: String? {
        guard let b = base, let k = Songsterr.parse(b.url)?.kind, k != .bass else { return nil }
        return b.versions.first { $0.label == Songsterr.tabSolo }?.url
    }

    /// Songsterr's main sheet is its chords; the solos are in its tab.
    private var solosTab: String? {
        if let s = soloTab { return s }
        guard let b = base, Songsterr.parse(b.url)?.kind == .chords else { return nil }
        return b.versions.first { $0.label == "Tab" }?.url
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
        // Songsterr's bass tab; its lead sheet is a version of the bass one, offered in bass mode.
        if Songsterr.isSongsterr(v.url) { return Songsterr.parse(v.url).map { $0.kind == .bass && !$0.lead } ?? false }
        return v.label.lowercased().contains("baixo") || v.url.contains("baixo") || v.url.contains("bass")
    }

    /// Tablature, not chords: Ultimate Guitar's tab, Songsterr's tab and lead sheet.
    private static func isTabVersion(_ v: Version) -> Bool {
        if Source.isUg(v.url) { return Source.ugKind(v.url) == "tab" }
        if Songsterr.isSongsterr(v.url) { return Songsterr.parse(v.url)?.kind != .chords }
        let l = v.label.lowercased()
        return l == "tab" || l == "lead sheet" || l.hasPrefix("tab (")
    }

    private var sections: [SheetSection] {
        guard let m = base else { return [] }
        let o = original
        let own = m.versions.filter { o.hasVariant($0.url, label: $0.label) && !Source.isOtherSite($0) }
        var out = [SheetSection(label: "Principal", url: m.url, view: 0)]
        // Only when the song has one ("Simplificar acordes" covers the rest).
        let simp = own.first { $0.label.lowercased() == "simplificada" || $0.url.hasSuffix("/simplificada.html") }
            ?? own.first { $0.label.lowercased().contains("simplif") }
        if let simp { out.append(SheetSection(label: "Simplificada", url: simp.url, view: 0, simplified: true, fallback: true)) }
        if !chordsView {
            // The solo guitar's solos before those of the guitar shown (Songsterr's rhythm one plays along under them).
            let tabSolos = tabFlags?.hasSolos == true
            if let u = soloTab, tabSolos { out.append(SheetSection(label: "Solos", url: u, view: 2)) }
            else if flags?.hasSolos == true { out.append(SheetSection(label: "Solos", url: m.url, view: 2)) }
            else if let u = solosTab, tabSolos { out.append(SheetSection(label: "Solos", url: u, view: 2)) }
            if flags?.hasRiffs == true { out.append(SheetSection(label: "Riffs", url: m.url, view: 3)) }
        }
        for v in own where v.url != simp?.url && v.label.lowercased() != "principal" && !SongView.isBassVersion(v) && !(chordsView && SongView.isTabVersion(v)) {
            out.append(SheetSection(label: v.label.prefix(1).uppercased() + v.label.dropFirst(), url: v.url, view: 0))
        }
        for v in userVersions where o.hasVariant(v.url, label: v.label) && !out.contains(where: { $0.url == v.url || $0.label == v.label }) {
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

    /// A bass version is mostly tablature: keep it visible there; so is a sheet that is
    /// only tablature (a tab, a lead sheet), which would show nothing without it.
    private var showTabs: Bool {
        if chordsView { return false }
        let tabSheet = source.map { SongView.isTabVersion(Version(label: "", url: $0.url)) } ?? false
        return settings.showTabs || ((usingBass || tabSheet) && (section?.view ?? 0) == 0)
    }

    private var renderKey: String {
        "\(source?.url ?? "")|\(source?.text.count ?? 0)|\(prefs.transpose - capo + tuningShift)|\(prefs.simplify || (derived && section?.simplified == true))|\(section?.view ?? 0)|\(derived)|\(showTabs)|\(settings.accidentals)|\(cols)"
    }

    // MARK: body

    // In three parts: one chain of all of it is too much for the compiler.
    var body: some View {
        following
        .onChange(of: prefs) { if prefsFor == here.id { model.store.savePrefs(here.id, $0) } }
        .onAppear { keepAwake(settings.keepScreenOn); showBars() }
        .onDisappear { keepAwake(false); auto = false }
        // A sheet typed by hand cannot be downloaded again.
        .alert("Apagar \"\(listed.title)\"?", isPresented: $deleting) {
            Button("Apagar", role: .destructive) { model.store.deleteSong(shown.id); model.changed(); dismiss() }
            Button("Cancelar", role: .cancel) {}
        }
        .sheet(isPresented: $addToList) { AddToPlaylistSheet(song: listed) }
        .sheet(item: Binding(get: { chordPopup.map { ChordName(name: $0) } }, set: { chordPopup = $0?.name })) { chordCard($0) }
    }

    /// The page, with what it looks up as the song and its sheet change.
    private var following: some View {
        reader
        .task(id: "\(shown.id)|\(here.id)") { await load(force: false) }
        .task(id: "\(main?.url ?? "")|\(named?.id ?? "")") { await findReferences() }
        .task(id: recordingsKey) { groupRecordings() }
        .task(id: main?.url) { await findUgVersions() }
        .task(id: "\(main?.url ?? "")|\(bassAddress ?? "-")") { await loadBass() }
        .task(id: "\(main?.url ?? "")|\(main?.versions.count ?? 0)|\(bassSheet != nil || bassMissing)") { await findAcoustic() }
        .task(id: solosTab) { await loadSolosTab() }
        .task(id: main?.url) {
            guard let m = main else { return }
            mainChords = await SongView.facts(m).hasChords
        }
        .task(id: base?.url) {
            guard let m = base else { return }
            flags = await SongView.facts(m)
        }
        .task(id: section?.url) { await loadSection() }
        .task(id: renderKey) { await render() }
        .onChange(of: bass) { _ in selected = 0; restoreSection() }
        // The versions show up one by one (solos and riffs once read, the acoustic one once found).
        .onChange(of: sections.map(\.label)) { _ in restoreSection() }
        // A site's check passed (SiteCheck.swift): the sheet it kept from opening is asked again.
        .onChange(of: checks.passed) { _ in
            if error != nil && main == nil { Task { await load(force: true) } }
        }
    }

    /// What a sheet has: chords, solos, riffs.
    private static func facts(_ s: Sheet) async -> Rendered {
        let (text, key) = (s.text, s.key)
        return await Task.detached {
            Rendered.parse(Core.render(text, key: key, transpose: 0, simplify: false, view: 0, showTabs: true, accidentals: 0, cols: 1000))
        }.value
    }

    private var reader: some View {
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
        .navigationTitle(main?.title ?? here.title)
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                FavButton(on: fav) {
                    fav = model.toggleFav(song: listed)
                }
            }
        }
    }

    private func chordCard(_ c: ChordName) -> some View {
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

    private var topBar: some View {
        VStack(spacing: 0) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    if !shown.isLocal {
                        // The three sites, always: the song may be found on any of them, in this recording or in another one.
                        SelectChip(options: SongView.siteChoices, value: SheetSource.providers.contains(original.source) ? original.source.rawValue : SheetSource.cifraClub.rawValue) { v in
                            Task { await chooseSite(v) }
                        }
                    }
                    // Bass picked and its page on its way: shown as picked meanwhile.
                    SelectChip(options: instruments, value: wantBass && !bassMissing ? "bass" : instrument, missing: missingInstruments) { settings.instrument = $0 }
                    // One recording only: nothing to choose.
                    if !shown.isLocal && siteRecordings.count > 1 {
                        SelectChip(options: recordingChoices, value: siteRecordings[0][0].ref.id) { chooseRecording($0) }
                    }
                    if switching { ProgressView().controlSize(.small) }
                }
                .padding(.horizontal, 16).padding(.top, 6)
            }
            if !sections.isEmpty || variants.count > 1 {
                versionsRow
                Divider().overlay(t.line)
            }
        }
    }

    private func pickSection(_ i: Int) {
        let all = sections
        guard all.indices.contains(i) else { return }
        selected = i
        picked = true
        prefs.section = i == 0 ? "" : all[i].label
    }

    /// The one "Principal" stands for.
    private func mainItem(_ all: [Transcription]) -> Transcription {
        let whole = all.filter { $0.info.scope == .full }
        if let v = all.first(where: { $0.ref.id == here.id && $0.isPlain }) { return v }
        if let v = all.first(where: { $0.isPlain }) { return v }
        if let v = whole.first(where: { $0.ref.variantLabel == "Cifra" }) { return v }
        if let v = whole.first(where: { $0.ref.variantLabel == "Tab" }) { return v }
        return whole.first { !SongView.isLead($0) } ?? original
    }

    /// Main, simplified, solos, riffs and lead sheet have a button, when the song has them; the rest is under "Mais...".
    private var versionsRow: some View {
        let all = variants, secs = sections, id = here.id
        let main = mainItem(all)
        let songsterr = original.source == .songsterr
        func index(_ test: (SheetSection) -> Bool) -> Int? { secs.indices.dropFirst().first { test(secs[$0]) } }
        let lead = index { songsterr && Songsterr.parse($0.url ?? "")?.lead == true }
        let simple = index(\.simplified)
        let solos = index { $0.view == 2 }
        let riffs = index { $0.view == 3 }
        let leadItem = all.first { songsterr && $0.ref.id != main.ref.id && SongView.isLead($0) }
        // No solos in the sheet: a solo-only transcription stands for them.
        let soloItem = solos != nil || usingBass ? nil
            : all.first { $0.ref.id != main.ref.id && $0.ref.id != leadItem?.ref.id && $0.info.scope == .solo }
        // On bass the main one is what a guitar sheet left open shows too.
        let own = main.ref.id == id || (usingBass && !all.contains { $0.ref.id == id })
        let buttons = Set([main.ref.id, leadItem?.ref.id, soloItem?.ref.id].compactMap { $0 })
        let labels = Transcriptions.numbered(all.map(SongView.transcriptionLabel))
        var rest: [VersionChoice] = []
        for (i, item) in all.enumerated() where !buttons.contains(item.ref.id) {
            let mine = item.ref.id == id
            rest.append(VersionChoice(id: item.ref.id, label: labels[i], active: mine && selected == 0) { if mine { pickSection(0) } else { openSheet(item.ref) } })
        }
        for i in secs.indices.dropFirst() where ![lead, simple, solos, riffs].contains(i) {
            rest.append(VersionChoice(id: "section:\(i)", label: versionTitle(secs[i].label), active: selected == i) { pickSection(i) })
        }
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Pill(text: loc("Principal"), selected: own && selected == 0) { if own { pickSection(0) } else { openSheet(main.ref) } }
                if let i = simple { Pill(text: loc("Simplificada"), selected: selected == i) { pickSection(i) } }
                if let i = solos {
                    Pill(text: loc("Solos"), selected: selected == i) { pickSection(i) }
                } else if let item = soloItem {
                    Pill(text: loc("Solos"), selected: item.ref.id == id && selected == 0) { if item.ref.id == id { pickSection(0) } else { openSheet(item.ref) } }
                }
                if let i = riffs { Pill(text: loc("Riffs"), selected: selected == i) { pickSection(i) } }
                if let i = lead {
                    Pill(text: loc("Lead sheet"), selected: selected == i) { pickSection(i) }
                } else if let item = leadItem {
                    Pill(text: loc("Lead sheet"), selected: item.ref.id == id && selected == 0) { if item.ref.id == id { pickSection(0) } else { openSheet(item.ref) } }
                }
                VersionMenu(choices: rest, discover: canDiscover, loading: discovering) { Task { await discover() } }
            }
            .padding(.horizontal, 16).padding(.vertical, 6)
        }
    }

    /// The song's Cifra Club page may name more versions under its "Mais".
    private var canDiscover: Bool {
        guard let m = main, original.source == .cifraClub, !usingBass, Source.isMainSheet(m.url) else { return false }
        return !menuLooked.contains(m.url) && !m.versions.contains(where: \.fromMenu)
    }

    private func discover() async {
        guard let url = main?.url, !discovering else { return }
        discovering = true
        defer { discovering = false }
        guard let links = await WebFetcher.versions(url) else {
            model.say(String(localized: "Sem conexão com a busca."))
            return
        }
        menuLooked.insert(url)
        if links.isEmpty { model.say(String(localized: "Nada aqui")); return }
        guard var now = main, now.url == url else { return }
        now.versions = links + now.versions.filter { v in !links.contains { $0.url == v.url } }
        model.store.saveSheet(now)
        main = now
    }

    // MARK: choosing another sheet

    /// Reads the song on another of its sheets.
    private func openSheet(_ next: SongRef, adding more: [SongRef] = []) {
        guard next.id != here.id else { return }
        found = Transcriptions.distinct(more + found + linked + [original.ref])
        clearSheet()
        otherNote = nil
        restored = false
        standing = false
        stoodIn = false
        ref = next
    }

    private func chooseRecording(_ id: String) {
        guard let group = siteRecordings.first(where: { $0[0].ref.id == id }) else { return }
        openSheet((group.first(where: \.isPlain) ?? group.first { $0.info.scope == .full } ?? group[0]).ref)
    }

    private func chooseSite(_ key: String) async {
        guard let target = SheetSource(rawValue: key), target != original.source else { return }
        let o = original
        var choices = allRecordings[0].filter { $0.source == target }
        if choices.isEmpty { choices = allRecordings.flatMap { $0 }.filter { $0.source == target } }
        if let c = choices.first(where: { $0.info.scope == o.info.scope && $0.info.acousticArrangement == o.info.acousticArrangement }) ?? choices.first {
            settings.source = key
            openSheet(c.ref)
            return
        }
        switching = true
        defer { switching = false }
        let pages = await Catalog.page("\(o.ref.artist) \(o.info.baseTitle)", on: [target])
        guard here.id == o.ref.id else { return }
        let hits = Catalog.matches(of: o, in: pages)
        let options = hits.map(Transcription.of)
        guard let next = options.first(where: { o.confirmedMatch($0) })
                ?? options.first(where: { $0.info.kind == .unknown && $0.info.scope == .full }) ?? options.first else {
            let site: Source.Site = target == .songsterr ? .songsterr : target == .ultimateGuitar ? .ug : .search
            // Its check is on the screen: nothing else to say.
            if checks.waiting(site) { checks.offer(site); return }
            model.say(!pages.isEmpty ? String(localized: "Cifra não encontrada.")
                : Source.refused(site) ? String(localized: "Busca indisponível (\(429))") : String(localized: "Sem conexão com a busca."))
            return
        }
        settings.source = key
        // The live and other recordings found with it are offered next time too.
        model.store.saveReferences(hits)
        openSheet(next.ref, adding: hits)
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
                        if source == nil {
                            if let u = section?.url, failed.contains(u) {
                                EmptyStateView(title: String(localized: "Não deu para abrir"), message: String(localized: "Não consegui abrir a cifra. Verifique a conexão."))
                            } else {
                                ProgressView().padding()
                            }
                        }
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
                        if let u = URL(string: section?.url ?? here.url) { Link(destination: u) { Text("Abrir no site").font(.subheadline).padding(.horizontal, 14).padding(.vertical, 7).background(Capsule().fill(t.surface2)) } }
                    } else {
                        Pill(text: String(localized: "Apagar cifra"), selected: false) { deleting = true }
                    }
                    if let s = source {
                        Pill(text: String(localized: "Copiar para diagnóstico"), selected: false) {
                            SongView.copy(SongView.diagnostic(s))
                            model.say(String(localized: "Texto copiado. Cole na conversa para análise."))
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 10)
    }

    /// The sheet as it came, with the characters that do not show written out.
    private static func diagnostic(_ s: Sheet) -> String {
        var out = "url: \(s.url)\ntom: \(s.key)  capo: \(s.capo)\n"
        out += "versões: " + s.versions.map { "\($0.label) \($0.url)" }.joined(separator: ", ") + "\n---\n"
        for u in s.text.unicodeScalars {
            let kind = u.properties.generalCategory
            let odd = u != "\n" && (u.value < 32 || (0x7f...0xa0).contains(u.value) || kind == .format || (kind == .spaceSeparator && u != " "))
            if odd { out += String(format: "<U+%04X>", u.value) } else { out.unicodeScalars.append(u) }
        }
        return out
    }

    private static func copy(_ text: String) {
        #if canImport(UIKit)
        UIPasteboard.general.string = text
        #else
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
        #endif
    }

    // MARK: actions

    private func updateCols(_ width: CGFloat) {
        let w = monoCharWidth(CGFloat(settings.fontSize))
        let c = max(12, Int((width - 32) / max(1, w)))
        if c != cols { cols = c }
    }

    /// The song's own sheet, or one of a site, that is it whole and in the same recording: what may be opened without asking.
    private static func stands(_ c: SongRef, for own: Transcription) -> Bool {
        if Source.isUg(c.url) && Source.ugKind(c.url) == "bass" { return false }
        if let s = Songsterr.parse(c.url), s.kind == .bass || s.lead { return false }
        let t = Transcription.of(c)
        guard t.info.scope == own.info.scope, t.info.acousticArrangement == own.info.acousticArrangement else { return false }
        return own.confirmedMatch(t) || (own.sameSong(t) && own.info.kind == .unknown && t.info.kind == .unknown)
    }

    /// The song's sheets known on this device.
    private func savedReferences(_ own: Transcription) -> [SongRef] {
        let sheets = model.store.linkedSheets(shown.id)
        let kept = sheets.filter { s in
            Source.isMainSheet(s.url) || Songsterr.parse(s.url).map { $0.kind != .bass && !$0.lead } == true
        }.map { SongRef.fromLink($0.url, title: $0.title, artist: $0.artist) }
        // The same song on the other site, as kept by older versions of the app.
        let links = sheets.flatMap(\.versions).filter(Source.isOtherSite)
            .map { SongRef.fromLink($0.url, title: own.info.baseTitle, artist: own.ref.artist) }
        return model.store.references(own.song) + kept + links
    }

    /// The same song on another site: known already, or searched there. `asked`: the site answered.
    private func sameSong(_ own: Transcription, on site: SheetSource) async -> (ref: SongRef?, asked: Bool) {
        let known = (matches + savedReferences(own)).filter { $0.sheetSource == site && SongView.stands($0, for: own) }
        if let r = known.first(where: { model.store.hasSheet($0.url) }) ?? known.first { return (r, true) }
        let pages = await Catalog.page("\(own.ref.artist) \(own.info.baseTitle)", on: [site])
        let hits = Catalog.matches(of: own, in: pages)
        model.store.saveReferences(hits)
        return (hits.first { SongView.stands($0, for: own) }, !pages.isEmpty)
    }

    /// Songsterr's check is offered when the person picked the site here or prefers it, not
    /// because the song was left on it some other day (the song's own sheet opens instead).
    private func offerCheck(_ url: String, picked: Bool = false) {
        guard Songsterr.isSongsterr(url) else { return }
        if picked || !restored || settings.source == SheetSource.songsterr.rawValue { checks.offer(.songsterr) }
    }

    private func load(force: Bool) async {
        error = nil
        let home = shown
        if !loaded {
            fav = model.store.isFav("song", home.id)
            userVersions = model.store.userVersions(home.id)
            var other: SongRef?
            if !home.isLocal, startSection == nil || current != nil {
                if let left = model.store.openedId(home.id) {
                    other = left.isEmpty ? nil : model.store.reference(left)
                } else if let site = SheetSource(rawValue: model.store.site(home.id) ?? settings.source) {
                    // Never read here: on the site preferred, when it has this same recording.
                    let saved = model.store.sheet(home.url)
                    var name = home
                    if name.title.isEmpty { name.title = saved?.title ?? "" }
                    if name.artist.isEmpty { name.artist = saved?.artist ?? "" }
                    let own = Transcription.of(name)
                    if own.source != site, SheetSource.providers.contains(own.source), own.sameSong(own) {
                        switching = true
                        let answer = await sameSong(own, on: site)
                        if Task.isCancelled || shown.id != home.id { return }
                        switching = false
                        other = answer.ref
                        // Not asked (no connection): tried again the next time.
                        if !answer.asked {
                            standing = true
                            if site == .songsterr && settings.source == site.rawValue { checks.offer(.songsterr) }
                        }
                    }
                }
            }
            loaded = true
            if let other, other.id != home.id {
                restored = true
                ref = other
                return
            }
        }
        let here = self.here
        if prefsFor != here.id {
            // A sheet of the song read before each one kept its own: the song's.
            let source = here.id == home.id || model.store.hasPrefs(here.id) || !restored ? here.id : home.id
            var p = model.store.prefs(source)
            if let s = startSection, current == nil, here.id == home.id { p.section = s }
            prefsFor = here.id
            prefs = p
        }
        if here.isLocal && !model.store.hasSheet(here.url) { error = String(localized: "Cifra não encontrada."); return }
        let sheet: Sheet
        do {
            sheet = try await sheetAt(here.url, force: force && !here.isLocal, title: here.title, artist: here.artist)
        } catch {
            if Task.isCancelled || self.here.id != here.id { return }
            offerCheck(here.url)
            if main == nil, await standIn(for: here) { return }
            if self.here.id == here.id { self.error = error.localizedDescription }
            return
        }
        guard !Task.isCancelled, self.here.id == here.id else { return }
        if force || main?.url != sheet.url {
            extra = [:]; failed = []; bassSheet = nil; bassMissing = false; bassTried = nil; ugChecked = false; tabFlags = nil
            if !picked { selected = 0 }
        }
        main = sheet
        var name = here
        if name.providerId.isEmpty && name.edition.isEmpty, let known = model.store.reference(name.id) { name = known }
        // A search says more of the recording than the page's own title does.
        if name.providerId.isEmpty && name.edition.isEmpty && !matches.contains(name) {
            if !sheet.title.isEmpty { name.title = sheet.title }
            if !sheet.artist.isEmpty { name.artist = sheet.artist }
        }
        named = name
        model.store.saveReferences([name], keep: true)
        model.store.savePrefs(here.id, prefs)
        // One line in the history, whichever of the song's sheets is read.
        model.store.touchRecent(listed)
        if here.id == home.id { model.store.updateSongMeta(home.id, title: name.title, artist: name.artist) }
        if !home.isLocal && !standing { model.store.saveOpened(home.id, here.id) }
        // A sheet saved by an older version of the app: read the page again quietly, keep the old one offline.
        if !force, !here.isLocal, model.store.isStale(sheet.url),
           let fresh = try? await Quiet.$on.withValue(true, operation: { try await sheetAt(sheet.url, force: true, title: sheet.title, artist: sheet.artist) }),
           main?.url == fresh.url {
            main = fresh
        }
        // A Songsterr sheet saved with an older list of its other sheets.
        if Songsterr.isSongsterr(sheet.url), let now = await Quiet.$on.withValue(true, operation: { await Songsterr.versions(sheet.url) }),
           var m = main, m.url == sheet.url, m.versions != now {
            m.versions = now
            model.store.saveSheet(m)
            main = m
        }
    }

    /// Another sheet of the song when the one wanted does not open, instead of an error.
    private func standIn(for here: SongRef) async -> Bool {
        let missing = here.sheetSource.label
        let note = String(localized: "Não consegui abrir no \(missing). Mostrando a outra fonte.")
        // The one it was left on (removed, no connection): the song's own.
        if restored && here.id != shown.id {
            restored = false
            standing = true
            otherNote = note
            ref = nil
            return true
        }
        // Cifra Club's page did not open (timed out, no connection, or the site holding
        // this one back for a while): the song's Ultimate Guitar sheet, the one saved
        // meanwhile or looked up now. Cifra Club's is still downloaded later.
        guard here.id == shown.id, here.sheetSource == .cifraClub, !stoodIn else { return false }
        stoodIn = true
        var other = await sameSong(Transcription.of(here), on: .ultimateGuitar).ref
        if self.here.id != here.id { return true }
        if other == nil, let s = model.store.otherSheetFor(shown.id, except: here.url), Source.isUg(s.url) {
            other = SongRef.fromLink(s.url, title: s.title, artist: s.artist)
        }
        guard let other else { return false }
        otherNote = Source.ccBlocked
            ? String(localized: "O Cifra Club está recusando pedidos por alguns minutos: mostrando a cifra do Ultimate Guitar. A do Cifra Club é salva depois.")
            : note
        standing = true
        ref = other
        return true
    }

    /// The song's other sheets: those known, and on Ultimate Guitar those its search names.
    private func findReferences() async {
        guard main != nil, named?.id == here.id, !here.isLocal else { return }
        let o = original
        guard !o.song.artist.isEmpty, !o.song.title.isEmpty else { return }
        let given = current == nil ? matches : []
        found = Transcriptions.distinct(given + savedReferences(o) + found)
        var sites: [SheetSource] = []
        if o.source == .ultimateGuitar && given.filter({ $0.sheetSource == .ultimateGuitar }).count < 2 { sites.append(.ultimateGuitar) }
        // The artist's page is Cifra Club's: its sheet of the song names it.
        if o.source != .cifraClub && !found.contains(where: { $0.sheetSource == .cifraClub }) { sites.append(.cifraClub) }
        guard !sites.isEmpty else { return }
        let asked = sites
        let pages = await Quiet.$on.withValue(true) { await Catalog.page("\(o.ref.artist) \(o.info.baseTitle)", on: asked) }
        guard here.id == o.ref.id else { return }
        let hits = Catalog.matches(of: o, in: pages)
        found = Transcriptions.distinct(hits + found)
        model.store.saveReferences(hits.filter { $0.id != o.ref.id })
    }

    /// A sheet from the database, or downloaded (always, when `force`).
    private func sheetAt(_ url: String, force: Bool, title: String, artist: String) async throws -> Sheet {
        if !force, let s = model.store.sheet(url) { return s }
        // The page does not name what was found for it before (the other site, Ultimate Guitar's versions): keep it.
        let s = Source.keepFound(try await Source.fetchSheet(url, songId: shown.id, title: title, artist: artist), old: model.store.sheet(url))
        model.store.saveSheet(s)
        return s
    }

    private func loadBass() async {
        // Looked for as the song opens, since bass is offered only when the song has a bass version.
        guard let m = main, bassSheet == nil else { return }
        let address = bassAddress
        if address == "" || (bassMissing && bassTried == address) { return }
        bassTried = address
        bassMissing = false
        guard let url = address else { bassMissing = true; return }
        if let s = url == m.url ? m : model.store.sheet(url) { bassSheet = s; return }
        // Not asked for by the person: no site's check comes up because of it.
        let s = await Quiet.$on.withValue(!wantBass) {
            try? await Source.fetchSheet(url, songId: shown.id, title: m.title, artist: m.artist, version: true)
        }
        // Called off (its address changed, the screen left): said by nobody that there is none.
        if Task.isCancelled { bassTried = nil; return }
        guard main?.url == m.url else { return }
        if let s {
            model.store.saveSheet(s)
            bassSheet = s
        } else {
            if wantBass { offerCheck(url) }
            bassMissing = true
        }
    }

    /// Songsterr's tab, read along with its chords to offer the solos.
    private func loadSolosTab() async {
        guard let url = solosTab, let m = base else { return }
        var tab = extra[url] ?? model.store.sheet(url)
        if tab == nil {
            tab = await Quiet.$on.withValue(true) {
                try? await Source.fetchSheet(url, songId: shown.id, title: m.title, artist: m.artist, version: true)
            }
            if let tab { model.store.saveSheet(tab) }
        }
        guard let tab, solosTab == url else { return }
        extra[url] = tab
        tabFlags = await SongView.facts(tab)
    }

    /// Cifra Club does not link a song's acoustic version on its page: ask for
    /// it once, and keep it with the song's other versions when it exists.
    private func findAcoustic() async {
        guard let m = main, bassSheet != nil || bassMissing, original.source == .cifraClub, Source.isMainSheet(m.url),
              !m.versions.contains(where: SongView.isAcousticVersion) else { return }
        let url = Source.acousticURL(m.url)
        var found = model.store.sheet(url)
        if found == nil, let s = await Quiet.$on.withValue(true, operation: {
            try? await Source.fetchSheet(url, songId: shown.id, title: m.title, artist: m.artist, version: true)
        }) {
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
        let o = original
        let found = await Quiet.$on.withValue(true) { await Source.ugVersions(m, of: o) }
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
            if !Task.isCancelled { offerCheck(url, picked: picked) }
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

    /// Nothing open yet: before another sheet, or another song.
    private func clearSheet() {
        auto = false
        main = nil
        error = nil
        named = nil
        flags = nil
        tabFlags = nil
        mainChords = false
        selected = 0
        picked = false
        extra = [:]
        failed = []
        rendered = Rendered()
        bassSheet = nil
        bassMissing = false
        bassTried = nil
        ugChecked = false
        visible = []
        showBars()
    }

    private func switchTo(_ s: SongRef) {
        clearSheet()
        loaded = false
        switching = false
        ref = nil
        restored = false
        standing = false
        stoodIn = false
        found = []
        recordings = []
        prefsFor = ""
        otherNote = nil
        userVersions = []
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
