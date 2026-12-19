# YourTube

A small YouTube client and media player for weak Android devices, built for a car head unit (Android 10, 32-bit ARM, 4 GB RAM),
and just as usable on phones and tablets (Android 8+), in any orientation and in resizable windows (split screen, freeform, picture-in-picture).
It is a plain-Views app (no Compose, no Leanback), one process; the release APK is about 3 MB.

| | |
|---|---|
| Layout | Like the YouTube app: Home, Subscriptions and You at the bottom, search as a magnifier in the top bar (suggestions and recent searches inline, Back closes it). |
| Home (video) | Continue watching, new from your subscriptions, "because you watched" (related videos); switchable in Settings: Shorts (from your subscriptions' RSS feeds), Music (YouTube Music's Top 100 music videos chart), Podcasts, Live, Gaming. YouTube's general trending and music kiosks are broken/empty in NewPipe. |
| Login | **Google's own sign-in page inside the app** (You > Sign in): email, password, 2-step verification as on any browser; no code to type, no "unverified app" screen. When Google hands over to youtube.com, YourTube keeps the youtube.com session cookies (encrypted with an Android Keystore key, app-private) and wipes the page's own copy; it then talks to YouTube's web API (InnerTube) like youtube.com does: account name, subscriptions, liked videos, Liked music (via YouTube Music), playlists, adding to and creating playlists. The password never reaches YourTube. Sign out asks YouTube to end the session (best effort) and deletes it on the device. |
| Subscriptions | Channel list from the account (once a day), the video feed from the public channel RSS feeds. |
| You | Account, history (with resume positions and a red progress bar; listening history in music mode), downloads; liked videos, liked music, playlists and channels come from your account. Long-press a video (or the player menu) to save it to a playlist or a new private one. |
| Codec | Auto (hardware decoders first), or H.264 / VP9 / AV1. A chosen codec is tried first and falls back down the chain: AV1, then VP9, then H.264; VP9, then H.264. Settings shows per codec whether it is hardware accelerated, software only or unsupported. |
| Frame rate | Switch "60 fps", off by default (30 fps). YouTube offers 720p and up of 60 fps uploads only at 60 fps, so with the switch off those play at 480p. On: 60 fps when decodable; a hardware decoder at 30 fps beats a software one at 60, and trouble on 60 fps first tries 30 fps at the same resolution. |
| Reliability | Fallback ladder: another codec, lower resolution, HLS, combined stream. Expired links are re-extracted. Dropped frames or repeated rebuffering step the resolution down. |
| Buffer | Four presets (Lean, Balanced, Stable, Maximum): minimum/maximum seconds, RAM ceiling and request size. |
| Video / Music | Switch in the top bar. Music mode is audio only, in a background `MediaSessionService` (car media buttons, notification, mini player above the tabs, Now Playing screen with shuffle/repeat). Home: Recently played (Replay mix of your most played songs, playlists, downloads and song radios played before), Recently played songs, Quick picks, downloaded, liked music, top music videos, "more like". A song tapped on Home or in search plays and its radio continues; in a playlist or the downloads the list plays. Tabs: Home, Downloads, You. |
| Lyrics | "Lyrics" in Now Playing replaces the artwork; synced lines highlight and scroll with the song, tapping a line seeks there. Sources in order: YouTube Music's own timed lyrics (Android Music client, Musixmatch/LyricFind, like Morphe), LRCLIB synced lyrics (lrclib.net, matched by title, artist, duration), then plain lyrics from either. Kept on disk; downloads fetch them, so they work offline. |
| Video player | Previous / next buttons (and the steering-wheel keys) walk the list the video was opened from, then related videos; previous restarts the video when more than 5 s in. Seek buttons and double tap jump 5 s, or 15 s in videos of 10 minutes and longer; double tap on the left / right half, every further tap adds a step. A quick swipe down on the video works like Back. The menu at the top right holds Quality, Playback speed (0.25x to 2x), Captions (YouTube's uploaded and auto-generated captions as WebVTT, or the subtitle tracks of a local file; the language is remembered for the next videos), Audio (only when a video has dubbed tracks, or a local file has several) and the Stats overlay; codec, buffer, picture-in-picture and background play are in Settings. No pop-up on start; messages only when the player has to change something (videos YouTube refuses to this app, e.g. many made for kids, say so). |
| Picture-in-picture | Back, Home or another app while a video plays: it shrinks to a floating window with Sound only, play/pause and next, and the rest of YourTube stays usable behind it (Android 12+ enters it by itself). Sound only closes the window and continues the video's sound in the music service from the same second, like background play (not for live streams and local files). Android allows three buttons in the window, so previous is not there. Closing the window stops the video. Switch in Settings. |
| One player | Only one video plays at a time: opening another video replaces the player (also one in a picture-in-picture window), and a video and the music pause each other through Android's audio focus. |
| Background play | Screen off or Home without picture-in-picture: the sound of the video goes on in the music service (lock screen and car media controls) from the same second; back in the player the video continues where the sound is. Not for live streams and local files. Switch in Settings. |
| Local Media | Third switch next to Video and Music. Add folders with Android's folder picker (internal storage, SD card, USB stick; no storage permission, access survives reboots); tabs Folders, Recent, You. Folders show subfolders, videos (thumbnail from the file, duration, size) and songs (title/artist tags, cover art), sorted naturally (Episode 2 before Episode 10). Videos play in the normal player (resume, next/previous through the folder, embedded subtitle tracks); songs play in the music service with lyrics from LRCLIB. Search finds file names in all added folders. Formats are whatever the device decodes (no FFmpeg: some AC3/DTS audio or old codecs may not play). |
| Phones and windows | Columns follow the window width (one card column on a phone, two in landscape, four on the car unit) and change live on resize or rotation. On narrow screens the mode switch shows icons only. The player rotates freely; on phones its fullscreen button turns the video to landscape, uses the notch area, and leaving a playing video opens picture-in-picture (setting, default on for phones only). Now Playing has a portrait layout with the artwork on top. |
| Radio | Endless playback from YouTube Music's radio mix of the song (`RDAMVM<id>`); the normal "related videos" list mixes in comedy clips and news, so music mode does not use it. |
| Song cache | Every song played lands in an LRU disk cache (Settings: 256 MB – 4 GB, keyed by video id + quality), so a song heard before plays again offline. |
| Unavailable songs | Some YouTube Music "Topic" tracks are refused to the extractor ("This video is not available"). Those are replaced by the first YouTube Music search hit with the same title and artist, for playback and downloads. |
| Downloads | Songs (audio) or videos (video + audio file) to app storage, from any long-press menu, a playlist's "Download all" or the player. Foreground service, bounded 4 MB requests, resumes `.part` files, retries a refused link with a fresh one, optional Wi-Fi only. Downloaded songs/videos play from the file (offline too) and fall back to streaming if the file fails. |
| Kept downloaded | "Download all" on a playlist as songs keeps it in sync (new songs downloaded, removed ones deleted, every 12 h and at app start), e.g. **Liked music** (`LM`, your YouTube Music likes) or **Liked videos** (`LL`). |
| Smart downloads | Off / 25 / 50 / 100 / 200 / 500 songs, picked from songs played in music mode and liked in YouTube Music, their radio mixes, then the charts; refreshed every 12 h. |
| Quality | Video: one maximum resolution for Wi-Fi and one for mobile data (default 720p / 360p; metered Wi-Fi such as a phone hotspot counts as mobile). Every video plays through a DASH manifest built from its streams, one entry per resolution; a custom track selection always takes the highest resolution the current network allows, so a network change applies from the next segment on: what is buffered plays out, nothing restarts. Slow network and dropped frames step down the same way. Audio: always the best Opus stream (~160 kbit/s, cheap to decode), AAC only as an automatic fallback; no audio settings. Video downloads 240p–1080p. |
| Visualizer | Settings > Music > Visualizer, shown in place of the artwork in Now Playing (the button next to Lyrics switches it on and off; tap = next preset or look, long press = fullscreen): Off, the theme's choice, Winamp's classic spectrum analyser or oscilloscope (redrawn natively, in the default skin's colours), MilkDrop (butterchurn, a WebGL 2 port of MilkDrop 2, with about 380 presets from the original packs, a new one every 25 s) or Geiss (a WebGL reimplementation of Ryan Geiss's 1998 plug-in after his description of how it works: waveform, warp map, decay, one cycling palette, a new map on a strong beat). The sound comes from the music player's own output (`player/AudioTap.kt`), so no microphone or recording permission is needed; when the music pauses the picture fades out. MilkDrop and Geiss need the system WebView with WebGL; otherwise the box says so. |
| Themes | Settings > Look > Theme. A theme sets the colours (text, cards, accent, links), the fonts, a logo for the top bar, a background picture (landscape for the car, portrait for phones) and the card style (corners, frame, or raised Windows-style edges). Themes live in `assets/themes/<id>/theme.json` plus the files it names. `tools/make-themes.py` builds five: Diablo II, Winamp, Windows 95, One Piece, Dragon Ball Z, with art drawn by the script (no logos, characters or screenshots). Settings > Look > Background picture puts a picture from the gallery behind any theme (kept per theme), e.g. a wallpaper of your own for One Piece or Dragon Ball Z. Windows 95 uses its widgets: raised and sunken bevels, check boxes, a navy title bar, the bottom tabs as a taskbar and dialogs as windows. A theme can name a visualizer (Winamp: the spectrum analyser). Own art goes into `tools/themes-own/<id>/` (`logo.png`, `background.*`, `background_portrait.*`, `font.ttf`, `bold.ttf`, `theme.json`) and replaces the generated part. Because the names belong to their owners, the built themes and `tools/themes-own/` are in `.gitignore`: a fresh clone builds without them (only the plain YourTube look) until the script runs. |
| Fonts | Settings > Look > Font: the theme's fonts, or System, Serif, Monospace, Condensed, Casual, or the fonts of another theme. |
| Languages | English, Deutsch, Português (Brasil), Español, Français, Italiano: the phone's language, or Settings > Look > Language. YouTube's own texts follow (dates, view counts). |
| Support | Settings > Support YourTube: a coffee through PayPal, or GitHub Sponsors. |
| Car remote | One app, two roles. In the car: Settings > Remote control > "This is the car" (or the car button in the top bar shows the pairing code and address). On the phone: the car button finds YourTube on the same Wi-Fi or hotspot (mDNS plus a scan of the local /24), asks the 4-digit code once, then "send to car": what you tap plays in the car (videos in the player, songs in the music service with radio), the mini player shows and controls the car, tapping it opens the car remote (seek, previous/play/next, up next). If the car does not answer, taps play on the phone as usual. |

## Build and run

```
python3 tools/make-themes.py         # optional: builds the themes into app/src/main/assets/themes (Pillow + numpy)
./gradlew :app:assembleDebug          # JDK 21, Android SDK 36
adb install -r app/build/outputs/apk/debug/app-debug.apk
tools/emulator.sh                     # car unit look-alike (Android 10, 1280x720), builds, installs, starts
tools/emulator.sh --phone             # phone (Android 14, 1080x2400)
tools/compare-ram.sh -s <serial> cold # start time + memory of YourTube vs Morphe YouTube / YT Music on a phone ("now" = measure only)
./gradlew :app:testDebugUnitTest      # planner + RSS tests
YOURTUBE_LIVE=1 ./gradlew :app:testDebugUnitTest -i   # plus live tests against the real YouTube (streams, kiosks, radio mix, song search)
```

### Google login

Nothing to configure: You > Sign in opens Google's page in the app (needs the system WebView). Without a login, search,
playback, music mode, downloads and history work; subscriptions, liked videos/music and playlists need it.

## How playback works (and why)

* Stream URLs come from NewPipeExtractor. Video and audio are separate files, merged by ExoPlayer.
* googlevideo throttles every request without an end (`bytes=0-`) to the video's own bitrate, so a player can never build a
  buffer. Requests with an explicit end (`bytes=a-b`) run at full speed (measured here: 6 Mbit/s vs 120+ Mbit/s).
  `ChunkedDataSource` therefore turns every read into bounded requests of 2-8 MB, which also makes the buffer size controllable.
* Resolution switching: `DashManifest` writes an MPD with one Representation per resolution (SegmentBase with the init and
  index byte ranges NewPipe reports), `CapSelection` picks within `VideoCap` (network limit, step-down limit) before every
  segment and never discards buffered segments. Streams without index ranges fall back to a single progressive stream.
* CPU: both players use ExoPlayer's dynamic scheduling (the playback thread sleeps until a renderer needs work instead of
  polling every 10 ms), and music uses a 1-2 s AudioTrack buffer (`player/Renderers.kt`). Measured on the emulator, release
  build: video 24-52 % -> 14 % of one core, music in the background 11-12 % -> 4 %, no underruns, no dropped frames.
  Audio offload is not used: the test phone offloads only MP3, and audio is always Opus.
