# 🎧 Music Player

A simple, single-file web music player. Everything runs in the browser — songs are never uploaded anywhere.

## Features
- Add songs with the **+ Gaan add** button or drag & drop (MP3, M4A, WAV, OGG, FLAC…)
- Playlist with search and remove
- Play / pause, previous / next, seek, volume
- Shuffle and repeat (off / all / one)
- Live circular audio visualizer with spinning disc
- Keyboard shortcuts: `Space` play/pause, `←` `→` prev/next, `↑` `↓` volume, `S` shuffle, `R` repeat
- Lock-screen / headphone controls via Media Session API
- Works on mobile and desktop

## Run
Open `index.html` in any browser, or enable **GitHub Pages** (Settings → Pages → Deploy from branch → `main` / root).

File names like `Artist - Title.mp3` are shown as artist and title automatically.

## Android APK
Every push to `main` builds an APK with GitHub Actions. Download it from **Releases → latest → MusicPlayer.apk**.
