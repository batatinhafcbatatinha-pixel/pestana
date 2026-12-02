//! Chord diagrams: finds the most playable guitar voicing for any chord by
//! searching every fingering in each 4-fret window and scoring it the way a
//! guitarist would (low position, few muted strings, few fingers, barres,
//! open strings, correct bass note).

use crate::chord::Chord;
use crate::json::Json;

/// Standard tuning, low to high (pitch classes).
pub const STANDARD: [u8; 6] = [4, 9, 2, 7, 11, 4];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Shape {
    /// -1 = muted, 0 = open, n = fret. Low E first.
    pub frets: [i8; 6],
    /// Barre fret (0 = none) and its lowest string index.
    pub barre: i8,
    pub barre_from: usize,
}

/// Canonical open shapes players expect to see.
fn known(name: &str) -> Option<[i8; 6]> {
    let s = match name {
        "C" => "x32010",
        "D" => "xx0232",
        "E" => "022100",
        "G" => "320003",
        "A" => "x02220",
        "Am" => "x02210",
        "Em" => "022000",
        "Dm" => "xx0231",
        "C7" => "x32310",
        "D7" => "xx0212",
        "E7" => "020100",
        "G7" => "320001",
        "A7" => "x02020",
        "B7" => "x21202",
        "Am7" => "x02010",
        "Em7" => "022030",
        "Dm7" => "xx0211",
        "C7M" | "Cmaj7" => "x32000",
        "D7M" | "Dmaj7" => "xx0222",
        "A7M" | "Amaj7" => "x02120",
        "F7M" | "Fmaj7" => "xx3210",
        "E7M" | "Emaj7" => "021100",
        "G7M" | "Gmaj7" => "320002",
        "Asus4" | "A4" => "x02230",
        "Dsus4" | "D4" => "xx0233",
        "Esus4" | "E4" => "022200",
        "Asus2" | "A2" => "x02200",
        "Dsus2" | "D2" => "xx0230",
        "Cadd9" | "C9" | "C(9)" | "Cadd9/E" => "x32033",
        "E7(4)" | "E7sus4" => "020200",
        "A7(4)" | "A7sus4" => "x02030",
        "D7(4)" | "D7sus4" => "xx0213",
        "A6" => "x02222",
        "E5" => "022xxx",
        "A5" => "x022xx",
        "D/F#" => "200232",
        "G/B" => "x20003",
        "C/G" => "332010",
        "C/E" => "032010",
        "Am/G" => "302210",
        "F/C" => "x33211",
        "F" => "133211",
        "Fm" => "133111",
        "Bm" => "x24432",
        "B" => "x24442",
        "Bb" => "x13331",
        "F#m" => "244222",
        "Gm" => "355333",
        "Cm" => "x35543",
        _ => return None,
    };
    let mut f = [0i8; 6];
    for (i, c) in s.chars().enumerate() {
        f[i] = if c == 'x' { -1 } else { c.to_digit(10)? as i8 };
    }
    Some(f)
}

fn fingers_needed(fr: &[i8; 6]) -> (usize, i8, usize) {
    let fretted: Vec<(usize, i8)> = fr.iter().enumerate().filter(|(_, f)| **f > 0).map(|(i, f)| (i, *f)).collect();
    if fretted.len() <= 4 {
        // Still report a barre when the lowest fret covers several strings ending on top.
        return (fretted.len(), 0, 0);
    }
    let min = fretted.iter().map(|x| x.1).min().unwrap_or(0);
    let from = fretted.iter().find(|x| x.1 == min).map(|x| x.0).unwrap_or(0);
    // A barre covers from `from` to the top string; nothing under it may be open or muted.
    if fr[from..].iter().any(|f| *f <= 0) {
        return (99, 0, 0);
    }
    let above = fretted.iter().filter(|x| x.1 > min).count();
    (1 + above, min, from)
}