* The planner (`player/Planner.kt`) is pure Kotlin and unit tested; `DeviceCaps` asks `MediaCodecList` what the device decodes.

## Notes

* Google Play: not possible with this design (see "Distribution" below).
* This talks to YouTube through an unofficial extractor. That is against YouTube's terms of service and it breaks whenever YouTube
  changes something (update the NewPipeExtractor version then). Personal use only, not for a store.
* The in-app sign-in stores the youtube.com session cookies encrypted on the device and sends them only to youtube.com /
  music.youtube.com, as a browser would. They are never logged, backed up (allowBackup is off) or sent anywhere else.
* Lyrics send the song's title, artist and duration to lrclib.net and the video id to music.youtube.com; nothing about the user.
* Car remote: plain HTTP on port 47800 of the local network only (the car's server runs only while "This is the car" is on). Phones
  need the 4-digit code once and then send a random 128-bit token; 5 wrong codes lock pairing for a minute; a new code unpairs
  all phones. Protocol in `remote/Wire.kt` (try it: `curl http://<car>:47800/hello`). The phone talks to it over raw sockets, so
  cleartext HTTP stays forbidden for everything else. Android 10+ blocks activities started from the background: a video sent
  while YourTube is not on the car's screen does not open (songs play either way); granting "display over other apps"
  (`adb shell appops set io.github.dhiegosilva.yourtube SYSTEM_ALERT_WINDOW allow`) would lift that, not done.
* Not done yet: channel pages beyond the 15 newest uploads, stepping the resolution back up after the network recovers, excluding
  single songs from a kept-downloaded playlist (removing one brings it back at the next sync).

## Translations

The English text in the code is the key: `tr("Saved to {0}", name)`. Each language is one file, `app/src/main/assets/i18n/<code>.json`
(`{"English text": "translation"}`, `{0}` `{1}` are the values), and a line in `I18n.languages`. A missing entry shows the English text.
`tools/i18n-wrap.py check` lists missing, unused and broken entries of every language; `tools/i18n-wrap.py report|apply FILES…` finds and
wraps new hard-coded texts; the unit test `I18nTest` fails on placeholder mismatches. The JSON files work as they are with Weblate.

## Distribution

Playback through NewPipeExtractor breaks YouTube's Terms of Service and the YouTube API Services policies (own player instead of the
embedded YouTube player, separate audio/video streams, no ads). Google Play rejects apps that do this, so YourTube is for sideloading
(adb, or APKs on GitHub Releases with Obtainium for updates). A Play version would need the official embedded player and the Data
API only, i.e. no codec choice, no buffer control, YouTube's ads, and a search quota of about 100 searches a day for all users.

## Credits

Fonts used by the themes (`tools/fonts`, licence texts next to each font): IM Fell English SC (Igino Marini), W95FA (Alina Sava,
FontsArena; converted from WOFF2 to OTF, otherwise unmodified), Share Tech Mono (Carrois Type Design), Orbitron (Matt McInerney), Bangers (Vernon Adams), all under the SIL Open Font License 1.1;
Luckiest Guy (Astigmatic) under the Apache License 2.0. Diablo II's original font (Exocet) is commercial and not included: a licensed copy
goes into `tools/themes-own/diablo2/font.otf`. Visualizers: butterchurn and butterchurn-presets (Jordan Berg, MIT, `assets/vis`), presets by
their MilkDrop authors; Geiss after geisswerks.com/geiss/secrets.html (the original's source is BSD-3, no code taken). Extraction: NewPipeExtractor (GPL-3.0). Playback: AndroidX Media3.
