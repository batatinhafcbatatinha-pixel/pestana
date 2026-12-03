//! Spotify playlists and albums, read from the public embed page
//! (open.spotify.com/embed/<kind>/<id>). It needs no account: the page carries
//! the list's name, its cover and its tracks (up to 100) in its Next.js data.

use crate::json::{self, Json, Value};

/// "playlist/<id>", "album/<id>" or "user/<id>" (a profile, to pick among its
/// public playlists) out of any Spotify link (open.spotify.com, with or without
/// "intl-xx/" or "embed/", or a "spotify:playlist:<id>" URI).
/// Empty when the link is not one.
pub fn spotify_target(link: &str) -> String {
    let l = link.trim();
    if let Some(rest) = l.strip_prefix("spotify:") {
        let mut it = rest.split(':');
        if let (Some(kind), Some(id)) = (it.next(), it.next()) {
            if matches!(kind, "playlist" | "album") && valid_id(id) {
                return format!("{kind}/{id}");
            }
            if kind == "user" && valid_user(id) {
                return format!("user/{id}");
            }
        }
        return String::new();
    }
    let no_scheme = l.split_once("://").map_or(l, |(_, r)| r);
    let (host, path) = no_scheme.split_once('/').unwrap_or((no_scheme, ""));
    if !host.eq_ignore_ascii_case("open.spotify.com") && !host.eq_ignore_ascii_case("play.spotify.com") {
        return String::new();
    }
    let path = path.split(['?', '#']).next().unwrap_or("");
    let segs: Vec<&str> = path.split('/').filter(|s| !s.is_empty() && *s != "embed" && !s.starts_with("intl-")).collect();
    match segs.as_slice() {
        [kind, id, ..] if matches!(*kind, "playlist" | "album") && valid_id(id) => format!("{kind}/{id}"),
        ["user", id, ..] if valid_user(id) => format!("user/{id}"),
        _ => String::new(),
    }
}

fn valid_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 40 && id.chars().all(|c| c.is_ascii_alphanumeric())
}

/// A profile's id: generated ("31yqv5wu2csj7usgqtmopfohad5a") or, on older
/// accounts, the name chosen at sign-up ("joao.silva_92").
fn valid_user(id: &str) -> bool {
    !id.is_empty() && id.len() <= 64 && id.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'))
}

/// One page of a profile's public playlists (Web API "users/<id>/playlists",
/// read with the embed page's anonymous session) ->
/// {"owner","playlists":[{"url","label","image","tracks"}],"next"}.
/// `owner` is the profile's name as its playlists credit it; `next` the
/// address of the following page, empty on the last.
pub fn spotify_user_playlists(json_text: &str, user: &str) -> String {
    let v = json::parse(json_text);
    let items = v.as_ref().and_then(|v| v.get("items")).map_or(&[][..], Value::items);
    let mut owner = String::new();
    let mut j = Json::object();
    j.key("playlists").begin_array();
    for p in items {
        let id = p.get("id").map_or("", Value::str);
        let name = p.get("name").map_or("", Value::str).trim();
        if !valid_id(id) || name.is_empty() {
            continue;
        }
        let by = p.get("owner");
        if owner.is_empty() && by.and_then(|o| o.get("id")).map_or("", Value::str) == user {
            owner = by.and_then(|o| o.get("display_name")).map_or("", Value::str).trim().to_string();
        }
        j.begin_object();
        j.key("url").string(&format!("https://open.spotify.com/playlist/{id}"));
        j.key("label").string(name);
        j.key("image").string(&p.get("images").map_or(String::new(), best_image));
        j.key("tracks").int(p.get("tracks").and_then(|t| t.get("total")).map_or(-1.0, Value::num) as i64);
        j.end_object();
    }
    j.end_array();
    j.key("owner").string(&owner);
    let next = v.as_ref().and_then(|v| v.get("next")).map_or("", Value::str);
    // Only the API's own pages are followed.
    j.key("next").string(if next.starts_with("https://api.spotify.com/") { next } else { "" });
    j.finish()
}