fn evaluate(fr: &[i8; 6], tuning: &[u8; 6], need: &[u8], allow: &[u8], bass: u8, root: u8) -> Option<i32> {
    let sounding: Vec<(usize, u8)> =
        fr.iter().enumerate().filter(|(_, f)| **f >= 0).map(|(i, f)| (i, (tuning[i] + *f as u8) % 12)).collect();
    if sounding.len() < 3 {
        return None;
    }
    if sounding[0].1 != bass {
        return None;
    }
    if sounding.iter().any(|(_, p)| !allow.contains(p)) {
        return None;
    }
    if need.iter().any(|n| !sounding.iter().any(|(_, p)| p == n)) {
        return None;
    }
    // Muted strings: only below the lowest note, or the top string.
    let first = sounding[0].0;
    let inner_mutes = fr[first..5].iter().filter(|f| **f < 0).count();
    if inner_mutes > 1 {
        return None;
    }
    let (fingers, barre, _) = fingers_needed(fr);
    if fingers > 4 {
        return None;
    }
    let fretted: Vec<i8> = fr.iter().copied().filter(|f| *f > 0).collect();
    let low = fretted.iter().copied().min().unwrap_or(0) as i32;
    let high = fretted.iter().copied().max().unwrap_or(0) as i32;
    if high - low > 3 {
        return None;
    }
    let mutes = fr.iter().filter(|f| **f < 0).count() as i32;
    let opens = fr.iter().filter(|f| **f == 0).count() as i32;
    let mut score = low * 3 + mutes * 2 + inner_mutes as i32 * 6 + fingers as i32 + (high - low);
    if barre > 0 {
        score += 2;
    }
    if fr[5] < 0 {
        score += 3;
    }
    if low <= 4 {
        score -= opens;
    } else if opens > 0 {
        score += 4; // open strings far from the hand sound odd
    }
    score += match sounding.len() {
        3 => 6,
        4 => 2,
        _ => 0,
    };
    if sounding.iter().filter(|(_, p)| *p == root).count() >= 2 {
        score -= 1;
    }
    Some(score)
}

pub fn find(chord: &Chord, tuning: &[u8; 6]) -> Option<Shape> {
    find_all(chord, tuning).into_iter().next()
}

/// Every voicing worth offering, the most playable first: the best of each
/// 4-fret window up the neck, each shape once.
pub fn find_all(chord: &Chord, tuning: &[u8; 6]) -> Vec<Shape> {
    let (req, opt) = chord.intervals();
    let root = chord.root;
    let mut need: Vec<u8> = req.iter().map(|i| (root + i) % 12).collect();
    let mut allow: Vec<u8> = need.clone();
    allow.extend(opt.iter().map(|i| (root + i) % 12));
    let bass = chord.bass.unwrap_or(root);
    if !allow.contains(&bass) {
        allow.push(bass);
    }
    // With many tones, the fifth and then the root (above the bass) may be dropped.
    if need.len() > 4 {
        need.retain(|p| *p != (root + 7) % 12);
    }

    let mut found: Vec<([i8; 6], i32)> = Vec::new();
    for w in 0..=12i8 {
        let mut best: Option<([i8; 6], i32)> = None;
        let mut opts: Vec<i8> = vec![-1, 0];
        let lo = if w == 0 { 1 } else { w };
        for f in lo..lo + 4 {
            opts.push(f);
        }
        // Per string, only frets that sound a note of the chord (evaluate
        // rejects any other): the same result, a fraction of the combinations.
        let per: Vec<Vec<i8>> = tuning
            .iter()
            .map(|t| opts.iter().copied().filter(|f| *f < 0 || allow.contains(&((t + *f as u8) % 12))).collect())
            .collect();
        let mut idx = [0usize; 6];
        loop {
            let fr = [per[0][idx[0]], per[1][idx[1]], per[2][idx[2]], per[3][idx[3]], per[4][idx[4]], per[5][idx[5]]];
            if let Some(s) = evaluate(&fr, tuning, &need, &allow, bass, root) {
                if best.as_ref().map_or(true, |b| s < b.1) {
                    best = Some((fr, s));
                }
            }
            let mut k = 0;
            loop {
                idx[k] += 1;
                if idx[k] < per[k].len() {
                    break;
                }
                idx[k] = 0;
                k += 1;
                if k == 6 {
                    break;
                }
            }
            if k == 6 {
                break;
            }
        }
        if let Some(b) = best {
            if !found.iter().any(|f| f.0 == b.0) {
                found.push(b);
            }
        }
    }
    // Stable: on a tie the lower window stays first, as the single best always was.
    found.sort_by_key(|f| f.1);
    found.into_iter().map(|(fr, _)| with_barre(fr)).collect()
}

