package io.github.batatinha.pestana

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Picture URLs for artists ("artist-slug") and albums ("artist-slug/album-slug").
 * Every search result feeds it, so favorites, playlists and history show photos
 * too. Only URLs are stored (a few bytes each); the pictures themselves live in
 * Coil's memory cache, like Spotifast, so the app's storage never grows.
 */
object Images {
    private val urls = mutableStateMapOf<String, String>()
    private var db: Db? = null
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tried = HashSet<String>()
    private val lookups = Semaphore(2)

    fun init(db: Db) {
        this.db = db
        io.launch {
            val all = db.allImages()
            launch(Dispatchers.Main) { all.forEach { (k, v) -> urls.putIfAbsent(k, v) } }
        }
    }

    fun artist(slug: String): String? = urls[slug]
    fun album(key: String): String? = urls[key]

    fun remember(map: Map<String, String>) {
        val fresh = map.filter { (k, v) -> v.isNotEmpty() && urls[k] != v }
        if (fresh.isEmpty()) return
        io.launch {
            db?.saveImages(fresh)
            launch(Dispatchers.Main) { urls.putAll(fresh) }
        }
    }

    /** Looks up an artist's photo once (e.g. songs imported from a playlist). */
    fun ensureArtist(ctx: Context, slug: String) {
        if (slug.isEmpty() || urls.containsKey(slug) || slug == "local" || slug == "web") return
        synchronized(tried) { if (!tried.add(slug)) return }
        io.launch {
            lookups.withPermit {
                val name = Source.prettySlug(slug)
                val r = runCatching { Source.search(ctx, name) }.getOrNull()
                // Cifra Club has no photo of some artists (Eagles): Letras, same catalog, often has.
                val own = r?.artists?.firstOrNull { it.slug == slug }?.img.orEmpty()
                if (own.isEmpty() && !urls.containsKey(slug)) {
                    val who = r?.artists?.firstOrNull { it.slug == slug }?.name ?: r?.songs?.firstOrNull { it.artistSlug == slug }?.artist ?: name
                    runCatching { Source.letrasArtistPhoto(ctx, slug, who) }.getOrNull()?.let { remember(mapOf(slug to it)) }
                }
            }
        }
    }
}

/**
 * Covers the user picks for their playlists: copied into the app's own files
 * (made smaller), so they stay when the photo leaves the gallery.
 */
object Covers {
    private const val MAX = 800

    /** Saves the picture at `uri` as playlist `id`'s cover; returns its address. */
    fun save(ctx: Context, id: Long, uri: android.net.Uri): String {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("not an image")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) } ?: error("not an image")
        val scale = minOf(1f, MAX.toFloat() / maxOf(bmp.width, bmp.height))
        val out = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        val dir = java.io.File(ctx.filesDir, "covers").apply { mkdirs() }
        // A new name each time, so no cached copy of the old one is shown.
        val f = java.io.File(dir, "$id-${System.currentTimeMillis()}.jpg")
        f.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
        return android.net.Uri.fromFile(f).toString()
    }

    /** Deletes a cover file the user picked (a Spotify cover is only an address). */
    fun drop(image: String?) {
        if (image == null || !image.startsWith("file:")) return
        runCatching { android.net.Uri.parse(image).path?.let { java.io.File(it).delete() } }
    }
}
