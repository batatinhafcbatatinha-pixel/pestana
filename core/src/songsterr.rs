//! Songsterr: its sheets come as data, not as pages. The chords are a ChordPro
//! file; a tab is one track of the song (notes per beat, as JSON). Both are
//! turned here into the plain text the rest of the app reads: chords over
//! lyrics, and tablature ("e|--12--15--|") with section names and chord names
//! over it. The lead sheet is the same tab with the song's lyrics, taken from
//! its vocal track and put under the notes they are sung on.

use crate::json::{self, Json, Value};

/// ChordPro -> the same JSON as `html::extract` (title, artist, capo, tuning, text).
pub fn chordpro(text: &str, title: &str, artist: &str) -> String {
    let mut out: Vec<String> = Vec::new();
    let mut tuning = String::new();
    let mut capo = 0i64;
    for raw in text.lines() {
        // The marks around a tablature are often glued to its text: "{sot}[E] [G]", "E|--0--|{eot}".
        let bare = without_tab_marks(raw);
        if bare.len() != raw.len() && bare.trim().is_empty() {
            continue;
        }
        let line = bare.trim_end();
        let t = line.trim();
        if t.starts_with('{') && t.ends_with('}') {
            let inner = &t[1..t.len() - 1];
            let (name, value) = match inner.split_once(':') {
                Some((n, v)) => (n.trim().to_lowercase(), v.trim().to_string()),
                None => (inner.trim().to_lowercase(), String::new()),
            };
            match name.as_str() {
                "tuning" => tuning = value,
                "capo" => capo = value.parse().unwrap_or(0),
                "c" | "comment" | "ci" | "comment_italic" | "cb" | "comment_box" if !value.is_empty() => out.push(format!("[{value}]")),
                "soc" | "start_of_chorus" => out.push(if value.is_empty() { "[Chorus]".into() } else { format!("[{value}]") }),
                "sov" | "start_of_verse" if !value.is_empty() => out.push(format!("[{value}]")),
                "sob" | "start_of_bridge" => out.push(if value.is_empty() { "[Bridge]".into() } else { format!("[{value}]") }),
                _ => {}
            }
            continue;
        }
        if !line.contains('[') {
            out.push(line.to_string());
            continue;
        }
        let (chords, lyric) = chord_pair(line);
        out.push(chords.trim_end().to_string());
        if !lyric.trim().is_empty() {
            out.push(lyric.trim_end().to_string());
        }
    }
    // "Standard (EADGBE)" is what every sheet is read in: not named.
    if tuning.to_lowercase().starts_with("standard") {
        tuning.clear();
    }
    let mut j = Json::object();
    j.key("title").string(title);
    j.key("artist").string(artist);
    j.key("key").string("");
    j.key("capo").int(capo);
    j.key("tuning").string(&tuning);
    j.key("text").string(out.join("\n").trim_matches('\n'));
    j.key("versions").begin_array();
    j.end_array();
    j.finish()
}

/// A line without ChordPro's start and end of tablature, which hold nothing to show.
fn without_tab_marks(line: &str) -> String {
    ["{sot}", "{eot}", "{start_of_tab}", "{end_of_tab}"].iter().fold(line.to_string(), |s, mark| s.replace(mark, ""))
}

/// "[D]She's got a sm[G]ile" -> ("D           G", "She's got a smile"): each chord over
/// the letter it falls on, the lyric spread out where two chords would touch.
fn chord_pair(line: &str) -> (String, String) {
    let mut chords: Vec<char> = Vec::new();
    let mut lyric: Vec<char> = Vec::new();
    let mut rest = line;
    while let Some(open) = rest.find('[') {
        lyric.extend(rest[..open].chars());
        let Some(close) = rest[open..].find(']') else {
            lyric.extend(rest[open..].chars());
            rest = "";
            break;
        };
        let name = &rest[open + 1..open + close];
        rest = &rest[open + close + 1..];
        let mut col = lyric.len();
        if !chords.is_empty() && chords.len() + 1 > col {
            // Two chords on one syllable: room for the second one in the lyric.
            let pad = chords.len() + 1 - col;
            let fill = if lyric.last().is_some_and(|c| c.is_alphabetic()) && rest.starts_with(|c: char| c.is_alphabetic()) { '-' } else { ' ' };
            lyric.extend(std::iter::repeat_n(fill, pad));
            col = lyric.len();
        }
        while chords.len() < col {
            chords.push(' ');
        }
        chords.extend(name.trim().chars());
    }
    lyric.extend(rest.chars());
    (chords.into_iter().collect(), lyric.into_iter().collect())
}