fn with_barre(fr: [i8; 6]) -> Shape {
    let (_, barre, from) = fingers_needed(&fr);
    if barre > 0 {
        return Shape { frets: fr, barre, barre_from: from };
    }
    // Draw a barre for shapes like F (133211) when the lowest fret repeats.
    let min = fr.iter().copied().filter(|f| *f > 0).min().unwrap_or(0);
    let count = fr.iter().filter(|f| **f == min).count();
    if min > 0 && count >= 3 {
        if let Some(from) = fr.iter().position(|f| *f == min) {
            if fr[from..].iter().all(|f| *f >= min) {
                return Shape { frets: fr, barre: min, barre_from: from };
            }
        }
    }
    Shape { frets: fr, barre: 0, barre_from: 0 }
}

/// JSON for the UI: {"frets":[...],"barre":n,"barreFrom":i} or "{}".
pub fn shape_json(name: &str) -> String {
    let shape = match known(name) {
        Some(f) => Some(with_barre(f)),
        None => Chord::parse(name).and_then(|c| find(&c, &STANDARD)),
    };
    let mut j = Json::object();
    if let Some(s) = shape {
        j.key("frets").begin_array();
        for f in s.frets {
            j.int(f as i64);
        }
        j.end_array();
        j.key("barre").int(s.barre as i64);
        j.key("barreFrom").int(s.barre_from as i64);
    }
    j.finish()
}

/// 4-string bass tuning, low to high (E A D G).
pub const BASS: [u8; 4] = [4, 9, 2, 7];

/// The classic bass box for a chord: root on the E or A string (lowest fret),
/// fifth on the next string and octave two strings up. For slash chords the
/// bass note is the root and only its octave is shown.
/// Returns (frets per string, -1 = not played; index of the root string).
pub fn bass_box(chord: &Chord) -> ([i8; 4], usize) {
    let root = chord.bass.unwrap_or(chord.root);
    let on_e = ((root as i32 - BASS[0] as i32).rem_euclid(12)) as i8;
    let on_a = ((root as i32 - BASS[1] as i32).rem_euclid(12)) as i8;
    let (string, fret) = if on_e <= on_a || on_a > 7 { (0usize, on_e) } else { (1usize, on_a) };
    let mut frets = [-1i8; 4];
    frets[string] = fret;
    if chord.bass.is_none() {
        // Next string is a fourth up: the fifth sits 2 frets higher (b5: 1, #5: 3).
        let (req, opt) = chord.intervals();
        let fifth = [6u8, 7, 8].into_iter().find(|f| req.contains(f) || opt.contains(f)).unwrap_or(7);
        frets[string + 1] = fret + fifth as i8 - 5;
    }
    // Two strings up is a minor seventh higher: the octave is 2 frets higher.
    frets[string + 2] = fret + 2;
    (frets, string)
}

/// The bass box with its root on the other string (E or A) than bass_box's.
fn bass_box_other(chord: &Chord) -> Option<([i8; 4], usize)> {
    let (first, string) = bass_box(chord);
    let other = 1 - string;
    let root = chord.bass.unwrap_or(chord.root);
    let fret = ((root as i32 - BASS[other] as i32).rem_euclid(12)) as i8;
    let shift = fret - first[string];
    let mut frets = [-1i8; 4];
    for (i, f) in first.iter().enumerate() {
        if *f >= 0 {
            // The same box one string over: move every note to the string beside.
            let to = i as i32 + other as i32 - string as i32;
            if !(0..4).contains(&to) {
                return None;
            }
            frets[to as usize] = *f + shift;
        }
    }
    if frets.iter().any(|f| *f > 15) {
        return None;
    }
    Some((frets, other))
}

/// JSON for a bass diagram: {"frets":[4],"barre":0,"barreFrom":0,"root":i} or "{}".
pub fn bass_shape_json(name: &str) -> String {
    let mut j = Json::object();
    if let Some(c) = Chord::parse(name) {
        let (frets, root) = bass_box(&c);
        j.key("frets").begin_array();
        for f in frets {
            j.int(f as i64);
        }
        j.end_array();
        j.key("barre").int(0);
        j.key("barreFrom").int(0);
        j.key("root").int(root as i64);
    }
    j.finish()
}

/// Ukulele, G C E A (the G is high: re-entrant, so no string is "the bass").
pub const UKULELE: [u8; 4] = [7, 0, 4, 9];
/// Brazilian cavaquinho, D G B D.
pub const CAVAQUINHO: [u8; 4] = [2, 7, 11, 2];

