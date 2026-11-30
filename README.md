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
- Backup export / import as `.rse` files (merge or replace)

Everything runs on the device. There is no server and no account. The app only uses content that sites serve publicly and does not bypass logins, paywalls or DRM.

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

Stack: Kotlin, Jetpack Compose (Material 3), Room, DataStore, OkHttp, Jsoup, Media3. minSdk 26.

## Contributing

Contributions are welcome.

1. Fork the repository and create a branch for your change.
2. Keep changes focused, and add or update unit tests (see `app/src/test`), especially for new site parsers.
3. Run `./gradlew assembleDebug testDebugUnitTest` before opening a pull request.
4. Open a pull request describing what changed and why.

Bug reports and feature ideas are welcome as GitHub issues. Please include the app version and the "Copy error details" output when reporting a failing source.

## License

[MIT](LICENSE)