/// Ticks in a whole note: room for triplets and quintuplets.
const WHOLE: i64 = 3840;

struct Beat {
    start: i64,
    dur: i64,
    /// Per string, what is played there ("12", "x", "(5)"); empty when nothing is.
    notes: Vec<String>,
    chord: String,
}

struct Measure {
    marker: String,
    beats: Vec<Beat>,
    length: i64,
}

fn beat_ticks(b: &Value) -> i64 {
    let d = b.get("duration").map(|d| d.items()).unwrap_or(&[]);
    let (n, den) = (d.first().map(|v| v.num()).unwrap_or(1.0), d.get(1).map(|v| v.num()).unwrap_or(4.0).max(1.0));
    let mut t = WHOLE as f64 * n / den;
    match b.get("dots").map(|v| v.num() as i64).unwrap_or(0) {
        1 => t *= 1.5,
        2 => t *= 1.75,
        _ => {}
    }
    let tuplet = b.get("tuplet").map(|v| v.num() as i64).unwrap_or(0);
    if tuplet > 1 {
        let mut p = 1;
        while p * 2 < tuplet {
            p *= 2;
        }
        t = t * p as f64 / tuplet as f64;
    }
    t.round() as i64
}

fn note_text(n: &Value) -> Option<String> {
    let on = |k: &str| n.get(k).is_some_and(|v| matches!(v, Value::Bool(true)) || (matches!(v, Value::Num(_)) && v.num() != 0.0) || matches!(v, Value::Obj(_)));
    if on("rest") || on("tie") {
        return None;
    }
    if on("dead") {
        return Some("x".into());
    }
    let fret = n.get("fret")?.num() as i64;
    let mut s = if on("ghost") {
        format!("({fret})")
    } else if on("harmonic") {
        format!("<{fret}>")
    } else {
        fret.to_string()
    };
    if on("bend") {
        s.push('b');
    } else if on("slide") {
        s.push('/');
    } else if on("leftHandVibrato") || on("vibrato") {
        s.push('~');
    }
    Some(s)
}

fn measures_of(track: &Value, strings: usize) -> Vec<Measure> {
    let mut out = Vec::new();
    let mut sig = (4i64, 4i64);
    for m in track.get("measures").map(|v| v.items()).unwrap_or(&[]) {
        if let Some(s) = m.get("signature") {
            let s = s.items();
            if s.len() == 2 && s[0].num() > 0.0 && s[1].num() > 0.0 {
                sig = (s[0].num() as i64, s[1].num() as i64);
            }
        }
        let length = WHOLE * sig.0 / sig.1;
        let marker = m.get("marker").and_then(|k| k.get("text")).map(|t| t.str().trim().to_string()).unwrap_or_default();
        let mut beats = Vec::new();
        let mut at = 0i64;
        let voice = m.get("voices").and_then(|v| v.items().first());
        for b in voice.and_then(|v| v.get("beats")).map(|v| v.items()).unwrap_or(&[]) {
            let grace = b.get("graceNote").is_some();
            let dur = if grace { 0 } else { beat_ticks(b) };
            let mut notes = vec![String::new(); strings];
            for n in b.get("notes").map(|v| v.items()).unwrap_or(&[]) {
                let s = n.get("string").map(|v| v.num() as usize).unwrap_or(usize::MAX);
                if s < strings {
                    if let Some(t) = note_text(n) {
                        let hammer = n.get("hp").is_some_and(|v| matches!(v, Value::Bool(true)));
                        notes[s] = if hammer { format!("{t}\u{1}") } else { t };
                    }
                }
            }
            let chord = b.get("chord").and_then(|c| c.get("text")).map(|t| t.str().trim().to_string()).unwrap_or_default();
            beats.push(Beat { start: at, dur, notes, chord });
            at += dur;
        }
        out.push(Measure { marker, beats, length: length.max(at) });
    }
    hammer_marks(&mut out, strings);
    out
}