/// Chord shapes ukulele players expect to see, strings G C E A.
fn known_ukulele(name: &str) -> Option<[i8; 4]> {
    let s = match name {
        "C" => "0003",
        "C7" => "0001",
        "Cm" => "0333",
        "D" => "2220",
        "D7" => "2223",
        "Dm" => "2210",
        "E" => "1402",
        "E7" => "1202",
        "Em" => "0432",
        "F" => "2010",
        "Fm" => "1013",
        "G" => "0232",
        "G7" => "0212",
        "Gm" => "0231",
        "A" => "2100",
        "A7" => "0100",
        "Am" => "2000",
        "Am7" => "0000",
        "Bb" => "3211",
        "B" => "4322",
        "Bm" => "4222",
        "B7" => "2322",
        _ => return None,
    };
    let mut f = [0i8; 4];
    for (i, c) in s.chars().enumerate() {
        f[i] = c.to_digit(10)? as i8;
    }
    Some(f)
}

/// The most playable voicing on a 4-string instrument tuned `tuning` (every
/// string sounds, as is usual on ukulele and cavaquinho). The lowest note
/// need not be the root; a slash chord prefers its bass on the lowest string.
pub fn find4(chord: &Chord, tuning: &[u8; 4], reentrant: bool) -> Option<[i8; 4]> {
    find4_all(chord, tuning, reentrant).into_iter().next()
}

/// Every 4-string voicing worth offering, the most playable first (see find_all).
pub fn find4_all(chord: &Chord, tuning: &[u8; 4], reentrant: bool) -> Vec<[i8; 4]> {
    let (req, opt) = chord.intervals();
    let root = chord.root;
    let mut need: Vec<u8> = req.iter().map(|i| (root + i) % 12).collect();
    let mut allow: Vec<u8> = need.clone();
    allow.extend(opt.iter().map(|i| (root + i) % 12));
    if let Some(b) = chord.bass {
        if !allow.contains(&b) {
            allow.push(b);
        }
    }
    // Four strings: drop the fifth first, then the root, when there are too many tones.
    if need.len() > 4 {
        need.retain(|p| *p != (root + 7) % 12);
    }
    if need.len() > 4 {
        need.retain(|p| *p != root);
    }
    let mut found: Vec<([i8; 4], i32)> = Vec::new();
    for w in 0..=10i8 {
        let mut best: Option<([i8; 4], i32)> = None;
        let lo = if w == 0 { 1 } else { w };
        let mut opts: Vec<i8> = vec![0];
        opts.extend(lo..lo + 4);
        let n = opts.len();
        for code in 0..n.pow(4) {
            let mut c = code;
            let mut fr = [0i8; 4];
            for f in fr.iter_mut() {
                *f = opts[c % n];
                c /= n;
            }
            let pcs: Vec<u8> = fr.iter().enumerate().map(|(i, f)| (tuning[i] + *f as u8) % 12).collect();
            if pcs.iter().any(|p| !allow.contains(p)) || need.iter().any(|p| !pcs.contains(p)) {
                continue;
            }
            let fretted: Vec<i8> = fr.iter().copied().filter(|f| *f > 0).collect();
            let low = fretted.iter().copied().min().unwrap_or(0) as i32;
            let high = fretted.iter().copied().max().unwrap_or(0) as i32;
            if high - low > 3 {
                continue;
            }
            let opens = fr.iter().filter(|f| **f == 0).count() as i32;
            let mut score = low * 3 + (high - low) + fretted.len() as i32;
            score -= if low <= 4 { opens } else { -4 * opens };
            if !pcs.contains(&root) {
                score += 4;
            }
            if let Some(b) = chord.bass {
                // The lowest-sounding string: the second on a re-entrant ukulele.
                let lowest = if reentrant { 1 } else { 0 };
                if pcs[lowest] != b {
                    score += 3;
                }
            }
            if best.as_ref().map_or(true, |b| score < b.1) {
                best = Some((fr, score));
            }
        }
        if let Some(b) = best {
            if !found.iter().any(|f| f.0 == b.0) {
                found.push(b);
            }
        }
    }
    found.sort_by_key(|f| f.1);
    found.into_iter().map(|b| b.0).collect()
}

/// A barre for 4-string shapes: the lowest fret held on 3 or more strings up to the top one.
fn barre4(fr: &[i8; 4]) -> (i8, usize) {
    let min = fr.iter().copied().filter(|f| *f > 0).min().unwrap_or(0);
    if min == 0 || fr.iter().filter(|f| **f == min).count() < 2 {
        return (0, 0);
    }
    match fr.iter().position(|f| *f == min) {
        Some(from) if fr[from..].iter().all(|f| *f >= min) && fr.len() - from >= 3 && fr[3] == min => (min, from),
        _ => (0, 0),
    }
}

