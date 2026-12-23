package io.github.batatinha.pestana

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything the app keeps lives in one small SQLite file on the phone:
 * downloaded sheets (offline cache), favorites, playlists, per-song settings
 * and history. No account, no server.
 */
class Db(context: Context) : SQLiteOpenHelper(context, "pestana.db", null, 15) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE sheets(url TEXT PRIMARY KEY, song_id TEXT NOT NULL, title TEXT, artist TEXT,
               key TEXT, capo INTEGER, tuning TEXT, text TEXT, versions TEXT, fetched INTEGER)""",
        )
        db.execSQL("CREATE INDEX sheets_song ON sheets(song_id)")
        db.execSQL(
            """CREATE TABLE favs(kind TEXT NOT NULL, id TEXT NOT NULL, title TEXT, sub TEXT, extra TEXT,
               ts INTEGER, pos INTEGER, pinned INTEGER, PRIMARY KEY(kind, id))""",
        )
        db.execSQL("CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created INTEGER, image TEXT, pos INTEGER, pinned INTEGER, source TEXT, modified INTEGER)")
        db.execSQL(
            """CREATE TABLE playlist_items(playlist INTEGER NOT NULL, pos INTEGER, song_id TEXT NOT NULL,
               title TEXT, artist TEXT, PRIMARY KEY(playlist, song_id))""",
        )
        db.execSQL("CREATE TABLE prefs(song_id TEXT PRIMARY KEY, transpose INTEGER, speed INTEGER, simplify INTEGER, capo INTEGER, section TEXT, tuning INTEGER, shapes TEXT, opened TEXT, used INTEGER)")
        db.execSQL("CREATE TABLE recents(song_id TEXT PRIMARY KEY, title TEXT, artist TEXT, ts INTEGER)")
        createImages(db)
        createAlbumSongs(db)
        createSongInfo(db)
        createUserVersions(db)
        createCatalog(db)
    }

    private fun createCatalog(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE song_refs(id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL,
               artist_slug TEXT, album TEXT, album_slug TEXT, url TEXT NOT NULL, external_id TEXT NOT NULL,
               edition TEXT, variant_label TEXT, work_artist TEXT NOT NULL, work_title TEXT NOT NULL,
               seen INTEGER NOT NULL, kept INTEGER NOT NULL DEFAULT 0)""",
        )
        db.execSQL("CREATE INDEX song_refs_work ON song_refs(work_artist, work_title)")
    }

    /**
     * Versions of a song the user opened by their own link ("…/song/versao-2.html"):
     * shown among the song's versions and kept offline, listed in "My sheets".
     */
    private fun createUserVersions(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS user_versions(song_id TEXT NOT NULL, url TEXT NOT NULL, label TEXT,
               title TEXT, artist TEXT, ts INTEGER, PRIMARY KEY(song_id, url))""",
        )
    }

    /** The album each song came out on, as the site's search tells it (playlist sorting). */
    private fun createSongInfo(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS song_info(song_id TEXT PRIMARY KEY, album TEXT, album_slug TEXT, year INTEGER)")
    }

    /** Tracks of each favorite album, so their sheets are kept (and dropped with the album). */
    private fun createAlbumSongs(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS album_songs(album TEXT NOT NULL, song_id TEXT NOT NULL, title TEXT, artist TEXT,
               PRIMARY KEY(album, song_id))""",
        )
    }

    /** Picture URLs by artist slug or "artist/album" key (only URLs; bitmaps stay in memory). */
    private fun createImages(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS images(key TEXT PRIMARY KEY, url TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createImages(db)
        if (oldVersion < 3) createAlbumSongs(db)
        if (oldVersion < 4) createSongInfo(db)
        // The version (Principal, Simplificada…) last opened of each song.
        if (oldVersion < 5) db.execSQL("ALTER TABLE prefs ADD COLUMN section TEXT")
        if (oldVersion < 6) db.execSQL("ALTER TABLE prefs ADD COLUMN tuning INTEGER")
        // The chord diagrams chosen for the song (SongPrefs.shapes).
        if (oldVersion < 7) db.execSQL("ALTER TABLE prefs ADD COLUMN shapes TEXT")
        // Sheets read by an older parser (key, tuning): shown as they are, read again when opened online.
        if (oldVersion < 8) db.execSQL("UPDATE sheets SET fetched = 0 WHERE url NOT LIKE 'local:%'")
        // A playlist's picture (a Spotify playlist's cover) and versions added by link.
        // Order and pins chosen by the user, for playlists and favorite songs.
        if (oldVersion < 9) {
            db.execSQL("ALTER TABLE playlists ADD COLUMN image TEXT")
            db.execSQL("ALTER TABLE playlists ADD COLUMN pos INTEGER")
            db.execSQL("ALTER TABLE playlists ADD COLUMN pinned INTEGER")
            db.execSQL("ALTER TABLE favs ADD COLUMN pos INTEGER")
            db.execSQL("ALTER TABLE favs ADD COLUMN pinned INTEGER")
            createUserVersions(db)
        }
        // Where an imported playlist came from ("Spotify · Fulano").
        if (oldVersion < 10) db.execSQL("ALTER TABLE playlists ADD COLUMN source TEXT")
        // Song names kept with the site's "(Cifra verificada)" badge, which is not part of them.
        if (oldVersion < 11) dropBadges(db)
        // When each playlist last changed, to order them by it.
        if (oldVersion < 12) {
            db.execSQL("ALTER TABLE playlists ADD COLUMN modified INTEGER")
            db.execSQL("UPDATE playlists SET modified = created")
        }
        if (oldVersion < 13) createCatalog(db)
        if (oldVersion < 14) cleanNames(db)
        // The sheet a song was last read on, and when, to forget the ones long unused.
        if (oldVersion < 15) {
            db.execSQL("ALTER TABLE prefs ADD COLUMN opened TEXT")
            db.execSQL("ALTER TABLE prefs ADD COLUMN used INTEGER")
        }
    }

    fun saveReferences(songs: List<SongRef>, keep: Boolean = false) {
        if (songs.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (s in songs.distinctBy { it.id }) {
                if (s.isLocal || s.title.isBlank() || s.artist.isBlank()) continue
                val work = Transcription(s).song
                val values = ContentValues().apply {
                    put("id", s.id); put("title", s.title); put("artist", s.artist)
                    put("artist_slug", s.artistSlug); put("album", s.album); put("album_slug", s.albumSlug)
                    put("url", s.url); put("external_id", s.externalId); put("edition", s.edition)
                    put("variant_label", s.variantLabel); put("work_artist", work.artist); put("work_title", work.title)
                    put("seen", System.currentTimeMillis())
                }
                if (keep) values.put("kept", 1)
                if (db.update("song_refs", values, "id = ?", arrayOf(s.id)) == 0) db.insertOrThrow("song_refs", null, values)
            }
            db.execSQL("DELETE FROM song_refs WHERE id IN (SELECT id FROM song_refs WHERE kept = 0 ORDER BY seen DESC LIMIT -1 OFFSET 2000)")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun references(where: String, args: Array<String>): List<SongRef> = readableDatabase.query(
        "song_refs", arrayOf("id", "title", "artist", "artist_slug", "album", "album_slug", "url", "external_id", "edition", "variant_label"),
        where, args, null, null, "seen DESC, rowid", "250",
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(SongRef(
                c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
                c.getString(6), c.getString(7), c.getString(8), c.getString(9),
            ))
        }
    }

    fun reference(id: String): SongRef? = references("id = ?", arrayOf(id)).firstOrNull()
    fun references(work: SongIdentity): List<SongRef> =
        references("work_artist = ? AND work_title = ?", arrayOf(work.artist, work.title))

    /** Earlier releases cached sheets from other sites under the original song id. */
    fun linkedSheets(songId: String): List<SongRef> = readableDatabase.rawQuery(
        "SELECT url, title, artist FROM sheets WHERE song_id = ? ORDER BY fetched DESC", arrayOf(songId),
    ).use { c -> buildList {
        while (c.moveToNext()) add(SongRef.fromLink(c.getString(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()))
    } }

    /**
     * Names kept as Ultimate Guitar writes them ("Legi&atilde;o") or with the site's badge, and
     * sheets read with such letters or with "{sot}" in them: those are read again when opened.
     */
    private fun cleanNames(db: SQLiteDatabase) {
        dropBadges(db)
        // Found again, clean, by the next search.
        db.execSQL("DELETE FROM song_refs WHERE title LIKE '%&%;%' OR artist LIKE '%&%;%' OR title LIKE '% (Cifra verificada)'")
        val columns = listOf("playlist_items" to "title", "playlist_items" to "artist", "recents" to "title", "recents" to "artist",
            "favs" to "title", "favs" to "sub", "sheets" to "title", "sheets" to "artist", "user_versions" to "title", "user_versions" to "artist")
        for ((table, column) in columns) {
            val names = db.rawQuery("SELECT DISTINCT $column FROM $table WHERE $column LIKE '%&%;%'", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            for (name in names) db.execSQL("UPDATE $table SET $column = ? WHERE $column = ?",
                arrayOf(android.text.Html.fromHtml(name, android.text.Html.FROM_HTML_MODE_LEGACY).toString(), name))
        }
        db.execSQL("UPDATE sheets SET fetched = 0 WHERE url NOT LIKE 'local:%' AND (text LIKE '%{sot}%' OR text LIKE '%{eot}%' OR text GLOB '*&[a-zA-Z]*;*')")
    }

    private fun dropBadges(db: SQLiteDatabase) {
        for ((table, column) in listOf("playlist_items" to "title", "recents" to "title", "favs" to "title", "sheets" to "title", "album_songs" to "title")) {
            db.execSQL("UPDATE $table SET $column = RTRIM(SUBSTR($column, 1, LENGTH($column) - 18)) WHERE $column LIKE '% (Cifra verificada)'")
        }
    }

    fun allImages(): Map<String, String> = readableDatabase.rawQuery("SELECT key, url FROM images", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
    }

    fun saveImages(map: Map<String, String>) {
        if (map.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            map.forEach { (k, v) ->
                db.insertWithOnConflict("images", null, ContentValues().apply { put("key", k); put("url", v) }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    // ---- sheets ----

    fun sheet(url: String): Sheet? = readableDatabase.rawQuery(
        "SELECT url, song_id, title, artist, key, capo, tuning, text, versions FROM sheets WHERE url = ?", arrayOf(url),
    ).use { c ->
        if (!c.moveToFirst()) return null
        val vs = JSONArray(c.getString(8) ?: "[]")
        Sheet(
            c.getString(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: "", c.getString(4) ?: "",
            c.getInt(5), c.getString(6) ?: "", c.getString(7) ?: "",
            (0 until vs.length()).map { vs.getJSONObject(it).let { v ->
                Version(v.getString("label"), v.getString("url"), v.optBoolean("fromMenu"))
            } },
        )
    }

    fun saveSheet(s: Sheet) {
        writableDatabase.insertWithOnConflict("sheets", null, ContentValues().apply {
            put("url", s.url); put("song_id", s.songId); put("title", s.title); put("artist", s.artist)
            put("key", s.key); put("capo", s.capo); put("tuning", s.tuning); put("text", s.text)
            put("versions", s.versionsJson()); put("fetched", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun nextLocalId(): String {
        val n = readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(CAST(SUBSTR(song_id, 7) AS INTEGER)), 0) FROM sheets WHERE song_id LIKE 'local/%'", null,
        ).use { if (it.moveToFirst()) it.getLong(0) else 0 }
        return "local/${n + 1}"
    }

    fun localSongs(): List<SongRef> = readableDatabase.rawQuery(
        "SELECT song_id, title, artist FROM sheets WHERE url LIKE 'local:%' ORDER BY title COLLATE NOCASE", null,
    ).use { c -> buildList { while (c.moveToNext()) add(SongRef(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "")) } }

    fun deleteSong(id: String) {
        writableDatabase.delete("sheets", "song_id = ?", arrayOf(id))
        writableDatabase.delete("favs", "kind = 'song' AND id = ?", arrayOf(id))
        writableDatabase.delete("playlist_items", "song_id = ?", arrayOf(id))
        writableDatabase.delete("recents", "song_id = ?", arrayOf(id))
        writableDatabase.delete("user_versions", "song_id = ?", arrayOf(id))
        writableDatabase.delete("prefs", "song_id = ?", arrayOf(id))
    }

    /** Read by an older version of the app: worth downloading again when opened. */
    fun isStale(url: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM sheets WHERE url = ? AND fetched = 0", arrayOf(url)).use { it.moveToFirst() }

    /**
     * The song's sheet from the other site than `except`'s, kept on the phone
     * (its Ultimate Guitar one while Cifra Club's is missing, or the reverse);
     * never one of the song's versions (bass, acoustic) on the same site.
     */
    fun otherSheetFor(songId: String, except: String): Sheet? = readableDatabase.rawQuery(
        "SELECT url FROM sheets WHERE song_id = ? AND url != ? ORDER BY fetched DESC", arrayOf(songId, except),
    ).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
        .firstOrNull { Source.isUg(it) != Source.isUg(except) && Source.isMainSheet(it) }?.let { sheet(it) }

    /** Songs with a sheet on the phone (their own, or the Ultimate Guitar one kept while it waits). */
    fun songsWithSheet(): Set<String> = readableDatabase.rawQuery("SELECT DISTINCT song_id FROM sheets", null)
        .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    /** The address of every sheet on the phone. */
    fun sheetUrls(): Set<String> = readableDatabase.rawQuery("SELECT url FROM sheets", null)
        .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    fun hasSheet(songUrl: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM sheets WHERE url = ?", arrayOf(songUrl)).use { it.moveToFirst() }

    /** Real title/artist learned from a downloaded page replace the guessed ones. */
    fun updateSongMeta(songId: String, title: String, artist: String) {
        if (title.isBlank()) return
        val v = ContentValues().apply { put("title", title); put("artist", artist) }
        writableDatabase.update("playlist_items", v, "song_id = ?", arrayOf(songId))
        writableDatabase.update("recents", v, "song_id = ?", arrayOf(songId))
        writableDatabase.update("favs", ContentValues().apply { put("title", title); put("sub", artist) }, "kind = 'song' AND id = ?", arrayOf(songId))
    }

    fun cachedCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM sheets WHERE url NOT LIKE 'local:%'", null)
        .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun clearCache() {
        writableDatabase.delete("sheets", "url NOT LIKE 'local:%'", null)
    }

    /** How many of the last opened songs stay on the phone without being a favorite. */
    private val keepRecent = 10

    private val keptIds = """SELECT id FROM favs WHERE kind = 'song'
        UNION SELECT song_id FROM playlist_items
        UNION SELECT song_id FROM album_songs WHERE album IN (SELECT id FROM favs WHERE kind = 'album')
        UNION SELECT song_id FROM user_versions"""

    /**
     * Downloaded sheets stay only for favorite songs, songs in playlists, tracks
     * of favorite albums and the last few opened; everything else is dropped.
     * Sheets typed or pasted by the user are never touched.
     */
    fun pruneCache() {
        val wanted = """$keptIds
            UNION SELECT song_id FROM (SELECT song_id FROM recents ORDER BY ts DESC LIMIT $keepRecent)"""
        // With each song goes the sheet it was last read on, which may be another site's.
        writableDatabase.execSQL(
            """DELETE FROM sheets WHERE url NOT LIKE 'local:%' AND song_id NOT IN ($wanted
               UNION SELECT opened FROM prefs WHERE opened <> '' AND song_id IN ($wanted))""",
        )
    }

    /**
     * Forgets the key, capo, tuning and version of songs not opened for three
     * months. The library's songs stay as they were left, however long ago.
     */
    fun forgetUnused() {
        val now = System.currentTimeMillis()
        // Kept by a release that did not note when: counted from today.
        writableDatabase.execSQL("UPDATE prefs SET used = $now WHERE used IS NULL")
        writableDatabase.execSQL(
            """DELETE FROM prefs WHERE used < ${now - 90L * 24 * 60 * 60 * 1000} AND song_id NOT LIKE 'local/%'
               AND song_id NOT IN ($keptIds
               UNION SELECT opened FROM prefs WHERE opened <> '' AND song_id IN ($keptIds))""",
        )
    }

    /**
     * Songs that should always be on the phone: favorites, playlists, favorite
     * albums. In the order they are shown (favorites, then each playlist from
     * the top of the library), so the first lists are complete first.
     */
    fun keptSongs(): List<SongRef> = readableDatabase.rawQuery(
        """SELECT id, title, sub, 0, 0, 0, '', 0, 0 FROM favs WHERE kind = 'song'
           UNION ALL SELECT i.song_id, i.title, i.artist, 1, -COALESCE(p.pinned, 0), COALESCE(p.pos, 1e9), p.name, p.id, i.pos
             FROM playlist_items i JOIN playlists p ON p.id = i.playlist
           UNION ALL SELECT song_id, title, artist, 2, 0, 0, '', 0, 0 FROM album_songs WHERE album IN (SELECT id FROM favs WHERE kind = 'album')
           UNION ALL SELECT song_id, title, artist, 3, 0, 0, '', 0, 0 FROM user_versions
           ORDER BY 4, 5, 6, 7 COLLATE NOCASE, 8, 9""",
        null,
    ).use { c -> buildList { while (c.moveToNext()) add(SongRef(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "")) } }
        .distinctBy { it.id }

    fun setAlbumSongs(album: String, songs: List<SongRef>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("album_songs", "album = ?", arrayOf(album))
            songs.forEach { s ->
                db.insertWithOnConflict("album_songs", null, ContentValues().apply {
                    put("album", album); put("song_id", s.id); put("title", s.title); put("artist", s.artist)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- favorites ----

    fun isFav(kind: String, id: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM favs WHERE kind = ? AND id = ?", arrayOf(kind, id)).use { it.moveToFirst() }

    fun setFav(kind: String, id: String, title: String, sub: String, extra: String, on: Boolean) {
        if (on) {
            writableDatabase.insertWithOnConflict("favs", null, ContentValues().apply {
                put("kind", kind); put("id", id); put("title", title); put("sub", sub); put("extra", extra)
                put("ts", System.currentTimeMillis())
            }, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            writableDatabase.delete("favs", "kind = ? AND id = ?", arrayOf(kind, id))
            if (kind == "album") writableDatabase.delete("album_songs", "album = ?", arrayOf(id))
        }
    }

    data class Fav(val kind: String, val id: String, val title: String, val sub: String, val extra: String)

    fun favs(kind: String): List<Fav> = readableDatabase.rawQuery(
        // Songs in the order the user put them (new ones last); the rest by name.
        "SELECT kind, id, title, sub, extra FROM favs WHERE kind = ? ORDER BY " +
            (if (kind == "song") "pos IS NULL, pos, ts, " else "") + "title COLLATE NOCASE", arrayOf(kind),
    ).use { c -> buildList { while (c.moveToNext()) add(Fav(c.getString(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: "", c.getString(4) ?: "")) } }

    // ---- playlists ----

    fun playlists(): List<Playlist> = readableDatabase.rawQuery(
        """SELECT p.id, p.name, (SELECT COUNT(*) FROM playlist_items i WHERE i.playlist = p.id), p.image,
              (SELECT group_concat(song_id, char(10)) FROM (SELECT song_id FROM playlist_items i WHERE i.playlist = p.id ORDER BY pos LIMIT 24))
              , COALESCE(p.pinned, 0), COALESCE(p.source, ''), COALESCE(p.modified, p.created, 0)
           FROM playlists p
           ORDER BY COALESCE(p.pinned, 0) DESC, p.pos IS NULL, p.pos, p.name COLLATE NOCASE""", null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(Playlist(c.getLong(0), c.getString(1), c.getInt(2), c.getString(3) ?: "", firstArtists(c.getString(4)), c.getInt(5) == 1, c.getString(6), c.getLong(7)))
        }
    }

    /** Playlists in the order given (pinned ones first, as the list shows them). */
    fun reorderPlaylists(ids: List<Long>) = inTransaction { db ->
        ids.forEachIndexed { i, id -> db.update("playlists", ContentValues().apply { put("pos", i) }, "id = ?", arrayOf(id.toString())) }
    }

    fun pinPlaylist(id: Long, on: Boolean) {
        writableDatabase.update("playlists", ContentValues().apply { put("pinned", if (on) 1 else 0) }, "id = ?", arrayOf(id.toString()))
    }

    /** Favorite songs in the order given. */
    fun reorderFavSongs(ids: List<String>) = inTransaction { db ->
        ids.forEachIndexed { i, id -> db.update("favs", ContentValues().apply { put("pos", i) }, "kind = 'song' AND id = ?", arrayOf(id)) }
    }

    fun pinFavSong(id: String, on: Boolean) {
        writableDatabase.update("favs", ContentValues().apply { put("pinned", if (on) 1 else 0) }, "kind = 'song' AND id = ?", arrayOf(id))
    }

    /** When each favorite song was added. */
    fun favSongsAdded(): Map<String, Long> = readableDatabase.rawQuery("SELECT id, COALESCE(ts, 0) FROM favs WHERE kind = 'song'", null)
        .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getLong(1)) } }

    fun pinnedFavSongs(): Set<String> = readableDatabase.rawQuery("SELECT id FROM favs WHERE kind = 'song' AND pinned = 1", null)
        .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    private fun inTransaction(f: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            f(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun playlist(id: Long): Playlist? = playlists().firstOrNull { it.id == id }

    /** The artists of a playlist's first songs, each once, in order (for its picture). */
    private fun firstArtists(ids: String?): List<String> =
        ids.orEmpty().split('\n').map { SongRef.artistOf(it) }.filter { it.isNotEmpty() && it != "local" && it != "web" }.distinct()

    fun createPlaylist(name: String, image: String = "", source: String = ""): Long = writableDatabase.insert("playlists", null, ContentValues().apply {
        put("name", name); put("created", System.currentTimeMillis()); put("modified", System.currentTimeMillis())
        if (image.isNotBlank()) put("image", image)
        if (source.isNotBlank()) put("source", source)
    })

    fun setPlaylistImage(id: Long, image: String) {
        writableDatabase.update("playlists", ContentValues().apply { put("image", image) }, "id = ?", arrayOf(id.toString()))
        touchPlaylist(id)
    }

    /** The playlist changed now (its songs, their order, its name or picture). */
    private fun touchPlaylist(id: Long) {
        writableDatabase.update("playlists", ContentValues().apply { put("modified", System.currentTimeMillis()) }, "id = ?", arrayOf(id.toString()))
    }

    // ---- versions added by link ----

    data class UserVersion(val songId: String, val url: String, val label: String, val title: String, val artist: String)

    fun addUserVersion(v: UserVersion) {
        writableDatabase.insertWithOnConflict("user_versions", null, ContentValues().apply {
            put("song_id", v.songId); put("url", v.url); put("label", v.label); put("title", v.title); put("artist", v.artist)
            put("ts", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun userVersions(songId: String? = null): List<UserVersion> = readableDatabase.rawQuery(
        "SELECT song_id, url, label, title, artist FROM user_versions" +
            (if (songId != null) " WHERE song_id = ?" else "") + " ORDER BY title COLLATE NOCASE, label",
        songId?.let { arrayOf(it) },
    ).use { c ->
        buildList { while (c.moveToNext()) add(UserVersion(c.getString(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: "", c.getString(4) ?: "")) }
    }

    fun deleteUserVersion(songId: String, url: String) {
        writableDatabase.delete("user_versions", "song_id = ? AND url = ?", arrayOf(songId, url))
        writableDatabase.delete("sheets", "url = ?", arrayOf(url))
    }

    fun renamePlaylist(id: Long, name: String) {
        writableDatabase.update("playlists", ContentValues().apply { put("name", name) }, "id = ?", arrayOf(id.toString()))
        touchPlaylist(id)
    }

    fun deletePlaylist(id: Long) {
        Covers.drop(playlist(id)?.image)
        writableDatabase.delete("playlist_items", "playlist = ?", arrayOf(id.toString()))
        writableDatabase.delete("playlists", "id = ?", arrayOf(id.toString()))
    }

    fun playlistSongs(id: Long): List<SongRef> = readableDatabase.rawQuery(
        "SELECT song_id, title, artist FROM playlist_items WHERE playlist = ? ORDER BY pos", arrayOf(id.toString()),
    ).use { c -> buildList { while (c.moveToNext()) add(SongRef(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "")) } }

    fun addToPlaylist(id: Long, s: SongRef) {
        val pos = readableDatabase.rawQuery("SELECT COALESCE(MAX(pos), -1) + 1 FROM playlist_items WHERE playlist = ?", arrayOf(id.toString()))
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }
        writableDatabase.insertWithOnConflict("playlist_items", null, ContentValues().apply {
            put("playlist", id); put("pos", pos); put("song_id", s.id); put("title", s.title); put("artist", s.artist)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        touchPlaylist(id)
    }

    /** Which of `songIds` each playlist already has (playlists with none are left out). */
    fun playlistsHaving(songIds: Collection<String>): Map<Long, Set<String>> {
        if (songIds.isEmpty()) return emptyMap()
        val marks = songIds.joinToString(",") { "?" }
        return readableDatabase.rawQuery(
            "SELECT playlist, song_id FROM playlist_items WHERE song_id IN ($marks)", songIds.toTypedArray(),
        ).use { c ->
            val m = HashMap<Long, MutableSet<String>>()
            while (c.moveToNext()) m.getOrPut(c.getLong(0)) { HashSet() } += c.getString(1)
            m
        }
    }

    fun removeFromPlaylist(id: Long, songId: String) {
        writableDatabase.delete("playlist_items", "playlist = ? AND song_id = ?", arrayOf(id.toString(), songId))
        touchPlaylist(id)
    }

    fun reorderPlaylist(id: Long, songs: List<SongRef>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            songs.forEachIndexed { i, s ->
                db.update("playlist_items", ContentValues().apply { put("pos", i) }, "playlist = ? AND song_id = ?", arrayOf(id.toString(), s.id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        touchPlaylist(id)
    }

    // ---- per-song settings ----

    fun prefs(songId: String): SongPrefs = readableDatabase.rawQuery(
        "SELECT transpose, speed, simplify, capo, section, tuning, shapes FROM prefs WHERE song_id = ?", arrayOf(songId),
    ).use { c -> if (c.moveToFirst()) SongPrefs(c.getInt(0), c.getInt(1), c.getInt(2) != 0, c.getInt(3), c.getString(4) ?: "", c.getInt(5), c.getString(6) ?: "") else SongPrefs() }

    fun savePrefs(songId: String, p: SongPrefs) = putPrefs(songId, ContentValues().apply {
        put("transpose", p.transpose); put("speed", p.speed)
        put("simplify", if (p.simplify) 1 else 0); put("capo", p.capo); put("section", p.section); put("tuning", p.tuning); put("shapes", p.shapes)
    })

    /** The sheet (another site's, a live one) the song was last read on; null: its own. */
    fun opened(songId: String): SongRef? = readableDatabase.rawQuery(
        "SELECT opened FROM prefs WHERE song_id = ? AND opened <> ''", arrayOf(songId),
    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }?.let(::reference)

    fun saveOpened(songId: String, sheetId: String) =
        putPrefs(songId, ContentValues().apply { put("opened", if (sheetId == songId) "" else sheetId) })

    private fun putPrefs(songId: String, values: ContentValues) {
        values.put("used", System.currentTimeMillis())
        val db = writableDatabase
        if (db.update("prefs", values, "song_id = ?", arrayOf(songId)) > 0) return
        val p = SongPrefs()
        val row = ContentValues().apply {
            put("song_id", songId); put("transpose", p.transpose); put("speed", p.speed)
            put("simplify", 0); put("capo", p.capo); put("section", p.section); put("tuning", p.tuning); put("shapes", p.shapes)
            putAll(values)
        }
        db.insert("prefs", null, row)
    }

    // ---- history ----

    fun touchRecent(s: SongRef) {
        writableDatabase.insertWithOnConflict("recents", null, ContentValues().apply {
            put("song_id", s.id); put("title", s.title); put("artist", s.artist); put("ts", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        // Long enough a memory to sort a big playlist by when each song was last played.
        writableDatabase.execSQL("DELETE FROM recents WHERE song_id NOT IN (SELECT song_id FROM recents ORDER BY ts DESC LIMIT 1000)")
        pruneCache()
    }

    /** The same song opened from both sites shows once (the latest). */
    fun recents(limit: Int = 20): List<SongRef> = readableDatabase.rawQuery(
        "SELECT song_id, title, artist FROM recents ORDER BY ts DESC LIMIT ${limit * 2}", null,
    ).use { c -> buildList { while (c.moveToNext()) add(SongRef(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "")) } }
        .distinctBy { Source.loose(it.artist) to Source.loose(it.title) }.take(limit)

    fun clearRecents() {
        writableDatabase.delete("recents", null, null)
    }

    /** When each song was last opened (milliseconds), for the ones still remembered. */
    fun lastPlayed(): Map<String, Long> = readableDatabase.rawQuery("SELECT song_id, ts FROM recents", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), c.getLong(1)) }
    }

    /** A song's album; all blank when the search was asked and knew none. */
    class SongInfo(val album: String, val albumSlug: String, val year: Int)

    fun songInfo(): Map<String, SongInfo> = readableDatabase.rawQuery("SELECT song_id, album, album_slug, year FROM song_info", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), SongInfo(c.getString(1) ?: "", c.getString(2) ?: "", c.getInt(3))) }
    }

    fun saveSongInfo(songId: String, i: SongInfo) {
        writableDatabase.insertWithOnConflict("song_info", null, ContentValues().apply {
            put("song_id", songId); put("album", i.album); put("album_slug", i.albumSlug); put("year", i.year)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ---- backup ----

    private fun dump(sql: String): JSONArray = readableDatabase.rawQuery(sql, null).use { c ->
        val arr = JSONArray()
        while (c.moveToNext()) {
            val o = JSONObject()
            for (i in 0 until c.columnCount) {
                when (c.getType(i)) {
                    android.database.Cursor.FIELD_TYPE_INTEGER -> o.put(c.getColumnName(i), c.getLong(i))
                    android.database.Cursor.FIELD_TYPE_NULL -> {}
                    else -> o.put(c.getColumnName(i), c.getString(i))
                }
            }
            arr.put(o)
        }
        arr
    }

    fun exportJson(): String = JSONObject().apply {
        put("app", "pestana"); put("version", 1)
        put("favs", dump("SELECT * FROM favs"))
        put("playlists", dump("SELECT * FROM playlists"))
        put("playlist_items", dump("SELECT * FROM playlist_items"))
        put("prefs", dump("SELECT * FROM prefs"))
        put("album_songs", dump("SELECT * FROM album_songs"))
        put("user_versions", dump("SELECT * FROM user_versions"))
        put("song_refs", dump("SELECT * FROM song_refs WHERE kept = 1"))
        put("local", dump("SELECT * FROM sheets WHERE url LIKE 'local:%'"))
    }.toString()

    /** The file chosen is not a Pestana backup (the screen says so in the phone's language). */
    class NotBackup : IllegalArgumentException("not a Pestana backup")

    /** Merges a backup into the current data. Returns how many rows were read. */
    fun importJson(json: String): Int {
        val o = JSONObject(json)
        if (o.optString("app") != "pestana") throw NotBackup()
        var n = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            fun load(table: String, key: String, map: (JSONObject) -> ContentValues = { r -> values(r) }) {
                val arr = o.optJSONArray(key) ?: return
                for (i in 0 until arr.length()) {
                    db.insertWithOnConflict(table, null, map(arr.getJSONObject(i)), SQLiteDatabase.CONFLICT_REPLACE)
                    n++
                }
            }
            // Playlist ids may clash with existing ones: remap them.
            val idMap = HashMap<Long, Long>()
            o.optJSONArray("playlists")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val newId = db.insert("playlists", null, ContentValues().apply {
                        put("name", r.getString("name")); put("created", r.optLong("created"))
                        if (r.has("pos")) put("pos", r.optInt("pos")); if (r.has("pinned")) put("pinned", r.optInt("pinned"))
                        r.optString("image").takeIf { it.isNotBlank() }?.let { put("image", it) }
                        r.optString("source").takeIf { it.isNotBlank() }?.let { put("source", it) }
                    })
                    idMap[r.getLong("id")] = newId
                    n++
                }
            }
            load("favs", "favs")
            load("prefs", "prefs")
            load("album_songs", "album_songs")
            load("user_versions", "user_versions")
            load("song_refs", "song_refs")
            load("sheets", "local")
            load("playlist_items", "playlist_items") { r ->
                values(r).apply { put("playlist", idMap[r.getLong("playlist")] ?: r.getLong("playlist")) }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return n
    }

    private fun values(r: JSONObject) = ContentValues().apply {
        for (k in r.keys()) {
            when (val v = r.get(k)) {
                is Int -> put(k, v)
                is Long -> put(k, v)
                is Number -> put(k, v.toLong())
                else -> put(k, v.toString())
            }
        }
    }
}
