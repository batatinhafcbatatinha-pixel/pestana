package io.github.batatinha.pestana

/** Bridge to the Rust core (core/src/jni_api.rs). */
object Native {
    init {
        System.loadLibrary("pestana")
    }

    /** Page HTML -> JSON {title, artist, key, capo, tuning, text, versions:[{label,url}]} */
    @JvmStatic external fun extractPage(html: String, url: String): String

    /** Playlist/profile page -> {title, songs:[{id,label}], playlists:[{url,label,image}]} */
    @JvmStatic external fun playlistLinks(html: String, url: String): String

    /** "playlist/<id>", "album/<id>" or "user/<id>" (a profile) out of a Spotify link; "" when it is not one. */
    @JvmStatic external fun spotifyTarget(link: String): String

    /** Spotify embed page -> {kind, title, image, tracks:[{title, artist, raw}]} */
    @JvmStatic external fun spotifyEmbed(html: String): String

    /** Spotify track metadata JSON -> {title, artist, raw} */
    @JvmStatic external fun spotifyTrack(json: String): String

    /** A page of a Spotify profile's playlists (Web API JSON) -> {owner, playlists:[{url,label,image,tracks}], next} */
    @JvmStatic external fun spotifyUserPlaylists(json: String, user: String): String

    /** A shared Ultimate Guitar playlist page -> {title, songs:[{url,title,artist,kind}]} */
    @JvmStatic external fun ugPlaylist(html: String): String

    /** Spotify base-62 id -> 32-hex-digit gid ("" when not one). */
    @JvmStatic external fun spotifyGid(id: String): String

    /** Artist, discography or album page -> {name, songs:[{id,label}], albums:[{slug,name,year,kind}]} */
    @JvmStatic external fun artistPage(html: String, url: String): String

    /** Ultimate Guitar search page -> {results:[{title,artist,kind,version,url,rating100,votes}]} */
    @JvmStatic external fun ugSearch(html: String): String

    /** Songsterr's ChordPro -> the same JSON as [extractPage] (see core/src/songsterr.rs). */
    @JvmStatic external fun songsterrChords(chordpro: String, title: String, artist: String): String

    /** A Songsterr track (and, for a lead sheet, its vocal track; "" for none) -> the same JSON as [extractPage]. */
    @JvmStatic external fun songsterrTab(track: String, vocals: String, title: String, artist: String): String

    /** Chord sheet text -> rendered JSON (see core/src/sheet.rs). */
    @JvmStatic external fun render(
        text: String,
        key: String,
        transpose: Int,
        simplify: Boolean,
        view: Int,
        showTabs: Boolean,
        accidentals: Int,
        cols: Int,
    ): String

    /** Chord name -> {"frets":[6],"barre":n,"barreFrom":i} or "{}". */
    @JvmStatic external fun chordShape(name: String): String

    /** Chord name -> 4-string bass box {"frets":[4],"root":i,...} or "{}". */
    @JvmStatic external fun bassShape(name: String): String

    /** Chord name -> diagram for "guitar", "bass", "ukulele" or "cavaquinho", or "{}". */
    @JvmStatic external fun instrumentShape(name: String, instrument: String): String

    /** Every diagram offered for a chord, the usual one first: {"shapes":[...]}. */
    @JvmStatic external fun instrumentShapes(name: String, instrument: String): String

    /** Semitones a tuning sits from standard when every string moves alike (-1 for Eb), else 0. */
    @JvmStatic external fun tuningOffset(tuning: String): Int

    @JvmStatic external fun newDetector(): Long
    @JvmStatic external fun freeDetector(ptr: Long)

    /** Returns [frequency (-1 if none), clarity 0..1, rms]. */
    @JvmStatic external fun detect(ptr: Long, samples: FloatArray, count: Int, sampleRate: Int, minHz: Float, maxHz: Float): FloatArray
}
