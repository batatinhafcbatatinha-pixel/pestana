import SwiftUI
import WebKit

/// Work nobody is waiting for (quiet downloads, versions looked up ahead): a
/// site asking for a check does not interrupt the person because of it.
enum Quiet {
    @TaskLocal static var on = false
}

/// A site asking the person to show they are human (a captcha) before it answers
/// again: Songsterr's "Quick check" for networks it flags, a Cloudflare or
/// reCAPTCHA page. No app can pass one, the person can: the site's own page opens
/// in the app, and the cookie it gives back goes with the app's requests.
@MainActor
final class SiteChecks: ObservableObject {
    static let shared = SiteChecks()

    struct Challenge: Equatable {
        var site: Source.Site
        var url: URL
    }

    /// The check offered to the person right now, over every screen.
    @Published private(set) var challenge: Challenge?
    /// Counts the checks passed: what failed for want of one is asked again.
    @Published private(set) var passed = 0
    private var asked: [Source.Site: URL] = [:]

    private static let marks = [
        "challenge_required", "<title>Quick check</title>", "<title>Just a moment...</title>",
        "cf-chl-", "challenges.cloudflare.com", "g-recaptcha", "grecaptcha.render", "hcaptcha.com/1/api.js",
    ]

    /// A refusal whose page is a captcha the person can pass, not a plain "no".
    static func isCheck(_ code: Int, _ body: String) -> Bool {
        (code == 403 || code == 429 || code == 503) && marks.contains { body.contains($0) }
    }

    func waiting(_ site: Source.Site) -> Bool { asked[site] != nil }

    func note(_ site: Source.Site, url: URL, body: String) {
        // Songsterr answers its API with {"error":"challenge_required","challenge_url":"/__gate/..."};
        // a page that is the check itself is opened as it is.
        let o = (try? JSONSerialization.jsonObject(with: Data(body.utf8))) as? [String: Any]
        var page = url
        if let path = o?["challenge_url"] as? String, path.hasPrefix("/"), !path.hasPrefix("//") {
            page = URL(string: path, relativeTo: url)?.absoluteURL ?? url
        } else if o != nil {
            page = URL(string: "/", relativeTo: url)?.absoluteURL ?? url
        }
        asked[site] = page
        offerUnasked(site)
    }

    /// A request refused by the site's check offers it by itself, but never Songsterr's, which
    /// checks often: only when the person picked that site, or has it as the preferred one, and
    /// then by `offer`, from the search or sheet that needed it.
    func offerUnasked(_ site: Source.Site) {
        if site != .songsterr { offer(site) }
    }

    func offer(_ site: Source.Site) {
        guard !Quiet.on, let url = asked[site] else { return }
        let c = Challenge(site: site, url: url)
        if challenge != c { challenge = c }
    }

    /// Not now: the site stays unasked until something the person opens needs it again.
    func dismiss() { challenge = nil }

    /// The person passed the check: its cookies go with the app's own requests too.
    func pass(_ site: Source.Site, cookies: [HTTPCookie], agent: String) {
        for c in cookies { HTTPCookieStorage.shared.setCookie(c) }
        if !agent.isEmpty { UserDefaults.standard.set(agent, forKey: "check.agent") }
        asked[site] = nil
        Source.forgetRefusal(site)
        challenge = nil
        passed += 1
    }

    /// The browser that earned the pass kept for this address, when there is one.
    static func agent(for url: URL) -> String? {
        guard HTTPCookieStorage.shared.cookies(for: url)?.contains(where: { $0.name == "cf_clearance" }) == true else { return nil }
        return UserDefaults.standard.string(forKey: "check.agent")
    }
}

/// Offers a site's check over any screen: first a question, then the site's own page.
struct SiteCheckHost: ViewModifier {
    @EnvironmentObject var model: AppModel
    @ObservedObject private var checks = SiteChecks.shared
    @State private var asking = false
    @State private var opened: Opened?
    @Environment(\.reading) private var t

    private struct Opened: Identifiable {
        var site: Source.Site
        var url: URL
        var id: String { url.absoluteString }
    }

