# Sparrow Player

An album-first music player for your own collection on **Android, iOS, macOS, Linux, and the web**.

**[Join the public TestFlight beta](https://testflight.apple.com/join/yJ8eqBtE)**

> [!IMPORTANT]
> **Development is heavily AI-assisted.** We use AI tools to write and revise substantial portions of Sparrow’s code, tests, and documentation. Your music recommendations run on Sparrow Server without an external AI service.

![Sparrow on the web: the cover of Bryan Scary’s Birds beside the waveform and playback controls for “Quick Wendy, Wake the Sparrow!”](docs/screenshots/birds.webp)

## What do you feel like hearing?

**When you know what you want**, open **Library → Artists**, scroll to a name, and pick an album. If you own both the original release and a remaster, you can choose which one to play.

**When you just need music**, tap **Your Radio** on Home. For familiar favorites, try **Comfort**. For something more intense, try **Let It Out**. Give either mix a few examples to make it yours. **Return to previous queue** picks up where you left off, even mid-song.

<p align="center">
  <a href="docs/screenshots/ios-home.webp"><img src="docs/screenshots/ios-home.webp" width="32%" alt="iPhone Home with Your Radio, Comfort, Let It Out, and recent plays"></a>
  <a href="docs/screenshots/ios-daffys-elixir.webp"><img src="docs/screenshots/ios-daffys-elixir.webp" width="32%" alt="Daffy’s Elixir on iPhone with the mini player floating over the track list"></a>
  <a href="docs/screenshots/ios-mad-valentines.webp"><img src="docs/screenshots/ios-mad-valentines.webp" width="32%" alt="Now Playing on iPhone: (It’s a) Gambler’s Whirl from Mad Valentines"></a>
</p>

*Sparrow on iPhone.* Home, the track list for *Daffy’s Elixir*, and Now Playing with colors drawn from *Mad Valentines*.

<details>
<summary>Mobile web player · Home, Daffy’s Elixir, and Flight of the Knife</summary>

<p align="center">
  <a href="docs/screenshots/home.webp"><img src="docs/screenshots/home.webp" width="32%" alt="Home with Your Radio, pinned mixes, and recently added albums"></a>
  <a href="docs/screenshots/daffys-elixir.webp"><img src="docs/screenshots/daffys-elixir.webp" width="32%" alt="Daffy’s Elixir by Bryan Scary, with album artwork, track listing, and the mini player"></a>
  <a href="docs/screenshots/flight-of-the-knife.webp"><img src="docs/screenshots/flight-of-the-knife.webp" width="32%" alt="Now Playing on a narrow screen: Venus Ambassador from Flight of the Knife by Bryan Scary &amp; the Shredding Tears"></a>
</p>

</details>

## Take your library with you

- **Keep a favorite offline.** Download a specific edition, playlist, or track. Saved artwork and available lyrics travel with it.
- **Follow the vocals.** In Now Playing, choose **Lyrics** or open **More → Show lyrics**. Read [synchronized lyrics](docs/reference.md#synchronized-lyrics) and translations, or tap a line to jump to it.
- **Leave the next few hours to Smart Cache.** By default, Sparrow prepares up to four hours of music within 2 GiB. A mix with a cached opener can start before the server responds.
- **Start a mix without opening Home.** Use an app shortcut, the Android widget, or <kbd>Ctrl</kbd>/<kbd>⌘</kbd> + <kbd>Shift</kbd> + <kbd>M</kbd> on desktop. Pick your default in **Settings → Appearance → Home**.

[Listening and shortcuts](docs/reference.md#instant-playback) · [Downloads and caching](docs/reference.md#downloads-and-caching) · [Listening history](docs/reference.md#listening-and-radio) · [Opt-in diagnostics](docs/reference.md#diagnostics)

## Sparrow Theater (experimental)

Browse album covers, start a mix, and follow synchronized lyrics from the couch. Use the remote’s direction buttons to move, Select to play, and Back to return to the same spot on a shelf.

![Sparrow Theater playing “Bird or Beast?” by Bryan Scary & the Shredding Tears, with the Birds album cover beside the playback controls](docs/screenshots/theater-bird-or-beast.webp)

<p align="center">
  <a href="docs/screenshots/theater-flight-of-the-knife.webp"><img src="docs/screenshots/theater-flight-of-the-knife.webp" width="49%" alt="Flight of the Knife in the Theater library, with Venus Ambassador highlighted in the track list"></a>
  <a href="docs/screenshots/theater-venus-ambassador.webp"><img src="docs/screenshots/theater-venus-ambassador.webp" width="49%" alt="Now Playing with synchronized lyrics for Venus Ambassador"></a>
</p>

*Sparrow Theater on desktop.* Pick a song from *Flight of the Knife*, then open **Lyrics** in Now Playing to follow along.

- **Android TV and Google TV:** Install the regular Android APK and open Sparrow from the TV launcher.
- **Home theater PC:** Start the desktop app with `--theater`, or run `./gradlew :composeApp:run --args=--theater`. Arrow keys, Enter, Space, and Escape work from a keyboard.
- **Apple TV:** Sparrow Theater shares Sparrow’s TestFlight listing. When a tvOS build is available to your tester group, install it from TestFlight on Apple TV. You can also [build the tvOS app](docs/reference.md#apple-tv) on a Mac.

[Theater controls, sign-in, and limitations](docs/reference.md#sparrow-theater) · [Android TV screenshot](docs/screenshots/theater-lyrics.webp)

## Running Sparrow

Sparrow Player connects to a music server using [OpenSubsonic](https://opensubsonic.net/). [Sparrow Server](https://github.com/Sidpatchy/sparrow-server) adds album editions, waveforms, and personal mixes powered by [Sparrow Sonic](https://github.com/Sidpatchy/sparrow-sonic). If your server hosts the web player, open `/player/` to sign in.

**Build from source** with JDK 25 and the [Sparrow SDK](https://github.com/Sidpatchy/sparrow-sdk) next to the player. To run the desktop app from a fresh checkout:

```sh
git clone https://github.com/Sidpatchy/sparrow-sdk.git
git clone https://github.com/Sidpatchy/sparrow-player.git
cd sparrow-player
./gradlew :composeApp:run
```

[Project layout](docs/reference.md#project-layout) · [Android and iOS](docs/reference.md#android-and-ios) · [macOS](docs/reference.md#macos) · [Linux](docs/reference.md#linux) · [Web](docs/reference.md#web) · [Testing](docs/reference.md#verification)

## License and credits

Sparrow Player is licensed under the [GNU Affero General Public License, version 3 only](LICENSE) (`AGPL-3.0-only`).
[Material Symbols Rounded](MATERIAL_SYMBOLS_LICENSE) and [Inter](composeApp/src/commonMain/composeResources/files/inter-license.txt) retain their respective licenses. Album artwork shown in the screenshots belongs to its respective rights holders.
