package io.github.batatinha.pestana

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume

/**
 * Where chord sheets come from. The phone talks to the sites directly (no
 * server in between): search uses Cifra Club's public search endpoint, and a
 * song page is read like a browser would, with plain HTTP first and the
 * system WebView as a fallback. Pages are cached in the local database, so a
 * song opened once works offline.
 */
object Source {
    const val SITE = "https://www.cifraclub.com.br"
    private const val SEARCH = "https://solr.sscdn.co/cc/c7/?q="

    private var ua: String? = null
    private fun userAgent(ctx: Context): String =
        ua ?: runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrDefault("Mozilla/5.0 (Linux; Android)").also { ua = it }

    private fun get(ctx: Context, url: String, timeout: Int = 12000, agent: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeout
            c.readTimeout = timeout
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", agent ?: userAgent(ctx))
            c.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.6")
            c.setRequestProperty("Accept-Encoding", "gzip")
            val code = c.responseCode
            val stream = (if (code >= 400) c.errorStream else c.inputStream) ?: return code to ""
            val input = if (c.contentEncoding == "gzip") GZIPInputStream(stream) else stream
            return code to input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** `limit` is how many results (artists, songs and albums together) the endpoint sends; it sends 10 by default. */
    suspend fun search(ctx: Context, query: String, limit: Int = 10): SearchResults = withContext(Dispatchers.IO) {
        // connectTimeout does not cover DNS; bound the whole request.
        val (code, body) = kotlinx.coroutines.withTimeout(15_000) {
            kotlinx.coroutines.runInterruptible { get(ctx, SEARCH + URLEncoder.encode(query.trim(), "UTF-8") + "&limit=$limit") }
        }
        if (code != 200) error(ctx.getString(R.string.error_search_unavailable, code))
        parseSearch(body)
    }

    fun parseSearch(body: String): SearchResults {
        // The endpoint may answer JSON or JSONP; keep what is between the outer braces.
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) return SearchResults()
        val docs = JSONObject(body.substring(start, end + 1)).optJSONObject("response")?.optJSONArray("docs") ?: JSONArray()
        val artists = ArrayList<ArtistRef>()
        val songs = ArrayList<SongRef>()
        val albums = ArrayList<AlbumRef>()
        for (i in 0 until docs.length()) {
            val d = docs.getJSONObject(i)
            val dns = d.optString("dns")
            if (dns.isEmpty()) continue
            when (d.optString("tipo")) {
                "1" -> artists += ArtistRef(dns, d.optString("art").ifBlank { d.optString("txt") }, d.optString("imgm"))
                "2" -> {
                    val url = d.optString("url")
                    if (url.isNotEmpty()) songs += SongRef(
                        id = "$dns/$url", title = d.optString("txt"), artist = d.optString("art"),
                        artistSlug = dns, album = d.optString("album_name"), albumSlug = d.optString("url_album"),
                    )
                }
                "6" -> albums += AlbumRef(
                    d.optString("url_album"), d.optString("txt").trim(), d.optString("art"), dns, d.optString("ano"), d.optString("imgm"),
                )
            }
        }
        // Song results carry the artist's photo: remember it for every list.
        val pics = HashMap<String, String>()
        for (i in 0 until docs.length()) {
            val d = docs.getJSONObject(i)
            val img = d.optString("imgm")
            if (img.isEmpty()) continue
            when (d.optString("tipo")) {
                "1", "2" -> pics.putIfAbsent(d.optString("dns"), img)
                "6" -> pics["${d.optString("dns")}/${d.optString("url_album")}"] = img
            }
        }
        Images.remember(pics)
        return SearchResults(artists, songs, albums)
    }

    // Lists already loaded stay in memory, so going back to an artist or album is instant.
    private val artistCache = HashMap<String, Pair<List<SongRef>, List<AlbumRef>>>()
    private val albumCache = HashMap<String, List<SongRef>>()

    fun cachedArtist(slug: String) = artistCache[slug]
    fun cachedAlbum(key: String) = albumCache[key]

