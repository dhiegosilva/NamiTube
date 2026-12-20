# YourTube

A small YouTube client and media player for weak Android devices, built for a car head unit (Android 10, 32-bit ARM, 4 GB RAM),
and just as usable on phones and tablets (Android 8+), in any orientation and in resizable windows (split screen, freeform, picture-in-picture).
It is a plain-Views app (no Compose, no Leanback), one process; the release APK is about 23 MB, nearly all of it native decoders
and projectM for four CPU types (a device uses only its own: 3.4 MB on 32-bit ARM).

| | |
|---|---|
| Layout | Like the YouTube app: Home, Subscriptions and You at the bottom, search as a magnifier in the top bar (suggestions and recent searches inline, Back closes it). |
| Home (video) | Continue watching, new from your subscriptions, "because you watched" (related videos); switchable in Settings > Home page: Shorts (from your subscriptions' RSS feeds), Music (YouTube Music's Top 100 music videos chart), Podcasts, Live, Gaming. YouTube's general trending and music kiosks are broken/empty in NewPipe. |
| Login | **Google's own sign-in page inside the app** (You > Sign in): email, password, 2-step verification as on any browser; no code to type, no "unverified app" screen. When Google hands over to youtube.com, YourTube keeps the youtube.com session cookies (encrypted with an Android Keystore key, app-private) and wipes the page's own copy; it then talks to YouTube's web API (InnerTube) like youtube.com does: account name, subscriptions, liked videos, Liked music (via YouTube Music), playlists, adding to and creating playlists. The password never reaches YourTube. Sign out asks YouTube to end the session (best effort) and deletes it on the device. |
| Subscriptions | Channel list from the account (once a day), the video feed from the public channel RSS feeds. Premieres and live streams announced for later are left out until they start (an entry with 0 views is checked with one small request), in search, lists and playlists too. |
| You | Account, history (with resume positions and a red progress bar; listening history in music mode), downloads; liked videos, liked music, playlists and channels come from your account. Long-press a video (or the player menu, or Save in Now Playing) for **Save to playlist**: your playlists with a tick where the video already is; tick to add, untick to take it out (like youtube.com's dialog), or make a new private one. Inside one of your playlists (or Liked videos / Liked music) the long-press menu also has **Remove from …** (for the liked lists: removes the like). |
| Codec | Auto (hardware decoders first), or H.264 / VP9 / AV1. A chosen codec is tried first and falls back down the chain: AV1, then VP9, then H.264; VP9, then H.264. Settings shows per codec whether it is hardware accelerated, software only or unsupported. **AV1 without a hardware decoder** (e.g. the car unit) plays through dav1d, VideoLAN's AV1 decoder, built into the app (`player/av1`, `app/src/main/cpp`): 8-bit only, up to 720p on 32-bit or quad-core devices, 1080p otherwise; a device with a hardware AV1 decoder keeps using it. "Auto" still puts hardware decoders first, so dav1d only plays when AV1 is chosen. **VP9 without a hardware decoder** plays through libvpx 1.15.2 (built into the app, NEON, multi-threaded by rows) instead of Android's older software VP9 decoder; a device with hardware VP9 keeps using it. libvpx also lifts the 480p30 ceiling some units declare for Android's own VP9 software decoder: up to 720p30 on 4-core and 32-bit devices (measured on the car unit: 720p25 plays with no dropped frames at about 1.6 cores of 4).
  **Too slow?** When a software decoder (dav1d, libvpx, Android's) drops frames, the player steps down one resolution of the same codec at a time and only changes codec when the lowest one of it is still too slow; the height it managed is remembered per codec on this device (until the next app update), so the next videos start there instead of dropping frames again. YouTube offers AV1 for many videos only at 1440p and up, or not at all; then the chain goes on to VP9 / H.264. |
| Frame rate | Switch "60 fps", off by default (30 fps). YouTube offers 720p and up of 60 fps uploads only at 60 fps, so with the switch off those play at 480p. On: 60 fps when decodable; a hardware decoder at 30 fps beats a software one at 60, and trouble on 60 fps first tries 30 fps at the same resolution. |
| Reliability | Fallback ladder: another codec, lower resolution, HLS, combined stream. Expired links are re-extracted. Dropped frames or repeated rebuffering step the resolution down. **YouTube's bot check** ("Sign in to confirm you're not a bot", per request and connection, more often when many requests come from one IP): all YouTube traffic goes over IPv4 when the host has an IPv4 address (a phone's own public IPv6 address is flagged far sooner than a shared IPv4 one, and stream addresses are tied to the address that asked for them); every InnerTube request also carries the visitor id in the `X-Goog-Visitor-Id` header, as the official clients do (NewPipe puts it only into the body); a blocked lookup is tried twice more with a new visitor id; a stream address refused in the middle of a song (403) is looked up again and the song goes on where it was. Music mode tries a failing song three times (0, 2, 6 s) and the AAC stream before it skips it, and then says why in a message. |
| Buffer | Four presets (Lean, Balanced, Stable, Maximum): minimum/maximum seconds, RAM ceiling and request size. |
| Video / Music | Switch in the top bar; switching always opens the mode's Home tab. Music mode is audio only, in a background `MediaSessionService` (car media buttons, notification, mini player above the tabs, Now Playing screen with shuffle/repeat). Home: Recently played (Replay mix of your most played songs, playlists, downloads and song radios played before), Recently played songs, Quick picks, downloaded, liked music, top music videos, "more like". A song tapped on Home or in search plays and its radio continues; in a playlist or the downloads the list plays. Tabs: Home, Downloads, You. |
| Lyrics | "Lyrics" in Now Playing replaces the artwork once lyrics are found (while they load, or when a song has none, the artwork stays and no text is shown) (with the visualizer also on, the lyrics run on top of it, the picture dimmed and the lines white; in the full-screen visualizer too, with its own lyrics button); synced lines highlight and scroll with the song, tapping a line seeks there. **Lyrics size** (Settings > Music, or the Now Playing gear): 80 % to 200 %, for car screens seen from a distance. Sources in order: YouTube Music's own timed lyrics (Android Music client, Musixmatch/LyricFind, like Morphe), LRCLIB synced lyrics (lrclib.net, matched by title, artist, duration), then plain lyrics from either. Kept on disk; downloads fetch them, so they work offline. |
| Watch page | Phones in portrait, like the YouTube app: the video on top (16:9, at most 60 % of the height) and below it the title, views and date with "…more" for the description, the channel (picture, subscribers; tap opens the channel page while the video goes on in picture-in-picture), Save / Download / Listen (audio only) / Share, "More from <channel>", then **Up next**: the rest of the list and YouTube's suggested videos. Tapping one plays it in the same player. Landscape (phone turned, car unit, tablets) and the fullscreen button show the video alone. |
| Autoplay | When a video ends: **Same channel** (default: the channel's next older upload, ones not watched yet first, then the channel's videos among the suggestions), **Suggested videos** (YouTube's first related video) or **Off**. Switch in the player's top bar (the autoplay icon), the player menu, the "Up next" header and Settings > Video player. A card counts down 5 s ("Up next in 5", Cancel / Play now); in picture-in-picture the next video starts at once. A list (playlist, channel's Play all, downloads) plays to its end first. Videos tapped on Home, Subscriptions, search, history or a channel page play alone, so autoplay picks what follows, as in the YouTube app. |
| Channel page | Banner, picture, subscribers and description (tap for all of it), **Play all**, **Shuffle**, **Listen (audio only)** (the uploads in the music service), the newest Shorts when the Shorts section is on, then every upload, loading more as you scroll (YouTube's channel page; the channel's RSS feed of the last 15 videos if that fails). In music mode the uploads show as songs. |
| Video player | Previous / next buttons (and the steering-wheel keys) walk the list the video was opened from, then autoplay's choice; previous restarts the video when more than 5 s in. Seek buttons and double tap jump 5 s, or 15 s in videos of 10 minutes and longer; double tap on the left / right half, every further tap adds a step. **Drag the video down** to minimize it: the picture follows the finger and shrinks, a label behind it says what letting go will do (Minimize, Close, or on a phone in full screen Exit full screen) and turns into the accent colour with a tick once far enough; a short drag springs back. A swipe up on a phone's watch page goes full screen. The menu at the top right holds Quality, Playback speed (0.25x to 2x), Captions (YouTube's uploaded and auto-generated captions as WebVTT, or the subtitle tracks of a local file; the language is remembered for the next videos), Audio (only when a video has dubbed tracks, or a local file has several) and the Stats overlay; codec, buffer, picture-in-picture and background play are in Settings > Video player. No pop-up on start; messages only when the player has to change something (videos YouTube refuses to this app, e.g. many made for kids, say so). |
| Picture-in-picture | Back, Home or another app while a video plays: it shrinks to a floating window with Sound only, play/pause and next, and the rest of YourTube stays usable behind it (Android 12+ enters it by itself). Sound only closes the window and continues the video's sound in the music service from the same second, like background play (not for live streams and local files). Android allows three buttons in the window, so previous is not there. Closing the window stops the video, and so does playing music (where the video stood is kept for Continue watching). Switch in Settings. |
| One player | Only one video plays at a time: opening another video replaces the player (also one in a picture-in-picture window), and a video and the music pause each other through Android's audio focus. |
| Background play | Screen off or Home without picture-in-picture: the sound of the video goes on in the music service (lock screen and car media controls) from the same second; back in the player the video continues where the sound is. Not for live streams and local files. Switch in Settings. |
| Local Media | Third switch next to Video and Music. Add folders with Android's folder picker (internal storage, SD card, USB stick; no storage permission, access survives reboots); tabs Folders, Recent, You. Folders show subfolders, videos (thumbnail from the file, duration, size) and songs (title/artist tags, cover art), sorted naturally (Episode 2 before Episode 10). Videos play in the normal player (resume, next/previous through the folder, embedded subtitle tracks); songs play in the music service with lyrics from LRCLIB. Search finds file names in all added folders. Video formats are whatever the device decodes; audio the device cannot decode (AC-3, E-AC-3, DTS, TrueHD, MP2, ALAC) goes through FFmpeg's audio decoders built into the app. |
| Phones and windows | Columns follow the window width (one card column on a phone, two in landscape, four on the car unit) and change live on resize or rotation. On narrow screens the mode switch shows icons only. The player rotates freely; on phones its fullscreen button turns the video to landscape and back (with auto-rotate on, turning the phone afterwards rotates as usual), uses the notch area, and leaving a playing video opens picture-in-picture (setting, default on for phones only). Now Playing has a portrait layout with the artwork on top; in landscape, while the visualizer or lyrics cover the big box, the artwork moves next to the controls (as large as the controls leave room for). |
| Radio | Endless playback from YouTube Music's radio mix of the song (`RDAMVM<id>`); the normal "related videos" list mixes in comedy clips and news, so music mode does not use it. |
| Song cache | Every song played lands in an LRU disk cache (Settings: 256 MB – 4 GB, keyed by video id + quality), so a song heard before plays again offline. |
| Unavailable songs | Some YouTube Music "Topic" tracks are refused to the extractor ("This video is not available"). Those are replaced by the first YouTube Music search hit with the same title and artist, for playback and downloads. |
| Downloads | Songs (audio) or videos (video + audio file) to app storage, from any long-press menu, a playlist's "Download all" or the player. Foreground service, bounded 4 MB requests, resumes `.part` files, retries a refused link with a fresh one, optional Wi-Fi only. Downloaded songs/videos play from the file (offline too) and fall back to streaming if the file fails. |
| Kept downloaded | "Download all" on a playlist as songs keeps it in sync (new songs downloaded, removed ones deleted, every 12 h and at app start), e.g. **Liked music** (`LM`, your YouTube Music likes) or **Liked videos** (`LL`). |
| Smart downloads | Off / 25 / 50 / 100 / 200 / 500 songs, picked from songs played in music mode and liked in YouTube Music, their radio mixes, then the charts; refreshed every 12 h. |
| Quality | Video: one maximum resolution for Wi-Fi and one for mobile data (default 720p / 360p; metered Wi-Fi such as a phone hotspot counts as mobile). Every video plays through a DASH manifest built from its streams, one entry per resolution; a custom track selection always takes the highest resolution the current network allows, so a network change applies from the next segment on: what is buffered plays out, nothing restarts. Slow network and dropped frames step down the same way. Audio: the original language first (dubs, YouTube's automatic dubs and descriptive audio only from the player menu; the track is chosen before the stream, by its "original" mark, its name, or as the one track not marked as a dub), then the best quality in it whatever the codec: the highest bitrate, Opus on a tie, so without Premium Opus ~160 kbit/s over AAC 128 kbit/s and with AAC 256 kbit/s AAC. "Stable volume" (DRC) copies and Dolby 5.1 tracks only when nothing else exists. If a video's sound fails, the same picture is tried with the AAC stream of the same language before anything else; HLS and the combined stream come last because they carry YouTube's default sound, which can be a dub. No audio settings (`music/AudioPick.kt`). Video downloads 240p–1080p. |
| Visualizer | The gear at the bottom right of Now Playing (also playback speed), shown in place of the artwork in Now Playing (the button next to Lyrics switches it on and off; tap = next preset or look, fullscreen button or long press = full screen, where a touch shows the buttons to leave it and for its settings): Off, the theme's choice, Winamp's classic spectrum analyser or oscilloscope (redrawn natively, in the default skin's colours), MilkDrop (projectM, the native MilkDrop 2 engine on OpenGL ES 3, with about 390 presets from the original packs, a new one every 25 s) or Geiss (a native OpenGL ES 2 reimplementation of Ryan Geiss's 1998 plug-in after his description of how it works: waveform, warp map, decay, one cycling palette, a new map on a strong beat). **Visualizer settings** (gear > Visualizer settings, saved per visualizer): Winamp's spectrum has its original options: analyser style (normal, fire, line), thick or thin bands, peaks on or off, analyser and peak falloff (slowest to fastest), refresh rate (full, half, quarter, eighth) and colour schemes (Winamp classic, ice, green phosphor, neon purple, mono, the theme's colours); the oscilloscope draws dots, lines or solid. MilkDrop: auto change on or off, every 10 s to 2 min, random or alphabetical, blend time, and a list to switch single presets off. Geiss: when to change the look (strong beat, 10 s, 30 s, never), random or in turn, which looks and waves take part, new colours on each look. **Slow presets switch themselves off:** every preset is measured once, after it has settled (4 s): below about two thirds of the target frame rate (20 of 30 fps in low-performance mode, 39 of 60 otherwise) it is "slow", unchecked in the preset list and the next one starts; otherwise it is "ok". Both verdicts are kept per mode (low-performance / normal) on the device and a preset with a verdict is never measured again; checking a slow preset in the list turns it into "ok". A slow preset in normal mode also switches low-performance mode on when that setting is on Automatic (an explicit Off stays off). Low-performance mode starts with the 18 presets that were too slow on the car unit already unchecked (`assets/milkdrop/slow-low.txt`, of about 245 measured there; the others were not recorded). Turn the measuring off with "Switch off presets that run too slowly". **Low-performance device** (in every visualizer's settings; automatic = on for 32-bit-only or low-RAM systems, like cheap car units): MilkDrop at 400 px instead of 720 and a coarser warp mesh, Geiss at 320 px, all at most 30 frames a second; the settings title shows the frame rate drawn now. Paused for a few seconds, every visualizer drops to 5 frames a second. The sound comes from the music player's own output (`player/AudioTap.kt`), so no microphone or recording permission is needed; when the music pauses the picture fades out. No WebView is involved; MilkDrop needs OpenGL ES 3, Geiss OpenGL ES 2, otherwise the box says so. |
| Themes | Settings > Look > Theme. A theme sets the colours (text, cards, accent, links), the fonts, a logo for the top bar, a background picture (landscape for the car, portrait for phones) and the card style (corners, frame, or raised Windows-style edges). Themes live in `assets/themes/<id>/theme.json` plus the files it names. `tools/make-themes.py` builds five: Diablo II, Winamp, Windows 95, One Piece, Dragon Ball Z, with art drawn by the script (no logos, characters or screenshots). Settings > Look > Background picture puts a picture from the gallery behind any theme (kept per theme), e.g. a wallpaper of your own for One Piece or Dragon Ball Z. Windows 95 uses its widgets: raised and sunken bevels, check boxes, a navy title bar, the bottom tabs as a taskbar and dialogs as windows. A theme can name a visualizer (Winamp: the spectrum analyser). Own art goes into `tools/themes-own/<id>/` (`logo.png`, `background.*`, `background_portrait.*`, `font.ttf`, `bold.ttf`, `theme.json`) and replaces the generated part. Because the names belong to their owners, the built themes and `tools/themes-own/` are in `.gitignore`: a fresh clone builds without them (only the plain YourTube look) until the script runs. **Your own themes:** Settings > Look > Theme > Import a theme (.zip)… (the last entry of the theme list): `theme.json` plus fonts and pictures; while an imported theme is in use, the same list can remove it. [THEMES.md](THEMES.md) explains the format and has a template. |
| Fonts | Settings > Look > Font: the theme's fonts, or System, Serif, Monospace, Condensed, Casual, or the fonts of another theme. |
| Languages | English, Deutsch, Português (Brasil), Español, Français, Italiano: the phone's language, or Settings > Look > Language. YouTube's own texts follow (dates, view counts). |
| Settings | Grouped like the YouTube app: Look (theme with import, font, background picture, language), Video player (autoplay, picture-in-picture, background play, stats; codec and resolution; buffer), Music (radio, lyrics size, song cache), Home page (which sections), Downloads, Remote control, Support and about. |
| Support | Settings > Support and about: a coffee through PayPal, or GitHub Sponsors. |
| Car remote | One app, two roles. In the car: Settings > Remote control > "This is the car" (or the remote button in the top bar shows the pairing code and address). On the phone: the remote button finds YourTube on the same Wi-Fi or hotspot (mDNS plus a scan of the local /24), asks the 4-digit code once, then "send to car": what you tap plays in the car (videos in the player, songs in the music service with radio), the mini player shows and controls the car, tapping it opens the car remote (seek, previous/play/next, up next, and the car's volume: buttons, a slider, and the phone's own volume keys while the remote is open). On NWD/Allwinner head units the volume you hear is the MCU amplifier's, not Android's (Android's music volume stays at its top there and volume keys sent through Android change nothing audible), so the car sets it with the firmware's `com.nwd.action.ACTION_REQUEST_SET_SYSTEM_VOLUME` broadcast and reads `mcu_system_volume`; elsewhere it is Android's music volume (`remote/CarVolume.kt`). If the car does not answer, taps play on the phone as usual. |

## Build and run

```
python3 tools/make-themes.py         # optional: builds the themes into app/src/main/assets/themes (Pillow + numpy)
tools/build-dav1d.sh                  # once: builds dav1d (pinned 1.5.5) for the 4 ABIs into app/src/main/cpp/dav1d (NDK 29, downloads meson)
tools/build-libvpx.sh                 # once: libvpx 1.15.2, VP9 decoder only -> app/src/main/cpp/libvpx
tools/build-ffmpeg.sh                 # once: FFmpeg 6.0.1, audio decoders + swresample only -> app/src/main/cpp/ffmpeg
tools/build-projectm.sh               # once: projectM 4.1.8 (shared lib, GLES 3) -> app/src/main/cpp/projectm
python3 -I tools/fetch-milkdrop.py    # once: presets listed in tools/milkdrop-presets.txt + textures -> app/src/main/assets/milkdrop
./gradlew :app:assembleDebug          # JDK 21, Android SDK 36, NDK 29.0.14206865, CMake 3.22.1
./gradlew :app:assembleRelease -PsplitApks   # also one APK per CPU type (about 10 MB each instead of 23 MB)
tools/install.sh --local              # installs the APK that fits the connected device (-s <serial> for one of several)
adb install -r app/build/outputs/apk/debug/app-debug.apk
tools/emulator.sh                     # car unit look-alike (Android 10, 1280x720), builds, installs, starts
tools/emulator.sh --phone             # phone (Android 14, 1080x2400)
tools/compare-ram.sh -s <serial> cold # start time + memory of YourTube vs Morphe YouTube / YT Music on a phone ("now" = measure only)
./gradlew :app:testDebugUnitTest      # planner + RSS tests
YOURTUBE_LIVE=1 ./gradlew :app:testDebugUnitTest -i   # plus live tests against the real YouTube (streams, kiosks, radio mix, song search)
```

## Releases and CI (GitHub Actions)

* **CI** (`.github/workflows/ci.yml`, on every push to main and pull request): translations complete, unit tests, release
  APKs (one per CPU type + universal), then a smoke test on an Android 14 emulator (`tools/ci-smoke.sh`): opens a video link,
  the main screen and music mode, and fails on a crash or freeze. The universal APK is kept 5 days as a run artifact; it is
  signed with the runner's debug key, so it installs only where YourTube isn't installed yet (or after uninstalling).
* **Release** (`.github/workflows/release.yml`): push a tag, e.g. `git tag v0.2.0 && git push origin v0.2.0` (or run the
  workflow by hand with a version). Tests, signed APKs `YourTube-0.2.0-<cpu>.apk` for arm64-v8a, armeabi-v7a, x86_64, x86 and
  universal, `SHA256SUMS.txt`, and a GitHub release with notes. The version comes from the tag (versionCode 0.2.0 -> 200,
  the same for all APKs of a version, so they replace each other); local builds take the newest tag.
* **Signing:** releases need the key in the repository secrets `YOURTUBE_KEYSTORE_BASE64` (`base64 -w0 key.jks`),
  `YOURTUBE_KEYSTORE_PASSWORD`, `YOURTUBE_KEY_ALIAS` and, if different, `YOURTUBE_KEY_PASSWORD`; without them the release stops
  instead of publishing APKs that can't update the installed app. Locally the same environment variables
  (`YOURTUBE_KEYSTORE` = path to the file) switch release builds from the debug key to that key.
* **Installing the right APK:** `tools/install.sh` (computer + adb) downloads the newest release with the GitHub CLI, checks
  the sums, asks the device for its CPU types and installs the matching APK. On the device itself,
  [Obtainium](https://github.com/ImranR98/Obtainium) does the same and keeps it updated: add the repository URL; for a private
  repository add a fine-grained GitHub token with read access to its contents in Obtainium's settings.
* **Dependabot** (`.github/dependabot.yml`): one grouped pull request a month for Gradle dependencies and one for Actions.
* Free tier for a private repository: 2,000 Action minutes a month (a CI run takes roughly 10-15 minutes, a release about 10)
  and 500 MB of artifact storage. Themes are drawn by `tools/make-themes.py` in CI; `tools/themes-own/` (your own pictures
  and fonts) is not in the repository, so CI and release APKs have the script's art.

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
  Audio offload is not used: the test phone offloads only MP3, and audio is nearly always Opus.
* The planner (`player/Planner.kt`) is pure Kotlin and unit tested; `DeviceCaps` asks `MediaCodecList` what the device decodes.
* dav1d (`player/av1`): a Media3 `DecoderVideoRenderer` placed before MediaCodec; pictures stay native until they are drawn into the
  Surface as YV12 (RGBX in the emulator, whose gralloc corrupts memory with CPU-written YV12, which is why Android's own
  SoftwareRenderer avoids it there too). When the planner falls back to VP9 / H.264 on the same Surface, the CPU producer
  connection is dropped first, or MediaCodec gets EINVAL. Adds 0.65-0.8 MB per ABI. Media3 has its own dav1d module
  (`decoder_av1`), but it is not published with native code.
* libvpx and FFmpeg: Media3's `decoder_vp9` and `decoder_ffmpeg` are not published with native code either, so their Java and JNI
  (Apache 2.0) are copied into `app/src/main/java/androidx/media3/decoder/` and `app/src/main/cpp/`; changes are marked "YourTube".
  The VP9 JNI got the same CPU-producer disconnect and emulator RGBX path as dav1d (`cpp/surface_out.h`). libvpx is used only
  when the device has no hardware VP9; the FFmpeg renderer comes after MediaCodec, so it only takes audio nothing else can decode.
* MilkDrop and Geiss (`ui/NativeVis.kt`) draw on a GLSurfaceView driven by Choreographer; projectM is loaded as a shared library
  (`libprojectM-4.so`, LGPL, replaceable), so all native code uses `c++_shared`. Native libraries take 3.4 MB on 32-bit ARM,
  4.2-4.3 MB on the other ABIs (stored uncompressed, mapped straight from the APK).
* Emoji: text views are AppCompat ones, so emoji2 (via AppCompat) draws current emoji on old Android versions.
* Not used: Cronet / HTTP/3. Measured from a home line it saves 6-10 ms per new connection, it costs several MB per ABI, and
  its own DNS and QUIC would bypass the IPv4-first connection that keeps stream URLs (bound to the requesting IP) working.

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
goes into `tools/themes-own/diablo2/font.ttf` (it then also draws the logo); Dragon Ball Z takes Saiyan Sans (Ben Palmer, freeware) from `tools/themes-own/dbz/bold.ttf`. Visualizers: projectM (LGPL 2.1, shared library, `cpp/projectm`), presets and textures from butterchurn-presets (Jordan Berg, MIT,
`assets/milkdrop`), presets by their MilkDrop authors; Geiss after geisswerks.com/geiss/secrets.html (the original's source is BSD-3, no code taken). Extraction: NewPipeExtractor (GPL-3.0). Playback: AndroidX Media3 (Apache 2.0); dav1d (BSD-2), libvpx (BSD-3), FFmpeg (LGPL 2.1, audio decoders only, static).

## Licence

Copyright (C) 2026 Dhiego. YourTube is free software under the GNU General Public License, version 3 (see `LICENSE`):
you may use, change and share it, and changed versions you distribute must be GPL-3.0 with their source too. It comes with
no warranty. The bundled libraries keep their own licences (listed under Credits; LGPL, BSD, MIT and Apache 2.0 are all
compatible with GPL-3.0); projectM stays a separate shared library that can be replaced.
