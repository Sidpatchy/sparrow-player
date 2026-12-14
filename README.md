# Sparrow Player

An album-first music player for your own collection on **Android, iOS, macOS, Linux, and the web**.

> [!IMPORTANT]
> **Development is heavily AI-assisted.** We use AI tools to write and revise substantial portions of Sparrow’s code, tests, and documentation. Your music recommendations run on Sparrow Server without an external AI service.

![Sparrow’s wide Now Playing view with Bryan Scary’s “Quick Wendy, Wake the Sparrow!” from Birds, a seekable waveform, and the upcoming queue](docs/screenshots/birds.webp)

## What do you feel like hearing?

**When you know what you want**, open **Library → Artists**, scroll to a name, and pick an album. If you own both the original release and a remaster, you can choose which one to play.

**When you just need music**, tap **Your Radio** on Home. For familiar favorites, try **Comfort**. For something more intense, try **Let It Out**. Give either mix a few examples to make it yours. **Return to previous queue** picks up where you left off, even mid-song.

<p align="center">
  <a href="docs/screenshots/home.webp"><img src="docs/screenshots/home.webp" width="32%" alt="Home with Your Radio, pinned mixes, and recently added albums"></a>
  <a href="docs/screenshots/daffys-elixir.webp"><img src="docs/screenshots/daffys-elixir.webp" width="32%" alt="Daffy’s Elixir by Bryan Scary, with album artwork, track listing, and the mini player"></a>
  <a href="docs/screenshots/flight-of-the-knife.webp"><img src="docs/screenshots/flight-of-the-knife.webp" width="32%" alt="Now Playing on a narrow screen: Venus Ambassador from Flight of the Knife by Bryan Scary &amp; the Shredding Tears"></a>
</p>

*Web player, desktop and phone widths.* Featuring Bryan Scary’s **Birds** and **Daffy’s Elixir**, plus **Flight of the Knife** by Bryan Scary & the Shredding Tears.

## Take your library with you

- **Keep a favorite offline.** Download a specific edition, playlist, or track. Saved artwork and available lyrics travel with it.
- **Leave the next few hours to Smart Cache.** By default, Sparrow prepares up to four hours of music within 2 GiB. A mix with a cached opener can start before the server responds.
- **Start a mix without opening Home.** Use an app shortcut, the Android widget, or <kbd>Ctrl</kbd>/<kbd>⌘</kbd> + <kbd>Shift</kbd> + <kbd>M</kbd> on desktop. Pick your default in **Settings → Appearance → Home**.

[Listening and shortcuts](docs/reference.md#instant-playback) · [Downloads and caching](docs/reference.md#downloads-and-caching) · [Listening history](docs/reference.md#listening-and-radio) · [Opt-in diagnostics](docs/reference.md#diagnostics)

## Running Sparrow

Sparrow Player connects to a music server using [OpenSubsonic](https://opensubsonic.net/). Features such as personal mixes, album editions, and waveforms depend on Sparrow Server extensions. On a server hosting the web player, open `/player/` to sign in.

**Building from source:** This repository contains the Kotlin and Compose Multiplatform player. The build requires JDK 25 and a checkout of `sparrow-sdk` alongside `sparrow-player`. The SDK and Sparrow Server are currently private, so the public checkout alone won’t build the app.

[Project layout](docs/reference.md#project-layout) · [Android and iOS](docs/reference.md#android-and-ios) · [macOS](docs/reference.md#macos) · [Linux](docs/reference.md#linux) · [Web](docs/reference.md#web) · [Testing](docs/reference.md#verification)

## License and credits

Sparrow Player is licensed under the [GNU Affero General Public License, version 3 only](LICENSE) (`AGPL-3.0-only`).
[Material Symbols Rounded](MATERIAL_SYMBOLS_LICENSE) and [Inter](composeApp/src/commonMain/composeResources/files/inter-license.txt) retain their respective licenses. Album artwork shown in the screenshots belongs to its respective rights holders.