    private var name: String { checks.challenge?.site.label ?? "" }

    func body(content: Content) -> some View {
        content
            .onChange(of: checks.challenge) { c in
                if c == nil { asking = false; opened = nil } else if opened == nil { asking = true }
            }
            .alert(Text("Verificação do \(name)"), isPresented: $asking) {
                Button("Abrir") { if let c = checks.challenge { opened = Opened(site: c.site, url: c.url) } }
                Button("Agora não", role: .cancel) { checks.dismiss() }
            } message: {
                Text("O \(name) está pedindo para confirmar que você é uma pessoa (captcha) antes de responder de novo. Abrir a verificação aqui no Pestana? Depois disso o app volta a usar o \(name) normalmente.")
            }
            .sheet(item: $opened, onDismiss: { checks.dismiss() }) { o in
                VStack(spacing: 0) {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Verificação do \(o.site.label)").font(.headline).foregroundColor(t.text)
                            Text("Fica salva no Pestana para as próximas vezes").font(.caption).foregroundColor(t.muted)
                        }
                        Spacer()
                        Button("Fechar") { opened = nil }
                    }
                    .padding(16)
                    Divider().overlay(t.line)
                    CheckPage(url: o.url) { cookies, agent in
                        checks.pass(o.site, cookies: cookies, agent: agent)
                        model.say(String(localized: "Verificado: o \(o.site.label) voltou a responder"))
                    }
                }
                .background(t.surface)
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 640)
                #endif
            }
    }
}

/// The site's page, watched until it stops being the check.
@MainActor
private final class CheckWatcher: NSObject, WKNavigationDelegate {
    private let host: String?
    private let onPassed: ([HTTPCookie], String) -> Void
    private var done = false

    init(host: String?, onPassed: @escaping ([HTTPCookie], String) -> Void) {
        self.host = host
        self.onPassed = onPassed
    }

    /// The browser's name once the page is the site itself; "" while it is still the check (a captcha on it).
    private static let look = """
    (function(){
      var t=document.title||'', h=document.documentElement.outerHTML;
      var check=/quick check|just a moment|attention required|verify you are human/i.test(t)
        || h.indexOf('grecaptcha.render')>=0 || h.indexOf('challenges.cloudflare.com')>=0 || h.indexOf('hcaptcha.com/1/api.js')>=0;
      return check?'':navigator.userAgent;
    })()
    """

    func webView(_ web: WKWebView, didFinish navigation: WKNavigation!) {
        guard !done, web.url?.host == host else { return }
        web.evaluateJavaScript(CheckWatcher.look) { [weak self] answer, _ in
            guard let agent = answer as? String, !agent.isEmpty else { return }
            web.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
                guard let self, !self.done else { return }
                self.done = true
                self.onPassed(cookies.filter { c in
                    let domain = c.domain.hasPrefix(".") ? String(c.domain.dropFirst()) : c.domain
                    return self.host == domain || self.host?.hasSuffix("." + domain) == true
                }, agent)
            }
        }
    }

    func page(_ url: URL) -> WKWebView {
        let web = WKWebView()
        web.navigationDelegate = self
        web.load(URLRequest(url: url))
        return web
    }
}

#if os(iOS)
private struct CheckPage: UIViewRepresentable {
    var url: URL
    var onPassed: ([HTTPCookie], String) -> Void

    func makeCoordinator() -> CheckWatcher { CheckWatcher(host: url.host, onPassed: onPassed) }
    func makeUIView(context: Context) -> WKWebView { context.coordinator.page(url) }
    func updateUIView(_ web: WKWebView, context: Context) {}
}
#else
private struct CheckPage: NSViewRepresentable {
    var url: URL
    var onPassed: ([HTTPCookie], String) -> Void

    func makeCoordinator() -> CheckWatcher { CheckWatcher(host: url.host, onPassed: onPassed) }
    func makeNSView(context: Context) -> WKWebView { context.coordinator.page(url) }
    func updateNSView(_ web: WKWebView, context: Context) {}
}
#endif
