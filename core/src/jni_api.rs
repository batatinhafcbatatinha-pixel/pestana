//! JNI entry points for `io.github.batatinha.pestana.Native`.

use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jboolean, jfloatArray, jint, jlong, jstring};
use jni::{EnvUnowned, Outcome};

use crate::pitch::Detector;
use crate::sheet::{Options, View};

type JNIEnv<'a> = EnvUnowned<'a>;

/// Runs `f` with the JNI env; an error or a panic gives `fallback` (never unwinds into the JVM).
fn with<'a, T>(env: &mut JNIEnv<'a>, fallback: T, f: impl FnOnce(&mut jni::Env<'a>) -> jni::errors::Result<T>) -> T {
    match env.with_env(f).into_outcome() {
        Outcome::Ok(v) => v,
        _ => fallback,
    }
}

fn get(env: &mut JNIEnv, s: &JString) -> String {
    with(env, String::new(), |e| s.try_to_string(e))
}

fn out(env: &mut JNIEnv, s: &str) -> jstring {
    with(env, std::ptr::null_mut(), |e| Ok(JString::new(e, s)?.into_raw()))
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_extractPage(
    mut env: JNIEnv,
    _: JClass,
    html: JString,
    url: JString,
) -> jstring {
    let h = get(&mut env, &html);
    let u = get(&mut env, &url);
    let r = crate::html::extract(&h, &u);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_playlistLinks(
    mut env: JNIEnv,
    _: JClass,
    html: JString,
    url: JString,
) -> jstring {
    let h = get(&mut env, &html);
    let u = get(&mut env, &url);
    let r = crate::html::playlist_links(&h, &u);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_spotifyTarget(mut env: JNIEnv, _: JClass, link: JString) -> jstring {
    let l = get(&mut env, &link);
    let r = crate::spotify::spotify_target(&l);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_spotifyEmbed(mut env: JNIEnv, _: JClass, html: JString) -> jstring {
    let h = get(&mut env, &html);
    let r = crate::spotify::spotify_embed(&h);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_spotifyTrack(mut env: JNIEnv, _: JClass, json: JString) -> jstring {
    let j = get(&mut env, &json);
    let r = crate::spotify::spotify_track(&j);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_spotifyUserPlaylists(
    mut env: JNIEnv,
    _: JClass,
    json: JString,
    user: JString,
) -> jstring {
    let j = get(&mut env, &json);
    let u = get(&mut env, &user);
    let r = crate::spotify::spotify_user_playlists(&j, &u);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_ugPlaylist(mut env: JNIEnv, _: JClass, html: JString) -> jstring {
    let h = get(&mut env, &html);
    let r = crate::html::ug_playlist(&h);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_spotifyGid(mut env: JNIEnv, _: JClass, id: JString) -> jstring {
    let i = get(&mut env, &id);
    let r = crate::spotify::spotify_gid(&i);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_artistPage(
    mut env: JNIEnv,
    _: JClass,
    html: JString,
    url: JString,
) -> jstring {
    let h = get(&mut env, &html);
    let u = get(&mut env, &url);
    let r = crate::html::artist_page(&h, &u);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_ugSearch(mut env: JNIEnv, _: JClass, html: JString) -> jstring {
    let h = get(&mut env, &html);
    let r = crate::html::ug_search(&h);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_songsterrChords(
    mut env: JNIEnv,
    _: JClass,
    chordpro: JString,
    title: JString,
    artist: JString,
) -> jstring {
    let c = get(&mut env, &chordpro);
    let t = get(&mut env, &title);
    let a = get(&mut env, &artist);
    let r = crate::songsterr::chordpro(&c, &t, &a);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_songsterrTab(
    mut env: JNIEnv,
    _: JClass,
    track: JString,
    vocals: JString,
    title: JString,
    artist: JString,
) -> jstring {
    let tr = get(&mut env, &track);
    let v = get(&mut env, &vocals);
    let t = get(&mut env, &title);
    let a = get(&mut env, &artist);
    let r = crate::songsterr::tab(&tr, &v, &t, &a);
    out(&mut env, &r)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_render(
    mut env: JNIEnv,
    _: JClass,
    text: JString,
    key: JString,
    transpose: jint,
    simplify: jboolean,
    view: jint,
    show_tabs: jboolean,
    accidentals: jint,
    cols: jint,
) -> jstring {
    let t = get(&mut env, &text);
    let k = get(&mut env, &key);
    let opts = Options {
        transpose,
        simplify,
        view: View::from(view),
        show_tabs,
        accidentals,
        cols: cols.max(8) as usize,
    };
    let r = crate::sheet::render(&t, &k, opts);
    out(&mut env, &r.json)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_chordShape(
    mut env: JNIEnv,
    _: JClass,
    name: JString,
) -> jstring {
    let n = get(&mut env, &name);
    let r = crate::shapes::shape_json(&n);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_bassShape(
    mut env: JNIEnv,
    _: JClass,
    name: JString,
) -> jstring {
    let n = get(&mut env, &name);
    let r = crate::shapes::bass_shape_json(&n);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_instrumentShape(
    mut env: JNIEnv,
    _: JClass,
    name: JString,
    instrument: JString,
) -> jstring {
    let n = get(&mut env, &name);
    let i = get(&mut env, &instrument);
    let r = crate::shapes::instrument_shape_json(&n, &i);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_instrumentShapes(
    mut env: JNIEnv,
    _: JClass,
    name: JString,
    instrument: JString,
) -> jstring {
    let n = get(&mut env, &name);
    let i = get(&mut env, &instrument);
    let r = crate::shapes::instrument_shapes_json(&n, &i);
    out(&mut env, &r)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_tuningOffset(mut env: JNIEnv, _: JClass, tuning: JString) -> jint {
    let t = get(&mut env, &tuning);
    crate::chord::tuning_offset(&t)
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_newDetector(_env: JNIEnv, _: JClass) -> jlong {
    Box::into_raw(Box::new(Detector::new())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_freeDetector(_env: JNIEnv, _: JClass, ptr: jlong) {
    if ptr != 0 {
        unsafe { drop(Box::from_raw(ptr as *mut Detector)) };
    }
}

/// Returns [frequency Hz (-1 if none), clarity 0..1, rms].
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_io_github_batatinha_pestana_Native_detect(
    mut env: JNIEnv,
    _: JClass,
    ptr: jlong,
    samples: JFloatArray,
    count: jint,
    sample_rate: jint,
    min_hz: f32,
    max_hz: f32,
) -> jfloatArray {
    with(&mut env, std::ptr::null_mut(), |e| {
        let mut result = [-1.0f32, 0.0, 0.0];
        if ptr != 0 {
            let det = unsafe { &mut *(ptr as *mut Detector) };
            let len = samples.len(e).unwrap_or(0).min(count.max(0) as usize);
            let mut buf = vec![0f32; len];
            if samples.get_region(e, 0, &mut buf).is_ok() {
                let p = det.detect(&buf, sample_rate as f32, min_hz, max_hz);
                result = [p.freq, p.clarity, p.rms];
            }
        }
        let arr = JFloatArray::new(e, 3)?;
        arr.set_region(e, 0, &result)?;
        Ok(arr.into_raw())
    })
}
