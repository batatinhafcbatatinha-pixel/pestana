// C interface of the Rust core (core/src/ffi.rs).
#pragma once
#include <stdbool.h>
#include <stdint.h>

typedef struct PestanaDetector PestanaDetector;

/// Every returned string must be released with pestana_free_string.
void pestana_free_string(char *s);
char *pestana_extract_page(const char *html, const char *url);
char *pestana_playlist_links(const char *html, const char *url);
char *pestana_artist_page(const char *html, const char *url);
char *pestana_ug_search(const char *html);
char *pestana_songsterr_chords(const char *chordpro, const char *title, const char *artist);
char *pestana_songsterr_tab(const char *track, const char *vocals, const char *title, const char *artist);
char *pestana_render(const char *text, const char *key, int32_t transpose, bool simplify,
                     int32_t view, bool show_tabs, int32_t accidentals, int32_t cols);
char *pestana_chord_shape(const char *name);
char *pestana_bass_shape(const char *name);
/// instrument: "guitar", "bass", "ukulele" or "cavaquinho".
char *pestana_instrument_shape(const char *name, const char *instrument);
/// Every diagram offered for a chord, the usual one first: {"shapes":[...]}. Free with pestana_free.
char *pestana_instrument_shapes(const char *name, const char *instrument);
/// Semitones a tuning sits from standard when every string moves alike (-1 for Eb), else 0.
int32_t pestana_tuning_offset(const char *tuning);

/// "playlist/<id>", "album/<id>" or "user/<id>" (a profile) for a Spotify link, "" for any other.
char *pestana_spotify_target(const char *link);
/// A page of a profile's playlists (Web API JSON) -> {"owner","playlists":[{"url","label","image","tracks"}],"next"}.
char *pestana_spotify_user_playlists(const char *json, const char *user);
/// A shared Ultimate Guitar playlist page -> {"title","songs":[{"url","title","artist","kind"}]}.
char *pestana_ug_playlist(const char *html);
/// Spotify's embed page -> {"kind","title","image","token","tracks":[{"uri","title","artist","raw"}]}.
char *pestana_spotify_embed(const char *html);
/// A track's metadata (JSON) -> {"title","artist","raw"}.
char *pestana_spotify_track(const char *json);
/// A Spotify id (base62) as the 32 hex digits its metadata is asked by; "" when not one.
char *pestana_spotify_gid(const char *id);

PestanaDetector *pestana_detector_new(void);
void pestana_detector_free(PestanaDetector *d);
/// Writes [frequency (-1 if none), clarity 0..1, rms] into out[0..3].
void pestana_detect(PestanaDetector *d, const float *samples, int32_t count, int32_t sample_rate,
                    float min_hz, float max_hz, float *out);
