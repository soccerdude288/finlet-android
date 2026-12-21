# Finlet for Android TV

<img src="app/src/main/res/drawable-xhdpi/tv_banner.png" width="320" alt="Finlet banner">

A family-friendly [Jellyfin](https://jellyfin.org) client for Android TV and Google TV, written
in Kotlin with Compose for TV and Media3. It is a port of my Finlet app for Apple TV, built
around two things: a remote control in a child's hand, and parents who want to decide what that
child can see.

This is a personal project that I sideload at home. It isn't on the Play Store, and it isn't
affiliated with the Jellyfin project.

## What it does

- **Profiles for the whole family.** Each person has their own Jellyfin account, picture, home
  rows and place in every show. Grown-up profiles can be locked with a password or PIN.
- **Parental controls in the app.** Ratings are checked when a list is drawn and again when
  something plays. Titles with no rating are hidden from kids, Live TV is for grown-ups only,
  and there is a bedtime cutoff and a sleep timer.
- **Playback that recovers.** A watchdog follows the player and, when a stream stalls or fails,
  steps down from direct play to other ways of getting the same title.
- **The usual comforts.** Skip intro, up next, chapters, scrubbing previews, subtitles and audio
  tracks, search by voice, trailers, and the launcher's Watch Next row.
- **Live TV** with a guide.
- **Downloads.** Save titles to the TV and watch them when the server can't be reached.
- **A video store.** An optional 3D rental shop laid out from your own library. Walk the aisles
  with the D-pad, pick a case off the shelf and turn it over. The renderer is plain OpenGL ES 3.0,
  with no game engine.

Downloads and the video store are the newest parts and have had little time on real TVs.

## How it's put together

| Module | What it holds |
|---|---|
| `:core` | Plain Kotlin with no Android imports: Jellyfin client, playback decisions, parental rules, downloads engine and the video store's layout |
| `:app` | The Android TV app: screens, session, player and storage |
| `:store3d` | The video store's renderer. See its [README](store3d/README.md) |
| `:baselineprofile` | Records the startup and scrolling profile that keeps slow TV sticks smooth |

Most of the logic lives in `:core` so it can be tested without a device. The store's layout is
checked bit for bit against results from the Apple TV version, so one library makes the same
shop on both.

## Building

You need the Android SDK (platform 36) and JDK 17. Gradle 8.13 won't run on JDK 25, so point
`JAVA_HOME` at 17 or 21 if yours is newer.

```sh
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Use the release build on a TV, since debug Compose is too slow there. It is signed with your
local debug key, which is fine for sideloading but not for a store.

Android 8 (API 26) or later. Developed against Jellyfin 12.4.

## Tests

```sh
./gradlew :core:test
./gradlew :app:testDebugUnitTest
./gradlew :store3d:testDebugUnitTest
```

`scripts/jellyfin_smoke.py` replays the app's main requests against a real server and reports any
answer the app couldn't use. It changes no watch history or settings.

## Good to know

- The app accepts plain `http://` servers, because many home servers have no certificate.
- `MainActivity` has a launch hook (the `mt.*` extras) that can sign in to a server from `adb`.
  It is on in release builds, so remove it before giving the app to anyone else.

## License

[MIT](LICENSE). A few icons come from Google's Material set under Apache 2.0. See
[third-party notices](THIRD_PARTY_NOTICES.md).
