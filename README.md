# Live TV — a Google TV client for tvheadend

An Android TV / Google TV app for watching and recording TV from a
[tvheadend](https://tvheadend.org) server. Built for and tested on a Chromecast with Google TV
(4K, Android 14) with UK Freesat via SAT>IP.

Kotlin · Jetpack Compose for TV · Media3/ExoPlayer · tvheadend HTSP + HTTP APIs.

## Features

- **Live TV over HTSP** with **server-side timeshift**: pause, rewind 30 s, jump back to live.
- **Fast channel changes** over a persistent HTSP connection; number keys, last-channel, channel list.
- **Display refresh-rate matching** (50 Hz for UK/EU broadcasts) to avoid judder.
- **TV guide** grid tuned for remote navigation, and the **guide over live TV** (hold OK).
- **Search** the guide by title or description, with "other showings".
- **Recordings**: record / series record / cancel, playback with resume.
- **Reminders** that pop up over any app a minute before a programme starts.
- **Continue watching** on the Google TV home screen for part-watched recordings.
- Audio/subtitle track selection (DVB subtitles); avoids audio-description tracks by default;
  FFmpeg software decoding for audio the device can't decode (e.g. MP2 on SD channels).
- Optional **open straight into live TV**, a lightweight **clock screensaver**, and **self-update**.

## tvheadend setup

- A user with **Streaming: HTSP** (plus Basic/Advanced) and **Video recorder** rights.
- HTTP port (default 9981) and HTSP port (default 9982) reachable from the TV.
- For pause/rewind: Configuration → Recording → **Timeshift** enabled, with storage (or RAM only).
- Stream profile `pass` (default) sends the broadcast unchanged. Choose a transcoding profile
  (e.g. `webtv-h264-aac-mpegts`) in the app's Settings for slow links.

## Direct satellite backup

With Tvheadend online, open **Settings → Satellite backup**. Enter the DIGIBIT
minisatip host (HTTP port 8080 by default), select **Save & enable**, then check
the mapped channel count. The supplied setup defaults to `192.168.0.137:8080`
when Tvheadend is `192.168.0.5`. Use **Disable** to turn off direct tuning.

**Sync channels** reads Tvheadend’s MPEG-TS service and multiplex grids. These
may require additional API permissions. A successful sync is needed before the
first outage. **Test satellite backup** briefly tunes the first mapped channel
and checks for programme packets. It does not change server settings.

The TV needs a route to the tuner independent of the failed server. Direct mode
uses free-to-air DVB-S/S2 services on satellite source 1 and leaves tuner
allocation to minisatip. It requires broadcast bandwidth and decoder support.
The app caches the lineup and up to seven days of listings. During an outage
there is no transcoding, DVR or timeshift. The foreground app checks Tvheadend
every 30 seconds and tries it again on the next tune after recovery.

## Build

Requires JDK 21 and the Android SDK (platform `android-37.1`).

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease      # signed with keystore/live-tv.keystore if present (see below)
```

`env.sh` sets `JAVA_HOME`/`ANDROID_HOME` for the original development machine; adjust or use
your own environment.

Install on a TV with developer options and wireless debugging enabled:

```sh
adb pair <tv-ip>:<pairing-port>     # code shown on the TV
adb connect <tv-ip>:<port>
adb install -r app/build/outputs/apk/release/app-release.apk
```

Grant the permissions used by reminders and self-update (once):

```sh
for op in SCHEDULE_EXACT_ALARM SYSTEM_ALERT_WINDOW REQUEST_INSTALL_PACKAGES; do
  adb shell appops set io.github.tvhtv $op allow
done
```

## Releases and self-update

Push the tested commit to `main` first. Check the latest version with
`gh release view --json tagName`. Choose a higher, unused version and keep
the minor and patch numbers below 100. The version code is X·10000 + Y·100 + Z.

For example, to publish 0.3.10 from the current remote main branch, run

```sh
git fetch origin main
git tag v0.3.10 origin/main
git push origin refs/tags/v0.3.10
```

Watch **Actions → Release** on GitHub. The workflow uses the repository secret
`KEYSTORE_BASE64`, checks the APK against the v0.3.8 signing certificate, then
publishes `live-tv.apk` and `update.json`. Confirm both downloads with
`gh release view v0.3.10`. If a runner fails transiently, rerun the failed job
from Actions. Keep published tags unchanged.

In the app, **Settings → Updates → Update URL**:

```
https://github.com/dartmoordunbar/googleheadend/releases/latest/download/update.json
```

The app checks on start and offers **Download & install**. Alternatively
`tools/publish-update.sh <version> "<notes>"` builds locally into `dist/` for hosting on any
file server.

### Signing key

Updates only install if they're signed with the same key as the installed app. The key is
**not** in this repository:

For a local release, `tools/release-github.sh X.Y.Z` requires the original
`keystore/live-tv.keystore` (git-ignored). Keep a secure backup.

Without the key, release builds fall back to the debug key and can't update existing installs.

## Layout

```
app/src/main/java/io/github/tvhtv/
  data/          tvheadend HTTP API, repository, settings
  data/htsp/     HTSP client, subscriptions/timeshift, MPEG-TS repackaging for ExoPlayer
  player/        ExoPlayer setup, frame-rate matching, HTSP live controller
  ui/            Compose for TV screens: channels, guide, search, recordings, settings, players
  reminders/     reminder storage, alarms and the pop-up
  tif/           Continue watching (Watch Next), legacy cleanup
  dream/         clock screensaver
  update/        self-updater
tools/           UI benchmark, release scripts
```