/// A hammer-on or pull-off is marked on the note it starts from ("\u{1}"):
/// "h" when the next note on that string is higher, "p" when it is lower.
fn hammer_marks(measures: &mut [Measure], strings: usize) {
    for s in 0..strings {
        let mut pending: Option<(usize, usize, i64)> = None;
        for mi in 0..measures.len() {
            for bi in 0..measures[mi].beats.len() {
                let t = measures[mi].beats[bi].notes[s].clone();
                if t.is_empty() {
                    continue;
                }
                let fret: i64 = t.trim_matches(|c: char| !c.is_ascii_digit()).parse().unwrap_or(-1);
                if let Some((pm, pb, pf)) = pending.take() {
                    let mark = if fret >= 0 && fret < pf { "p" } else { "h" };
                    let n = &mut measures[pm].beats[pb].notes[s];
                    *n = n.replace('\u{1}', mark);
                }
                if t.contains('\u{1}') {
                    pending = Some((mi, bi, fret));
                }
            }
        }
        if let Some((pm, pb, _)) = pending {
            let n = &mut measures[pm].beats[pb].notes[s];
            *n = n.replace('\u{1}', "h");
        }
    }
}

/// The song's lyrics, syllable by syllable, at (measure, tick) of the vocal
/// track: each struck note of the melody takes the next syllable.
fn sung(vocals: &Value) -> Vec<(usize, i64, String)> {
    let entry = vocals.get("newLyrics").map(|v| v.items()).unwrap_or(&[]).iter().find(|e| !e.get("text").map(|t| t.str().trim()).unwrap_or("").is_empty());
    let Some(entry) = entry else { return Vec::new() };
    let text = entry.get("text").map(|t| t.str()).unwrap_or("");
    let first = (entry.get("offset").map(|v| v.num() as i64).unwrap_or(1) - 1).max(0) as usize;
    let mut syllables: Vec<String> = Vec::new();
    for word in text.split_whitespace() {
        let mut cur = String::new();
        for c in word.chars() {
            cur.push(c);
            if c == '-' && cur.len() > 1 {
                syllables.push(std::mem::take(&mut cur));
            }
        }
        if !cur.is_empty() && cur != "-" {
            syllables.push(cur.replace('+', " "));
        }
    }
    let mut out = Vec::new();
    let mut next = syllables.into_iter();
    for (mi, m) in vocals.get("measures").map(|v| v.items()).unwrap_or(&[]).iter().enumerate().skip(first) {
        let voice = m.get("voices").and_then(|v| v.items().first());
        let mut at = 0i64;
        for b in voice.and_then(|v| v.get("beats")).map(|v| v.items()).unwrap_or(&[]) {
            let grace = b.get("graceNote").is_some();
            let dur = if grace { 0 } else { beat_ticks(b) };
            let notes = b.get("notes").map(|v| v.items()).unwrap_or(&[]);
            let struck = !grace
                && b.get("rest").is_none()
                && notes.iter().any(|n| n.get("rest").is_none() && n.get("tie").is_none_or(|t| matches!(t, Value::Bool(false))));
            if struck {
                match next.next() {
                    Some(s) => out.push((mi, at, s)),
                    None => return out,
                }
            }
            at += dur;
        }
    }
    out
}

const NAMES_SHARP: [&str; 12] = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"];
const NAMES_FLAT: [&str; 12] = ["C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B"];

