# Pestana

[Português (Brasil)](../README.md) | **English**

<p>
  <a href="https://github.com/batatinhafcbatatinha-pixel/pestana/actions/workflows/build.yml"><img src="https://github.com/batatinhafcbatatinha-pixel/pestana/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <a href="https://github.com/batatinhafcbatatinha-pixel/pestana/actions/workflows/codeql.yml"><img src="https://github.com/batatinhafcbatatinha-pixel/pestana/actions/workflows/codeql.yml/badge.svg" alt="CodeQL"></a>
  <a href="https://scorecard.dev/viewer/?uri=github.com/batatinhafcbatatinha-pixel/pestana"><img src="https://api.scorecard.dev/projects/github.com/batatinhafcbatatinha-pixel/pestana/badge" alt="OpenSSF Scorecard"></a>
  <a href="../SECURITY.md#conferir-um-download"><img src="https://img.shields.io/badge/build_provenance-attested-2ea44f?logo=github" alt="Build provenance attested"></a>
  <a href="../LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT license"></a>
</p>

Chord sheets, tuner and metronome in a lightweight native app with no account, for **Android, Mac and iPhone/iPad**.

<p align="center">
  <img src="screenshots/leitor.png" width="200" alt="Chord sheet reader">
  <img src="screenshots/sepia-tablatura.png" width="200" alt="Sepia theme with highlighted tablature">
  <img src="screenshots/baixo.png" width="200" alt="Bass diagrams">
</p>
<p align="center">
  <img src="screenshots/afinador.png" width="200" alt="Tuner">
  <img src="screenshots/metronomo.png" width="200" alt="Metronome">
  <img src="screenshots/ajustes.png" width="200" alt="Settings">
</p>

## Download

