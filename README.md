# Joint Launcher for Wear OS

Joint Launcher's look on a round Wear OS watch (built for a Fossil Gen 6, Wear OS 3): near-black, dark orange
`#E8650A`, the flip clock. Everything live comes from Home Assistant.

- **Joint Launcher watch face:** icon, small flip clock, Now Playing pill (song, artist, cover from any HA
  `media_player`, e.g. Spotify), TV buttons. Tappable: the buttons call HA, the pill opens the player.
- **Joint Flip watch face:** big flip clock, weather above, steps and heart rate below, a Sonando line.
- **App:** three screens swiped up/down: flip clock, player (same as the face), notifications.
- **Accesos tile:** shortcuts into MauHomeAssist's screens, Spotify and Now Playing.

## Setup

1. Copy `config.example.json` to `app/src/main/assets/config.json` and fill in the HA addresses and entities
   (`players` for Now Playing, `tv` and `tvRemote` for the TV row).
2. `.\gradlew.bat assembleDebug assembleRelease`
3. Install the debug APK, run `set-token.ps1` and paste an HA long-lived token, then `adb install -r` the release APK
   (it keeps the token).
   Release APKs (from GitHub) can't use `run-as`. Instead, open the app once, push the files into its external folder,
   and reopen it; the app moves them into private storage and deletes the pushed copies:
   ```
   adb push config.json /sdcard/Android/data/com.mau.hub.wear/files/config.json
   adb push token.txt /sdcard/Android/data/com.mau.hub.wear/files/token
   adb shell am force-stop com.mau.hub.wear
   ```
   (`token.txt` holds only the token. A pushed `config.json` wins over one built into the APK. The SW3 build,
   `com.mau.hub.wear.sw3`, takes `config.json` the same way; its token stays on the phone helper.)
4. Notifications screen: `adb shell cmd notification allow_listener com.mau.hub.wear/com.mau.hub.wear.Notifs`
5. Open the app once and allow the complication permission (Joint Flip's weather, steps, heart rate).
6. Long-press the watch face to pick **Joint Launcher** or **Joint Flip**; long-press a tile → + → **Accesos**.

## SW3 builds

`wear-legacy` (Sony SmartWatch 3) and `phone-sw3` (its phone helper) read MauHomeAssist's `config.json` from a sibling
checkout of [ha-companion-revamped-public](https://github.com/mauriporte/ha-companion-revamped-public)
(`watch/app/src/main/assets`). See `docs/sw3-ha-relay.md`.
With `assistants` set there, the SW3's home list gets **Hablar**: pick an assistant and talk. The watch records and
sends the audio to the phone, HA turns it into text with that assistant's `pipeline`, and the question goes over the
phone's HA socket; the answer stays on screen (Android Wear 1.5 has no keyboard, so there's no Escribir).
It also gets **PTT** for the first assistant: tap to start and tap to send, or hold to talk and release to send (slide
sideways to cancel, 30 s limit). The phone runs `pttPipeline` (blank = the first assistant's `pipeline`) on to TTS and
plays the spoken answer; the text shows on the watch. The pipeline needs a TTS engine for the answer to be spoken.

`phone-sw3` carries the SW3 APK inside it (Android Wear 1.x packaged install): install or update the phone app, then
in the Wear OS app use Advanced settings → Resync apps, and the watch gets it without Bluetooth adb.

## Screensavers

Two looping projectM visuals, full screen on black, the screen kept on until a tap, Back or 10 minutes. On the
round watch: the sparkle right of the face's logo (or the Salvapantallas tile) and the equalizer left of it. On the
SW3: the top-right and top-left corners.

## License

MIT, see `LICENSE`.
