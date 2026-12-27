<p align="center"><img src="docs/logo.png" alt="Matazonic" width="420"></p>

# Matazonic Mobile

[![Build and test](https://github.com/RossAMataz/matazonic-mobile/actions/workflows/ci.yml/badge.svg)](https://github.com/RossAMataz/matazonic-mobile/actions/workflows/ci.yml) [![Licence: GPL-3.0](https://img.shields.io/badge/licence-GPL--3.0-blue)](LICENSE)

**[Download the latest release](https://github.com/RossAMataz/matazonic-mobile/releases/latest)**

A music and audiobook player for Android phones, for your own [Navidrome](https://www.navidrome.org/) and [Audiobookshelf](https://www.audiobookshelf.org/) servers. Free and open source (GPL-3.0). No ads, no accounts, no tracking.

It's the phone sibling of [Matazonic for Android TV](https://github.com/RossAMataz/matazonic) and shares its themes.

## Screenshots

These use made-up albums and accounts.

| Home | Player | Album |
|---|---|---|
| ![Home](docs/screenshots/home.png) | ![Player](docs/screenshots/player.png) | ![Album](docs/screenshots/album.png) |
| **Audiobooks** | **Listening stats** | **Equaliser** |
| ![Audiobooks](docs/screenshots/books.png) | ![Stats](docs/screenshots/stats.png) | ![Equaliser](docs/screenshots/equaliser.png) |

## Features

- **Two home screens**: switch between Music and Audiobooks with one tap
- **Your top 5**: your most played songs and albums, at the bottom of the music home screen
- **Music**: library picker, genre mixes, recently added and played, playlists, favourites, search, artist and song mixes, queue, synced lyrics
- **Import playlists**: paste or share a public playlist link from Spotify, YouTube Music, Deezer, Apple Music or TIDAL, or choose a CSV, TSV, M3U, XSPF or text file, and make the same playlist from your own songs, with its picture (Navidrome 0.61 or newer)
- **Quality badges**: a gold sunset on 24-bit albums at 96 kHz and up, silver on other 24-bit ones, and a neon one in the player for 16-bit lossless
- **Downloads**: keep songs, albums and playlists on the phone, sorted by album, in original quality or smaller, with an offline mode
- **Audiobooks and podcasts**: downloads for offline listening, chapters, speed, 30-second skips, bookmarks, series, listening stats, a yearly review to share, and your place kept on the phone and in sync with the server
- **Your audiobook library your way**: order by title, author, date added, release or length, with 2 to 5 covers across, and each series behind one cover if you like
- **A to Z down the side** of All books, Series and Authors, to get to a name quickly
- **Your own layout**: reorder, hide and rename home rows, show what you played last or choose your own shortcuts, and add rows for an artist, genre, decade, library, playlist, author or series
- **Sound**: 10-band equaliser with presets, AutoEQ headphone correction, bass and treble, crossfeed, stereo width, balance, mono, limiter, night mode, ReplayGain, fades, skip silence, speed and pitch, hi-res output, and Android 14 bit-perfect USB (experimental)
- **Streaming**: original quality or converted, set separately for Wi-Fi and mobile data; cached so repeats use no data; sleep timer
- **Play elsewhere**: send music and audiobooks to a TV running Matazonic, or to a DLNA Wi-Fi speaker, and control them from the phone, its lock screen and its volume keys
- **Themes**: Retro, Dark, Light, Cool, Warm, Glass, Suzi Mode, Spoti, Applify, Bhoys, Xmas, Loot Run, Red Dawn and Thorns & Stars, or your own picture, with your own main colour
- **Updates itself** from this page, if you let it

Not there yet: Chromecast and Android Auto.

## Install

Download `Matazonic-Mobile.apk` from the [latest release](https://github.com/RossAMataz/matazonic-mobile/releases/latest), open it, and allow the install when Android asks. Needs Android 8.0 or newer.

### Check the download

Each release lists the APK's SHA-256 checksum. It's signed with the same key as the TV app; the certificate fingerprint is:

```
SHA-256: 3B:E8:96:89:38:3D:E6:65:70:E8:77:4C:06:87:B1:45:73:0B:54:28:F4:C2:38:F4:A8:6E:7E:C0:86:DB:E8:2A
```

Check it yourself with `apksigner verify --print-certs Matazonic-Mobile.apk`.

## Privacy

For star ratings, your audiobook server looks books up on Audible; you can switch that off in Settings > Playback. The app itself talks only to the servers you enter, and to `api.github.com` and GitHub's downloads for updates. The popular books on the audiobook home screen come from Apple's public chart (`rss.marketingtools.apple.com`), with covers from Apple too; nothing about you or your library is sent, and you can remove that row in Settings. If you import a playlist from a link, the app opens that playlist's public page on the service it came from, without signing in; matching happens between your phone and your own server. When you open the cast menu it also looks for TVs and speakers on your own Wi-Fi. Your Navidrome login is stored in the app's private storage and is not backed up. For Audiobookshelf only sign-in tokens are kept, never the password.

Plain `http` addresses are allowed for servers on your own network. Use `https` for anything reached over the internet.

See [SECURITY.md](SECURITY.md) for more on how your logins and home network are handled.

## Build it yourself

You need JDK 17+ and the Android SDK (platform 35, build-tools 35.0.0).

```bash
./gradlew assembleGithubDebug
./gradlew testGithubDebugUnitTest   # also saves pictures of the screens in app/build/screens
```

A release build needs your own key in `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

To make a private build with your server addresses built in, create `private.properties` (git ignores it) and run `./gradlew assembleFriendsRelease`:

```properties
musicUrl=https://music.example.com
booksUrl=https://books.example.com
welcome=Sign in with the login I gave you
```

Anyone with that APK can find the addresses inside it.

## Feedback

Found a bug or have an idea? [Open an issue](https://github.com/RossAMataz/matazonic-mobile/issues).

## Licences

Matazonic is GPL-3.0. The Inter and Audiowide fonts are under the SIL Open Font License (see `licenses/`).
