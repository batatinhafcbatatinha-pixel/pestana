import Foundation

/// Calls into the Rust core (core/src/ffi.rs), the same code the Android app uses.
enum Core {
    private static func take(_ p: UnsafeMutablePointer<CChar>?) -> String {
        guard let p else { return "" }
        defer { pestana_free_string(p) }
        return String(cString: p)
    }

    static func extractPage(_ html: String, url: String) -> String {
        take(pestana_extract_page(html, url))
    }

    static func playlistLinks(_ html: String, url: String) -> String {
        take(pestana_playlist_links(html, url))
    }

    /// Artist, discography or album page -> {name, songs:[{id,label}], albums:[{slug,name,year,kind}]}
    static func artistPage(_ html: String, url: String) -> String {
        take(pestana_artist_page(html, url))
    }

    /// Ultimate Guitar search page -> {results:[{title,artist,kind,version,url,rating100,votes}]}
    static func ugSearch(_ html: String) -> String {
        take(pestana_ug_search(html))
    }

    /// Songsterr's ChordPro file as a sheet, in the shape of extractPage's answer.
    static func songsterrChords(_ chordPro: String, title: String, artist: String) -> String {
        take(pestana_songsterr_chords(chordPro, title, artist))
    }

    /// A Songsterr track (and the sung one, for a lead sheet) as a sheet, in the shape of extractPage's answer.
    static func songsterrTab(_ track: String, vocals: String, title: String, artist: String) -> String {
        take(pestana_songsterr_tab(track, vocals, title, artist))
    }

    static func render(
        _ text: String, key: String, transpose: Int, simplify: Bool, view: Int,
        showTabs: Bool, accidentals: Int, cols: Int
    ) -> String {
        take(pestana_render(text, key, Int32(transpose), simplify, Int32(view), showTabs, Int32(accidentals), Int32(cols)))
    }

    static func chordShape(_ name: String) -> String {
        take(pestana_chord_shape(name))
    }

    static func bassShape(_ name: String) -> String {
        take(pestana_bass_shape(name))
    }

    /// Semitones a tuning sits from standard when every string moves alike (-1 for Eb), else 0.
    static func tuningOffset(_ tuning: String) -> Int {
        Int(pestana_tuning_offset(tuning))
    }

    /// instrument: "guitar", "bass", "ukulele" or "cavaquinho".
    static func instrumentShape(_ name: String, instrument: String) -> String {
        take(pestana_instrument_shape(name, instrument))
    }

    /// Every diagram offered for a chord, the usual one first: {"shapes":[...]}.
    static func instrumentShapes(_ name: String, instrument: String) -> String {
        take(pestana_instrument_shapes(name, instrument))
    }

    /// "playlist/<id>", "album/<id>" or "user/<id>" (a profile) for a Spotify link, "" for any other.
    static func spotifyTarget(_ link: String) -> String {
        take(pestana_spotify_target(link))
    }

    /// Spotify's embed page -> {"kind","title","image","token","tracks":[{"uri","title","artist","raw"}]}.
    static func spotifyEmbed(_ html: String) -> String {
        take(pestana_spotify_embed(html))
    }

    /// A track's metadata (JSON) -> {"title","artist","raw"}.
    static func spotifyTrack(_ json: String) -> String {
        take(pestana_spotify_track(json))
    }

    /// A page of a profile's playlists (Web API JSON) -> {"owner","playlists":[{"url","label","image","tracks"}],"next"}.
    static func spotifyUserPlaylists(_ json: String, user: String) -> String {
        take(pestana_spotify_user_playlists(json, user))
    }

    /// A shared Ultimate Guitar playlist page -> {"title","songs":[{"url","title","artist","kind"}]}.
    static func ugPlaylist(_ html: String) -> String {
        take(pestana_ug_playlist(html))
    }

    /// A Spotify id (base62) as the 32 hex digits its metadata is asked by; "" when not one.
    static func spotifyGid(_ id: String) -> String {
        take(pestana_spotify_gid(id))
    }
}

/// McLeod pitch detector (Rust). Not thread-safe: use from one queue.
final class PitchDetector {
    private let ptr: OpaquePointer?

    init() { ptr = pestana_detector_new() }
    deinit { pestana_detector_free(ptr) }

    /// Returns (frequency or -1, clarity 0...1, rms).
    func detect(_ samples: [Float], sampleRate: Int, minHz: Float, maxHz: Float) -> (Float, Float, Float) {
        var out = [Float](repeating: 0, count: 3)
        samples.withUnsafeBufferPointer { buf in
            out.withUnsafeMutableBufferPointer { o in
                pestana_detect(ptr, buf.baseAddress, Int32(buf.count), Int32(sampleRate), minHz, maxHz, o.baseAddress)
            }
        }
        return (out[0], out[1], out[2])
    }
}
