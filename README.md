# Sparrow Player

An album-first Kotlin Multiplatform player with shared Compose Multiplatform and
Material 3 screens for Android, iOS, macOS, Linux desktop and the browser. All server
requests go through `sparrow-sdk`.

The UI follows the supplied Plexamp reference layouts: bottom Home, Library,
Search, Downloads and Settings navigation; mix shelves and recent listening;
library category rows; circular artist artwork with an alphabetical jump index;
and a miniature player that expands into an artwork-colored Now Playing view.
The view is side by side in wide windows and stacked in narrow windows. The
icons are Google's Material Symbols Rounded vector assets (Apache 2.0; see
`MATERIAL_SYMBOLS_LICENSE`).
The shared Material 3 typography uses bundled Inter 4.1 fonts (SIL Open Font
License 1.1; see `composeApp/src/commonMain/composeResources/files/inter-license.txt`),
with platform font fallback where needed.

## Listening and radio

When a server advertises `sparrowTasteProfile`, the player reports how much of
each loaded track was heard and whether it completed, was skipped, or was
stopped. It measures changes in the audio engine’s position; pauses, buffering,
and seek jumps do not add time. Queued tracks that never play contribute
nothing. Events distinguish manual selections, automatic queue playback,
shuffle, radio, and a return to a previously heard queue entry. A station keeps
the same listening session across refills. Re-listening after a seek can add
more than the track’s length; unknown track lengths are reported as zero.
Both time fields are limited to 24 hours. OpenSubsonic scrobbling is separate.

Finalized events are saved locally for the signed-in account and server. The
player attempts delivery at track boundaries, on reconnect, every 30 seconds,
and on orderly exit. Offline playback uses the server’s last advertised
capability. Retries send the same event IDs and measurements. The newest 256
pending events are kept per account/server, in batches of up to 32; the oldest
are dropped if that limit is reached. Clearing local player data removes
unsent events. A force-quit can lose the still-playing track’s unfinished
measurement. Browsers checkpoint it on page exit for the next connection.

Open **Settings → Account → Listener profile** to see which recordings and genres
are shaping radio. Track bars show the strength of positive listening evidence;
genre bars show its distribution across tagged recordings. Both use the server’s
recent evidence, while the listening-time totals cover all reports since reset.

### Instant playback

On servers advertising `sparrowPersonalMixes`, **Home** puts Your Radio,
Comfort and Let It Out first. Play starts from a suitable local copy when
possible. The live station is requested after playback starts. **Return to
previous queue** restores the queue displaced by radio, including its position,
repeat and shuffle settings, even after switching mixes.

Comfort uses familiar songs, ratings and explicit examples. Let It Out starts
with relative intensity (level and frequency balance), then uses your examples
to find similar music. Use **Add to mix** on a song, album, artist or playlist
to teach a mix or create one. Collections contribute a sample of tracks, up to
12 examples per mix. **Never in this mix** is independent of star ratings.
In a custom mix or Comfort, **Only play my examples** restricts the selection.
Choose **All mixes → Edit pinned mixes** to change the Home buttons.

Mix settings and playlist pins follow the account when preference sync is
enabled. **Downloads & Cache** manages preparation on this device. Smart Cache
uses the existing time and byte budgets, prioritizing the next transition and
the first song for each enabled mix. Preparation runs while the player is
active and transfers are permitted. A mix with no matching songs can be started
after adding examples. For guaranteed offline access to specific music, use
explicit downloads.

In the web player, idle preparation can also decode the first track of up to
three mixes from local storage, sharing a 112 MiB decoded-audio budget. Longer
tracks and unsupported formats use the normal playback path.

Choose a default in **Settings → Appearance → Home**. Start it using
Ctrl/⌘ + Shift + M, the Android Quick Settings tile, or an app icon shortcut.
Android has a Sparrow mixes widget. On iOS, add **Play a Sparrow mix** in
Shortcuts and select a mix; the shortcut can be assigned to a Shortcuts widget
or the Action Button. Desktop launches accept `--mix=default`, `--mix=comfort`
or `--mix=release`. The macOS Dock menu offers the same actions while Sparrow
is running. Installed web shortcuts use `#mix=default`, `#mix=comfort`
and `#mix=release`; browser autoplay rules can require a Play gesture.

When a live station has four minutes of audio left, the player requests a small refill based
on their typical duration. A temporary outage retries the same continuation
with increasing delays, up to one minute apart. If the current track ends
first, playback continues when the tracks arrive, unless you paused, stopped,
or set a sleep boundary.

## Project layout