/// The name a chord site gives a song: Spotify's title without what it adds
/// for the release ("Come Together - Remastered 2009", "Song (feat. X)",
/// "Song [From \"Film\"]", "Song - Ao Vivo").
pub fn clean_title(title: &str) -> String {
    let mut t = title.trim().to_string();
    // Bracketed notes: "(feat. …)", "(with …)", "[From …]", "(Remastered)", "(Live)"…
    loop {
        let Some(open) = t.rfind(['(', '[']) else { break };
        let close = if t[open..].starts_with('(') { ')' } else { ']' };
        let inner_end = t[open..].find(close).map(|i| open + i);
        let inner = t[open + 1..inner_end.unwrap_or(t.len())].to_lowercase();
        let noise = ["feat", "ft.", "with ", "com ", "from ", "remaster", "live", "ao vivo", "en vivo", "version", "versão", "edit", "mix", "mono", "stereo", "acoustic", "acústic", "deluxe", "bonus", "demo", "explicit", "radio", "single"];
        if open == 0 || !noise.iter().any(|n| inner.contains(n)) {
            break;
        }
        let end = inner_end.map_or(t.len(), |e| e + 1);
        t = format!("{}{}", &t[..open], &t[end..]).trim().to_string();
    }
    // " - Remastered 2009", " - Live at …", " - Ao Vivo".
    if let Some(i) = t.rfind(" - ") {
        let tail = t[i + 3..].to_lowercase();
        let noise = ["remaster", "live", "ao vivo", "en vivo", "version", "versão", "edit", "mix", "mono", "stereo", "acoustic", "acústic", "demo", "single", "bonus", "from ", "feat", "with "];
        if i > 0 && noise.iter().any(|n| tail.contains(n)) {
            t.truncate(i);
        }
    }
    t.trim().to_string()
}

/// The Next.js data of an embed page.
fn next_data(html: &str) -> Option<Value> {
    let marker = "id=\"__NEXT_DATA__\"";
    let at = html.find(marker)?;
    let start = at + html[at..].find('>')? + 1;
    let end = start + html[start..].find("</script>")?;
    json::parse(&html[start..end])
}

/// The anonymous access token the embed page carries.
fn next_token(html: &str) -> String {
    next_data(html)
        .and_then(|d| {
            let mut v = &d;
            for k in ["props", "pageProps", "state", "settings", "session", "accessToken"] {
                v = v.get(k)?;
            }
            Some(v.str().to_string())
        })
        .unwrap_or_default()
}

/// One track's metadata (spclient "metadata/4/track") -> {"title","artist","raw"};
/// empty strings when it is not one.
pub fn spotify_track(json_text: &str) -> String {
    let v = json::parse(json_text);
    let raw = v.as_ref().and_then(|v| v.get("name")).map_or("", Value::str).trim().to_string();
    let artist = v
        .as_ref()
        .and_then(|v| v.get("artist"))
        .and_then(|a| a.items().first())
        .and_then(|a| a.get("name"))
        .map_or("", Value::str)
        .trim()
        .to_string();
    let mut j = Json::object();
    j.key("title").string(&clean_title(&raw));
    j.key("artist").string(&artist);
    j.key("raw").string(&raw);
    j.finish()
}

/// A Spotify id (base 62) as the 32-hex-digit "gid" the metadata service takes.
pub fn spotify_gid(id: &str) -> String {
    const ALPH: &str = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    let mut n: u128 = 0;
    for c in id.chars() {
        let Some(d) = ALPH.find(c) else { return String::new() };
        n = n.wrapping_mul(62).wrapping_add(d as u128);
    }
    format!("{n:032x}")
}

/// The largest picture in a list of {url, width|maxWidth}.
fn best_image(list: &Value) -> String {
    list.items()
        .iter()
        .filter(|s| !s.get("url").map_or("", Value::str).is_empty())
        .max_by_key(|s| {
            let w = s.get("width").or_else(|| s.get("maxWidth")).map_or(0.0, Value::num);
            w as i64
        })
        .and_then(|s| s.get("url"))
        .map_or(String::new(), |u| u.str().to_string())
}