/// Dashes after a beat, by how long it lasts: compact, as a phone is narrow.
fn gap(ticks: i64) -> usize {
    match ticks * 16 / WHOLE {
        0 | 1 => 1,
        2 | 3 => 2,
        4..=7 => 3,
        _ => 4,
    }
}

/// One track (and, for a lead sheet, the vocal track's lyrics and chords) ->
/// the same JSON as `html::extract`.
pub fn tab(track_json: &str, vocals_json: &str, title: &str, artist: &str) -> String {
    let empty = || {
        let mut j = Json::object();
        j.key("text").string("");
        j.finish()
    };
    let Some(track) = json::parse(track_json) else { return empty() };
    let tuning: Vec<i64> = track.get("tuning").map(|v| v.items().iter().map(|n| n.num() as i64).collect()).unwrap_or_default();
    let strings = track.get("strings").map(|v| v.num() as usize).filter(|n| *n > 0).unwrap_or(tuning.len());
    if strings == 0 || tuning.len() < strings {
        return empty();
    }
    let flat = track.get("tuningFlat").is_some_and(|v| matches!(v, Value::Bool(true)));
    let names: Vec<String> = tuning.iter().take(strings).map(|m| (if flat { NAMES_FLAT } else { NAMES_SHARP })[m.rem_euclid(12) as usize].to_string()).collect();
    let low_to_high: Vec<String> = names.iter().rev().cloned().collect();
    let standard = low_to_high == ["E", "A", "D", "G", "B", "E"] || low_to_high == ["E", "A", "D", "G"];
    let mut labels = names.clone();
    // The thin E string is written "e", as in every tab.
    if labels.len() > 1 && labels[0] == labels[labels.len() - 1] {
        labels[0] = labels[0].to_lowercase();
    }
    let width = labels.iter().map(|l| l.chars().count()).max().unwrap_or(1);
    let labels: Vec<String> = labels.iter().map(|l| format!("{l:<width$}")).collect();

    let measures = measures_of(&track, strings);
    let vocals = json::parse(vocals_json);
    let lyrics = vocals.as_ref().map(sung).unwrap_or_default();
    // Chords the vocal track names where this one names none (a lead sheet).
    let mut vocal_chords: Vec<(usize, i64, String)> = Vec::new();
    if let Some(v) = &vocals {
        for (mi, m) in measures_of(v, 1).into_iter().enumerate() {
            for b in m.beats {
                if !b.chord.is_empty() {
                    vocal_chords.push((mi, b.start, b.chord));
                }
            }
        }
    }

    let mut text: Vec<String> = Vec::new();
    let mut rows: Vec<String> = Vec::new();
    let mut chord_row = String::new();
    let mut lyric_row = String::new();
    let mut any_chord = false;
    let mut any_lyric = false;
    // Whether the section's bars play anything: a solo guitar rests through most of a song.
    let mut any_note = false;
    let flush = |text: &mut Vec<String>, rows: &mut Vec<String>, chord_row: &mut String, lyric_row: &mut String, any_chord: &mut bool, any_lyric: &mut bool, any_note: &mut bool| {
        if rows.is_empty() || rows[0].chars().count() <= width + 1 {
            return;
        }
        // Nothing played nor sung there: neither its bars nor its name.
        if !*any_note && !*any_lyric {
            if text.last().is_some_and(|l| l.starts_with('[')) {
                text.pop();
            }
            rows.clear();
            chord_row.clear();
            lyric_row.clear();
            *any_chord = false;
            return;
        }
        if *any_lyric {
            text.push(lyric_row.trim_end().to_string());
        }
        if *any_chord {
            text.push(chord_row.trim_end().to_string());
        }
        for r in rows.iter() {
            text.push(r.clone());
        }
        text.push(String::new());
        rows.clear();
        chord_row.clear();
        lyric_row.clear();
        *any_chord = false;
        *any_lyric = false;
        *any_note = false;
    };
    let start_rows = |rows: &mut Vec<String>, chord_row: &mut String, lyric_row: &mut String| {
        *rows = labels.iter().map(|l| format!("{l}|")).collect();
        *chord_row = " ".repeat(width + 1);
        *lyric_row = " ".repeat(width + 1);
    };
    start_rows(&mut rows, &mut chord_row, &mut lyric_row);

    for (mi, m) in measures.iter().enumerate() {
        if !m.marker.is_empty() {
            flush(&mut text, &mut rows, &mut chord_row, &mut lyric_row, &mut any_chord, &mut any_lyric, &mut any_note);
            start_rows(&mut rows, &mut chord_row, &mut lyric_row);
            text.push(format!("[{}]", section_name(&m.marker)));
        }
        // Where something happens in the bar: a beat of the track, a syllable, a chord.
        let mut events: Vec<i64> = m.beats.iter().map(|b| b.start).collect();
        let syl: Vec<&(usize, i64, String)> = lyrics.iter().filter(|l| l.0 == mi).collect();
        let vch: Vec<&(usize, i64, String)> = vocal_chords.iter().filter(|c| c.0 == mi).collect();
        events.extend(syl.iter().map(|l| l.1));
        events.extend(vch.iter().map(|c| c.1));
        events.sort();
        events.dedup();
        if events.is_empty() {
            events.push(0);
        }
        for (ei, &at) in events.iter().enumerate() {
            let until = events.get(ei + 1).copied().unwrap_or(m.length);
            let beat = m.beats.iter().find(|b| b.start == at && b.dur > 0).or_else(|| m.beats.iter().find(|b| b.start == at));
            let notes: Vec<&str> = (0..strings).map(|s| beat.map(|b| b.notes[s].as_str()).unwrap_or("")).collect();
            let chord = beat.map(|b| b.chord.as_str()).filter(|c| !c.is_empty()).or_else(|| vch.iter().find(|c| c.1 == at).map(|c| c.2.as_str())).unwrap_or("");
            let words: Vec<&str> = syl.iter().filter(|l| l.1 == at).map(|l| l.2.as_str()).collect();
            let word = words.concat();
            let cell = notes.iter().map(|n| n.chars().count()).max().unwrap_or(0).max(1);
            let room = cell + gap(until - at);
            let room = room.max(if chord.is_empty() { 0 } else { chord.chars().count() + 1 }).max(if word.is_empty() { 0 } else { word.chars().count() + 1 });
            // Overlays may run late (a long chord name before): they catch up here.
            let col = rows[0].chars().count();
            if !chord.is_empty() {
                let c = chord_row.chars().count();
                if c > col {
                    // No room left over the bar: the chord waits for the next beat.
                } else {
                    chord_row.push_str(&" ".repeat(col - c));
                    chord_row.push_str(chord);
                    any_chord = true;
                }
            }
            if !word.is_empty() {
                let c = lyric_row.chars().count();
                if c <= col {
                    lyric_row.push_str(&" ".repeat(col - c));
                } else {
                    lyric_row.push(' ');
                }
                lyric_row.push_str(&word);
                any_lyric = true;
            }
            if notes.iter().any(|n| !n.is_empty()) {
                any_note = true;
            }
            for (s, r) in rows.iter_mut().enumerate() {
                let n = notes[s];
                r.push_str(n);
                r.push_str(&"-".repeat(room - n.chars().count()));
            }
        }
        for r in rows.iter_mut() {
            r.push('|');
        }
    }
    flush(&mut text, &mut rows, &mut chord_row, &mut lyric_row, &mut any_chord, &mut any_lyric, &mut any_note);

    let mut j = Json::object();
    j.key("title").string(title);
    j.key("artist").string(artist);
    j.key("key").string("");
    j.key("capo").int(track.get("capo").map(|v| v.num() as i64).unwrap_or(0));
    let named = if standard { String::new() } else { low_to_high.join(" ") };
    j.key("tuning").string(&named);
    j.key("text").string(text.join("\n").trim_matches('\n'));
    j.key("versions").begin_array();
    j.end_array();
    j.finish()
}