/// JSON for an instrument's diagram ("guitar", "bass", "ukulele", "cavaquinho"):
/// {"frets":[...],"barre":n,"barreFrom":i[,"root":i]} or "{}".
pub fn instrument_shape_json(name: &str, instrument: &str) -> String {
    let (tuning, reentrant) = match instrument {
        "bass" => return bass_shape_json(name),
        "ukulele" => (UKULELE, true),
        "cavaquinho" => (CAVAQUINHO, false),
        _ => return shape_json(name),
    };
    let frets = (if reentrant { known_ukulele(name) } else { None })
        .or_else(|| Chord::parse(name).and_then(|c| find4(&c, &tuning, reentrant)));
    let mut j = Json::object();
    if let Some(fr) = frets {
        let (barre, from) = barre4(&fr);
        j.key("frets").begin_array();
        for f in fr {
            j.int(f as i64);
        }
        j.end_array();
        j.key("barre").int(barre as i64);
        j.key("barreFrom").int(from as i64);
    }
    j.finish()
}

/// Most diagrams offered for one chord.
const MAX_SHAPES: usize = 8;

fn shape_obj(j: &mut Json, frets: &[i8], barre: i8, from: usize, root: Option<usize>) {
    j.begin_object();
    j.key("frets").begin_array();
    for f in frets {
        j.int(*f as i64);
    }
    j.end_array();
    j.key("barre").int(barre as i64);
    j.key("barreFrom").int(from as i64);
    if let Some(r) = root {
        j.key("root").int(r as i64);
    }
    j.end_object();
}

