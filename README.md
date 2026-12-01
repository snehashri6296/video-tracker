# Video Tracker

Video Tracker is an Android app that keeps track of new videos on the websites and channels you follow. Add a link, pull to refresh, and the newest videos from every source show up in one feed with a **NEW** badge.

## Features

- Add YouTube channels (`@handle`, channel or playlist links), RSS/Atom feeds, or ordinary website pages (feed discovery, then page scanning for video cards)
- One combined feed, newest first, with list, compact and grid layouts in three sizes
- In-app details screen and Media3 (ExoPlayer) player for publicly served streams, with downloads where a direct file is offered
- Favourites, Watch later and watched marks
- Networks that group sources, with per-video sub-site / studio detection and filters
- Search, filters and sorting; "Load older videos" pagination
- Downloads screen with offline playback
- Backup export / import as `.rse` files (merge or replace), including installed plugins
- **Save video (v3.3):** sends the video's page link straight to the [YTDLnis](https://github.com/deniscerri/ytdlnis) app, which does the downloading
- **Secure DNS (v3.1):** DNS-over-HTTPS (Cloudflare or Google) for all app requests
- **Site plugins (v3.0):** every site is supported through a downloadable `.rse-plugin` rules file; the app itself has no site-specific code

Everything runs on the device. There is no server and no account. The app only uses content that sites serve publicly and does not bypass logins, paywalls or DRM.

## Save video with YTDLnis (v3.3)

**Save video** on a details screen hands the video's page link to [YTDLnis](https://github.com/deniscerri/ytdlnis) (package `com.deniscerri.ytdl`), a separate open-source yt-dlp downloader. YTDLnis opens its download card, where you pick the format and download, or leave it for later. Video Tracker makes no checks and downloads nothing itself for Save video, so the two apps stay separate.

Install YTDLnis from its [GitHub releases](https://github.com/deniscerri/ytdlnis/releases/latest), [F-Droid](https://f-droid.org/en/packages/com.deniscerri.ytdl) or [IzzyOnDroid](https://apt.izzysoft.de/packages/com.deniscerri.ytdl). If it isn't installed, Save video says so and opens the normal share sheet instead.

The **Download** button (direct video files a plugin offers, such as trailers) still uses Android's download manager and the in-app Downloads screen. **⋮ > Downloads** turns that button *On* (the default) or *Off*.

Up to 3.2 the app bundled yt-dlp and FFmpeg with a licence check; 3.3 removes them, so the APK is about 14 MB instead of about 110 MB.

## Plugins (v3.0)

From 3.0 the app contains **no site-specific rules**. Each site is described by a plugin: one declarative JSON file (`.rse-plugin`) with selectors, JSON paths, regexes, URL templates and request settings (cookies, headers, retry, block detection). The app's generic engines (HTML selectors, embedded JSON, the gallery scanner and a search-index engine) interpret it. Plugins never contain code.

- **Where plugins live:** the app loads plugins only from its own `plugins` folder on the phone. Each file is validated: schema version, required fields, host patterns, engine name, regex and CSS syntax. Invalid files are rejected and listed with the reason.
- **Installing:**
  - **Plugins** in the side menu: paste a `.rse-plugin` URL or a plugin index URL, turn plugins on or off, check for updates, or remove them.
  - **Plugin store** in the side menu: lists the plugins in a public Google Drive folder and installs one with a tap.
  - **First launch:** the app offers *Install recommended plugins*.
- **Default index:** [`plugins/index.json`](plugins/index.json) on the `v3-plugins` branch, `https://raw.githubusercontent.com/snehashri6296/video-tracker/v3-plugins/plugins/index.json`.
- **Plugins in this repo:** the [`plugins/`](plugins) folder has Pornhub, xHamster, AnalVids, the Nubiles network, Double Pies, Pure Taboo, Devil's Film and Gangbang Creampie.
- **Sources from 2.5:** these keep their data and show "Needs the X plugin" until that plugin is installed.
- **Writing a plugin:** see [`docs/PLUGINS.md`](docs/PLUGINS.md) and [`docs/plugin.schema.json`](docs/plugin.schema.json). After editing a plugin, run `python3 tools/make_index.py`. `ParityTest` checks each plugin against saved pages in `app/src/test/resources`.

## Install

Download the APK from the [Releases](../../releases) page, open it on your phone and allow installing from unknown sources when Android asks. Updates install over the previous version and keep your data.

## Build from source

Requirements: JDK 17 and the Android SDK (API 35). Android Studio works, or the command line:

```bash
git clone https://github.com/snehashri6296/video-tracker.git
cd video-tracker
./gradlew assembleDebug          # APK in app/build/outputs/apk/debug/
./gradlew testDebugUnitTest      # offline unit tests
./gradlew testDebugUnitTest -Dlive=true   # also run live network tests
```

Stack: Kotlin, Jetpack Compose (Material 3), Room, DataStore, OkHttp (+ DNS-over-HTTPS), Jsoup, Media3. minSdk 26.

## Contributing

Contributions are welcome.

1. Fork the repository and create a branch for your change.
2. Keep changes focused, and add or update unit tests (see `app/src/test`). New sites should be plugins in `plugins/`, not app code.
3. Run `./gradlew assembleDebug testDebugUnitTest` before opening a pull request.
4. Open a pull request describing what changed and why.

Bug reports and feature ideas are welcome as GitHub issues. Please include the app version and the "Copy error details" output when reporting a failing source.

## License

Video Tracker is free software, licensed under the [GNU General Public License v3.0](LICENSE) (GPL-3.0-only) from version 3.2. From 3.3 it no longer bundles yt-dlp or youtubedl-android. Versions up to 3.1 were released under the MIT licence.
