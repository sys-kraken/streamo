# Streamo for TV

A separate, small Streamo for Android TV boxes, made for a remote: arrows, OK and Back. App id `com.streamo.tv`,
Android 8 or newer, 32-bit boxes included. The phone app (`:app`) is not changed by it.

## What it does

- **Home**: rows of large thumbnails (continue watching, recommendations, then Music, Gaming, Movies & TV and Live),
  or one of those lists in full from the chips on top. **Search** with an on-screen keyboard, suggestions and recent
  searches, channels, YouTube playlists, subscriptions, history and liked videos
- **Player**: resume, up next, captions, quality, speed, SponsorBlock
- Everything is saved on the TV. It starts empty: nothing is copied from the phone

Not in it: downloads, comments, making playlists, background or pop-up play, equalizer, updating itself.

## The remote

| Where | Button | Does |
|-------|--------|------|
| Lists | OK | Opens |
| Lists | OK held down, or Menu | Like, open channel, not interested, remove from history |
| Search | OK held down on an earlier search | Removes it |
| Lists | Left at the first card | Opens the side menu |
| Side menu | OK or Right | Opens the place, or goes back to where you were |
| Home | OK on the chip that is showing | Loads it again |
| Video | OK | Pause or play |
| Video | Left / Right | 10 seconds back or on, with the time above the bar; hold for bigger steps |
| Video | Up / Down | Buttons; Down again for Up next |
| Anywhere | Back | One step back, then the side menu, then asks before closing |

White always means "you are here": a button turns white, a video grows and gets a white outline.

## A mouse

| Where | Mouse | Does |
|-------|-------|------|
| Lists | Wheel | One row up or down |
| Rows | Arrows at the ends | As many videos further as fit on the screen |
| Lists | Left button held down | The same menu as holding OK |
| Left edge | Pointing | Opens the side menu |
| Video | Moving, or a click | Shows the controls; another click hides them |
| Video | Double click on the left or right | 10 seconds back or on |
| Video | Click or drag on the bar | Jumps there |
| Open menu | Click beside it | Closes the menu |
| Top left | Arrow | One step back. Right-click does the same on many boxes |

## How it's put together

| Part | Where |
|------|-------|
| Lookups, recommendations, history, SponsorBlock | `:shared`, same as the phone |
| `NewPipeRepo`, `OkHttpDownloader`, `ChunkedDataSource`, `StreamSourceFactory` | Copied from `:app` at build time (task `phoneSources`), so a fix there reaches the TV too |
| Which files a TV can play (H.264 and AAC, up to 1080p, 720p at first) | `TvStreams.kt` |
| Opening a video, links that stop halfway, related videos kept on disk | `TvRepo.kt`, `RelatedCache.kt` |
| Player | `player/ExoPlayback.kt` |
| Screens (plain Android views, no Compose) | `ui/`; which part of a screen an arrow leads to is in `ui/Screen.kt` |

YouTube no longer fills its Music and Movies & TV lists (checked December 2026: both come back empty). When a list is
empty, an ordinary search stands in, on the phone and the TV alike: see `StandIns` in `:shared`.

Nothing loads forever: a list gives up after 40 seconds and opening a video after 60, with a message and Try again.
A video that gets stuck for 12 seconds is fetched again, twice at most. After three hiccups in three minutes it goes on
in a smaller picture, and so do the next ones for ten minutes, unless the viewer chose the quality.

What takes longest when opening a video is looking it up (3 to 4 seconds on a weak box). So a video the remote rests on
for over a second is looked up already, 40 an hour at most, and the next one 40 seconds before the end of this one.

Home shows Continue watching at once, with grey cards for the recommendations until they arrive. Recommendations are
kept on disk for an hour (`Picks`): boxes with little memory close Streamo as soon as another app opens.

A video is in history only once it has really played. On Home a video is in one row only, the first it fits in.

The screen is always treated as 540 dp high (`MainActivity.attachBaseContext`), because many boxes report a density
that makes everything tiny.

## Build, test, install

```bash
./gradlew :tv:testDebugUnitTest
./gradlew :tv:assembleRelease
```

The tests use saved data and never go online. `LookTest` draws the main screens to `tv/build/shots`.
The APK lands in `tv/build/outputs/apk/release/tv-release.apk`, signed with the same key as the phone app.

```bash
adb connect <address of the box>
adb -s <address of the box> install -r tv/build/outputs/apk/release/tv-release.apk
```

Android prepares the code listed in `src/main/baseline-prof.txt` overnight; until then the first scrolls stutter more.
To have it right away, open the app for ten seconds, then:

```bash
adb -s <address of the box> shell cmd package compile -m speed-profile -f com.streamo.tv
```

**Before publishing:** the phone's *Check for updates* takes the first `.apk` it finds on the latest GitHub release.
Give the TV app a release of its own (tag `tv-v…`) that is not marked as the latest (`--latest=false`), and never attach
its APK to a phone release, or phones will be offered the wrong app.
