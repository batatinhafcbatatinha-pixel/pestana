//! Timing of the core on large synthetic sheets (no network): a long chord sheet
//! with tablature, Songsterr tracks and an Ultimate Guitar page.
//! Usage: cargo run --release --example bench -- [rounds] [filter|-] [outdir]
//! Prints "case<TAB>median ms<TAB>output bytes". With `outdir`, writes every
//! output instead, to compare two builds byte for byte (see PERFORMANCE.md).
use std::time::Instant;

struct Lcg(u64);
impl Lcg {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        self.0 >> 33
    }
    fn pick<'a>(&mut self, v: &[&'a str]) -> &'a str {
        v[(self.next() as usize) % v.len()]
    }
}

const CHORDS: [&str; 12] = ["Am", "F", "C", "G", "Em7", "D/F#", "Bm7(b5)", "E7", "A7sus4", "Dm", "G7", "C#m"];
const WORDS: [&str; 14] = ["amor", "coração", "noite", "sempre", "quando", "você", "vem", "luz", "estrada", "the", "night", "is", "young", "again"];

fn tab_rows(r: &mut Lcg, width: usize) -> Vec<String> {
    let names = ["E|", "B|", "G|", "D|", "A|", "E|"];
    let mut rows: Vec<String> = names.iter().map(|n| n.to_string()).collect();
    let mut col = 0;
    while col < width {
        let s = (r.next() % 6) as usize;
        let fret = (r.next() % 15).to_string();
        for (k, row) in rows.iter_mut().enumerate() {
            if k == s {
                row.push_str(&fret);
                row.push_str(&"-".repeat(3 - fret.len()));
            } else {
                row.push_str("---");
            }
        }
        col += 3;
        if col % 24 == 0 {
            for row in rows.iter_mut() {
                row.push('|');
            }
            col += 1;
        }
    }
    rows
}

/// A long Cifra Club / Ultimate Guitar style sheet: chords over lyrics, headers, tab blocks.
fn chord_sheet(songs: usize, tab_width: usize) -> String {
    let mut r = Lcg(42);
    let mut out = Vec::new();
    for _ in 0..songs {
        out.push(format!("[Intro] {} {} {} {}", r.pick(&CHORDS), r.pick(&CHORDS), r.pick(&CHORDS), r.pick(&CHORDS)));
        out.push(String::new());
        out.push("[Tab - Intro]".into());
        out.push(String::new());
        for _ in 0..3 {
            out.push(format!("{}       {}", r.pick(&CHORDS), r.pick(&CHORDS)));
            out.extend(tab_rows(&mut r, tab_width));
            out.push("pm . . . .".into());
            out.push(String::new());
        }
        for part in ["Primeira Parte", "Refrão", "Segunda Parte", "Solo", "Refrão"] {
            out.push(format!("[{part}]"));
            out.push(String::new());
            if part == "Solo" {
                for _ in 0..4 {
                    out.extend(tab_rows(&mut r, tab_width));
                    out.push(String::new());
                }
                continue;
            }
            for _ in 0..8 {
                let mut chords = String::new();
                let mut lyric = String::new();
                for _ in 0..6 {
                    let w = r.pick(&WORDS);
                    if r.next() % 2 == 0 {
                        while chords.chars().count() < lyric.chars().count() {
                            chords.push(' ');
                        }
                        chords.push_str(r.pick(&CHORDS));
                        chords.push(' ');
                    }
                    lyric.push_str(w);
                    lyric.push(' ');
                }
                out.push(chords.trim_end().to_string());
                out.push(lyric.trim_end().to_string());
            }
            out.push(String::new());
        }
    }
    out.join("\n")
}

