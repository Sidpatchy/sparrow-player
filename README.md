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

## Features

Password/API key and Authentik device sign-in, album editions, artist and album
browsing, real listening history, artist-seeded sonic mixes, waveform seeking,
ratings, queues, repeat/shuffle, and server settings. Administrators can manage
users and library roots and monitor scans at Settings → Server. The waveform
and library overview are available with a server advertising `sparrowExperience`.

Offline downloads and casting are not implemented yet. The Downloads tab is a
placeholder, and casting controls indicate their unavailable state. Artists use
available representative album artwork when no artist portrait is available.
The server currently stores genre metadata, not distinct MusicBrainz style/mood
or release-type classifications; compilation and soundtrack views use available
artist/genre/title metadata. Sign-in credentials are kept in memory; signing in
again restores the queue saved by the server.

## Verification

`./gradlew desktopTest` runs JVM tests; opt into a real-server playback check
with a disposable instance and a track longer than 5 seconds:

```sh
SPARROW_TEST_URL=http://127.0.0.1:4040 \
SPARROW_TEST_USERNAME=demo SPARROW_TEST_PASSWORD=demo \
./gradlew desktopTest --rerun-tasks
```