/// An embed page -> {"kind","title","owner","image","token","tracks":[{"uri","title","artist","raw"}]}.
/// `owner` is who made the playlist (the artist, for an album).
/// `token` is the page's anonymous session, which reads the whole list (the
/// page itself shows up to 100 tracks).
/// `title` is the cleaned name to look up; `artist` the first artist credited.
/// "{}"-like (empty tracks) when the page carries no list.
pub fn spotify_embed(html: &str) -> String {
    let entity = next_data(html).and_then(|d| {
        let mut v = &d;
        for k in ["props", "pageProps", "state", "data", "entity"] {
            v = v.get(k)?;
        }
        Some(v.clone())
    });
    let mut j = Json::object();
    let Some(e) = entity else {
        j.key("kind").string("");
        j.key("title").string("");
        j.key("owner").string("");
        j.key("image").string("");
        j.key("token").string("");
        j.key("tracks").begin_array().end_array();
        return j.finish();
    };
    let kind = e.get("type").map_or("", Value::str);
    let title = e.get("name").or_else(|| e.get("title")).map_or("", Value::str);
    let mut image = e.get("coverArt").and_then(|c| c.get("sources")).map_or(String::new(), best_image);
    if image.is_empty() {
        image = e.get("visualIdentity").and_then(|v| v.get("image")).map_or(String::new(), best_image);
    }
    j.key("kind").string(kind);
    j.key("title").string(title.trim());
    j.key("owner").string(e.get("subtitle").map_or("", Value::str).replace('\u{a0}', " ").trim());
    let token = next_token(html);
    j.key("image").string(&image);
    j.key("token").string(&token);
    j.key("tracks").begin_array();
    for t in e.get("trackList").map_or(&[][..], Value::items) {
        // Podcasts and other entries are left out.
        let et = t.get("entityType").map_or("track", Value::str);
        if et != "track" {
            continue;
        }
        let raw = t.get("title").map_or("", Value::str).trim();
        // "KAROL G,\u{a0}Judeline": artists are separated by a comma and a no-break space.
        let artists = t.get("subtitle").map_or("", Value::str).replace('\u{a0}', " ");
        let artist = artists.split(", ").next().unwrap_or("").trim();
        if raw.is_empty() {
            continue;
        }
        j.begin_object();
        j.key("uri").string(t.get("uri").map_or("", Value::str));
        j.key("title").string(&clean_title(raw));
        j.key("artist").string(artist);
        j.key("raw").string(raw);
        j.end_object();
    }
    j.end_array();
    j.finish()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn targets() {
        assert_eq!(spotify_target("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc"), "playlist/37i9dQZF1DXcBWIGoYBM5M");
        assert_eq!(spotify_target("https://open.spotify.com/intl-pt/album/0ETFjACtuP2ADo6LFhL6HN"), "album/0ETFjACtuP2ADo6LFhL6HN");
        assert_eq!(spotify_target("open.spotify.com/embed/playlist/abc123"), "playlist/abc123");
        assert_eq!(spotify_target("spotify:playlist:abc123"), "playlist/abc123");
        assert_eq!(spotify_target("https://open.spotify.com/track/abc123"), "");
        assert_eq!(spotify_target("https://www.cifraclub.com.br/musico/1/repertorio/2/"), "");
        assert_eq!(spotify_target("https://evil.com/open.spotify.com/playlist/abc"), "");
        assert_eq!(
            spotify_target("https://open.spotify.com/user/31yqv5wu2csj7usgqtmopfohad5a?si=heJugbniQnaRxjAdFJgO_A&utm_source=copy-link&sci=spotify%3Acard-config%3A2NEuF9KjaEsFzl3jvwyuIm"),
            "user/31yqv5wu2csj7usgqtmopfohad5a"
        );
        assert_eq!(spotify_target("https://open.spotify.com/intl-pt/user/joao.silva_92/"), "user/joao.silva_92");
        assert_eq!(spotify_target("spotify:user:abc123"), "user/abc123");
        assert_eq!(spotify_target("https://open.spotify.com/user/a%2Fb"), "");
    }

    #[test]
    fn titles() {
        assert_eq!(clean_title("Come Together - Remastered 2009"), "Come Together");
        assert_eq!(clean_title("expectations (feat. Chappell Roan)"), "expectations");
        assert_eq!(clean_title("Go Easy (from GTAVI: The Album)"), "Go Easy");
        assert_eq!(clean_title("Flower In A Hurricane (feat. A, B) [From GTAVI: Original Score]"), "Flower In A Hurricane");
        assert_eq!(clean_title("Hotel California - Live On MTV, 1994"), "Hotel California");
        assert_eq!(clean_title("Tempo Perdido - Ao Vivo"), "Tempo Perdido");
        // Part of the name stays.
        assert_eq!(clean_title("So Easy (To Fall In Love)"), "So Easy (To Fall In Love)");
        assert_eq!(clean_title("Jamaican (Bam Bam)"), "Jamaican (Bam Bam)");
        assert_eq!(clean_title("Stateside + Zara Larsson"), "Stateside + Zara Larsson");
        assert_eq!(clean_title("(I Can't Get No) Satisfaction"), "(I Can't Get No) Satisfaction");
    }

    #[test]
    fn reads_embed() {
        let html = r#"<html><body><ol><li>x</li></ol><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"type":"playlist","name":"Rock é","subtitle":"Fulano","coverArt":{"sources":[{"height":null,"width":null,"url":"https://i.scdn.co/image/abc"}]},"trackList":[
{"uri":"spotify:track:1","title":"Come Together - Remastered 2009","subtitle":"The Beatles","entityType":"track"},
{"uri":"spotify:track:2","title":"BbY WOW","subtitle":"KAROL G, Judeline","entityType":"track"},
{"uri":"spotify:episode:3","title":"Ep","subtitle":"Pod","entityType":"episode"}]}}}}}}</script></body></html>"#;
        let j = spotify_embed(html);
        assert!(j.contains(r#""kind":"playlist""#), "{j}");
        assert!(j.contains(r#""title":"Rock é","owner":"Fulano""#), "{j}");
        assert!(j.contains(r#""image":"https://i.scdn.co/image/abc""#), "{j}");
        assert!(j.contains(r#"{"uri":"spotify:track:1","title":"Come Together","artist":"The Beatles","raw":"Come Together - Remastered 2009"}"#), "{j}");
        assert!(j.contains(r#"{"uri":"spotify:track:2","title":"BbY WOW","artist":"KAROL G","raw":"BbY WOW"}"#), "{j}");
        assert!(!j.contains("Pod"), "{j}");
    }

    #[test]
    fn track_metadata_and_gid() {
        let j = spotify_track(r#"{"gid":"5ff4","name":"Cooler Than Me - Single Mix","artist":[{"gid":"1","name":"Mike Posner"},{"name":"X"}]}"#);
        assert_eq!(j, r#"{"title":"Cooler Than Me","artist":"Mike Posner","raw":"Cooler Than Me - Single Mix"}"#);
        assert_eq!(spotify_gid("2V4bv1fNWfTcyRJKmej6Sj"), "5ff4e37e80cb41f4b2298ec4622d23c7");
        assert_eq!(spotify_gid("bad!"), "");
    }

    #[test]
    fn user_playlists() {
        let j = spotify_user_playlists(
            r#"{"items":[{"id":"75KvRvm4bNIeeWXMywzJKy","name":"soundtrack","images":[{"height":null,"url":"https://i/a","width":null}],"owner":{"display_name":"Fulano","id":"u1"},"tracks":{"total":12}},
            {"id":"bad id","name":"x"},null,
            {"id":"abc","name":" Rock ","images":[],"owner":{"display_name":"Outro","id":"u2"}}],
            "next":"https://api.spotify.com/v1/users/u1/playlists?offset=50&limit=50"}"#,
            "u1",
        );
        assert_eq!(
            j,
            r#"{"playlists":[{"url":"https://open.spotify.com/playlist/75KvRvm4bNIeeWXMywzJKy","label":"soundtrack","image":"https://i/a","tracks":12},{"url":"https://open.spotify.com/playlist/abc","label":"Rock","image":"","tracks":-1}],"owner":"Fulano","next":"https://api.spotify.com/v1/users/u1/playlists?offset=50&limit=50"}"#
        );
        assert!(spotify_user_playlists(r#"{"items":[],"next":"https://evil.com/x"}"#, "u").ends_with(r#""next":""}"#));
        assert!(spotify_user_playlists("not json", "u").contains(r#""playlists":[]"#));
    }

    #[test]
    fn album_cover_from_visual_identity() {
        let html = r#"<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"type":"album","name":"Abbey Road","visualIdentity":{"image":[{"url":"https://a/64","maxWidth":64},{"url":"https://a/640","maxWidth":640}]},"trackList":[]}}}}}}</script>"#;
        let j = spotify_embed(html);
        assert!(j.contains(r#""image":"https://a/640""#), "{j}");
        assert!(spotify_embed("<html></html>").contains(r#""tracks":[]"#));
    }
}