fn beat(frets: &[(u64, u64)], dur: u64, chord: Option<&str>) -> String {
    let notes: Vec<String> = frets.iter().map(|(s, f)| format!(r#"{{"string":{s},"fret":{f}}}"#)).collect();
    let ch = chord.map(|c| format!(r#","chord":{{"text":"{c}"}}"#)).unwrap_or_default();
    format!(r#"{{"duration":[1,{dur}]{ch},"notes":[{}]}}"#, notes.join(","))
}

/// A Songsterr track: `bars` measures of eighth notes, a marker every `section` bars (0 = none).
fn songsterr_track(bars: usize, section: usize) -> String {
    let mut r = Lcg(7);
    let names = ["Intro", "Verse 1", "Chorus", "Guitar Solo", "Bridge", "Outro"];
    let mut ms = Vec::new();
    for m in 0..bars {
        let beats: Vec<String> = (0..8)
            .map(|_| {
                let n = 1 + r.next() % 2;
                let fr: Vec<(u64, u64)> = (0..n).map(|_| (r.next() % 6, r.next() % 17)).collect();
                beat(&fr, 8, None)
            })
            .collect();
        let marker = if section > 0 && m % section == 0 {
            format!(r#""marker":{{"text":"{} - {} bars"}},"#, names[(m / section) % names.len()], section)
        } else {
            String::new()
        };
        ms.push(format!(r#"{{{marker}"voices":[{{"beats":[{}]}}]}}"#, beats.join(",")));
    }
    format!(r#"{{"strings":6,"tuning":[64,59,55,50,45,40],"measures":[{}]}}"#, ms.join(","))
}

fn songsterr_vocals(bars: usize) -> String {
    let mut r = Lcg(9);
    let mut words = Vec::new();
    let mut ms = Vec::new();
    for _ in 0..bars {
        let beats: Vec<String> = (0..4)
            .map(|k| {
                words.push(r.pick(&WORDS).to_string());
                beat(&[(0, 5 + r.next() % 7)], 4, if k == 0 { Some(r.pick(&CHORDS)) } else { None })
            })
            .collect();
        ms.push(format!(r#"{{"voices":[{{"beats":[{}]}}]}}"#, beats.join(",")));
    }
    format!(
        r#"{{"strings":6,"tuning":[64,59,55,50,45,40],"newLyrics":[{{"line":1,"offset":1,"text":"{}"}}],"measures":[{}]}}"#,
        words.join(" "),
        ms.join(",")
    )
}

/// Ultimate Guitar page: the sheet inside the HTML-escaped js-store JSON, plus page padding.
fn ug_page(sheet: &str, kind: &str) -> String {
    let content = sheet.replace('\\', "\\\\").replace('"', "\\\"").replace('\n', "\\r\\n");
    let mut filler = String::new();
    for i in 0..3000 {
        filler.push_str(&format!(r#"{{"id":{i},"song_name":"Song {i}","artist_name":"Artist","rating":4.5,"votes":{i}}},"#));
    }
    filler.pop();
    let store = format!(
        r#"{{"store":{{"page":{{"data":{{"tab":{{"type":"{kind}","song_name":"Big Song","artist_name":"Band"}},"related":[{filler}],"tab_view":{{"wiki_tab":{{"content":"{content}"}},"meta":{{"capo":2,"tonality_name":"Am","tuning":{{"value":"E A D G B E"}}}}}}}}}}}}}}"#
    );
    let escaped = store.replace('&', "&amp;").replace('"', "&quot;");
    format!("<html><head><title>Big Song</title></head><body><div class=\"js-store\" data-content=\"{escaped}\"></div></body></html>")
}

fn field(json: &str, key: &str) -> String {
    pestana::json::parse(json).and_then(|v| v.get(key).map(|x| x.str().to_string())).unwrap_or_default()
}


fn time(name: &str, rounds: usize, iters: usize, mut f: impl FnMut() -> usize) {
    let out = f();
    let mut t = Vec::new();
    for _ in 0..rounds {
        let s = Instant::now();
        for _ in 0..iters {
            std::hint::black_box(f());
        }
        t.push(s.elapsed().as_secs_f64() * 1e3 / iters as f64);
    }
    t.sort_by(|x, y| x.partial_cmp(y).unwrap());
    println!("{name}\t{:.3}\t{out}", t[rounds / 2]);
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let rounds = args.get(1).and_then(|s| s.parse().ok()).unwrap_or(11);
    let filter = args.get(2).cloned().filter(|f| f != "-").unwrap_or_default();
    let outdir = args.get(3).cloned();
    let run = |n: &str| filter.is_empty() || n.contains(&filter);

    let sheet = chord_sheet(6, 140);
    let track = songsterr_track(240, 8);
    let track_flat = songsterr_track(240, 0);
    let vocals = songsterr_vocals(120);
    let lead_track = songsterr_track(120, 0);
    let ug = ug_page(&sheet, "Tabs");
    let ss_text = field(&pestana::songsterr::tab(&track, "", "T", "A"), "text");
    let ss_flat_text = field(&pestana::songsterr::tab(&track_flat, "", "T", "A"), "text");
    let lead_text = field(&pestana::songsterr::tab(&lead_track, &vocals, "T", "A"), "text");
    let texts = [("sheet", &sheet), ("songsterr", &ss_text), ("songsterr-nomarkers", &ss_flat_text), ("leadsheet", &lead_text)];

    if let Some(dir) = outdir {
        // Every output, for diffing two builds.
        std::fs::create_dir_all(&dir).unwrap();
        let mut all = String::new();
        for (n, t) in texts {
            for cols in [20usize, 36, 45, 80, 1000] {
                for view in 0..4 {
                    for show_tabs in [true, false] {
                        for transpose in [0, 2] {
                            let o = pestana::sheet::render(t, "", pestana::sheet::Options { cols, view: pestana::sheet::View::from(view), show_tabs, transpose, ..Default::default() });
                            all.push_str(&format!("== {n} {cols} {view} {show_tabs} {transpose}\n{}\n", o.json));
                        }
                    }
                }
            }
        }
        for (t, v) in [(&track, ""), (&track_flat, ""), (&lead_track, vocals.as_str())] {
            all.push_str(&pestana::songsterr::tab(t, v, "T", "A"));
            all.push('\n');
        }
        all.push_str(&pestana::html::extract(&ug, "https://tabs.ultimate-guitar.com/tab/x/y-123"));
        std::fs::write(format!("{dir}/outputs.txt"), all).unwrap();
        std::fs::write(format!("{dir}/fixture_sheet.txt"), &sheet).unwrap();
        std::fs::write(format!("{dir}/fixture_track.json"), &track).unwrap();
        std::fs::write(format!("{dir}/fixture_ug.html"), &ug).unwrap();
        std::fs::write(format!("{dir}/fixture_ss.txt"), &ss_text).unwrap();
        std::fs::write(format!("{dir}/fixture_ssflat.txt"), &ss_flat_text).unwrap();
        return;
    }

    for (name, text) in texts {
        for cols in [45usize, 1000] {
            let n = format!("render {name} cols={cols}");
            if run(&n) {
                time(&n, rounds, 5, || pestana::sheet::render(text, "", pestana::sheet::Options { cols, ..Default::default() }).json.len());
            }
        }
    }
    for (name, t, v) in [("songsterr::tab sections", &track, ""), ("songsterr::tab nomarkers", &track_flat, ""), ("songsterr::tab leadsheet", &lead_track, vocals.as_str())] {
        if run(name) {
            time(name, rounds, 5, || pestana::songsterr::tab(t, v, "T", "A").len());
        }
    }
    if run("html::extract ug") {
        let u = "https://tabs.ultimate-guitar.com/tab/x/y-123";
        time("html::extract ug", rounds, 5, || pestana::html::extract(&ug, u).len());
    }
}
