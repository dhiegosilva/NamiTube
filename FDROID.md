# YourTube on F-Droid

F-Droid builds the app itself from the public source, signs it with its own key and lists it.

| Requirement | Status |
|---|---|
| Public source repository | Done (the repository is public). |
| Free licence | GPL-3.0 (`LICENSE`). |
| Only free dependencies | Media3, OkHttp, Coil, NewPipeExtractor (GPL-3.0), SwipeRefreshLayout, ZXing core (Apache-2.0, reads the QR code of a theme repository); no Google Play services, no tracker. The MilkDrop presets (`assets/milkdrop`) come from butterchurn-presets (MIT); their authors' licences are worth a second look. |
| No prebuilt binaries in git | Done: libvpx, FFmpeg and projectM are built from their pinned upstream sources (version and SHA-256 inside `tools/build-*.sh`) before Gradle runs; their output folders are git-ignored. The AV1 software decoder (dav1d) was removed. The only binary in git is `gradle-wrapper.jar`, which F-Droid accepts. |
| Version from a tag | A tag `v<major>.<minor>.<patch>` sets the version (`-PappVersion`); versionCode = major*10000 + minor*100 + patch (0.1.0 = 100). |
| Store texts and images | `fastlane/metadata/android/en-US`: title, descriptions, `images/icon.png`, `images/phoneScreenshots`, `changelogs/<versionCode>.txt`. |
| Anti-features | `NonFreeNet` (YouTube), the same label NewPipe and OuterTune carry. |
| The build recipe | `fdroid/io.github.dhiegosilva.yourtube.yml`, a draft. |

## Submitting

1. Tag the release you want listed (for example `git tag v0.2.0`, push the tag) and make sure its commit contains everything above.
2. Fork https://gitlab.com/fdroid/fdroiddata, add the recipe as `metadata/io.github.dhiegosilva.yourtube.yml` (check `versionName`, `versionCode` and `commit` against your tag), open a merge request. The merge-request template asks you to tick what you checked. The bot and the reviewers answer there; native builds usually need a round or two of fixes.
3. Or, if you'd rather not write the recipe: open a "Request for Packaging" issue at https://gitlab.com/fdroid/rfp and a volunteer may do it (slower).

Locally, before submitting, with the F-Droid server tools installed: `fdroid lint io.github.dhiegosilva.yourtube` and `fdroid build io.github.dhiegosilva.yourtube:200`.

## Consequences to know

* F-Droid signs with its own key, so a GitHub-release APK (your key) can't update an F-Droid install, or the other way round. Pick one source per device. Only reproducible builds (the same bytes as yours) let F-Droid ship your signature.
* The build server compiles libvpx, FFmpeg (audio decoders only) and projectM for four CPU types on each release; if it hits time limits the scripts can be trimmed.
* Themes: the app ships the plain look and nine colour-only themes (`assets/themes`, no pictures or fonts); no theme repository is added by default. The YourTube-Skins repository is a template for others; keep personal skins out of any public repository.