    /**
     * Songs of an artist the search knows about. Several queries are merged and
     * each partial result is handed to `onUpdate` as it arrives.
     */
    suspend fun artistSongs(ctx: Context, a: ArtistRef, onUpdate: (List<SongRef>, List<AlbumRef>) -> Unit) {
        artistCache[a.slug]?.let { onUpdate(it.first, it.second); return }
        val songs = LinkedHashMap<String, SongRef>()
        val albums = LinkedHashMap<String, AlbumRef>()
        for (q in listOf(a.name, "${a.name} cifra", "${a.name} ao vivo", "${a.name} acústico")) {
            val r = runCatching { search(ctx, q) }.getOrNull() ?: continue
            r.songs.filter { it.artistSlug == a.slug }.forEach { songs.putIfAbsent(it.id, it) }
            r.albums.filter { it.artistSlug == a.slug }.forEach { albums.putIfAbsent(it.slug, it) }
            onUpdate(songs.values.toList(), albums.values.sortedByDescending { it.year })
        }
        val result = songs.values.toList() to albums.values.sortedByDescending { it.year }
        if (result.first.isNotEmpty()) artistCache[a.slug] = result
        onUpdate(result.first, result.second)
    }

    /** The most played songs of an artist, in the site's order, and every album. */
    class ArtistPage(val top: List<SongRef>, val albums: List<AlbumRef>)

    private val artistPages = HashMap<String, ArtistPage>()

    fun cachedArtistPage(slug: String) = artistPages[slug]