Each version in [Releases](https://github.com/batatinhafcbatatinha-pixel/pestana/releases) ships all platforms together:

- **Android:** `pestana-<version>-android.apk`.
- **Mac:** `pestana-<version>-mac.dmg`, universal (Apple silicon and Intel). The app is not notarized by Apple, so the first time you need to right-click › **Open**.
- **iPhone/iPad:** `pestana-<version>-iphone.ipa`. Install it with [SideStore](https://sidestore.io) or [AltStore](https://altstore.io), which sign the app with your Apple ID. With a free Apple ID the signature lasts 7 days, and SideStore renews it automatically.

The Mac and iPhone apps are built automatically by CI, but **have not been tested on a device yet**.

Every release file has a signed provenance attestation. To verify: `gh attestation verify <file> -R batatinhafcbatatinha-pixel/pestana`. [SECURITY.md](../SECURITY.md) explains this in detail.

- **Fast and small:** Android uses Kotlin + Jetpack Compose, and Mac and iPhone use SwiftUI. All three share the same Rust core, through JNI and a C ABI. The APK is about 2.4 MB.
- **Three sources:** Cifra Club, Ultimate Guitar and, on Android, Songsterr. Search merges the sites into a single list (songs, artists and albums), and a picker inside the sheet switches site; the choice applies to the next sheets. Songsterr joins the search when it is the chosen site.
- **Instruments:** guitar, bass, ukulele and cavaquinho, chosen in Settings or inside the chord sheet (only the ones the song has are shown). Diagrams change to the instrument, the bass version of the sheet opens first and the tuner switches along with it. There is also a **left-handed** mode.
- **8 languages:** Portuguese, English, Spanish, French, German, Italian, Dutch and Polish. The app starts in the device's language.
- **Everything local:** favorites (songs, artists and albums), playlists, history and per-song settings live in a SQLite database on the device. There is no account and no server. Settings can back everything up to a file and restore it (the same file works on Android, iPhone and Mac).
- **Playlists with covers:** one imported from Spotify keeps its cover; for the others you can pick a photo, and without one the cover is a mosaic of the artists.
- **Pin and reorder:** favorite playlists and songs can be pinned to the top and put in any order you like.
- **Offline:** every sheet you open is saved. You can download a whole playlist at once to use without internet.
- **Sort and filter:** playlists, favorites and albums can be sorted (last played, release date, A-Z, artist, album) and filtered by solo, riff, capo and tuning.
- **Updates:** the app tells you when a new release is out. On Android it downloads the APK, checks its SHA-256 and opens the installer; on Mac and iPhone it opens the release page.
- **Artist page:** the 15 most played songs and the full discography. Search shows up to 10 artists, and those with no photo on Cifra Club get the one from Letras.

## Supported sites

| Site | Chord sheets | Playlists | Profile (pick several playlists) |
|---|---|---|---|
| **Cifra Club** | ✓ search and link | ✓ public playlist | ✓ `cifraclub.com.br/@…` |
| **Ultimate Guitar** | ✓ search and link | ✓ playlist shared by link | — (the site no longer has public profiles) |
| **Spotify** | — (no chord sheets) | ✓ playlist and album | ✓ `open.spotify.com/user/…` |
| **Songsterr** (Android) | ✓ search and link: chords, tab, lead sheet, solos and bass | — | — |

None of this needs a login. On Android, if a site asks you to confirm you are a person (a captcha), the check opens inside the app and is remembered for next time.

## Reading chord sheets

- Chords always sit **over the right syllable**. On a narrow screen, the chord line and the lyrics wrap together, in the same column, and never in the middle of a chord. Tablatures wrap as a block, with the 6 strings aligned.
- **Sections:** Main, Simplified, Solos, Riffs and the other published versions (Acoustic, Version 2, 3...). Pasting a version's link in Import adds it as a button on the main song, saved offline and listed in My sheets. The Simplified tab only appears when the song has that version; for the others, "Simplify chords" reduces chords to triads.
- **Reading settings:** transposition with correct spelling (♯/♭ depending on the key), capo with equivalent shapes, simplify chords, show or hide tablatures and diagrams.
- **Tuning:** for a song in another tuning (e.g. half step down), a picker shows its tuning and lets you choose another; the chords are transposed to sound the same.
- **Chord diagrams for any chord:** the table covers the classic open shapes, and the rest come from a search that scores playability (position, barre, muted strings, correct bass note). Tapping a chord shows up to 8 shapes of it; the chosen one is saved for that song only. Left-handed mode available.
- **Auto-scroll:** adjustable speed, remembered per song.
- **Bluetooth pedal:** Page Up/Down, arrows and space turn the page. The volume keys can also scroll (optional).
- **Colors:** chords have their own color, and you can choose the color of the chords and of the lyrics. In tablatures, the numbers and techniques (h, p, b, /, ~) stand out from the lines.
- **Themes made for reading:** Dark, Light, Sepia (Kindle), Paper (E-ink), Night (warm light), Black (AMOLED) and High contrast.
- The screen stays on while a sheet is open. Playlists play in sequence, with next and previous buttons.

## Tuner

- Uses the **McLeod Pitch Method** (NSDF with parabolic interpolation) in Rust, on the *UNPROCESSED* audio input when the device supports it (no noise reduction or automatic gain), and a median filter that discards octave jumps. In tests with a synthetic signal, the error stays below 0.5 cent from 31 Hz to 988 Hz.
- **Modes:** automatic (chromatic), which shows the note you play, or per string (you pick the string or let the app detect it).
- **23 tunings:** bass/guitar (standard, half step and whole step down, Drop D/C#/C/B, DADGAD, Open G/D/E/A/C, 7 strings), 4- and 5-string bass, ukulele, cavaquinho and viola caipira.
- A4 reference adjustable between 415 and 466 Hz.

## Metronome

It is sample-accurate: the clicks are mixed into the audio stream itself, so the tempo does not drift. It includes tap tempo, time signatures from 2/4 to 12/8, subdivisions (eighth, triplet and sixteenth) and an accent on the first beat. You can also start the metronome from inside a chord sheet.

## Where the chord sheets come from

Search uses Cifra Club's public search endpoint, Ultimate Guitar's search page and Songsterr's public API. The phone itself opens the song page the way a browser would: it first tries plain HTTP and, if that fails, uses the system WebView, blocking ads. The Rust core extracts the `<pre>` block, the key, the capo, the tuning and the links to other versions.

The parser does not depend on the CSS classes of a specific site, so it works with other chord sites (**Import › link** option). On **Ultimate Guitar**, the sheet comes in a JSON embedded in the page, and the song's other versions (chords, tab, bass) come from the site's search. On **Songsterr** (Android), the data comes from the site's API, and the Rust core turns it into text chords, tablature and lead sheets. You can also **paste the text** of any chord sheet, or **share** a link or text from another app to Pestana.

## Importing playlists

In **Import › link**, paste one of these links, without logging in:

- a **public Cifra Club playlist**;
- a **playlist shared on Ultimate Guitar** (the link shown after turning on "Sharing Link" for the playlist);
- a **Spotify playlist or album**;
- a **Cifra Club or Spotify profile**: all of that person's public playlists show up, with cover and name, to tick one by one or with **Select all** / **Select none**.

The app creates local playlists with the songs and, if you want, downloads their **chord sheets** for offline use. Each imported playlist quietly keeps where it came from (for example "Spotify · Someone").

> **Pestana does not download music from Spotify.** No audio is downloaded, played or recorded. From Spotify the app only reads each track's **name and artist** (the same information as the playlist's public page) and uses it to look for the song's **chord sheet** on Cifra Club and, if it is not there, on Ultimate Guitar. Tracks neither site has are listed. What stays on the device is the text of the chord sheets.

All of a Spotify playlist's tracks are read, with no 100-track limit.

The chord sheets belong to the authors and the source sites. The app only displays them for personal use.

## Structure

```
core/      Rust: chord.rs (chords, transposition), sheet.rs (parser and layout),
           shapes.rs (instrument diagrams), pitch.rs (tuner), html.rs (extraction),
           songsterr.rs and spotify.rs (reading those sites),
           jni_api.rs (Android) and ffi.rs (C ABI for Swift)
android/   Kotlin + Compose app
apple/     SwiftUI app for Mac and iPhone/iPad (project generated with xcodegen on CI)
```

## Build

Requirements: JDK 17+, Android SDK and NDK, Rust with `cargo-ndk`.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk
cd core && cargo test --release     # core tests
cd ../android && ./gradlew assembleRelease
```

The Apple app is generated on macOS with `sh apple/build-core.sh && cd apple && xcodegen generate`, and then you just open `Pestana.xcodeproj`.

GitHub Actions builds everything on every push, and a `v*` tag publishes **a single release** with Android, Mac and iPhone.

## License

MIT