/// Every diagram offered for a chord, the usual one first (the one
/// instrument_shape_json gives): {"shapes":[{"frets":[...],"barre":n,"barreFrom":i[,"root":i]},...]}.
pub fn instrument_shapes_json(name: &str, instrument: &str) -> String {
    let mut j = Json::object();
    j.key("shapes").begin_array();
    let chord = Chord::parse(name);
    match instrument {
        "bass" => {
            if let Some(c) = &chord {
                let (fr, root) = bass_box(c);
                shape_obj(&mut j, &fr, 0, 0, Some(root));
                if let Some((fr, root)) = bass_box_other(c) {
                    shape_obj(&mut j, &fr, 0, 0, Some(root));
                }
            }
        }
        "ukulele" | "cavaquinho" => {
            let (tuning, reentrant) = if instrument == "ukulele" { (UKULELE, true) } else { (CAVAQUINHO, false) };
            let mut all: Vec<[i8; 4]> = (if reentrant { known_ukulele(name) } else { None }).into_iter().collect();
            if let Some(c) = &chord {
                for fr in find4_all(c, &tuning, reentrant) {
                    if !all.contains(&fr) {
                        all.push(fr);
                    }
                }
            }
            for fr in all.iter().take(MAX_SHAPES) {
                let (barre, from) = barre4(fr);
                shape_obj(&mut j, fr, barre, from, None);
            }
        }
        _ => {
            let mut all: Vec<Shape> = known(name).map(with_barre).into_iter().collect();
            if let Some(c) = &chord {
                for s in find_all(c, &STANDARD) {
                    if !all.iter().any(|a| a.frets == s.frets) {
                        all.push(s);
                    }
                }
            }
            for s in all.iter().take(MAX_SHAPES) {
                shape_obj(&mut j, &s.frets, s.barre, s.barre_from, None);
            }
        }
    }
    j.end_array();
    j.finish()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shape_choices() {
        // The usual diagram first, then others up the neck, each once.
        for (name, inst) in [("D", "guitar"), ("Db", "guitar"), ("C#m7(b5)/G", "guitar"), ("G", "ukulele"), ("Am", "cavaquinho"), ("C", "bass")] {
            let all = crate::json::parse(&instrument_shapes_json(name, inst)).unwrap();
            let shapes = all.get("shapes").unwrap().items();
            assert!(!shapes.is_empty(), "{name} {inst}");
            let one = crate::json::parse(&instrument_shape_json(name, inst)).unwrap();
            let frets = |v: &crate::json::Value| v.get("frets").unwrap().items().iter().map(|f| f.num() as i64).collect::<Vec<_>>();
            assert_eq!(frets(&shapes[0]), frets(&one), "{name} {inst}");
            let mut seen: Vec<Vec<i64>> = shapes.iter().map(frets).collect();
            seen.dedup();
            assert_eq!(seen.len(), shapes.len());
        }
        let d = crate::json::parse(&instrument_shapes_json("D", "guitar")).unwrap();
        assert!(d.get("shapes").unwrap().items().len() >= 3);
        // Bass: root on E and on A.
        assert!(instrument_shapes_json("C", "bass").matches("\"root\"").count() == 2);
    }

    #[test]
    fn four_string_shapes() {
        let u = |n: &str| find4(&Chord::parse(n).unwrap(), &UKULELE, true).unwrap_or_else(|| panic!("{n}"));
        let c = |n: &str| find4(&Chord::parse(n).unwrap(), &CAVAQUINHO, false).unwrap_or_else(|| panic!("{n}"));
        // The search alone finds the shapes ukulele players use.
        assert_eq!(u("C"), [0, 0, 0, 3]);
        assert_eq!(u("Am"), [2, 0, 0, 0]);
        assert_eq!(u("F"), [2, 0, 1, 0]);
        assert_eq!(u("G7"), [0, 2, 1, 2]);
        // Cavaquinho (D G B D): G is all open; D is 0 2 3 4 / 4 2 3 4 family.
        assert_eq!(c("G"), [0, 0, 0, 0]);
        for name in ["C", "D", "Em", "A7", "F#m7(b5)", "Bb7M", "E/G#", "C#º", "Am7(9)"] {
            let ch = Chord::parse(name).unwrap();
            for (fr, t) in [(u(name), UKULELE), (c(name), CAVAQUINHO)] {
                let pcs: Vec<u8> = fr.iter().enumerate().map(|(i, f)| (t[i] + *f as u8) % 12).collect();
                let (req, _) = ch.intervals();
                let third = req.iter().find(|i| matches!(i, 3 | 4)).map(|i| (ch.root + i) % 12);
                assert!(third.is_none_or(|t| pcs.contains(&t)), "{name} {fr:?}");
            }
        }
        assert!(instrument_shape_json("G", "ukulele").contains("[0,2,3,2]"));
        assert!(instrument_shape_json("G", "guitar").contains("[3,2,0,0,0,3]"));
        assert!(instrument_shape_json("C", "bass").contains("\"root\":"));
        assert_eq!(instrument_shape_json("xyz", "cavaquinho"), "{}");
    }

    fn f(name: &str) -> [i8; 6] {
        find(&Chord::parse(name).unwrap(), &STANDARD).unwrap_or_else(|| panic!("{name}")).frets
    }

    fn sounds(fr: [i8; 6]) -> Vec<u8> {
        fr.iter().enumerate().filter(|(_, f)| **f >= 0).map(|(i, f)| (STANDARD[i] + *f as u8) % 12).collect()
    }

    #[test]
    fn finds_playable_shapes() {
        // Search (not the table) must find standard-looking shapes.
        assert_eq!(f("C"), [-1, 3, 2, 0, 1, 0]);
        assert_eq!(f("F"), [1, 3, 3, 2, 1, 1]);
        for name in ["C#m7", "Ab", "Bbm", "F#7", "G#m7(b5)", "Ebmaj7", "Bdim", "A7(9)", "C7/9", "G/B", "D/F#", "E7(4)", "Gm6", "F#º"] {
            let fr = f(name);
            let c = Chord::parse(name).unwrap();
            let pcs = sounds(fr);
            assert_eq!(pcs[0], c.bass.unwrap_or(c.root), "{name} bass {fr:?}");
        }
    }

    #[test]
    fn bass_boxes() {
        let b = |n: &str| bass_box(&Chord::parse(n).unwrap());
        // C: root on A string 3rd fret, fifth G on D 5, octave C on G 5.
        assert_eq!(b("C"), ([-1, 3, 5, 5], 1));
        // E: open E, fifth B on A 2, octave E on D 2.
        assert_eq!(b("Em"), ([0, 2, 2, -1], 0));
        // G on E string 3rd fret.
        assert_eq!(b("G7"), ([3, 5, 5, -1], 0));
        // Diminished fifth one fret lower.
        assert_eq!(b("Bdim"), ([-1, 2, 3, 4], 1));
        // Slash chord: the bass note and its octave only.
        assert_eq!(b("D/F#"), ([2, -1, 4, -1], 0));
        assert!(bass_shape_json("A").contains("\"root\":"));
    }

    #[test]
    fn json_has_frets() {
        assert!(shape_json("G").contains("[3,2,0,0,0,3]"));
        assert!(shape_json("F").contains("\"barre\":1"));
        assert_eq!(shape_json("xyz"), "{}");
    }
}