/// "[A] Verse 1 - 16 bars" -> "Verse 1".
fn section_name(marker: &str) -> String {
    let mut s = marker.trim();
    if s.starts_with('[') {
        if let Some(end) = s.find(']') {
            if end <= 4 {
                s = s[end + 1..].trim();
            }
        }
    }
    let lower = s.to_lowercase();
    if let Some(dash) = lower.rfind(" - ") {
        let tail = lower[dash + 3..].trim();
        if tail.ends_with("bars") || tail.ends_with("bar") {
            s = s[..dash].trim();
        }
    }
    if s.is_empty() {
        marker.trim().to_string()
    } else {
        s.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn field(j: &str, k: &str) -> String {
        json::parse(j).and_then(|v| v.get(k).map(|x| x.str().to_string())).unwrap_or_default()
    }

    #[test]
    fn chordpro_puts_chords_over_lyrics() {
        let cp = "{tuning: Standard (EADGBE)}\n{c: Intro}\n[D]She's got a smile\nWhere e[G]verything\n[A]Oooo[C]h\n[D] [C] [G]";
        let j = chordpro(cp, "Sweet Child", "GNR");
        let t = field(&j, "text");
        assert_eq!(field(&j, "tuning"), "");
        assert!(t.starts_with("[Intro]\nD\nShe's got a smile\n       G\nWhere everything\nA   C\nOoooh\nD C G"), "{t}");
    }

    #[test]
    fn chordpro_tab_marks_are_not_shown() {
        let j = chordpro("{sot}\n{sot}[E] [G]\nE|--0--|(x10){eot}\n{eot}\n{sot}Riff{eot}\n", "", "");
        assert_eq!(field(&j, "text"), "E G\nE|--0--|(x10)\nRiff");
    }

    #[test]
    fn chordpro_makes_room_for_chords_on_one_syllable() {
        let (c, l) = chord_pair("[Am][G]Ah");
        assert_eq!(c, "Am G");
        assert_eq!(l, "   Ah");
    }

    #[test]
    fn section_names_lose_letters_and_bar_counts() {
        assert_eq!(section_name("[A] Verse 1 - 16 bars"), "Verse 1");
        assert_eq!(section_name("Intro - 8 bars"), "Intro");
        assert_eq!(section_name("Solo"), "Solo");
    }

    fn beat(frets: &[(i64, i64)], dur: i64) -> String {
        let notes: Vec<String> = frets.iter().map(|(s, f)| format!(r#"{{"string":{s},"fret":{f}}}"#)).collect();
        format!(r#"{{"duration":[1,{dur}],"notes":[{}]}}"#, notes.join(","))
    }

    #[test]
    fn tab_draws_strings_bars_and_sections() {
        let m1 = format!(
            r#"{{"marker":{{"text":"Intro - 1 bar"}},"signature":[2,4],"voices":[{{"beats":[{},{}]}}]}}"#,
            beat(&[(2, 12)], 4),
            beat(&[(0, 15), (1, 3)], 4)
        );
        let track = format!(r#"{{"strings":6,"tuning":[64,59,55,50,45,40],"measures":[{m1}]}}"#);
        let j = tab(&track, "", "T", "A");
        let t = field(&j, "text");
        let lines: Vec<&str> = t.lines().collect();
        assert_eq!(lines[0], "[Intro]");
        assert_eq!(lines[1], "e|-----15---|");
        assert_eq!(lines[2], "B|-----3----|");
        assert_eq!(lines[3], "G|12--------|");
        assert!(lines.iter().take(7).skip(1).all(|l| l.chars().count() == lines[1].chars().count()), "{t}");
        assert_eq!(field(&j, "tuning"), "");
        assert!(crate::sheet::is_tab_line(lines[1]) && crate::sheet::is_tab_line(lines[6]), "{t}");
    }

    #[test]
    fn tab_names_a_lowered_tuning_and_marks_slurs() {
        let m1 = format!(
            r#"{{"voices":[{{"beats":[{},{},{},{}]}}]}}"#,
            r#"{"duration":[1,4],"notes":[{"string":0,"fret":5,"hp":true}]}"#,
            beat(&[(0, 7)], 4),
            r#"{"duration":[1,4],"notes":[{"string":0,"fret":7,"hp":true}]}"#,
            beat(&[(0, 5)], 4)
        );
        let track = format!(r#"{{"strings":6,"tuning":[63,58,54,49,44,39],"tuningFlat":true,"measures":[{m1}]}}"#);
        let j = tab(&track, "", "T", "A");
        let t = field(&j, "text");
        assert_eq!(field(&j, "tuning"), "Eb Ab Db Gb Bb Eb");
        let top = t.lines().next().unwrap();
        assert!(top.starts_with("eb|5h") && top.contains("7p") && top.contains("|5"), "{t}");
    }

    #[test]
    fn solos_are_told_apart_by_their_sections() {
        let bar = |marker: &str, fret: i64| {
            format!(r#"{{"marker":{{"text":"{marker}"}},"voices":[{{"beats":[{}]}}]}}"#, beat(&[(0, fret)], 1))
        };
        let track = format!(
            r#"{{"strings":6,"tuning":[64,59,55,50,45,40],"measures":[{},{},{}]}}"#,
            bar("[A] Verse 1 - 1 bar", 3),
            bar("Guitar Solo", 13),
            bar("Bass Solo", 5)
        );
        let text = field(&tab(&track, "", "T", "A"), "text");
        let opts = crate::sheet::Options { view: crate::sheet::View::Solos, ..Default::default() };
        let r = crate::sheet::render(&text, "", opts).json;
        assert!(r.contains("\"hasSolos\":true"), "{r}");
        // The bass's solo is the guitar playing along: not one of its solos.
        assert!(r.contains("13") && !r.contains("|3-") && !r.contains("|5-") && !r.contains("Bass"), "{r}");
    }

    #[test]
    fn sections_the_track_rests_through_are_left_out() {
        let rest = r#"{"duration":[1,1],"rest":true,"notes":[]}"#;
        let track = format!(
            r#"{{"strings":6,"tuning":[64,59,55,50,45,40],"measures":[{},{},{}]}}"#,
            format!(r#"{{"marker":{{"text":"Verse 1"}},"voices":[{{"beats":[{rest}]}}]}}"#),
            format!(r#"{{"voices":[{{"beats":[{rest}]}}]}}"#),
            format!(r#"{{"marker":{{"text":"Guitar Solo"}},"voices":[{{"beats":[{}]}}]}}"#, beat(&[(0, 12)], 1))
        );
        let t = field(&tab(&track, "", "T", "A"), "text");
        assert!(!t.contains("Verse") && t.starts_with("[Guitar Solo]") && t.contains("12"), "{t}");
    }

    #[test]
    fn lead_sheet_puts_lyrics_and_chords_over_the_notes() {
        let vocal = format!(
            r#"{{"strings":6,"tuning":[64,59,55,50,45,40],"newLyrics":[{{"line":1,"offset":1,"text":"Sweet child-hood"}}],"measures":[{{"voices":[{{"beats":[{},{},{},{}]}}]}}]}}"#,
            r#"{"duration":[1,4],"chord":{"text":"D"},"notes":[{"string":0,"fret":5}]}"#,
            beat(&[(0, 5)], 4),
            beat(&[(0, 7)], 4),
            r#"{"duration":[1,4],"rest":true,"notes":[{"string":0,"fret":0,"rest":true}]}"#
        );
        let guitar = format!(r#"{{"strings":6,"tuning":[64,59,55,50,45,40],"measures":[{{"voices":[{{"beats":[{}]}}]}}]}}"#, r#"{"duration":[1,1],"rest":true,"notes":[]}"#);
        let t = field(&tab(&guitar, &vocal, "T", "A"), "text");
        let lines: Vec<&str> = t.lines().collect();
        assert!(lines[0].contains("Sweet") && lines[0].contains("child-") && lines[0].contains("hood"), "{t}");
        assert_eq!(lines[1].trim(), "D", "{t}");
        assert!(lines[2].starts_with("e|"), "{t}");
    }
}

