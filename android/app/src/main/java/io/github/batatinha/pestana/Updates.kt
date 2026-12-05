package io.github.batatinha.pestana

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updates from the app's own GitHub releases: the newest release (tag v*)
 * is compared with the installed version, and
 * its APK for this phone's architecture is downloaded, checked against the
 * release's SHA256SUMS.txt and handed to Android's package installer. Android
 * itself refuses an APK signed with a different key than the installed app.
 */
object Updates {
    const val REPO = "batatinhafcbatatinha-pixel/pestana"
    private const val API = "https://api.github.com/repos/$REPO/releases?per_page=20"
    private val PREFIXES = listOf("v")

    data class Release(
        val version: String,
        val apkName: String,
        val apkUrl: String,
        val sumsUrl: String?,
        val pageUrl: String,
    )

    /** "v0.6.0" → [0, 6, 0]; null for a tag that is not a release. */
    fun versionOf(tag: String): List<Int>? {
        val rest = PREFIXES.firstOrNull { tag.startsWith(it) }?.let { tag.removePrefix(it) } ?: return null
        return parse(rest)
    }

    /** "0.3.0" → [0, 3, 0]; anything after a "-" or "+" (a build label) is ignored. */
    fun parse(version: String): List<Int>? {
        val parts = version.trim().substringBefore('-').substringBefore('+').split('.')
        return parts.map { it.toIntOrNull() ?: return null }.takeIf { it.isNotEmpty() }
    }

    /** Whether version [a] comes after [b]; missing parts count as zero. */
    fun isNewer(a: List<Int>, b: List<Int>): Boolean {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * The newest release in GitHub's [json] list that is newer than [current]
     * and has an APK for [abi] (the phone's preferred one), or null.
     */
    fun pick(json: String, current: String, abi: String): Release? {
        val installed = parse(current) ?: return null
        val wantsX86 = abi == "x86_64"
        val list = JSONArray(json)
        var best: Pair<List<Int>, Release>? = null
        for (i in 0 until list.length()) {
            val r = list.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val version = versionOf(r.optString("tag_name")) ?: continue
            if (!isNewer(version, installed)) continue
            if (best != null && !isNewer(version, best.first)) continue
            val assets = r.optJSONArray("assets") ?: continue
            var apk: Pair<String, String>? = null
            var sums: String? = null
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                if (name == "SHA256SUMS.txt") sums = url
                // "pestana-0.6.0-android.apk" (arm64) and "pestana-0.6.0-android-x86_64.apk".
                if (name.endsWith(".apk") && name.endsWith("-x86_64.apk") == wantsX86) apk = name to url
            }
            val (apkName, apkUrl) = apk ?: continue
            best = version to Release(version.joinToString("."), apkName, apkUrl, sums, r.optString("html_url"))
        }
        return best?.second
    }

    /** The checksum [sums] (a SHA256SUMS.txt) gives for [file], or null. */
    fun checksumFor(sums: String, file: String): String? = sums.lineSequence()
        .map { it.trim().split(Regex("\\s+"), limit = 2) }
        .firstOrNull { it.size == 2 && it[1].removePrefix("*") == file }
        ?.get(0)?.lowercase()

    /** The release page, for a phone that will not install it from here. */
    const val PAGE = "https://github.com/$REPO/releases/latest"

    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Pestana")
        }

    private fun fetchText(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode != 200) error("GitHub answered ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Blocking: the newest release newer than this install, or null. */
    fun latest(context: Context): Release? =
        pick(fetchText(API), installedVersion(context), Build.SUPPORTED_ABIS.firstOrNull().orEmpty())

    /** Blocking: downloads the APK into the cache and checks its checksum. */
    fun download(context: Context, release: Release, progress: (Float) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, release.apkName)
        val digest = MessageDigest.getInstance("SHA-256")
        val c = open(release.apkUrl)
        try {
            if (c.responseCode != 200) error("GitHub answered ${c.responseCode}")
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        if (total > 0) progress(done.toFloat() / total)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        release.sumsUrl?.let { url ->
            val expected = checksumFor(fetchText(url), release.apkName)
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (expected != null && expected != actual) {
                file.delete()
                error("The downloaded update does not match its checksum.")
            }
        }
        return file
    }

    /** Whether Android lets Pestana install apps; if not, the user allows it in Settings. */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData(android.net.Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Blocking: hands [apk] to the package installer, which asks the user to confirm. */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val intent = PendingIntent.getBroadcast(
                context, id, Intent(context, UpdateReceiver::class.java), flags,
            )
            session.commit(intent.intentSender)
        }
    }
}

/** Shows Android's install confirmation when the installer asks for it. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(context::startActivity)
            }
            // Installed (the app restarts), or the user said no.
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                android.widget.Toast.makeText(
                    context,
                    context.getString(R.string.update_failed, message ?: ""),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}
