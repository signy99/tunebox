<p align="center"><img src="docs/banner.svg" alt="Tunebox — Android Music Player" width="100%"></p>

<h1 align="center">🎧 Tunebox — Android Music Player</h1>

<p align="center">
  <b>Tunebox is an Android music player</b> that is honest about audio quality:<br>
  the best Opus stream available, a real bitrate badge,<br>
  no ads, no account, no paywall on the basics.
</p>

<p align="center">
  <img alt="Version" src="https://img.shields.io/badge/version-1.4.0-f6c453">
  <img alt="Platform" src="https://img.shields.io/badge/Android-8.0%2B-2dd4bf">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Compose-7f52ff">
  <img alt="License" src="https://img.shields.io/badge/license-MIT-blue">
</p>

## Screenshots

<p align="center">
  <img src="docs/screenshots/home.svg" alt="Tunebox home screen" width="170">
  <img src="docs/screenshots/player.svg" alt="Tunebox now playing screen" width="170">
  <img src="docs/screenshots/artist.svg" alt="Tunebox artist page" width="170">
  <img src="docs/screenshots/queue.svg" alt="Tunebox queue with autoplay radio" width="170">
  <img src="docs/screenshots/settings.svg" alt="Tunebox settings: audio quality, blur theme, crossfade" width="170">
</p>

<p align="center">
  <i>Home · Now playing · Artist page · Queue with autoplay radio ·
  Settings</i>
</p>

<p align="center">
  <img src="docs/screenshots/widget.svg" alt="Tunebox home-screen widget with live lyrics" width="520">
</p>

<p align="center">
  <i>Home-screen widget with the live lyric line, progress, and controls</i>
</p>

## Why Tunebox?

Too many music players lock the most basic things behind a paywall:
background playback, lyrics, proper shuffle, a queue that survives.
Tunebox flips that logic — all of it is free, and audio quality is shown
transparently (the real format and bitrate, not a marketing label).

> Tunebox is **not** a Premium bypass. Quality ceilings are still set by
> the server and your account; Tunebox simply picks the best format that
> is actually available (targeting ~160 kbps Opus) and shows it honestly.

## Highlights in v1.4.0

- 🎧 **Opus-first** — the format picker automatically hunts for the highest
  Opus stream, and the `OPUS 145 KBPS` badge is always visible.
- 🎤 **Widget with live lyrics** — the active lyric line shows on your
  home-screen widget, in sync with the song, plus progress, favorite,
  shuffle, and repeat.
- 🔁 **Autoplay radio** — tap one song or an artist's top 5 and the music
  keeps going with relevant tracks instead of stopping cold. Can be turned off.
- 🔀 **Anti-repeat shuffle** — true shuffle; no song repeats until the
  whole cycle has played.
- 📋 **A queue that survives** — saved after the app closes, reorderable,
  with "play next" and save-queue-as-playlist.
- 🌫️ **Blur theme** — the album cover melts into a blurred background with
  frosted-glass cards and an accent color that follows the artwork.
- ✨ **Daily Mix & Play Yesterday Again** — a personal home screen built
  from your listening history, refreshed every day.
- 🛏️ **Sleep timer** with gentle volume fade, **data saver mode**,
  **block song/artist**, and **backup export/import** for favorites and playlists.
- 🖼️ **Shareable song cards in 5 styles** — full-cover with golden lyrics,
  vinyl, retro cassette, gig ticket, and magazine editorial. Rendered at
  9:16 from the song you are playing (real cover, Opus bitrate badge, live
  lyric line) and shared straight to WhatsApp, Instagram Stories, Threads,
  and more.
- 🎬 **Animated loading screen** — the Tunebox app-icon logo splits apart and
  snaps back together while the wordmark moves letter by letter with a light
  sweep, over a background that follows your active theme.
- 🛡️ **PO token via hidden WebView** — when the server flags your network
  as a bot (`LOGIN_REQUIRED` on every client), Tunebox mints a BotGuard
  proof-of-origin token locally, the same approach as other open-source
  players. Free, no paid server, and it falls back gracefully if minting
  fails.
- ⚡ **Leaner stream resolving** — sequential, request-sparing client
  fallback with a stable session and locale, so playback starts faster and
  does not trigger bot gates with request bursts.
- 📱 Two-panel tablet layout, in-app updates, and local crash diagnostics.

## Install & update

The latest release APK (v1.4.0) is available from the official update server:

**https://tunebox-update.pages.dev/tunebox-1.4.0.apk**

Once installed, future updates come from inside the app:
**Settings → Update app**. Android will ask once for permission to install
apps from this source — that is normal for APKs outside the Play Store.

## Build from source

Requires JDK 17 and Android SDK 34.

```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Note: this repo was published via a text snapshot, so binary files
(`gradle-wrapper.jar`, PNG icons) are not included. Regenerate the wrapper
with `gradle wrapper` (Gradle 8.9) before your first build; the adaptive
icon XML is still available in `app/src/main/res`.

Optional configuration:

- `sentry.properties` — copy from `sentry.properties.example` if you want
  opt-in Sentry crash reports. The app runs fine without it.
- `signing/key.properties` — your own release key; never commit it.

## Tech stack

Kotlin · Jetpack Compose · Material 3 · Media3/ExoPlayer · OkHttp ·
kotlinx.serialization · LRCLIB for lyrics.

## License

[MIT](LICENSE) — use it, change it, share it freely.

---

Made with ❤️ in Indonesia. Feedback and bug reports are very welcome
via Issues.
