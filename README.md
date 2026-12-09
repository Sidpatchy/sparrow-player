# Sparrow Player

An album-first Kotlin Multiplatform player with shared Compose Multiplatform and
Material 3 screens for Linux desktop and the browser. All server requests go
through `sparrow-sdk`. Android and iOS remain source-set placeholders.

The UI follows the supplied Plexamp reference layouts: bottom Home, Library,
Search, Downloads and Settings navigation; mix shelves and recent listening;
library category rows; circular artist artwork with an alphabetical jump index;
and a miniature player that expands into an artwork-colored Now Playing view.
The view is side by side in wide windows and stacked in narrow windows. The
icons are Google's Material Symbols Rounded vector assets (Apache 2.0; see
`MATERIAL_SYMBOLS_LICENSE`).
The shared Material 3 typography uses bundled Inter 4.1 fonts (SIL Open Font
License 1.1; see `src/commonMain/composeResources/files/inter-license.txt`),
with platform font fallback where needed.

## Linux

Keep `sparrow-sdk` next to this repository and use JDK 25 to build:

```sh
./gradlew run
```

Or build an application distribution containing the Java runtime and native
FFmpeg decoder for Linux x86-64:

```sh
./gradlew createDistributable
build/compose/binaries/main/app/Sparrow/bin/Sparrow
```

Audio is decoded in-process and played through the Linux Java Sound/ALSA audio
system at the source sample rate, using signed 32-bit PCM when the output
supports it and 16-bit PCM otherwise. No external player or client-side FFmpeg
installation is required.

## Web

```sh
./gradlew wasmJsBrowserDistribution
```

Point Sparrow's `SPARROW_PLAYER_DIR` to the resulting
`build/dist/wasmJs/productionExecutable` directory and restart the server.
Open `http://127.0.0.1:4040/player/` (including the trailing slash). This serves
the player and API from the same origin. Remote deployments should use HTTPS.
Modern Firefox and Chromium with WebAssembly GC and WebGL support are required.
The browser uses native HTML audio, with an MP3 transcode fallback when needed.

Web setup and sign-in use a styled native HTML form with standard username,
current-password and new-password autocomplete semantics. All other editable
text fields use native browser inputs or textareas inside the shared Compose
layout, including numeric, URL and multiline fields. This preserves touch
keyboard, selection and paste behavior without replacing Sparrow's visual theme.

### Browser text-entry regression tests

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
remote streams to Opus at 192 kbps. Both can be changed independently of download
quality. A lower-quality cached copy will not replace a higher-quality stream
while connected.
**Settings → Source** shows the active endpoint. Linux players prefer a reachable
local URL and fall back to the remote URL; administrators can advertise both
and listeners can override them per device. The server identity is checked before
connecting to an alternate URL. Browser sessions stay on their original origin.
**Settings → Appearance** controls background saturation, bottom tab labels,
cover motion, artist release layout and grouping, and, on Linux, the system
title bar. Artist pages default to a compact, newest-original-release-first
discography, with optional large covers and release type sections.
**Settings → Account** enables preference sync by default. Appearance and streaming
preferences follow the listener account; download formats, cache budgets, endpoint
overrides and window settings remain device-specific. Administrators can set
defaults and edit listener preferences in Settings → Server.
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

The player checkpoints its browsing location, back stack, search, scroll
positions, queue, player layout, playback position and preferences per
server/listener. Desktop also restores window geometry. Closing the player
keeps this checkpoint; browser autoplay policies may require pressing Play
again after a reload. If a credential is unavailable or expired, signing into
the same account restores its saved context.

## Verification

`./gradlew desktopTest` runs JVM tests; opt into a real-server playback check
with a disposable instance and a track longer than 5 seconds:

```sh
SPARROW_TEST_URL=http://127.0.0.1:4040 \
SPARROW_TEST_USERNAME=demo SPARROW_TEST_PASSWORD=demo \
./gradlew desktopTest --rerun-tasks
```
