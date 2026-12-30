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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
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

    /** One line per request, for `adb logcat -s Pestana`: what the app asks the sites and when. */
    internal fun log(msg: String) { android.util.Log.i("Pestana", (if (foreground.get() > 0) "[fg] " else "[bg] ") + msg) }

    private var ua: String? = null
    private fun userAgent(ctx: Context): String =
        ua ?: runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrDefault("Mozilla/5.0 (Linux; Android)").also { ua = it }

    // Cifra Club sits behind a bot wall that refuses a plain HTTP client (403)
    // and, after many pages in a short time, refuses every page from the
    // connection for a while, even in a browser ("Access Denied").
    /** A plain request to Cifra Club was refused: its pages go straight to the WebView from then on. */
    @Volatile private var ccPlainRefused = false
    /** Until when (wall clock, kept across launches) Cifra Club refuses every page: it is not asked for any until then. */
    @Volatile private var ccBlockedUntil = 0L
    /** The first pause; each refusal in a row doubles it, up to [CC_BLOCK_MAX]. */
    private const val CC_BLOCK_PAUSE = 10 * 60_000L
    private const val CC_BLOCK_MAX = 2 * 60 * 60_000L
    /** Refusals in a row, kept across launches: the site let nothing through since the first of them. */
    @Volatile private var ccStrikes = 0

    /**
     * How hard each site may be asked, so that none has a reason to start
     * refusing: downloads of many pages wait at least [bulkGap] (give or take a
     * random part, as a person reading would) between two pages, and never ask
     * more than [perWindow] pages in [WINDOW]. Any request waits [minGap] after
     * the one before it on the same site, which a person never notices.
     */
    enum class Site(val bulkGap: Long, val perWindow: Int, val minGap: Long, val label: String) {
        CC(30_000, 20, 1_000, "Cifra Club"),
        UG(8_000, 40, 500, "Ultimate Guitar"),
        SPOTIFY(3_000, 30, 500, "Spotify"),
        /** Songsterr's API, its CDN and its ChordPro files. */
        SONGSTERR(5_000, 40, 300, "Songsterr"),
        /** Cifra Club's search (another host, which has never refused). */
        SEARCH(0, Int.MAX_VALUE, 150, "Cifra Club"),
    }

    /**
     * A site asking the person to show they are human (a captcha) before it
     * answers again: Songsterr's "Quick check" for networks it flags, a
     * Cloudflare or reCAPTCHA page. No app can pass one, the person can: the
     * page opens in the app (see ui/SiteCheck.kt), and the cookie the site
     * gives back is kept in the WebView's cookie store, which every request
     * here sends. `url` is the page of the check.
     */
    class Challenge(val site: Site, val url: String)
    private val challenged = java.util.concurrent.ConcurrentHashMap<Site, String>()
    /** The check offered to the person right now, over every screen. */
    var challenge by androidx.compose.runtime.mutableStateOf<Challenge?>(null)
        private set
    /** Counts the checks passed: what failed for want of one is asked again. */
    var verified by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    fun challenged(site: Site) = challenged.containsKey(site)
    fun challengedUrl(url: String) = siteOf(url)?.let(::challenged) == true

    /** A search or sheet the person asked for failed: the site's check, if it asks one, is offered. */
    fun offerChallenge(source: SheetSource): Boolean {
        val sites = when (source) {
            SheetSource.SONGSTERR -> listOf(Site.SONGSTERR)
            SheetSource.ULTIMATE_GUITAR -> listOf(Site.UG)
            SheetSource.CIFRA_CLUB -> listOf(Site.SEARCH, Site.CC)
            else -> emptyList()
        }
        val site = sites.firstOrNull(::challenged) ?: return false
        challenge = Challenge(site, challenged.getValue(site))
        return true
    }

    /** Not now: the site stays unasked until something the person opens needs it again. */
    fun dismissChallenge() { challenge = null }

    /** The person passed the site's check. */
    fun passed(site: Site) {
        challenged.remove(site)
        refusedUntil.remove(site)
        blockPrefs?.edit()?.remove("refused.$site")?.apply()
        runCatching { android.webkit.CookieManager.getInstance().flush() }
        log("check passed: $site")
        challenge = null
        verified++
    }


    /**
     * Whether a request refused by the site's check may offer it by itself. Never Songsterr's, which
     * checks often: only when the person picked that site, or has it as the preferred one, and then
     * by [offerChallenge], from the search or sheet that needed it.
     */
    private fun offeredUnasked(site: Site) = site != Site.SONGSTERR && foreground.get() > 0

    private fun noteChallenge(site: Site, url: String, body: String) {
        val origin = URL(url).let { "${it.protocol}://${it.host}" }
        // Songsterr answers its API with {"error":"challenge_required","challenge_url":"/__gate/..."};
        // a page that is the check itself is opened as it is.
        val page = runCatching { JSONObject(body).optString("challenge_url") }.getOrNull()
            ?.takeIf { it.startsWith("/") }?.let { origin + it } ?: if (body.trimStart().startsWith("{")) "$origin/" else url
        challenged[site] = page
        log("check asked by $site: $page")
        if (offeredUnasked(site)) challenge = Challenge(site, page)
    }

    /** The message for a request that failed: the site's check, when that is why. */
    internal fun failure(ctx: Context, url: String, otherwise: String): String =
        siteOf(url)?.takeIf(::challenged)?.let { ctx.getString(R.string.error_site_check, it.label) } ?: otherwise
    private const val WINDOW = 10 * 60_000L
    /** After a refusal, for this long, the site is asked at half the pace. */
    private const val CAUTION = 24 * 60 * 60_000L
    private val asked = Site.entries.associateWith { ArrayDeque<Long>() }

    fun siteOf(url: String): Site? {
        val host = runCatching { URL(url).host }.getOrNull() ?: return null
        return when {
            host.endsWith("cifraclub.com.br") -> Site.CC
            host.endsWith("ultimate-guitar.com") -> Site.UG
            host.endsWith("spotify.com") -> Site.SPOTIFY
            host.endsWith("songsterr.com") || host == Songsterr.CDN_HOST -> Site.SONGSTERR
            host.endsWith("sscdn.co") -> Site.SEARCH
            else -> null
        }
    }

    private fun careful(site: Site) = site == Site.CC && ccStrikes > 0 ||
        site == Site.CC && System.currentTimeMillis() - (blockPrefs?.getLong("ccLastBlock", 0L) ?: 0L) < CAUTION

    /** How long a request to `site` should still wait (0: go). */
    private fun waitFor(site: Site, gap: Long): Long {
        val now = android.os.SystemClock.elapsedRealtime()
        val times = asked.getValue(site)
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > WINDOW) times.removeFirst()
            val cap = if (careful(site)) site.perWindow / 2 else site.perWindow
            val byGap = (times.lastOrNull() ?: Long.MIN_VALUE / 2) + gap - now
            val byWindow = if (times.size >= cap) times.first() + WINDOW - now else 0L
            return maxOf(0L, byGap, byWindow)
        }
    }

    /** Every request to a known site is counted. */
    internal fun noteAsked(url: String) {
        val times = asked[siteOf(url) ?: return] ?: return
        synchronized(times) { times.addLast(android.os.SystemClock.elapsedRealtime()) }
    }

    /** Waits until `site` may be asked for the next page of a download of many. */
    suspend fun pace(site: Site) {
        val slow = if (careful(site)) 2.0 else 1.0
        val gap = (site.bulkGap * slow * (0.8 + kotlin.random.Random.nextDouble() * 0.6)).toLong()
        while (true) {
            val w = waitFor(site, gap)
            if (w <= 0) return
            kotlinx.coroutines.delay(w)
        }
    }
    suspend fun pace(url: String) { pace(siteOf(url) ?: return) }

    /**
     * Pages the person is waiting for (a sheet being opened), in flight. The
     * downloads in the background give way to them: they never run at the same
     * time, nor right after on Cifra Club, and never use more than a third of a site's pages,
     * so what is opened to play never finds the site refusing.
     */
    private val foreground = java.util.concurrent.atomic.AtomicInteger()
    /** When the person last waited for a page; the app's start counts, as a song is usually opened right after. */
    @Volatile private var lastForeground = android.os.SystemClock.elapsedRealtime()
    private const val QUIET_AFTER = 20_000L

    suspend fun <T> asForeground(block: suspend () -> T): T {
        foreground.incrementAndGet()
        try {
            return block()
        } finally {
            foreground.decrementAndGet()
            lastForeground = android.os.SystemClock.elapsedRealtime()
        }
    }

    /**
     * Waits until a download in the background may ask `site` for its next page.
     * `shared`: kept to the background's third of the site's pages; a profile's
     * lists, which the person is watching arrive, are not (still spaced out, and
     * still after whatever the person opens).
     */
    suspend fun paceBackground(site: Site, shared: Boolean = true) {
        pace(site)
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            val held = if (site == Site.CC) bgHeldUntil - System.currentTimeMillis() else 0L
            val w = when {
                held > 0 -> held
                foreground.get() > 0 -> 1_000L
                // The quiet after is Cifra Club's, the site whose pages stall when asked in a row;
                // the others (a Songsterr bass tab, an Ultimate Guitar search) are only kept to their share.
                site == Site.CC && now - lastForeground < QUIET_AFTER -> QUIET_AFTER - (now - lastForeground)
                shared -> backgroundShareWait(site, now)
                else -> 0L
            }
            if (w <= 0) return
            kotlinx.coroutines.delay(w)
        }
    }
    suspend fun paceBackground(url: String, shared: Boolean = true) { paceBackground(siteOf(url) ?: return, shared) }

    /** Someone is waiting for a page right now. */
    internal val foregroundBusy get() = foreground.get() > 0

    /**
     * Until when (wall clock, kept across launches) the background leaves
     * Cifra Club alone: a page of its own that stalled is the site starting to
     * hold the connection back, so the downloads stop there, long before the
     * site refuses anything, and the person opening a song is not held back by it.
     */
    @Volatile private var bgHeldUntil = 0L
    /** The background is leaving Cifra Club alone for now. */
    val bgHeld get() = System.currentTimeMillis() < bgHeldUntil
    @Volatile private var bgStalls = 0

    private fun noteBgStall() {
        val pause = (CC_BLOCK_PAUSE shl bgStalls.coerceAtMost(4)).coerceAtMost(CC_BLOCK_MAX)
        bgStalls++
        bgHeldUntil = System.currentTimeMillis() + pause
        log("background holds off Cifra Club for ${pause / 60_000} min (stall ${bgStalls})")
        blockPrefs?.edit()?.putLong("bgHeldUntil", bgHeldUntil)?.putInt("bgStalls", bgStalls)?.apply()
    }

    /** How long until the background has a page of `site`'s window left: it gets a third of them, the person the rest. */
    private fun backgroundShareWait(site: Site, now: Long): Long {
        if (site.perWindow == Int.MAX_VALUE) return 0
        val times = asked.getValue(site)
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > WINDOW) times.removeFirst()
            val share = ((if (careful(site)) site.perWindow / 2 else site.perWindow) / 3).coerceAtLeast(1)
            if (times.size < share) return 0
            return times.elementAt(times.size - share) + WINDOW - now + 1
        }
    }

    /** Until when (wall clock) Ultimate Guitar or Spotify refuse this connection: not asked before then. */
    private val refusedUntil = java.util.concurrent.ConcurrentHashMap<Site, Long>()
    fun refused(site: Site) = (refusedUntil[site] ?: 0L) > System.currentTimeMillis()
    private fun noteRefused(site: Site) {
        refusedUntil[site] = System.currentTimeMillis() + 15 * 60_000L
        blockPrefs?.edit()?.putLong("refused.$site", refusedUntil.getValue(site))?.apply()
    }

    /** Cifra Club refuses this connection for now. */
    val ccBlocked get() = System.currentTimeMillis() < ccBlockedUntil
    /** How long Cifra Club still refuses this connection, in ms. */
    val ccBlockedMs get() = (ccBlockedUntil - System.currentTimeMillis()).coerceAtLeast(0)
    private var blockPrefs: android.content.SharedPreferences? = null

    /** The refusal noted on an earlier launch still holds: a relaunch does not ask again before it ends. */
    fun restoreBlock(ctx: Context) {
        blockPrefs = ctx.getSharedPreferences("net", Context.MODE_PRIVATE).also {
            ccBlockedUntil = it.getLong("ccBlockedUntil", 0L)
            ccStrikes = it.getInt("ccStrikes", 0)
            bgHeldUntil = it.getLong("bgHeldUntil", 0L)
            bgStalls = it.getInt("bgStalls", 0)
            ccPlainRefused = System.currentTimeMillis() - it.getLong("ccPlainRefusedAt", 0L) < PLAIN_REFUSED_FOR
            Site.entries.forEach { s -> refusedUntil[s] = it.getLong("refused.$s", 0L) }
        }
    }
    private var ccTimeouts = 0

    /** The bot wall refused a plain request: for a day, every page goes straight to the WebView without asking it so first. */
    private const val PLAIN_REFUSED_FOR = 24 * 60 * 60_000L

    /**
     * A page of the site that never finished. One of the background's holds
     * the background off (see [bgHeldUntil]); two in a row that someone waited
     * for are taken for the site holding the connection back.
     */
    internal fun noteCcTimeout(timedOut: Boolean, background: Boolean) {
        if (timedOut) log("cc page timed out")
        if (background) {
            if (timedOut) noteBgStall()
            return
        }
        ccTimeouts = if (timedOut) ccTimeouts + 1 else 0
        if (ccTimeouts >= 2) { ccTimeouts = 0; noteCcBlocked() }
    }

    /** A page of the site came through: the next refusal starts again from the first pause. */
    internal fun noteCcAnswered() {
        ccTimeouts = 0
        // A few pages getting through right after a pause prove little: the site still
        // remembers the connection and refuses again soon. Only a long run of answered
        // pages brings the pause back down to the first one.
        ccAnsweredRun++
        if (bgStalls != 0 && ccAnsweredRun >= 10) { bgStalls = 0; blockPrefs?.edit()?.putInt("bgStalls", 0)?.apply() }
        if (ccStrikes != 0 && ccAnsweredRun >= 10) { ccStrikes = 0; blockPrefs?.edit()?.putInt("ccStrikes", 0)?.apply() }
    }
    private var ccAnsweredRun = 0

    internal fun noteCcBlocked() {
        log("cc blocked (strike ${ccStrikes + 1})")
        val pause = (CC_BLOCK_PAUSE shl ccStrikes.coerceAtMost(4)).coerceAtMost(CC_BLOCK_MAX)
        ccStrikes++
        ccAnsweredRun = 0
        ccBlockedUntil = System.currentTimeMillis() + pause
        blockPrefs?.edit()?.putLong("ccBlockedUntil", ccBlockedUntil)?.putInt("ccStrikes", ccStrikes)
            ?.putLong("ccLastBlock", System.currentTimeMillis())?.apply()
    }
    fun isCc(url: String) = runCatching { URL(url).host.endsWith("cifraclub.com.br") }.getOrDefault(false)

    internal fun get(ctx: Context, url: String, timeout: Int = 12000, agent: String? = null): Pair<Int, String> {
        // Not asked again what it refused: no request at all.
        if ((ccPlainRefused || ccBlocked) && isCc(url)) return 403 to ""
        val site = siteOf(url)
        if (site != null && challenged(site)) {
            if (offeredUnasked(site)) challenge = Challenge(site, challenged.getValue(site))
            return 429 to ""
        }
        if (site != null && refused(site)) return 429 to ""
        if (site != null) {
            val times = asked.getValue(site)
            while (true) {
                val wait = synchronized(times) {
                    waitFor(site, site.minGap).also {
                        if (it == 0L) times.addLast(android.os.SystemClock.elapsedRealtime())
                    }
                }
                if (wait == 0L) break
                Thread.sleep(wait)
                if (refused(site)) return 429 to ""
            }
        }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeout
            c.readTimeout = timeout
            c.instanceFollowRedirects = true
            // The cookies the sites gave, here or in the WebView (a check passed among them).
            val cookies = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
            if (!cookies.isNullOrBlank()) c.setRequestProperty("Cookie", cookies)
            // Cloudflare's pass holds for the browser that earned it only: the WebView's.
            val pass = cookies?.contains("cf_clearance") == true
            c.setRequestProperty("User-Agent", if (pass) userAgent(ctx) else agent ?: userAgent(ctx))
            c.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.6")
            c.setRequestProperty("Accept-Encoding", "gzip")
            val t0 = android.os.SystemClock.elapsedRealtime()
            val code = c.responseCode
            log("http $code ${android.os.SystemClock.elapsedRealtime() - t0}ms $url")
            if (code == 403 && isCc(url)) {
                ccPlainRefused = true
                blockPrefs?.edit()?.putLong("ccPlainRefusedAt", System.currentTimeMillis())?.apply()
            }
            // A renewed pass, a session: kept with the WebView's cookies.
            c.headerFields["Set-Cookie"]?.forEach { runCatching { android.webkit.CookieManager.getInstance().setCookie(url, it) } }
            val stream = (if (code >= 400) c.errorStream else c.inputStream)
            val body = stream?.let { s ->
                (if (c.contentEncoding == "gzip") GZIPInputStream(s) else s).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.orEmpty()
            when {
                // A captcha: the person can pass it, so the site is not left alone for a set time.
                site != null && SiteChallenge.isChallenge(code, body) -> noteChallenge(site, url, body)
                // Too many requests (or, there, refused outright): the site is left alone for a while.
                site != null && site != Site.CC && (code == 429 || (code == 403 && site != Site.SEARCH)) -> noteRefused(site)
            }
            return code to body
        } finally {
            c.disconnect()
        }
    }

    private val ccSearches = SearchCache<SearchResults>()
    private val searchGates = Site.entries.associateWith { kotlinx.coroutines.sync.Mutex() }

    /** The search endpoint returns a bounded prefix of artists, songs and albums. */
    suspend fun search(ctx: Context, query: String, limit: Int = 10): SearchResults {
        val url = SEARCH + URLEncoder.encode(query.trim(), "UTF-8") + "&limit=$limit"
        return ccSearches.get(url) {
            val (code, body) = searchRequest(ctx, url)
            if (code == 200) parseSearch(body)
            // The search itself is broken there (its ranking model gone, for one): the site's suggestions still answer.
            else (if (challenged(Site.SEARCH)) null else suggestions(ctx, query))
                ?: error(failure(ctx, url, ctx.getString(R.string.error_search_unavailable, code)))
        }
    }

    // What the site's own search box suggests: fewer answers (about ten), and no albums, which Letras has at the same address.
    private const val SUGGESTIONS = "https://solr.sscdn.co/cc/h2/?q="

    private suspend fun suggestions(ctx: Context, query: String): SearchResults? {
        val answer = searchOrNull { searchRequest(ctx, SUGGESTIONS + URLEncoder.encode(query.trim(), "UTF-8")) }
        if (answer == null || answer.first != 200) return null
        val found = runCatching { Suggestions.parse(answer.second) }.getOrNull() ?: return null
        Images.remember(found.artists.filter { it.img.isNotEmpty() }.associate { it.slug to it.img })
        val albums = letrasDocs(ctx, query).filter { it.optString("t") == "3" && it.optString("urlal").isNotBlank() }.map {
            AlbumRef(it.optString("urlal"), it.optString("txt").trim(), it.optString("art"), it.optString("dns"), it.optString("lanc"), it.optString("imgm"))
        }.distinctBy { it.key }
        return found.copy(albums = albums)
    }

    internal suspend fun searchRequest(ctx: Context, url: String, agent: String? = null): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            kotlinx.coroutines.withTimeout(15_000) {
                val gate = searchGates.getValue(requireNotNull(siteOf(url)))
                gate.withLock { kotlinx.coroutines.runInterruptible { get(ctx, url, agent = agent) } }
            }
        }

    fun parseSearch(body: String): SearchResults {
        // The endpoint may answer JSON or JSONP; keep what is between the outer braces.
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        require(start >= 0 && end > start) { "Invalid Cifra Club search response" }
        val response = JSONObject(body.substring(start, end + 1)).getJSONObject("response")
        val docs = response.getJSONArray("docs")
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
                        providerId = d.optString("id_song").takeIf { it.isNotBlank() && it != "0" },
                        edition = d.optString("album_name").takeIf(Recording::isRecordingCredit).orEmpty(),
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
        return SearchResults(artists, songs.distinctBy { it.id }, albums, response.optInt("numFound", -1).takeIf { it >= 0 })
    }

    private const val LETRAS_SEARCH = "https://solr.sscdn.co/letras/m1/?q="

    /** Docs of Letras' search (same company, same artist addresses as Cifra Club), or none. */
    private suspend fun letrasDocs(ctx: Context, query: String): List<JSONObject> = withContext(Dispatchers.IO) {
        val answer = withTimeoutOrNull(10_000) {
            runCatching { kotlinx.coroutines.runInterruptible { get(ctx, LETRAS_SEARCH + URLEncoder.encode(query.trim(), "UTF-8")) } }.getOrNull()
        } ?: return@withContext emptyList()
        val body = answer.second
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (answer.first != 200 || start < 0 || end <= start) return@withContext emptyList()
        val docs = runCatching { JSONObject(body.substring(start, end + 1)).optJSONObject("response")?.optJSONArray("docs") }.getOrNull()
            ?: return@withContext emptyList()
        (0 until docs.length()).map { docs.getJSONObject(it) }
    }

    /**
     * Up to `max` artists for a search: the search's own, then the artists of
     * the songs and albums it found, then those Letras knows by that name.
     */
    suspend fun moreArtists(ctx: Context, query: String, r: SearchResults, max: Int = 10): List<ArtistRef> {
        val out = LinkedHashMap<String, ArtistRef>()
        r.artists.forEach { out.putIfAbsent(it.slug, it) }
        fun add(slug: String, name: String) {
            if (out.size < max && slug.isNotBlank() && name.isNotBlank()) out.putIfAbsent(slug, ArtistRef(slug, name, Images.artist(slug) ?: ""))
        }
        if (out.size < max) {
            val pics = HashMap<String, String>()
            for (d in letrasDocs(ctx, query)) {
                if (d.optString("t") != "1") continue
                val slug = d.optString("dns")
                val img = d.optString("imgm")
                if (img.isNotEmpty() && Images.artist(slug) == null) pics[slug] = img
                if (out.size < max && slug.isNotBlank()) out.putIfAbsent(slug, ArtistRef(slug, d.optString("art").ifBlank { d.optString("txt") }.trim(), img))
            }
            Images.remember(pics)
        }
        r.songs.forEach { add(it.artistSlug, it.artist) }
        r.albums.forEach { add(it.artistSlug, it.artist) }
        return out.values.take(max).map { a -> if (a.img.isEmpty()) a.copy(img = Images.artist(a.slug) ?: "") else a }
    }

    /**
     * An artist's photo when Cifra Club's search has none (Eagles, for one):
     * Letras has the same artists, by the same address, often with a photo.
     */
    suspend fun letrasArtistPhoto(ctx: Context, slug: String, name: String): String? =
        letrasDocs(ctx, name).firstOrNull { it.optString("t") == "1" && it.optString("dns") == slug }
            ?.optString("imgm")?.takeIf { it.isNotEmpty() }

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
    private suspend fun pageHtml(ctx: Context, url: String): String? = asForeground {
        val http = withContext(Dispatchers.IO) {
            withTimeoutOrNull(15_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, url) } }.getOrNull() }
        }
        if (http != null && http.first == 200) return@asForeground http.second
        if (http != null && http.first == 404) return@asForeground null
        WebFetcher.fetch(ctx, url, WebFetcher.Wait.LINKS)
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

    /**
     * Version pages the site answered with another page or with "not found"
     * (the acoustic or bass version a song does not have): not asked for again
     * for two weeks, kept across launches, since every song opened looks for them.
     */
    private val missingVersions: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    private var missingPrefs: android.content.SharedPreferences? = null
    private const val MISSING_FOR = 14 * 24 * 3_600_000L

    private fun loadMissing(ctx: Context) {
        if (missingPrefs != null) return
        val p = ctx.getSharedPreferences("missingVersions", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - p.getLong("since", 0L) > MISSING_FOR) {
            p.edit().clear().putLong("since", System.currentTimeMillis()).apply()
        } else {
            missingVersions += p.getStringSet("urls", emptySet()).orEmpty()
        }
        missingPrefs = p
    }

    private fun noteMissing(url: String) {
        missingVersions += url
        missingPrefs?.edit()?.putStringSet("urls", HashSet(synchronized(missingVersions) { missingVersions.toList() }))?.apply()
    }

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
    suspend fun fetchSheet(
        ctx: Context, url: String, songId: String, title: String, artist: String,
        version: Boolean = false, background: Boolean = false,
    ): Sheet = if (background) readSheet(ctx, url, songId, title, artist, version) else asForeground { readSheet(ctx, url, songId, title, artist, version) }

    private suspend fun readSheet(ctx: Context, url: String, songId: String, title: String, artist: String, version: Boolean): Sheet {
        // Songsterr's sheets are data from its API, not a page.
        if (Songsterr.isSongsterr(url)) return Songsterr.sheet(ctx, url, songId, title, artist)
        if (version) loadMissing(ctx)
        if (version && url in missingVersions) error(ctx.getString(R.string.error_no_such_version))
        if (ccBlocked && isCc(url)) error(ctx.getString(R.string.error_site_busy))
        val http = withContext(Dispatchers.IO) {
            withTimeoutOrNull(15_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, url) } }.getOrNull() }
        }
        // The site says the page does not exist: no need to load it in the WebView too.
        if (http?.first == 404) {
            if (version) noteMissing(url)
            error(ctx.getString(if (version) R.string.error_no_such_version else R.string.error_open_sheet))
        }
        val html = http?.takeIf { (code, body) -> code == 200 && hasSheet(body) }?.second
            ?: WebFetcher.fetch(ctx, url, WebFetcher.Wait.CHORDS) ?: error(ctx.getString(R.string.error_open_sheet))
        // The page opened and has no sheet: a version the song does not have.
        if (html.isEmpty()) {
            if (version) noteMissing(url)
            error(ctx.getString(if (version) R.string.error_no_such_version else R.string.error_open_sheet))
        }
        val json = withContext(Dispatchers.Default) { Native.extractPage(html, url) }
        if (version) {
            val own = runCatching { JSONObject(json).optString("canonical") }.getOrDefault("")
            if (own.isNotBlank() && !samePage(own, url)) {
                noteMissing(url)
                error(ctx.getString(R.string.error_no_such_version))
            }
        }
        val sheet = withContext(Dispatchers.Default) { Sheet.fromExtract(json, url, songId, title, artist) }
        if (sheet.text.isBlank()) error(ctx.getString(R.string.error_no_sheet_on_page))
        return sheet
    }

    /**
     * `image`: the list's cover, when the page has one (Spotify). `missing`:
     * tracks of a Spotify list no chord site has, as "Artist – Title".
     * `source`: where the list came from, kept with it ("Spotify · Fulano").
     */
    class PlaylistPage(
        val title: String,
        val songs: List<SongRef>,
        val playlists: List<ListRef>,
        val image: String = "",
        val missing: List<String> = emptyList(),
        val source: String = "",
    )

    /** One playlist on a profile. `image`: its cover, or one of its albums'; `tracks` -1 when unknown. */
    class ListRef(val label: String, val url: String, val image: String = "", val tracks: Int = -1)

    /** "Site · Person", or the site alone when the page does not name its owner. */
    fun sourceOf(site: String, owner: String) = if (owner.isBlank()) site else "$site · ${owner.trim()}"

    fun isSpotify(link: String) = Native.spotifyTarget(link).isNotEmpty()

    /** A playlist shared on Ultimate Guitar ("/user/playlist/shared?h=…"). */
    fun isUgPlaylist(link: String): Boolean {
        val l = link.lowercase()
        return "ultimate-guitar.com" in l && "/playlist" in l
    }

    /**
     * A Spotify profile's public playlists: the profile page is drawn by
     * JavaScript, but the Web API lists them with the anonymous session of
     * any embed page (no account).
     */
    private suspend fun readSpotifyProfile(ctx: Context, user: String): PlaylistPage {
        val token = SPOTIFY_TOKEN_PAGES.firstNotNullOfOrNull { page ->
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(20_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, page, agent = DESKTOP_UA) } }.getOrNull() }
            }?.takeIf { it.first == 200 }?.let { JSONObject(Native.spotifyEmbed(it.second)).optString("token") }?.takeIf { it.isNotBlank() }
        } ?: error(ctx.getString(R.string.error_open_link))
        val lists = ArrayList<ListRef>()
        var owner = ""
        var next = "https://api.spotify.com/v1/users/${URLEncoder.encode(user, "UTF-8")}/playlists?limit=50"
        while (next.isNotBlank() && lists.size < 1000) {
            val page = JSONObject(Native.spotifyUserPlaylists(spotifyJson(ctx, next, token).toString(), user))
            val ps = page.getJSONArray("playlists")
            for (i in 0 until ps.length()) ps.getJSONObject(i).let { lists += ListRef(it.getString("label"), it.getString("url"), it.optString("image"), it.optInt("tracks", -1)) }
            if (owner.isBlank()) owner = page.optString("owner")
            next = page.optString("next")
        }
        if (lists.isEmpty()) error(ctx.getString(R.string.error_no_public_playlists))
        val shown = owner.ifBlank { user }
        return PlaylistPage(shown, emptyList(), lists.distinctBy { it.url }, source = sourceOf("Spotify", shown))
    }

    /** Embed pages any visitor can open, for the anonymous session a profile is read with. */
    private val SPOTIFY_TOKEN_PAGES = listOf(
        "https://open.spotify.com/embed/playlist/37i9dQZF1DXcBWIGoYBM5M",
        "https://open.spotify.com/embed/album/0ETFjACtuP2ADo6LFhL6HN",
    )

    /** A playlist shared on Ultimate Guitar: its sheets, each opened like a link to it. */
    private suspend fun readUgPlaylist(ctx: Context, url: String): PlaylistPage {
        val (code, body) = withContext(Dispatchers.IO) {
            withTimeoutOrNull(20_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, url, agent = DESKTOP_UA) } }.getOrNull() }
        } ?: error(ctx.getString(R.string.error_open_link))
        if (code != 200) error(ctx.getString(R.string.error_ug_playlist))
        val o = withContext(Dispatchers.Default) { JSONObject(Native.ugPlaylist(body)) }
        val ss = o.getJSONArray("songs")
        val songs = (0 until ss.length()).map { ss.getJSONObject(it).let { s -> SongRef.fromLink(s.getString("url"), s.getString("title"), s.getString("artist")) } }
        if (songs.isEmpty()) error(ctx.getString(R.string.error_ug_playlist))
        return PlaylistPage(o.optString("title"), songs.distinctBy { it.id }, emptyList(), source = UG_LABEL)
    }

    /**
     * A Spotify playlist or album: its name, cover and tracks come from the
     * public embed page (no account); the tracks past its first 100 are read
     * with the page's anonymous session, so there is no limit. Each
     * track is then looked for on Cifra Club, and on Ultimate Guitar when
     * Cifra Club does not have it. `onProgress(done, total)` as they are found.
     */
    private suspend fun readSpotify(ctx: Context, link: String, onProgress: (Int, Int, Boolean) -> Unit): PlaylistPage {
        val target = Native.spotifyTarget(link)
        val (code, html) = withContext(Dispatchers.IO) {
            withTimeoutOrNull(20_000) { runCatching { kotlinx.coroutines.runInterruptible { get(ctx, "https://open.spotify.com/embed/$target", agent = DESKTOP_UA) } }.getOrNull() }
        } ?: error(ctx.getString(R.string.error_open_link))
        if (code != 200) error(ctx.getString(R.string.error_open_link))
        val o = withContext(Dispatchers.Default) { JSONObject(Native.spotifyEmbed(html)) }
        val ts = o.getJSONArray("tracks")
        // The embed page names the first 100 tracks; the rest are read with its session.
        val named = HashMap<String, Pair<String, String>>()
        val embedOrder = ArrayList<String>()
        for (i in 0 until ts.length()) {
            val t = ts.getJSONObject(i)
            val uri = t.optString("uri").ifBlank { "embed:$i" }
            named[uri] = t.getString("title") to t.getString("artist")
            embedOrder += uri
        }
        val token = o.optString("token")
        val all = if (token.isBlank()) embedOrder else runCatching { spotifyUris(ctx, target, token) }.getOrNull()?.takeIf { it.size > embedOrder.size } ?: embedOrder
        val unnamed = all.filter { it !in named }
        if (unnamed.isNotEmpty()) {
            var read = 0
            onProgress(0, unnamed.size, true)
            val gate = kotlinx.coroutines.sync.Semaphore(8)
            val got = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
            kotlinx.coroutines.coroutineScope {
                unnamed.forEach { uri ->
                    launch {
                        gate.withPermit { runCatching { spotifyTrack(ctx, uri, token) }.getOrNull()?.let { got[uri] = it } }
                        withContext(Dispatchers.Main) { read++; onProgress(read, unnamed.size, true) }
                    }
                }
            }
            named.putAll(got)
        }
        val tracks = all.mapNotNull { named[it] }.filter { it.first.isNotBlank() }
        if (tracks.isEmpty()) error(ctx.getString(R.string.error_no_songs_on_page))
        val found = arrayOfNulls<SongRef>(tracks.size)
        var done = 0
        onProgress(0, tracks.size, false)
        val gate = kotlinx.coroutines.sync.Semaphore(4)
        kotlinx.coroutines.coroutineScope {
            tracks.forEachIndexed { i, (title, artist) ->
                launch {
                    gate.withPermit { found[i] = runCatching { matchTrack(ctx, title, artist) }.getOrNull() }
                    withContext(Dispatchers.Main) { done++; onProgress(done, tracks.size, false) }
                }
            }
        }
        val songs = found.filterNotNull().distinctBy { it.id }
        val missing = tracks.indices.filter { found[it] == null }.map { "${tracks[it].second} – ${tracks[it].first}" }
        return PlaylistPage(o.optString("title"), songs, emptyList(), o.optString("image"), missing, sourceOf("Spotify", o.optString("owner")))
    }

    private const val SPCLIENT = "https://spclient.wg.spotify.com"

    private suspend fun spotifyJson(ctx: Context, url: String, token: String): JSONObject = withContext(Dispatchers.IO) {
        val (code, body) = kotlinx.coroutines.withTimeout(30_000) {
            kotlinx.coroutines.runInterruptible {
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 15000; c.readTimeout = 30000
                    c.setRequestProperty("User-Agent", DESKTOP_UA)
                    c.setRequestProperty("Authorization", "Bearer $token")
                    c.setRequestProperty("Accept", "application/json")
                    val code = c.responseCode
                    code to ((if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "")
                } finally {
                    c.disconnect()
                }
            }
        }
        if (code != 200) error("spotify $code")
        JSONObject(body)
    }

    /**
     * Every track of a Spotify playlist or album, in order, as "spotify:track:<id>"
     * (no limit: a playlist is read in pages; episodes and local files are left out).
     */
    private suspend fun spotifyUris(ctx: Context, target: String, token: String): List<String> {
        val (kind, id) = target.split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val out = ArrayList<String>()
        if (kind == "album") {
            val a = spotifyJson(ctx, "$SPCLIENT/metadata/4/album/${Native.spotifyGid(id)}?market=from_token", token)
            val discs = a.optJSONArray("disc") ?: return out
            for (d in 0 until discs.length()) {
                val tr = discs.getJSONObject(d).optJSONArray("track") ?: continue
                for (i in 0 until tr.length()) tr.getJSONObject(i).optString("gid").takeIf { it.isNotBlank() }?.let { out += "gid:$it" }
            }
            return out
        }
        var from = 0
        while (true) {
            val p = spotifyJson(ctx, "$SPCLIENT/playlist/v2/playlist/$id?decorate=length&from=$from&length=1000", token)
            val items = p.optJSONObject("contents")?.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val uri = items.getJSONObject(i).optString("uri")
                if (uri.startsWith("spotify:track:")) out += uri
            }
            from += items.length()
            if (items.length() == 0 || from >= p.optInt("length", from)) break
        }
        return out
    }

    /** A track's name and first artist, from its metadata ("spotify:track:<id>" or "gid:<hex>"). */
    private suspend fun spotifyTrack(ctx: Context, uri: String, token: String): Pair<String, String>? {
        val gid = if (uri.startsWith("gid:")) uri.removePrefix("gid:") else Native.spotifyGid(uri.substringAfterLast(':'))
        if (gid.isBlank()) return null
        val meta = spotifyJson(ctx, "$SPCLIENT/metadata/4/track/$gid?market=from_token", token)
        val t = JSONObject(Native.spotifyTrack(meta.toString()))
        return (t.getString("title") to t.getString("artist")).takeIf { it.first.isNotBlank() }
    }

    /** Words a chord site may leave out of a name: "The Beatles" is "Beatles" there sometimes. */
    private fun bare(s: String) = loose(s.replace(Regex("^(the|os|as|o|a)\\s+", RegexOption.IGNORE_CASE), ""))

    /** A Spotify track on Cifra Club (or Ultimate Guitar): matched by artist and title. */
    private suspend fun matchTrack(ctx: Context, title: String, artist: String): SongRef? {
        if (title.isBlank() || artist.isBlank()) return null
        val original = Transcription(SongRef("spotify/track", title, artist))
        val a = bare(artist)
        fun matches(ref: SongRef): Boolean {
            if (bare(ref.artist) != a) return false
            val candidate = Transcription(ref)
            if (candidate.info.scope != original.info.scope ||
                candidate.info.acousticArrangement != original.info.acousticArrangement) return false
            if (original.recording.unidentified == null) {
                return candidate.recording == original.recording && candidate.song.title == original.song.title
            }
            // A nominal title match is useful only if neither catalog names a recording.
            return original.info.kind == Recording.Kind.UNKNOWN && candidate.info.kind == Recording.Kind.UNKNOWN &&
                loose(title) == loose(ref.title)
        }
        val query = "$artist $title"
        val cc = searchOrNull { search(ctx, query, limit = 30).songs }.orEmpty()
        cc.firstOrNull(::matches)?.let { return it }
        return searchOrNull { ugSongs(ctx, query) }.orEmpty().firstOrNull(::matches)
    }

    /**
     * Reads a playlist (its songs) or a profile (its playlists): Cifra Club,
     * Spotify or a playlist shared on Ultimate Guitar. Cifra Club's lists are
     * often drawn by JavaScript, so when plain HTTP finds nothing the page is
     * loaded in the WebView and read once it settles.
     */
    suspend fun readPlaylistPage(
        ctx: Context, url: String, background: Boolean = false, onProgress: (Int, Int, Boolean) -> Unit = { _, _, _ -> },
    ): PlaylistPage = if (background) readPlaylist(ctx, url, onProgress) else asForeground { readPlaylist(ctx, url, onProgress) }

    private suspend fun readPlaylist(ctx: Context, url: String, onProgress: (Int, Int, Boolean) -> Unit): PlaylistPage {
        val spotify = Native.spotifyTarget(url)
        if (spotify.startsWith("user/")) return readSpotifyProfile(ctx, spotify.removePrefix("user/"))
        if (spotify.isNotEmpty()) return readSpotify(ctx, url, onProgress)
        if (isUgPlaylist(url)) return readUgPlaylist(ctx, url)
        if (ccBlocked && isCc(url)) error(ctx.getString(R.string.error_site_busy))
        fun parse(html: String): PlaylistPage {
            val o = JSONObject(Native.playlistLinks(html, url))
            val ss = o.getJSONArray("songs")
            val ps = o.getJSONArray("playlists")
            val songs = (0 until ss.length()).map {
                val s = ss.getJSONObject(it)
                val id = s.getString("id")
                SongRef(id, s.getString("label"), s.optString("artist").ifBlank { prettySlug(id.substringBefore('/')) })
            }
            val lists = (0 until ps.length()).map { ps.getJSONObject(it).let { p -> ListRef(p.getString("label"), p.getString("url"), p.optString("image")) } }
            return PlaylistPage(o.optString("title"), songs, lists, source = sourceOf(CC_LABEL, o.optString("owner")))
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
    class UgTab(
        val title: String, val artist: String, val kind: String, val url: String,
        val rating: Float, val votes: Int, val version: Int, val providerId: String?,
        val performance: String = "", val part: String = "",
    ) {
        fun ref() = SongRef.fromLink(url, title, artist).copy(
            providerId = providerId,
            edition = listOfNotNull(
                performance.takeIf { it.isNotBlank() }?.let { if (it.startsWith("Live ", true)) it else "Live at $it" },
                part.takeIf { it.lowercase() in setOf("intro", "solo", "outro", "jam") },
            ).joinToString(" "),
            variantLabel = when (kind) { "bass" -> "Baixo"; "tab" -> "Tab"; else -> "Cifra" } +
                if (version > 1) " #$version" else "",
        )
    }

    fun isUg(url: String) = "ultimate-guitar.com/tab/" in url

    /** A song's own sheet, not one of its versions: Cifra Club's <artist>/<song>/, an Ultimate Guitar chords or tab page. */
    fun isMainSheet(url: String): Boolean =
        if (isUg(url)) ugKind(url) != "bass"
        else isCc(url) && runCatching { URL(url).path.trim('/').split('/').size == 2 }.getOrDefault(false)

    /** "chords", "tab" or "bass" out of an address such as ".../wonderwall-chords-27596". */
    fun ugKind(url: String): String = when (Regex("-(chords|tabs|bass)-\\d+/?$").find(url)?.groupValues?.get(1)) {
        "chords" -> "chords"
        "tabs" -> "tab"
        "bass" -> "bass"
        else -> ""
    }

    /** The site's codes for a kind of sheet, to search only for it. */
    private val UG_TYPES = mapOf("tab" to 200, "chords" to 300, "bass" to 400)

    private val ugSearches = SearchCache<List<UgTab>>()

    suspend fun ugSearch(ctx: Context, query: String, kind: String? = null, page: Int = 1): List<UgTab> {
        val type = UG_TYPES[kind]?.let { "&type=$it" } ?: ""
        val url = UG_SEARCH + URLEncoder.encode(query.trim(), "UTF-8") + type +
            if (page > 1) "&page=$page" else ""
        return ugSearches.get(url) {
            val (code, body) = searchRequest(ctx, url, DESKTOP_UA)
            // With nothing found the site answers its page, empty, as a 404.
            if (code != 200 && !(code == 404 && "js-store" in body)) error(failure(ctx, url, ctx.getString(R.string.error_ug_search_unavailable, code)))
            val rs = JSONObject(Native.ugSearch(body)).getJSONArray("results")
            (0 until rs.length()).map { i ->
                rs.getJSONObject(i).let {
                    UgTab(it.getString("title"), it.getString("artist"), it.getString("kind"), it.getString("url"),
                        it.optInt("rating100") / 100f, it.optInt("votes"), it.optInt("version", 1),
                        it.optString("id").takeIf(String::isNotBlank), it.optString("performance"), it.optString("part"))
                }
            }
        }
    }

    suspend fun ugSongs(ctx: Context, query: String, page: Int = 1): List<SongRef> =
        ugSearch(ctx, query, page = page)
            .sortedWith(compareBy<UgTab> { listOf("chords", "tab", "bass").indexOf(it.kind) }.thenByDescending { it.votes })
            .map(UgTab::ref)

    // The same song on the other site is kept among a sheet's versions under these labels.
    const val UG_LABEL = "Ultimate Guitar"
    const val CC_LABEL = "Cifra Club"

    fun isOtherSite(v: Version) = v.label == UG_LABEL || v.label == CC_LABEL || v.label == Songsterr.LABEL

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

    /**
     * Each song once: the same address, or the same name by the same artist
     * (a list can hold one song twice, under two addresses).
     */
    fun distinctSongs(songs: List<SongRef>): List<SongRef> =
        songs.distinctBy { it.id }.distinctBy { loose(it.title) + "\u0000" + loose(it.artist).ifEmpty { it.id } }

    suspend fun counterpart(ctx: Context, song: SongRef, ug: Boolean): SongRef? {
        val original = Transcription(song)
        if (original.recording.unidentified != null) return null
        val query = "${song.artist} ${song.title}"
        val candidates = if (ug) ugSongs(ctx, query) else search(ctx, query, limit = 30).songs
        return preferredTranscription(original, candidates.map(::Transcription),
            if (ug) SheetSource.ULTIMATE_GUITAR.preference else SheetSource.CIFRA_CLUB.preference)?.ref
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
    suspend fun ugVersions(ctx: Context, sheet: Sheet, original: Transcription): List<Version> {
        if (original.recording.unidentified != null && original.info.kind != Recording.Kind.UNKNOWN) return emptyList()
        // A version's title reads "Song (Tab)": the search knows the song's own name.
        val title = sheet.title.replace(Regex("\\s*\\((Tab|Baixo)\\)$"), "")
        val found = searchOrNull { ugSearch(ctx, "${sheet.artist} $title") }
        // A search that failed is asked again the next time the song opens.
        if (found == null) return emptyList()
        ugLooked += sheet.url
        val own = ugKind(sheet.url)
        val names = mapOf("chords" to "Cifra", "tab" to "Tab", "bass" to "Baixo")
        return listOf("chords", "tab", "bass").filter { it != own && sheet.versions.none { v -> isUg(v.url) && ugKind(v.url) == it } }.mapNotNull { kind ->
            fun best(tabs: List<UgTab>) = tabs.filter {
                val candidate = Transcription(it.ref())
                val sameDefault = original.info.kind == Recording.Kind.UNKNOWN &&
                    candidate.info.kind == Recording.Kind.UNKNOWN && original.sameSong(candidate)
                it.kind == kind && (original.confirmedMatch(candidate) || sameDefault) && original.info.scope == candidate.info.scope &&
                    original.info.acousticArrangement == candidate.info.acousticArrangement
            }.maxByOrNull { it.votes }
            // Not on the first page of all kinds: search that kind alone.
            (best(found) ?: searchOrNull { best(ugSearch(ctx, "${sheet.artist} $title", kind)) })
                ?.let { Version(names.getValue(kind), it.url) }
        }
    }

    /** A version's name out of its sheet's title: "Dosed (Versão 2)" -> "Versão 2". */
    fun versionNameOf(title: String): String =
        Regex("""\(([^()]+)\)\s*$""").find(title)?.groupValues?.get(1)?.trim().orEmpty()

    /** A version's name out of its Cifra Club link: "…/dosed/versao-2.html" -> "Versão 2". */
    fun versionNameOfLink(link: String): String {
        val slug = link.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/').removeSuffix(".html")
        if (slug.isBlank() || !link.substringBefore('?').endsWith(".html")) return ""
        return slug.replace("versao", "versão").replace('-', ' ').trim()
    }

    /**
     * The song a version link belongs to, when the link is one version of a
     * song and not the song itself: Cifra Club's "/artist/song/versao-2.html"
     * belongs to "/artist/song/"; any other sheet (an Ultimate Guitar one) to
     * the same song on Cifra Club, found by artist and title. Null otherwise.
     */
    suspend fun mainSongOf(ctx: Context, link: String, sheet: Sheet): SongRef? {
        val u = link.substringAfter("://").substringBefore('#').substringBefore('?')
        val host = u.substringBefore('/')
        val segs = u.substringAfter('/', "").trim('/').split('/').filter { it.isNotEmpty() }
        val name = sheet.title.replace(Regex("""\s*\((?:Tab|Baixo)\)\s*$"""), "").trim()
        if (host.endsWith("cifraclub.com.br")) {
            if (segs.size == 3 && segs[2].endsWith(".html")) return SongRef("${segs[0]}/${segs[1]}", name, sheet.artist)
            return null
        }
        if (!isUg(link) || name.isBlank() || sheet.artist.isBlank()) return null
        val ref = searchOrNull { counterpart(ctx, SongRef.fromLink(link, name, sheet.artist), ug = false) } ?: return null
        return ref.takeIf { !it.id.startsWith("web/") }
    }

    fun prettySlug(slug: String) = slug.split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    fun isPlaylistLink(link: String): Boolean {
        val l = link.lowercase()
        return isSpotify(link) || isUgPlaylist(link) || ("cifraclub" in l && ("playlist" in l || "/musico/" in l || "/repertorio/" in l || "/@" in l))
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
    enum class Wait { CHORDS, LINKS, VERSIONS }

    // The public version menu is rendered only after "Mais" is opened.
    private const val VERSION_MENU = """
        (function(){
            if(document.readyState !== 'complete') return null;
            if(!window.readerReady) { window.readerReady = Date.now(); return null; }
            if(Date.now() - window.readerReady < 1200) return null;
            const menu = document.getElementById('chips-title')?.parentElement;
            if(!menu) return null;
            if(!window.readerOpened) {
                const more = Array.from(menu.querySelectorAll('button')).find(b => b.textContent.trim() === 'Mais');
                if(!more) return [];
                window.readerPrevious = new Set(document.links);
                more.click();
                window.readerOpened = Date.now();
                return null;
            }
            // Ignore links already on the page (lessons, contributors and the default tabs).
            const links = Array.from(document.links).filter(a =>
                !window.readerPrevious.has(a) && a.origin === location.origin &&
                a.pathname.startsWith(location.pathname) && a.pathname.endsWith('.html') &&
                a.innerText.trim());
            if(links.length && Date.now() - window.readerOpened > 1200)
                return links.map(a => [a.innerText.trim().split('\n')[0].trim(), a.pathname]);
            if(Date.now() - window.readerOpened > 4500 && document.body.innerText.includes('Cifras e transcrições')) return [];
            return null;
        })()
    """

    suspend fun versions(ctx: Context, url: String): List<Version>? {
        if (!url.startsWith(Source.SITE + "/") || !Source.isMainSheet(url)) return null
        val data = withContext(Dispatchers.Main) {
            gate.withLock { load(ctx, url, Wait.VERSIONS, 15_000) }
        } ?: return null
        val rows = JSONArray(data)
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONArray(index)
            val link = Source.SITE + row.getString(1)
            if (link.startsWith(url)) Version(row.getString(0), link, fromMenu = true) else null
        }.distinctBy { it.url }
    }

    /** Answers "denied" on the bot wall's refusal page, else what follows it does. */
    private const val DENIED = "document.title.indexOf('Access Denied')==0?'denied':"

    private val allowedHosts = listOf("cifraclub", "sscdn", "cloudflare", "akamai", "gstatic", "googleapis", "ultimate-guitar", "ugstatic")

    /**
     * One page at a time: two WebViews loading the site together both stall
     * (seen on a Galaxy S10e: two 25 s timeouts, taken for the site refusing),
     * and a page already loading is shared, not loaded twice (the background
     * download and the sheet just opened, often the same song).
     */
    private val gate = kotlinx.coroutines.sync.Mutex()
    private val loading = HashMap<String, kotlinx.coroutines.Deferred<String?>>()
    /** Loads outlive the caller that started them: another one may be waiting for the same page. */
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)

    suspend fun fetch(ctx: Context, url: String, wait: Wait, timeoutMs: Long = 25_000): String? = withContext(Dispatchers.Main) {
        val key = "$wait $url"
        val shared = loading[key] ?: scope.async {
            try {
                gate.withLock { load(ctx, url, wait, timeoutMs) }
            } finally {
                loading.remove(key)
            }
        }.also { loading[key] = it }
        shared.await()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun load(ctx: Context, url: String, wait: Wait, timeoutMs: Long): String? = withContext(Dispatchers.Main) {
        val cc = Source.isCc(url)
        if (cc && Source.ccBlocked) return@withContext null
        Source.noteAsked(url)
        val t0 = android.os.SystemClock.elapsedRealtime()
        Source.log("webview $url")
        // A list around the answer: null from here is the page never settling.
        val got = withTimeoutOrNull(timeoutMs) {
            listOf(suspendCancellableCoroutine<String?> { cont ->
                val handler = Handler(Looper.getMainLooper())
                val wv = WebView(ctx.applicationContext)
                // The responsive version picker needs a real viewport for layout.
                val host = if (wait == Wait.VERSIONS) (ctx as? android.app.Activity)
                    ?.findViewById<android.view.ViewGroup>(android.R.id.content) else null
                if (wait == Wait.VERSIONS) {
                    wv.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    wv.isFocusable = false
                    val metrics = ctx.resources.displayMetrics
                    wv.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
                    host?.addView(wv, 0, android.view.ViewGroup.LayoutParams(-1, -1))
                }
                var done = false
                fun finish(result: String?) {
                    if (done) return
                    done = true
                    handler.removeCallbacksAndMessages(null)
                    host?.removeView(wv)
                    wv.stopLoading()
                    // Destroyed once it has stopped reporting the page's loading, which it still does for a moment.
                    handler.postDelayed({ wv.destroy() }, 1_000)
                    cont.resume(result)
                }
                wv.settings.apply {
                    if (wait == Wait.VERSIONS) cacheMode = android.webkit.WebSettings.LOAD_CACHE_ELSE_NETWORK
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
                        // A Cifra Club sheet comes in the page's own HTML: nothing else of the
                        // page is asked for. Its ~60 scripts and styles, cut off when the chords
                        // show up and the WebView goes, got the connection held back by the
                        // site's CDN after two or three songs (25 s stalls).
                        val ok = allowedHosts.any { host.contains(it) } && !(cc && wait == Wait.CHORDS && !request.isForMainFrame)
                        if (ok) return null
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }
                var lastCount = -1
                var steady = 0
                val poll = object : Runnable {
                    override fun run() {
                        if (done) return
                        // The bot wall's refusal ("Access Denied") never turns into the page: stop
                        // now, and leave the site alone for a while.
                        val js = DENIED + when (wait) {
                            Wait.VERSIONS -> VERSION_MENU
                            // "done" once the page has finished loading without chords (a song taken down by the site).
                            Wait.CHORDS -> "(function(){var h=document.documentElement.outerHTML;return (document.querySelector('pre')||h.indexOf('wiki_tab')>=0)?h:(document.readyState=='complete'?'done':null)})()"
                            // Lists render late, after the page says it is complete: wait
                            // until the number of links has stopped changing for a while.
                            Wait.LINKS -> "(function(){return document.readyState=='complete'?String(document.querySelectorAll('a[href]').length):null})()"
                        }
                        wv.evaluateJavascript(js) { v ->
                            if (v == "\"denied\"") {
                                if (cc) Source.noteCcBlocked()
                                finish(null)
                            } else if (v == null || v == "null") {

                                handler.postDelayed(this, 600)
                            } else if (wait == Wait.VERSIONS) {
                                finish(v)
                            } else if (v == "\"done\"") {
                                // Loaded, and still no chords a few seconds later: there are none ("", not null: the page answered).
                                if (++steady >= 5) finish("") else handler.postDelayed(this, 600)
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
                cont.invokeOnCancellation { handler.post {
                    finish(null)
                } }
                wv.loadUrl(url)
                handler.postDelayed(poll, 800)
            })
        }
        Source.log("webview ${if (got == null) "timeout" else if (got.first() == null) "denied/none" else "ok"} ${android.os.SystemClock.elapsedRealtime() - t0}ms $url")
        if (cc && wait == Wait.CHORDS) Source.noteCcTimeout(got == null, background = !Source.foregroundBusy)
        if (cc && got?.first() != null) Source.noteCcAnswered()
        got?.first()
    }
}