- `composeApp/` is the Kotlin Multiplatform module. `composeApp/src/commonMain` contains the shared UI and controller; platform source sets provide Android, iOS, desktop and web implementations.
- `androidApp/` is the Android application module. It packages `:composeApp` into an APK.
- `iosApp/` is the Swift host for the `SparrowPlayer` framework, with XcodeGen and xtool project files.
- `gradle/libs.versions.toml` pins Kotlin, Compose Multiplatform and Android Gradle plugin versions. Run Gradle commands from the repository root.

## Android and iOS

Keep the matching `sparrow-sdk` checkout next to `sparrow-player` and use JDK 25.
Both mobile apps open the same `PlayerScreen` as desktop and web. Downloads,
queue management, seeking, sign-in and settings use the shared controller.

- **Android:** Install Android SDK Platform 37 and set `ANDROID_HOME`. Run
  `./gradlew :androidApp:installDebug` with a device or emulator connected.
  The APK is `androidApp/build/outputs/apk/debug/androidApp-debug.apk` (Android 8+).
  Media3 provides audio focus, background playback and system media controls.
  To use a server bound to the development machine's loopback interface, run
  `adb reverse tcp:4040 tcp:4040` and enter `http://127.0.0.1:4040` in the app.
- **iOS:** `./gradlew :composeApp:compileKotlinIosArm64 :composeApp:compileKotlinIosSimulatorArm64`
  checks the shared UI, SDK and iOS adapters locally, including on Linux.
  The Swift host wraps a Compose view controller. AVPlayer provides audio;
  the player requests MP3 when the selected stream encoding is Ogg Opus.
  Sign-in credentials use Keychain on iOS and Android Keystore-backed encryption on Android.
- **Local Swift check with xtool:** Manually run the **iOS** workflow with **xtool**
  enabled and download `ios-frameworks`. Extract its `Frameworks.zip` **inside `iosApp/`**
  (it contains the XCFramework and bundled Compose fonts and drawables), then
  run `xtool dev build` from that directory. This uses the installed Darwin SDK.
  To use Xcode on macOS with the same inputs, run `xcodegen generate` in `iosApp/`
  and open `Sparrow.xcodeproj`. The deployment target is iOS 17.
- **WidgetKit:** To include the optional Home and Lock Screen widget, run
  `xcodegen generate --spec widget.yml` instead. Sign `com.sidpatchy.sparrow.player.mixes`
  with its own provisioning profile. The widget opens the app with a mix key;
  it has no access to account details or playback history. The single-profile
  TestFlight build uses the app icon actions and Shortcuts widget.

iOS TestFlight currently runs in Jenkins. The dormant **iOS** GitHub workflow is
retained for the optional `xtool` framework build.

## macOS

Run `./gradlew :composeApp:createDistributable` on a Mac with JDK 25 and the
sibling `sparrow-sdk` checkout to build `composeApp/build/compose/binaries/main/app/Sparrow.app`.
The GitHub **macOS** workflow tests the desktop player and packages an
Apple Silicon build for **macOS 15 or later**. It verifies that FFmpeg can decode
audio using the libraries inside the package. The signed macOS app uses Keychain for
remembered sign-ins and integrates with system Now Playing and media keys.

Pushes to `main` and manual runs on `main` sign and upload to macOS TestFlight when
the signing inputs are configured. Uncheck **testflight** for a manual build
without an upload. The workflow checks out the private SDK using the existing
repository secret `SPARROW_SDK_DEPLOY_KEY`. It always produces the
`sparrow-macos-arm64-unsigned` artifact for eligible builds.

To enable uploads, add the **macOS** platform to Sparrow's
`com.sidpatchy.sparrow.player` record in App Store Connect. Create a
**Mac App Store** distribution profile
for `com.sidpatchy.sparrow.player` in Apple Developer that authorizes the
imported Apple Distribution or Mac App Distribution certificate. Use the existing `testflight`
GitHub environment, which already carries `APPLE_TEAM_ID`, `ASC_ISSUER_ID`,
`ASC_KEY_ID`, and `ASC_PRIVATE_KEY`. Add these environment secrets:

| Secret | Value |
| --- | --- |
| `MACOS_DISTRIBUTION_P12` / `MACOS_DISTRIBUTION_PASSWORD` | Base64-encoded Mac App Distribution `.p12` and its password |
| `MACOS_INSTALLER_P12` / `MACOS_INSTALLER_PASSWORD` | Base64-encoded Mac Installer Distribution `.p12` and its password |
| `MACOS_PROVISIONING_PROFILE` | Base64-encoded profile for Sparrow |

Optionally set `MACOS_TESTFLIGHT_GROUPS` in that environment to the exact group
names, comma- or newline-separated, and fill in TestFlight Test Information in
App Store Connect. With no groups configured, the workflow uploads the build and
App Store Connect manages processing and tester access. The signed installer is
also available from the workflow run.

## Linux

Keep `sparrow-sdk` next to this repository and use JDK 25 to build:

```sh
./gradlew :composeApp:run
```