    /** A page of the site as HTML: plain HTTP, or the WebView when the site refuses that. */
    private suspend fun pageHtml(ctx: Context, url: String): String? {
        val http = withContext(Dispatchers.IO) {
            withTimeoutOrNull(15_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, url) } }.getOrNull() }
        }
        if (http != null && http.first == 200) return http.second
        if (http != null && http.first == 404) return null
        return WebFetcher.fetch(ctx, url, WebFetcher.Wait.LINKS)
    }

    private suspend fun sitePage(ctx: Context, url: String): JSONObject? {
        val html = pageHtml(ctx, url) ?: return null
        return withContext(Dispatchers.Default) { runCatching { JSONObject(Native.artistPage(html, url)) }.getOrNull() }
    }

    private fun JSONObject.objects(key: String): List<JSONObject> =
        optJSONArray(key)?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }.orEmpty()

    /**
     * Reads the artist's page (its most played songs) and the discography page
     * (every album and single). Null when neither could be read.
     */
    suspend fun artistPage(ctx: Context, a: ArtistRef, top: Int = 15): ArtistPage? {
        artistPages[a.slug]?.let { return it }
        val base = "$SITE/${a.slug}/"
        val main = sitePage(ctx, base) ?: return null
        val name = a.name.ifBlank { main.optString("name") }
        fun albums(o: JSONObject) = o.objects("albums").map {
            AlbumRef(it.getString("slug"), it.getString("name"), name, a.slug, it.optString("year"), kind = it.optString("kind"))
        }
        val songs = main.objects("songs").filter { it.getString("id").startsWith(a.slug + "/") }.take(top)
            .map { SongRef(it.getString("id"), it.getString("label"), name) }
        // The artist's page shows only the latest albums; the discography has them all.
        val all = sitePage(ctx, base + "discografia.html")?.let(::albums).orEmpty().ifEmpty { albums(main) }
        if (songs.isEmpty() && all.isEmpty()) return null
        return ArtistPage(songs, all).also { artistPages[a.slug] = it }
    }

    /** The tracks of an album, in order, from its page on the site. */
    private suspend fun albumTracks(ctx: Context, a: AlbumRef): List<SongRef> {
        if (a.slug.isBlank() || a.artistSlug.isBlank()) return emptyList()
        val page = sitePage(ctx, "$SITE/${a.artistSlug}/discografia/${a.slug}/") ?: return emptyList()
        return page.objects("songs").map {
            val id = it.getString("id")
            val artist = if (id.startsWith(a.artistSlug + "/")) a.artist else prettySlug(id.substringBefore('/'))
            SongRef(id, it.getString("label"), artist, album = a.name, albumSlug = a.slug)
        }
    }

    /**
     * The album a song came out on, as the search knows it. Blank fields when
     * the search answered and knew none; null when it could not be asked.
     */
    suspend fun songAlbum(ctx: Context, s: SongRef): Db.SongInfo? = withContext(Dispatchers.IO) {
        val answer = withTimeoutOrNull(15_000) {
            runCatching { kotlinx.coroutines.runInterruptible { get(ctx, SEARCH + URLEncoder.encode("${s.artist} ${s.title}".trim(), "UTF-8")) } }.getOrNull()
        } ?: return@withContext null
        if (answer.first != 200) return@withContext null
        val body = answer.second
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) return@withContext null
        val docs = runCatching { JSONObject(body.substring(start, end + 1)).optJSONObject("response")?.optJSONArray("docs") }.getOrNull()
            ?: return@withContext null
        for (i in 0 until docs.length()) {
            val d = docs.getJSONObject(i)
            if (d.optString("tipo") != "2" || "${d.optString("dns")}/${d.optString("url")}" != s.id) continue
            val slug = d.optString("url_album")
            // Album addresses end with the year: "by-the-way-2002".
            val year = slug.substringAfterLast('-', "").takeIf { it.length == 4 }?.toIntOrNull() ?: 0
            return@withContext Db.SongInfo(d.optString("album_name"), slug, year)
        }
        Db.SongInfo("", "", 0)
    }

    suspend fun albumSongs(ctx: Context, a: AlbumRef, onUpdate: (List<SongRef>) -> Unit) {
        albumCache[a.key]?.let { onUpdate(it); return }
        // The album's own page has every track, in order; the search is the fallback.
        val tracks = albumTracks(ctx, a)
        if (tracks.isNotEmpty()) {
            albumCache[a.key] = tracks
            onUpdate(tracks)
            return
        }
        val songs = LinkedHashMap<String, SongRef>()
        for (q in listOf("${a.artist} ${a.name}", a.name)) {
            val r = runCatching { search(ctx, q) }.getOrNull() ?: continue
            r.songs.filter { it.artistSlug == a.artistSlug && it.albumSlug == a.slug }.forEach { songs.putIfAbsent(it.id, it) }
            onUpdate(songs.values.toList())
        }
        val list = songs.values.toList()
        if (list.isNotEmpty()) albumCache[a.key] = list
        onUpdate(list)
    }

    /** Version pages the site answered with another page: not asked for again. */
    private val missingVersions = HashSet<String>()

    private fun samePage(a: String, b: String): Boolean {
        fun path(u: String) = u.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#').trimEnd('/')
        return path(a).equals(path(b), ignoreCase = true)
    }

    /**
     * Downloads and parses one sheet page. Throws with a readable message on failure.
     * `version`: the page is one version of a song (simplified, acoustic, bass).
     * Cifra Club answers a version the song does not have with the main sheet;
     * that is a failure here, not the main sheet under another name.
     */
    suspend fun fetchSheet(ctx: Context, url: String, songId: String, title: String, artist: String, version: Boolean = false): Sheet {
        if (version && url in missingVersions) error(ctx.getString(R.string.error_no_such_version))
        val html = withContext(Dispatchers.IO) {
            withTimeoutOrNull(15_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, url) } }.getOrNull() }?.takeIf { (code, body) -> code == 200 && hasSheet(body) }?.second
        } ?: WebFetcher.fetch(ctx, url, WebFetcher.Wait.CHORDS) ?: error(ctx.getString(R.string.error_open_sheet))
        val json = withContext(Dispatchers.Default) { Native.extractPage(html, url) }
        if (version) {
            val own = runCatching { JSONObject(json).optString("canonical") }.getOrDefault("")
            if (own.isNotBlank() && !samePage(own, url)) {
                missingVersions += url
                error(ctx.getString(R.string.error_no_such_version))
            }
        }
        val sheet = withContext(Dispatchers.Default) { Sheet.fromExtract(json, url, songId, title, artist) }
        if (sheet.text.isBlank()) error(ctx.getString(R.string.error_no_sheet_on_page))
        return sheet
    }

    class PlaylistPage(val title: String, val songs: List<SongRef>, val playlists: List<Version>)

    /**
     * Reads a Cifra Club playlist page (its songs) or a profile page (its
     * playlists). Lists are often drawn by JavaScript, so when plain HTTP finds
     * nothing the page is loaded in the WebView and read once it settles.
     */
    suspend fun readPlaylistPage(ctx: Context, url: String): PlaylistPage {
        fun parse(html: String): PlaylistPage {
            val o = JSONObject(Native.playlistLinks(html, url))
            val ss = o.getJSONArray("songs")
            val ps = o.getJSONArray("playlists")
            val songs = (0 until ss.length()).map {
                val s = ss.getJSONObject(it)
                val id = s.getString("id")
                SongRef(id, s.getString("label"), s.optString("artist").ifBlank { prettySlug(id.substringBefore('/')) })
            }
            val lists = (0 until ps.length()).map { ps.getJSONObject(it).let { p -> Version(p.getString("label"), p.getString("url")) } }
            return PlaylistPage(o.optString("title"), songs, lists)
        }
        val http = withContext(Dispatchers.IO) { withTimeoutOrNull(15_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, url) } }.getOrNull() } }
        if (http != null && http.first == 200) {
            val p = withContext(Dispatchers.Default) { parse(http.second) }
            if (p.songs.isNotEmpty() || p.playlists.isNotEmpty()) return p
        }
        val html = WebFetcher.fetch(ctx, url, WebFetcher.Wait.LINKS) ?: error(ctx.getString(R.string.error_open_link))
        val p = withContext(Dispatchers.Default) { parse(html) }
        if (p.songs.isEmpty() && p.playlists.isEmpty()) error(ctx.getString(R.string.error_no_songs_on_page))
        return p
    }

    // Ultimate Guitar. Its search page carries the results in its data only
    // when asked by a desktop browser; a phone gets a page drawn later.
    private const val UG_SEARCH = "https://www.ultimate-guitar.com/search.php?search_type=title&value="
    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    /** One sheet on Ultimate Guitar. `kind` is "chords", "tab" or "bass"; `rating` in stars. */
    class UgTab(val title: String, val artist: String, val kind: String, val url: String, val rating: Float, val votes: Int)

    fun isUg(url: String) = "ultimate-guitar.com/tab/" in url

    /** "chords", "tab" or "bass" out of an address such as ".../wonderwall-chords-27596". */
    fun ugKind(url: String): String = when (Regex("-(chords|tabs|bass)-\\d+/?$").find(url)?.groupValues?.get(1)) {
        "chords" -> "chords"
        "tabs" -> "tab"
        "bass" -> "bass"
        else -> ""
    }

    /** The site's codes for a kind of sheet, to search only for it. */
    private val UG_TYPES = mapOf("tab" to 200, "chords" to 300, "bass" to 400)

    /** `kind` ("chords", "tab", "bass") searches only that kind: a song's bass tabs are seldom on the first page of all. */
    suspend fun ugSearch(ctx: Context, query: String, kind: String? = null): List<UgTab> = withContext(Dispatchers.IO) {
        val type = UG_TYPES[kind]?.let { "&type=$it" } ?: ""
        val (code, body) = kotlinx.coroutines.withTimeout(15_000) {
            kotlinx.coroutines.runInterruptible { get(ctx, UG_SEARCH + URLEncoder.encode(query.trim(), "UTF-8") + type, agent = DESKTOP_UA) }
        }
        if (code != 200) error(ctx.getString(R.string.error_ug_search_unavailable, code))
        val rs = JSONObject(Native.ugSearch(body)).getJSONArray("results")
        (0 until rs.length()).map { i ->
            rs.getJSONObject(i).let {
                UgTab(it.getString("title"), it.getString("artist"), it.getString("kind"), it.getString("url"), it.optInt("rating100") / 100f, it.optInt("votes"))
            }
        }
    }

    /**
     * Ultimate Guitar's songs for a search, one entry per song: its best rated
     * chord sheet (a tab or bass tab when the song has no chords). The other
     * sheets of a song show up as its versions once it is opened.
     */
    suspend fun ugSongs(ctx: Context, query: String, limit: Int = 10): List<SongRef> {
        val order = listOf("chords", "tab", "bass")
        return ugSearch(ctx, query)
            .groupBy { it.artist.lowercase() to it.title.lowercase() }.values
            .mapNotNull { tabs -> tabs.minWithOrNull(compareBy<UgTab> { order.indexOf(it.kind) }.thenByDescending { it.votes }) }
            .take(limit)
            .map { SongRef.fromLink(it.url, it.title, it.artist) }
    }

    // The same song on the other site is kept among a sheet's versions under these labels.
    const val UG_LABEL = "Ultimate Guitar"
    const val CC_LABEL = "Cifra Club"

    fun isOtherSite(v: Version) = v.label == UG_LABEL || v.label == CC_LABEL

    /**
     * A sheet downloaded again keeps what was found for it before and its page
     * does not name: the song on the other site and, on Ultimate Guitar, its versions.
     */
    fun keepFound(fresh: Sheet, old: Sheet?): Sheet {
        if (old == null) return fresh
        val kept = old.versions.filter { v ->
            (isOtherSite(v) || (isUg(fresh.url) && isUg(v.url))) && fresh.versions.none { it.url == v.url || it.label == v.label }
        }
        return if (kept.isEmpty()) fresh else fresh.copy(versions = fresh.versions + kept)
    }

    /** A name compared loosely: no accents, case, punctuation or spaces ("Legião Urbana" = "legiaourbana"). */
    fun loose(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).filter { it.isLetterOrDigit() }

    /** Songs looked for on the other site and not found there, on this run. */
    private val notOnOther = HashSet<String>()

    /**
     * The same song on the other site: Ultimate Guitar's best voted chord sheet
     * (a tab when it has no chords) when `ug`, Cifra Club's song page otherwise.
     * Matched by artist and title. Null when the site does not have it.
     */
    suspend fun counterpart(ctx: Context, artist: String, title: String, ug: Boolean): String? {
        val name = title.replace(Regex("\\s*\\((Tab|Baixo)\\)$"), "")
        val key = "$ug|${loose(artist)}|${loose(name)}"
        if (key in notOnOther) return null
        val query = "$artist $name"
        val url = if (ug) {
            val order = listOf("chords", "tab")
            ugSearch(ctx, query)
                .filter { it.kind in order && loose(it.title) == loose(name) && loose(it.artist) == loose(artist) }
                .minWithOrNull(compareBy<UgTab> { order.indexOf(it.kind) }.thenByDescending { it.votes })?.url
        } else {
            search(ctx, query, limit = 30).songs
                .firstOrNull { loose(it.title) == loose(name) && loose(it.artist) == loose(artist) }?.url
        }
        if (url == null) notOnOther += key
        return url
    }

    /**
     * One list of songs for a search: Cifra Club's, then those only Ultimate
     * Guitar has. A song on both sites shows once; it opens on the site chosen
     * in the sheet.
     */
    fun mergeSongs(cc: List<SongRef>, ug: List<SongRef>, extra: Int = 5): List<SongRef> {
        val known = cc.map { loose(it.artist) to loose(it.title) }.toHashSet()
        return cc + ug.filter { (loose(it.artist) to loose(it.title)) !in known }.take(extra)
    }

    /** Songs whose versions were looked up on this run, found or not. */
    private val ugLooked = HashSet<String>()

    fun ugVersionsLooked(url: String) = url in ugLooked

    /**
     * The song's other sheets on Ultimate Guitar, few as on Cifra Club: the
     * best voted tab ("Tab") and bass tab ("Baixo", read in bass mode), and the
     * chords ("Cifra") when the sheet open is not a chord sheet. The site has
     * many more versions; they are left out. The sheet's own page names only a
     * few of them, so the site's search is asked.
     */
    suspend fun ugVersions(ctx: Context, sheet: Sheet): List<Version> {
        // A version's title reads "Song (Tab)": the search knows the song's own name.
        val title = sheet.title.replace(Regex("\\s*\\((Tab|Baixo)\\)$"), "")
        val found = runCatching { ugSearch(ctx, "${sheet.artist} $title") }.getOrNull()
        ugLooked += sheet.url
        if (found == null) return emptyList()
        fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)
        val own = ugKind(sheet.url)
        val names = mapOf("chords" to "Cifra", "tab" to "Tab", "bass" to "Baixo")
        return listOf("chords", "tab", "bass").filter { it != own && sheet.versions.none { v -> isUg(v.url) && ugKind(v.url) == it } }.mapNotNull { kind ->
            fun best(tabs: List<UgTab>) = tabs.filter { it.kind == kind && same(it.title, title) && same(it.artist, sheet.artist) }.maxByOrNull { it.votes }
            // Not on the first page of all kinds: search that kind alone.
            (best(found) ?: runCatching { best(ugSearch(ctx, "${sheet.artist} $title", kind)) }.getOrNull())
                ?.let { Version(names.getValue(kind), it.url) }
        }
    }

    fun prettySlug(slug: String) = slug.split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    fun isPlaylistLink(link: String): Boolean {
        val l = link.lowercase()
        return "cifraclub" in l && ("playlist" in l || "/musico/" in l || "/repertorio/" in l || "/@" in l)
    }

    /** A page with a chord sheet: a <pre> block, or Ultimate Guitar's embedded store. */
    fun hasSheet(body: String) = body.contains("<pre", true) || body.contains("wiki_tab")

    /** Cifra Club keeps the bass version at <song>/tabs-baixo/. */
    fun bassUrl(songUrl: String) = songUrl.trimEnd('/') + "/tabs-baixo/"

    /** The acoustic version, which the song page does not link to. */
    fun acousticUrl(songUrl: String) = songUrl.trimEnd('/') + "/acustica.html"
}

