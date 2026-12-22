# Aurus IPTV for Android TV

<img src="app/src/main/res/drawable-xhdpi/banner.png" alt="Aurus IPTV" width="320">

> **Beta.** Aurus IPTV is still being tested, on few devices. Expect rough edges; faults are welcome under Issues.

A fast, ad-free player for your own IPTV playlist on Android TV and Google TV boxes. You give it a playlist link (M3U) from your provider; it shows the channels with logos and a programme guide, and plays them.

Aurus IPTV brings **no channels of its own**. Everything in it is free: there is no paid version and nothing is held back. It has no adverts, no account and no tracking, and your playlist link stays on the device. It is part of [Android TV Pack](https://github.com/android-tv-pack), next to the [Aurora launcher](https://github.com/android-tv-pack/aurora-launcher).

## Screenshots

| Watching | Channel list |
|---|---|
| ![Watching a channel, with the programme bar](docs/screenshots/watching.jpg) | ![The channel list with a small window and the programme guide](docs/screenshots/channels.jpg) |
| **Options while watching (hold OK)** | **Settings** |
| ![Sound, subtitles, picture, lip sync and sleep timer](docs/screenshots/options.jpg) | ![Playback settings](docs/screenshots/settings.jpg) |

The pictures show a demonstration playlist of open films (Big Buck Bunny and Tears of Steel, © Blender Foundation, CC BY). The app itself brings no channels.

## Install

1. Download **Aurus-IPTV.apk** from the newest entry named *aurus-...* on the [releases page](https://github.com/android-tv-pack/aurus-iptv/releases).
   Direct link, for the *Downloader* app on the TV: `https://github.com/android-tv-pack/aurus-iptv/releases/download/aurus-0.38-beta/Aurus-IPTV.apk` (the link names the version, so it changes with each beta)
   Once installed, the app updates itself: Settings (MENU) > About > *Aurus IPTV update*.
2. Put it on the TV and open it: with a file manager app, with the *Downloader* app, or from a USB stick. Android asks once to allow installs from that app.
3. Open **Aurus IPTV**, press **MENU** (or choose *Settings* at the bottom of the channel lists), and add your playlist under *Playlists*.

To update, install the new APK over the old one: playlists, favourites and settings are kept, because every *aurus-...* release has the same id and key.

### Coming from version 0.36 or earlier

Up to then the app had another id in Android (its working name, `app.hermes.channels`). It now is `io.github.android_tv_pack.aurus`, with a release key of its own, and to Android that is another app. Update once inside the old app (Settings > About > *Aurus IPTV update*): that version, 0.37 of the old app, installs the new one, which takes over your playlists, favourites, PIN and settings. When you have seen your channels in the new app, remove the old one there under Settings > About.

If the old app finds no update, install its last version over it by hand: `https://github.com/android-tv-pack/aurus-iptv/releases/download/v0.37-beta/Aurus-IPTV-beta.apk`

Typing a long link with a remote is slow. With a computer on the same network, `./send-playlist.sh <tv-address>` sends it over adb without showing it or keeping it on the computer. On the TV it waits in the app's shared folder until Aurus IPTV is next opened, which on Android 9 and earlier other apps with access to the storage could read; open the app right after sending, and it asks whether to use the link. `./send-epg.sh <tv-address>` does the same for an EPG link.

## What it does

- **A playlist link, or a login**: an M3U link, an Xtream Codes login (server, name, password), or a portal with a MAC address (Stalker, Ministra).
- **Several playlists**, each with its own favourites, recent channels and guide. Switch between them in the channel window.
- **Programme guide (EPG)**: the one your playlist names, or EPGs you add yourself (XMLTV, `.xml` or `.xml.gz`), chosen per playlist. An optional second list can supply logos.
- **Channel window**: groups, channels with logos and what is on now, and a small picture with the programme's description.
- **Catch-up**, where the playlist says a channel is recorded: earlier programmes, start over, pause and rewind.
- **Sound, subtitles and picture size** while watching, plus a sleep timer.
- **Subtitles your way**: size, colour, weight, kind of letters, background and height, for subtitles sent as text.
- **Channel change**: the last picture stays, a black screen, or a soft fade.
- **Sound your way**: Dolby Digital and Dolby Digital Plus passed on to the TV or decoded in the device, shown against what the TV says it takes; clearer speech for sound decoded in the device.
- **Quality**: channels sent in several qualities follow the connection, or always show the best.
- **Refresh rate matching**: the TV is switched to the channel's rate (50, 60 or 24 Hz) once you stay on a channel, for even motion.
- **Multi-view**: two to four channels at once, the sound from the one in focus (how many depends on the box's decoders).
- **PIN**: locks groups of channels, and the settings.
- **Reminders** for programmes that have not begun (while the app is open).
- **Your look**: seven colours, three text sizes, a roomy or compact channel list.
- **Recent channels on the TV's home screen**, so a launcher can show them.
- Streams: HLS (the well-tested path) and DASH; readers for Smooth Streaming, RTSP and plain files over HTTP are included.

## Keys

| Key | While watching |
|---|---|
| OK or Left | The channel window |
| Hold OK | Pause, start over, sound, subtitles, picture, lip sync, sleep timer |
| Up / Down | Next and previous channel |
| Right | Programmes of this channel (earlier days on recorded channels) |
| Digits | Go to a channel number |
| Back | The channel that was on before |
| MENU | Settings |

In the channel window: OK watches, hold OK marks a favourite, Back closes.

## Build

JDK 17 and the Android SDK (platform 36).

```sh
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties
./gradlew testAurusReleaseUnitTest assembleAurusRelease     # app/build/outputs/apk/aurus/release/app-aurus-release.apk
```

Without the release key the build gets the id `io.github.android_tv_pack.aurus.dev` and your own debug key, so it installs beside a released one. The other build, `assembleMoverRelease`, is the last version under the old id.

The parts that do not depend on Android (playlist and guide parsing, lists, catch-up addresses, frame-rate rules) are plain Kotlin under `core/`, with unit tests.

## Limits

- Tested on one device, a Xiaomi TV Box S (3rd gen, Android 14, Amlogic), mostly with one provider's HLS playlist. Other boxes and providers may behave differently.
- The portal login has loaded and played one real provider's channels; the Xtream Codes login was tested against a stand-in server only. Catch-up through either is untested. Portals bring no programme guide of their own: add an EPG link for one.
- No recording to disk.
- Not yet tested: Smooth Streaming and RTSP channels, opening a channel from the home-screen row, DVB bitmap subtitles, channels with several sound tracks on a real provider, catch-up formats other than the "shift" kind, and the "Video hardware" playback mode.
- A screen-rate change makes the TV go dark for a moment; boxes without seamless switching cannot avoid that.

## Open-source parts

Playback uses [AndroidX Media3 / ExoPlayer](https://github.com/androidx/media) (Apache License 2.0).

## License

MIT, see [LICENSE](LICENSE).

## Support

If this project is useful to you, you can support its development:

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/G0U5290K4T)

The licences of what the app is built with are in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