Or build an application distribution containing the Java runtime and native
FFmpeg decoder for Linux x86-64:

```sh
./gradlew :composeApp:createDistributable
composeApp/build/compose/binaries/main/app/Sparrow/bin/Sparrow
```

To install launcher actions for the current user, with `~/.local/bin` on PATH:

```sh
data=${XDG_DATA_HOME:-$HOME/.local/share}
mkdir -p "$data"
cp -a composeApp/build/compose/binaries/main/app/Sparrow "$data/"
install -Dm755 linuxApp/sparrow ~/.local/bin/sparrow
install -Dm644 linuxApp/com.sidpatchy.sparrow.player.desktop "$data/applications/com.sidpatchy.sparrow.player.desktop"
install -Dm644 composeApp/src/wasmJsMain/resources/icon512.png "$data/icons/hicolor/512x512/apps/com.sidpatchy.sparrow.player.png"
```

The launcher uses `gdbus` to send mix actions to an open Sparrow session.

Audio is decoded in-process and played through the Linux Java Sound/ALSA audio
system at the source sample rate, using signed 32-bit PCM when the output
supports it and 16-bit PCM otherwise. No external player or client-side FFmpeg
installation is required.

## Web

```sh
./gradlew :composeApp:wasmJsBrowserDistribution
```

Point Sparrow's `SPARROW_PLAYER_DIR` to the resulting
`composeApp/build/dist/wasmJs/productionExecutable` directory and restart the server.
If upgrading from the root-module layout, update that path in your existing server configuration.
Open `http://127.0.0.1:4040/player/` (including the trailing slash). This serves
the player and API from the same origin. Remote deployments should use HTTPS.
Modern Firefox and Chromium with WebAssembly GC and WebGL support are required.
The browser uses native HTML audio, with an MP3 transcode fallback when needed.

Web setup and sign-in use a styled native HTML form with standard username,
current-password and new-password autocomplete semantics. All other editable
text fields use native browser inputs or textareas inside the shared Compose
layout, including numeric, URL and multiline fields. This preserves touch
keyboard, selection and paste behavior without replacing Sparrow's visual theme.

### Browser regression tests

Build the web player and the sibling server's `installDist` first. The tests
require Node.js 20+, FFmpeg and Python 3; they create isolated local server
databases and synthetic music, never using an existing library.

```sh
cd tests/browser
npm ci
npx playwright install chromium firefox webkit
npm test
npm test -- firefox
npm test -- webkit
npm test -- webkit-login
node mix-start.cjs
```

The default run exercises every field on desktop Chromium and a touch-enabled
phone-sized Chromium viewport, including paste, focused input, multiline
editing, setup, simulated autofill, and a reduced keyboard viewport for every
field. Firefox exercises the desktop fields and WebKit exercises the
phone-sized fields using native keyboard input. `SPARROW_TEST_SERVER`
can override the server binary path. A field inventory check rejects new
untested textbox identities. Actual iOS/Android keyboard and password-manager
UI behavior still requires testing on devices.

## Features

Password/API key and Authentik device sign-in, album editions, artist and album
browsing, real listening history, artist-seeded sonic mixes, waveform seeking,
ratings, queues, repeat/shuffle, and server settings. Administrators can manage
users and library roots and monitor scans at Settings → Server. The waveform
and library overview are available with a server advertising `sparrowExperience`.

The Downloads tab shows explicitly saved album editions, playlists and individual
tracks. Saved music and its artwork remain browsable from Library even offline;
playlist order and repeated tracks are preserved. Temporary queue entries remain
playable offline but do not appear in Downloads or offline Library.
**Settings → Downloads & Cache** sets download format,
bitrate, queue depth, storage budget and network preferences per device.
The initial queue window is 30 tracks in either direction, with a 1 GiB budget
separate from explicit downloads. Accounts need the server's download role.
Sparrow servers advertising `sparrowDownloadTranscoding` can provide Opus or MP3;
other servers provide original files. The production web player caches its
application shell on HTTPS or localhost. Clearing site data removes web downloads.
**Settings → Playback** defaults local network streams to original quality and
remote streams to Opus at 192 kbps. Queue precaching uses the active streaming
quality and refreshes temporary copies when it changes. Download quality applies
only to explicitly saved music. On iOS, playback uses a playable download or queue-cache file first,
even when connected. Streaming quality applies on a cache miss; iOS requests
MP3 instead of Ogg Opus. Other players prefer the requested stream when a
cached copy does not meet the selected quality.
Queue precaching fills upcoming tracks first while streaming, and pauses when
the audio buffer falls low. Interrupted transfers retry with backoff; native
downloads time out after 30 seconds without progress instead of 30 seconds
total. Sustained playback stalls retry the current stream at its saved position.
Servers advertising `sparrowManagedDownloads` receive queue cache requests on
their dedicated background endpoint. Queue caches and pinned downloads share
the host's adaptive bandwidth budget; the player honors server retry delays
even when the queue or transfer settings change. Older servers retain the
existing streaming-based cache fallback.
**Settings → Support → Debug log** records the most recent 400 events locally. After a
stutter or timeout, use **Copy log** for a UTC timeline of playback, requests
and cache transfers. Browser audio events include the play position, buffered
time ahead and requests still in progress; supported native engines also report
buffered time. The log survives a tab reload.
It contains operation names rather than authenticated URLs or request bodies.
**Settings → Support → Automatic diagnostics** is off by default. Opt in to
send incident reports to this signed-in Sparrow host after sustained buffering,
request failures, cache transfer failures or player errors. Reports contain
only recent events captured after consent, app/platform information, a random
device ID and route type. Up to eight pending reports survive restart and retry
when the connection and audio buffer permit. Turning reporting off or signing
out discards the pending reports; the host retains sent reports for up to
14 days. A manual report can also be sent from the same page.

