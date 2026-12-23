# Sparrow Player reference

[Back to the README](../README.md)

- **Listening:** [Radio and history](#listening-and-radio) · [Listener profile](#listener-profile) · [Instant playback and shortcuts](#instant-playback) · [Synchronized lyrics](#synchronized-lyrics) · [Downloads and caching](#downloads-and-caching)
- **Settings:** [Diagnostics](#diagnostics) · [Connection and appearance](#connection-and-appearance) · [Accounts and library management](#accounts-and-library-management)
- **Development:** [Prerequisites](#project-layout) · [Sparrow Theater](#sparrow-theater) · [Apple TV](#apple-tv) · [Android and iOS](#android-and-ios) · [macOS](#macos) · [Linux](#linux) · [Web](#web) · [Browser tests](#browser-regression-tests) · [Playback tests](#verification)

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

### Listener profile

Open **Settings → Account → Listener profile** to see which tracks and genres
shape your radio. **How it works** explains the charts using your own music.
Select the featured record or a track in the list to play that song. Select
a genre to browse songs from your library. If your server offers personal
radio, the featured track also has a button to start or resume **Your Radio**.

- **Track influence** compares up to six tracks from the last 180 days. A
  full bar marks the strongest track. A half-length bar means the song has
  half as much influence on recommendations. Listening past 40% of a track
  counts in its favour. Replays and deliberate choices count more than
  shuffle, and early skips can reduce a track’s influence. The same play
  45 days ago has half the weight of a play today. These bars are independent
  of your star ratings.
- **Genre mix** adds up positive influence across all available tracks with
  genre tags, including those outside the top six. **Other genres** combines
  tags outside the six shown. Each percentage is a share of that influence.
  The mix of songs you hear on a station can differ from these percentages.
- **Listening since reset** measures time actually heard, including partial
  plays. It separates radio from other listening. These totals cover all
  player reports since the last reset. Dated plays from listening history,
  including Plex imports, can shape radio without adding time to these totals.

For example, if you skip a three-minute song after ten seconds, those ten
seconds still count toward your listening time. The early skip can reduce
that song’s influence on your radio. To hear more of a genre, select it in
**Genre mix** and play some favourites through.

The profile shows what the server has received when you open the page.
After a song ends or you skip it, reopen the profile to see the latest report.

Older servers may provide only listening totals. If you’re offline, reconnect
to see your profile.

**Reset listener profile** clears the server’s learned preferences and the
totals on this page after confirmation. Your ratings and listening history are kept.
Only listening after the reset contributes to the new profile.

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

On desktop and the web, press **Escape** to collapse Now Playing to the
mini-player. Music keeps playing while you browse.

On iOS, **Previous** on your car controls, headphones or Lock Screen restarts
the current track once you’re more than three seconds in. During the first
three seconds, it goes to the previous track if one is available. Press twice
in quick succession to go back from later in a track. Paused playback stays paused.

When a live station has four minutes of audio left, the player requests more
tracks based on their typical duration. During an outage, the player retries
with increasing delays, up to one minute apart. If the current track ends
first, playback continues when the tracks arrive, unless you paused, stopped,
or set a sleep boundary.

## Project layout

Use JDK 25 and run Gradle from the `sparrow-player` repository root.
The Kotlin and Compose Multiplatform project includes the [Sparrow SDK](https://github.com/Sidpatchy/sparrow-sdk)
as a sibling Gradle build at `../sparrow-sdk`. Browser tests that launch a
real server also need a built [Sparrow Server](https://github.com/Sidpatchy/sparrow-server).

- `composeApp/src/playerMain` contains the shared controller, session store, playback and radio logic, Home shelf selection, artwork, typography and lyrics renderer. Both Gradle builds compile these sources.
- `composeApp/src/commonMain` contains the phone, tablet, desktop and web interface and the Compose resources used by both interfaces.
- `composeApp/src/theaterMain` contains the TV screens, navigation and remote focus handling for desktop, Android TV and Apple TV. It is excluded from iOS and browser compilations.
- `composeApp/src/applePlaybackMain` shares AVQueuePlayer, system media controls, Keychain access and session lifecycle between iOS and tvOS. `mobileStorageMain` provides file storage for Android and both Apple targets.
- `androidApp/` packages `:composeApp` into a single phone, tablet and TV APK.
- `iosApp/` is the Swift host for the `SparrowPlayer` framework, with XcodeGen and xtool project files.
- `tvosApp/` is the separate Kotlin/Native build and Swift host for `SparrowTheater`.
- `gradle/libs.versions.toml` pins Kotlin, Compose Multiplatform and Android Gradle plugin versions. Run Gradle commands from the repository root.

## Sparrow Theater

Theater is an experimental full-screen interface for an existing music server.
On Android TV or Google TV, follow the [Android installation steps](#android-and-ios).
The Leanback launcher opens the same activity and Media3 playback service as
the mobile app. Sparrow checks the device’s TV features and UI mode at launch.

On a home theater PC, pass `--theater` to the desktop executable. From source:

```sh
./gradlew :composeApp:run --args=--theater
```

Theater shares the desktop account, preferences, saved music, queue and playback
position. It keeps its own browsing history and leaves the regular window’s
size and position alone. Quit one interface before switching to the other.
Signing out clears the account and its saved music for both interfaces.

Enter the server address, including `http://` for a local HTTP server. If the
server uses Authentik, choose **Sign in with Authentik** and open the displayed
address on a phone or computer. Enter the code shown on the TV. You can also
choose **Password** or **API key**.

| Action | Remote | Keyboard |
| --- | --- | --- |
| Browse shelves and grids | Direction buttons | Arrow keys |
| Choose an item | Select | Enter |
| Enter text | Select a field to open the system keyboard | Type in the focused field |
| Play or pause | Play/Pause | Space outside a text field |
| Seek | Focus the time bar and press Left or Right | Left or Right on the time bar |
| Go back | Back or Menu | Escape |

Move up to the tabs and choose **Home**, **Library**, **Search**, **Now Playing**
or **Settings**. On the time bar each press moves ten seconds. In **Lyrics**,
select a timed line to jump to it. Open **Queue** to play a different entry or
end radio. **Undo radio** restores the previous queue when one is available.
At the root, Back returns control to the TV system; Escape closes the desktop app.

Use the regular player for library administration, metadata editing and download
management. Android TV and Apple TV stream audio without offline downloads or
Smart Cache. The web player keeps its regular interface.

### Apple TV

Use an Apple Silicon Mac with Xcode 26 or later, a tvOS simulator runtime,
XcodeGen, JDK 25 and a sibling `sparrow-sdk` checkout with the tvOS targets.
The deployment target is tvOS 17. From the player repository root:

```sh
bash tvosApp/prepare.sh
open tvosApp/SparrowTheater.xcodeproj
```

Select the **SparrowTV** scheme and an Apple TV simulator. For a device build,
choose a signing team and an available bundle identifier. Run the preparation
script again after changing Kotlin sources or shared resources. It builds the
ARM64 device and simulator framework, copies the fonts and drawables, and
generates the Xcode project. The manual **Apple TV simulator** GitHub Actions
workflow builds both slices and uses the simulator remote to check sign-in
without a server or signing credentials. Test Siri Remote swipes on hardware.

The separate **Apple TV TestFlight** workflow runs manually from `main`. It
builds an optimized ARM64 device archive with `bash tvosApp/prepare.sh release`
and uploads it to the tvOS platform of Sparrow’s `com.sidpatchy.sparrow.player`
record. The build number is the workflow run number followed by the attempt
number, separated by a dot. The signing job runs on a fresh runner in the
`testflight` environment. Apple handles processing and tester access; the
workflow does not assign groups or submit the app for review.

The workflow reuses `APPLE_TEAM_ID`, `ASC_ISSUER_ID`, `ASC_KEY_ID`,
`ASC_PRIVATE_KEY`, `IOS_DISTRIBUTION_P12` and `IOS_DISTRIBUTION_PASSWORD`.
It looks up an active **tvOS App Store** profile for that Apple Distribution
certificate and requests one if missing. If the API key cannot manage profiles,
an Apple team admin can create one in Certificates, Identifiers & Profiles.
Store the base64-encoded `.mobileprovision` as `TVOS_PROVISIONING_PROFILE` in
`testflight` to skip the lookup. Re-run the failed signing job within seven
days to reuse the unsigned archive. Use a new run after an accepted upload.

The isolated Gradle build uses the [net+ Compose tvOS port](https://github.com/jj-netplus/compose-tvos).
Only `tvosApp` applies its settings plugin. Compose handles remote input and
focus; a UIKit overlay draws the top tabs with Liquid Glass on tvOS 26 and a
blur on earlier versions. iOS keeps its native `UITabBar`, glass mini-player
and edge gesture. tvOS stores credentials in Keychain and keeps the connection
and preferences in user defaults. The system can purge cached artwork and
local queue snapshots.

## Android and iOS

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
- **Local Swift check with xtool:** If the optional **iOS** workflow is enabled,
  run it with **xtool** selected and download `ios-frameworks`. Extract its `Frameworks.zip` **inside `iosApp/`**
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

### iOS TestFlight icons

Xcode builds use `iosApp/Sparrow.icon` directly. Linux `xcross` builds initially
use `AppIcon.appiconset`. In the **Sparrow-iOS** Jenkins job, add this step after
**Repair Unsigned IPA**, before archiving or signing, from the workspace root:

```groovy
sh 'python3 sparrow-player/iosApp/install-icon.py artifacts/Sparrow-unsigned.ipa'
```

This replaces the app's icon-only catalog, loose PNGs and primary icon entries
with the iPhone and iPad outputs of Apple's `actool`. Jenkins verifies the
source and output checksums before signing. If other asset sets are added,
include them in the native compilation before replacing the catalog.

When `Sparrow.icon` changes, download the **iOS icon** workflow's `ios-icon`
artifact for that revision into `iosApp/CompiledIcon/` and commit the updated
files. To regenerate locally on a Mac with Xcode 27.3, run
`bash iosApp/compile-icon.sh build/ios-icon` with a fresh output directory.
The workflow verifies separate default, dark and tinted renditions for both
devices plus the Icon Composer layers. It has no signing or upload credentials.

## macOS

Run `./gradlew :composeApp:createDistributable` on a Mac with JDK 25, Xcode 26 or later and the
sibling `sparrow-sdk` checkout to build `composeApp/build/compose/binaries/main/app/Sparrow.app`.
The build compiles `iosApp/Sparrow.icon` with the macOS SDK. It bundles the
light, dark and tinted appearances in `Contents/Resources/Assets.car` and
includes `Sparrow.icns` for older macOS versions.
The GitHub **macOS** workflow tests the desktop player and packages an
Apple Silicon build for **macOS 15 or later**. It verifies that FFmpeg can decode
audio using the libraries inside the package. The signed macOS app uses Keychain for
remembered sign-ins and integrates with system Now Playing and media keys.

Pushes to `main` and manual runs on `main` sign and upload to macOS TestFlight when
the signing inputs are configured. Uncheck **testflight** for a manual build
without an upload. The workflow checks out the SDK alongside the player and produces the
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
install -Dm644 composeApp/src/desktopMain/composeResources/drawable/sparrow_icon.png "$data/icons/hicolor/512x512/apps/com.sidpatchy.sparrow.player.png"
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
Use a modern browser with WebAssembly GC and WebGL support. The player uses
Web Audio for decoded tracks and native HTML audio for progressive playback.
It can fall back to an MP3 transcode when needed. Progressive streams may
have a gap between tracks.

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
npm test -- layouts
node player-startup.cjs
node mix-start.cjs
node listener-profile.cjs
node lyrics.cjs
node artwork.cjs
```

The default run exercises every field on desktop Chromium and a touch-enabled
phone-sized Chromium viewport, including paste, focused input, multiline
editing, setup, simulated autofill, and a reduced keyboard viewport for every
field. Firefox exercises the desktop fields and WebKit exercises the
phone-sized fields using native keyboard input. `SPARROW_TEST_SERVER`
can override the server binary path. A field inventory check rejects new
untested textbox identities. Actual iOS/Android keyboard and password-manager
UI behavior still requires testing on devices.

`npm test -- layouts` checks the three Now Playing layouts, wide-screen control
styles, volume visibility, saved choices, resizing and swipe gestures on phones.
`listener-profile.cjs` checks that track comparisons match the server’s
rankings and that listening totals include skips and older plays in desktop
Chromium and mobile WebKit. It verifies that cancelling returns to the
profile, resetting keeps ratings and history, and late reports from before
the reset leave the profile empty.
`lyrics.cjs` checks that the cover remains visible with lyrics in a wide
window, opening the queue preserves
the translation, and switching from FLAC to MP3 updates the quality label.
It verifies tap-to-seek, timing adjustments and one enhanced lyrics request
per track using local TTML and LRC fixtures in Chromium, WebKit and Firefox.

`artwork.cjs` checks the artist-only scan, cover choices and portrait choices
in desktop Chromium and mobile WebKit. It uses local images to test source and
cached dimensions, older choices and servers, the current image, previews in
portrait and landscape, saving an online choice, uploading a replacement and
restoring the original image.

## Synchronized lyrics

Open Now Playing and choose **More** (•••) → **Show lyrics**. On wide
screens, you can also select **Lyrics** in the bottom row. The album cover
stays on the left, with lyrics above the controls on the right. Instrumentals
and tracks without lyrics get a short status message there. Leave **Lyrics**
on to follow the next song automatically.

With word or syllable timings, the highlight moves through each
phrase. Lines can overlap for duets and backing vocals. Three dots mark longer
instrumental breaks. With reduced motion enabled, the active lines stay
highlighted and the view moves directly to them. Plain lyrics scroll manually.

- Tap a timed line to jump to it. Scroll to browse, then tap **Follow playback**
  to return to the current line. Seeking in the song also resumes following.
- Open **Lyrics options** to show a translation or pronunciation when available.
  **Adjust timing** moves the highlight earlier or later in 100 ms steps.
- **Automatic** prefers the library copy. Choose another source to compare
  versions. **Refresh lyrics** asks Sparrow Server to recheck online results.
  Scroll to the end for provider and contributor links.

The player saves eligible lyrics, the selected source and timing adjustment
with the track on this device, separately for each account and server. A failed
lookup leaves the previous offline copy available. Explicit music downloads
keep their lyrics; other recently viewed lyrics share a 4 MiB cache. Providers
that restrict storage require a connection to the server. The
[server guide](https://github.com/Sidpatchy/sparrow-server#synchronized-lyrics)
lists supported sidecar files, online providers and their settings.

## Downloads and caching

The Downloads tab shows explicitly saved album editions, playlists and individual
tracks. Saved music and its artwork remain browsable from Library even offline;
playlist order and repeated tracks are preserved. Temporary queue entries remain
playable offline but do not appear in Downloads or offline Library.

The top of **Downloads** shows the active song, bytes received and, when the
server provides a file size, the percentage complete. **Pause transfers** and
**Resume transfers** also control Smart Cache. If a track fails, the player
continues with the others and automatically retries the failed track. After
three failed attempts, use **Retry failed**. When replacing downloads, the
previous copy stays playable until the new one is complete.

**Settings → Downloads & Cache** sets download format,
bitrate, upcoming listening time, storage budget and network preferences per device.
Smart Cache defaults to four hours of upcoming music with a 2 GiB limit.
Music you choose to download takes priority over Smart Cache. Within the cache,
the next transition and mix openers take priority. Shared tracks count once.
Accounts need the server's download role.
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

In Now Playing, lossy tracks such as MP3 and Opus show the bitrate
(for example, **320 kbps**). Lossless tracks show the sample rate in kHz and
bit depth when available (**44.1 / 16**). Transcodes show the target bitrate.
If the server omits the bitrate or the codec is unclear, Sparrow may show
the available sample information instead.

Select the format or its status dot to open **Playback path** and compare
the original file with what the player receives. Green means original
encoding, blue means transcoded, and gray means unknown. Filled dots are
local copies and outlined dots are streams. The queue shows icons for
downloads and temporary copies.

Transfers pause when the audio buffer falls low. Native apps resume interrupted
downloads from the last saved byte when the server supports byte ranges and
provides a strong file identifier (ETag). A changed file restarts from the
beginning. Browsers restart incomplete tracks. Native downloads time out after
30 seconds without progress. Sustained playback stalls retry the current stream
at its saved position.
Servers advertising `sparrowManagedDownloads` receive queue cache requests on
their dedicated background endpoint. Queue caches and pinned downloads share
the host's adaptive bandwidth budget; the player honors server retry delays
even when the queue or transfer settings change. Older servers retain the
existing streaming-based cache fallback.

## Diagnostics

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

## Connection and appearance

**Settings → Source** shows the active endpoint and the addresses advertised
by the server. In native apps, set **This device → Remote URL** to replace the
server defaults, including after restart. If you also set **Local URL**, the app
tries it first. Saving checks the server identity and signs in at the selected
endpoint before changing the connection. Browser sessions stay on their original origin.

**Settings → Appearance** controls background saturation, bottom tab labels,
cover motion, artist release layout and grouping, and the system title bar on
desktop. On macOS, the title bar stays black in both light and dark mode.
Artist pages default to a compact, newest-original-release-first
discography, with optional large covers and release type sections.
On desktop and iPad, **Settings → Appearance → Now Playing** selects a layout
for this device: **Large artwork** (default), **Compact player + queue**, or
**Large artwork + queue**. iPhone and Android always open on large artwork.
The **Queue** button opens the list on demand on every device. When there’s
room, the large artwork layouts can show the cover, lyrics and queue
together. On smaller screens, **Large artwork + queue** places the queue
below the player.

Tap the station name to tune radio. It appears above the track details on
wide screens and below the cover in portrait when there’s room. You can
also tune the station from **More** or **Queue → Up Next**.

In the same section, **Controls on wide screens** sets the button style for
this device independently of the queue layout. It applies when the cover and
playback controls fit side by side in the wide player.

- **Classic** (default) keeps shuffle, repeat, queue and lyrics along the bottom.
- **Centered icons and labels** moves shuffle and repeat beside the playback
  buttons and labels **Lyrics** and **Queue**.
- **Centered icons only** keeps the centered arrangement and hides the labels.

Turn off **Show volume slider** to hide the Now Playing volume row on this
device. In the wide player this includes mute and Cast. The volume level
stays the same and can be adjusted in **Settings → Playback**. The native
iPhone and iPad apps use system volume and omit this setting.

## Accounts and library management

Sign in with a password, an API key, or Authentik device sign-in where supported.
The waveform and library overview require the `sparrowExperience` extension.

**Settings → Account** enables preference sync by default. Appearance and streaming
preferences follow the listener account; Now Playing layout, control style,
volume visibility, download formats, cache budgets, endpoint overrides and
window settings remain device-specific. Administrators can set
defaults in **Settings → Server → Server defaults**, and edit individual listener
preferences in **Users & permissions**. Server scanning, Sonic, metadata and
services each have their own administration page. On wide screens Settings
keeps a section sidebar beside the selected page; on phones the sections open
one at a time. Administrators can manage library roots and monitor scans at
**Settings → Server**.

Casting controls indicate their unavailable state. Artist pages use dedicated
portraits when available, otherwise a neutral artist icon.
Administrators can edit artist, release, edition and track metadata through
their detail menus, including artist portrait uploads and per-field reverts.
Catalog saves do not modify files. Settings → Server enables optional,
previewed FLAC and MP3 track tag write-back.

Use **Change cover** on an album or **Change portrait** on an artist, then
**Search online**. Each choice shows width × height in pixels when available.
**Current** marks the choice in use, including an automatic match. Select an
image to preview the library crop (circular for artists) and see its source
dimensions. Sparrow also shows the cached dimensions if it resized the image
to fit the 1,000-pixel limit on the longest edge. A **Cached** label on a
choice means only the stored size is known. Older servers may omit sizes.
The current image stays in place until you save.

**Settings → Server → Metadata → Find missing artist portraits** checks just
the artists, leaving album covers and release metadata alone. You can keep
browsing while it runs. The artist list and open artist pages update when the
scan finishes. **Find missing artwork** checks both covers and portraits.
Both actions leave your automatic scan settings unchanged.

Sparrow uses artist links, release credits and tracklists to verify matches.
It can replace a known, automatically assigned stock silhouette when it finds
a verified image. It keeps local artwork, uploads and manual choices. You can
review uncertain matches from the artist or album menu.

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

The desktop suite renders Theater with a simulated remote. It covers sign-in,
search, focus and scroll restoration, pagination retries, editions, playback,
radio undo, repeated queue entries, lyric seeking and sign-out. To run those
tests and compile both Apple TV targets without linking an app:

```sh
./gradlew :composeApp:desktopTest --tests '*TheaterTest*'
./gradlew -p tvosApp compileKotlinTvosArm64 compileKotlinTvosSimulatorArm64
```

On an Android TV emulator, install the debug APK and launch it through Leanback:

```sh
./gradlew :androidApp:installDebug
adb shell monkey -p com.sidpatchy.sparrow.player -c android.intent.category.LEANBACK_LAUNCHER 1
```

Set `SPARROW_MIX_FIXTURE` to a local multi-second FLAC file to include native
mix startup timing in `:composeApp:desktopTest`. It measures the interval from
the playback command to the first advancing output frame with the live radio
request stalled. `SPARROW_TRANSITION_FIXTURE` can point to a directory with
three-second `out.wav` and `in.wav` files for gapless playback, adaptive fades,
and recovery from interrupted HTTP streams using a local test server.

`./gradlew :composeApp:desktopTest` runs JVM tests; opt into a real-server playback check
with a disposable instance and a track longer than 5 seconds:

```sh
SPARROW_TEST_URL=http://127.0.0.1:4040 \
SPARROW_TEST_USERNAME=demo SPARROW_TEST_PASSWORD=demo \
./gradlew :composeApp:desktopTest --rerun-tasks
```