/**
 * Loads a page in an off-screen WebView, like opening it in the phone's
 * browser, and returns the HTML once the chord block is there.
 */
internal object WebFetcher {
    enum class Wait { CHORDS, LINKS }

    private val allowedHosts = listOf("cifraclub", "sscdn", "cloudflare", "akamai", "gstatic", "googleapis", "ultimate-guitar", "ugstatic")

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetch(ctx: Context, url: String, wait: Wait, timeoutMs: Long = 25_000): String? = withContext(Dispatchers.Main) {
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val handler = Handler(Looper.getMainLooper())
                val wv = WebView(ctx.applicationContext)
                var done = false
                fun finish(result: String?) {
                    if (done) return
                    done = true
                    handler.removeCallbacksAndMessages(null)
                    wv.stopLoading()
                    wv.destroy()
                    cont.resume(result)
                }
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    mediaPlaybackRequiresUserGesture = true
                }
                wv.webViewClient = object : WebViewClient() {
                    // Skip ads and trackers: only the site, its CDN and challenge pages load.
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val host = request.url.host ?: return null
                        if (allowedHosts.any { host.contains(it) }) return null
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }
                var lastCount = -1
                var steady = 0
                val poll = object : Runnable {
                    override fun run() {
                        if (done) return
                        val js = when (wait) {
                            Wait.CHORDS -> "(function(){var h=document.documentElement.outerHTML;return (document.querySelector('pre')||h.indexOf('wiki_tab')>=0)?h:null})()"
                            // Lists render late, after the page says it is complete: wait
                            // until the number of links has stopped changing for a while.
                            Wait.LINKS -> "(function(){return document.readyState=='complete'?String(document.querySelectorAll('a[href]').length):null})()"
                        }
                        wv.evaluateJavascript(js) { v ->
                            if (v == null || v == "null") {
                                handler.postDelayed(this, 600)
                            } else if (wait == Wait.CHORDS) {
                                finish(runCatching { JSONArray("[$v]").getString(0) }.getOrNull())
                            } else {
                                val n = v.trim('"').toIntOrNull() ?: 0
                                steady = if (n > 0 && n == lastCount) steady + 1 else 0
                                if (steady >= 2) {
                                    wv.evaluateJavascript("document.documentElement.outerHTML") { h ->
                                        finish(runCatching { JSONArray("[$h]").getString(0) }.getOrNull())
                                    }
                                } else {
                                    lastCount = n
                                    handler.postDelayed(this, 1200)
                                }
                            }
                        }
                    }
                }
                cont.invokeOnCancellation { handler.post { finish(null) } }
                wv.loadUrl(url)
                handler.postDelayed(poll, 800)
            }
        }
    }
}