**Settings → Connection** shows the active endpoint and the addresses advertised
by the server. In native apps, set **This device → Remote URL** to replace the
server defaults, including after restart. If you also set **Local URL**, the app
tries it first. Saving checks the server identity and signs in at the selected
endpoint before changing the connection. Browser sessions stay on their original origin.
**Settings → Appearance** controls background saturation, bottom tab labels,
cover motion, artist release layout and grouping, and, on Linux, the system
title bar. Artist pages default to a compact, newest-original-release-first
discography, with optional large covers and release type sections.
On desktop and iPad, **Settings → Appearance → Now Playing** selects a layout
for this device: **Large artwork** (default), **Compact player + queue**, or
**Large artwork + queue**. iPhone and Android always open on large artwork.
The Queue button opens the list on demand on every device. The
combined layout places the queue beside the artwork and controls on wide
screens and below them on smaller screens.
**Settings → Account** enables preference sync by default. Appearance and streaming
preferences follow the listener account; download formats, cache budgets, endpoint
overrides and window settings remain device-specific. Administrators can set
defaults in **Settings → Server → Server defaults**, and edit individual listener
preferences in **Users & permissions**. Server scanning, Sonic, metadata and
services each have their own administration page. On wide screens Settings
keeps a section sidebar beside the selected page; on phones the sections open
one at a time.
Casting controls indicate their unavailable state. Artist pages use dedicated
portraits when available, otherwise a neutral artist icon. Now Playing's codec
dot opens the playback path; green means original encoding, blue means
transcoded, and gray means unknown. Filled dots are local copies and outlined
dots are streams. The queue shows saved and temporary-cache availability icons
without replacing the audio quality display.
Administrators can edit artist, release, edition and track metadata through
their detail menus, including artist portrait uploads and per-field reverts.
Catalog saves do not modify files. Settings → Server enables optional,
previewed FLAC and MP3 track tag write-back.
The same-origin web player stays signed in using a
revocable 30-day HttpOnly session cookie; passwords and API keys are not saved
in browser storage. Linux desktop sign-ins use the system Secret Service through
`secret-tool` when available; other browser connections keep credentials in
memory. Disconnect signs out and clears the active local session.

The player checkpoints its browsing location, back stack, search, queue,
player layout, playback position and preferences per server/listener.
Each tab keeps its own browsing destination and back stack while the player
is running. Pages open from the top, including after a restart.
Desktop also restores window geometry. Closing the player
keeps this checkpoint; browser autoplay policies may require pressing Play
again after a reload. If a credential is unavailable or expired, signing into
the same account restores its saved context.

## Verification

Set `SPARROW_MIX_FIXTURE` to a local multi-second FLAC file to include native
mix startup timing in `:composeApp:desktopTest`. It measures the interval from
the playback command to the first advancing output frame with the live radio
request stalled. `SPARROW_TRANSITION_FIXTURE` can point to a directory with
three-second `out.wav` and `in.wav` files for gapless and adaptive fade checks.

`./gradlew :composeApp:desktopTest` runs JVM tests; opt into a real-server playback check
with a disposable instance and a track longer than 5 seconds:

```sh
SPARROW_TEST_URL=http://127.0.0.1:4040 \
SPARROW_TEST_USERNAME=demo SPARROW_TEST_PASSWORD=demo \
./gradlew :composeApp:desktopTest --rerun-tasks
```

## License

Sparrow Player is licensed under the [GNU Affero General Public License, version 3 only](LICENSE) (`AGPL-3.0-only`).
The bundled [Material Symbols](MATERIAL_SYMBOLS_LICENSE) and [Inter fonts](composeApp/src/commonMain/composeResources/files/inter-license.txt) retain their respective licenses.
