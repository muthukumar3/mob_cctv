# old-phone-cctv

Turn an old Android phone into a simple security camera. It records day and night with the screen off, deletes the
oldest clips when the phone fills up, and can send every clip to your own private Telegram channel.

There is no account, no advertising and no server to run. The app is about 50 KB and uses no outside libraries.

## What it does

- Records video and sound in short clips, with the camera name, date and time on the picture
- Saves space: full rate when something moves, one picture per second when nothing does, nothing when the view is black
- Starts by itself after the phone restarts
- Uploads clips to Telegram when there is internet, then deletes them from the phone once Telegram has confirmed them
- Makes quiet and deep voices easier to hear
- Plays recordings in the app

## Tested phones

| Phone | Android | Result |
|---|---|---|
| Honor 9N (LLD-AL20) | 9 (EMUI 9.1) | Works |

It needs Android 9 or newer, but **only Android 9 has been tested**. Newer versions limit using the camera from the
background, so starting after a restart may not work there. Reports for other phones are welcome.

## Install

1. Download the APK from the Releases page, or build it yourself (see below).
2. Open it on the phone and allow installing from this source.
3. Open **CCTV**, tap **Start recording** and allow the camera, storage and microphone.
4. Tap **Allow running in the background** if the button is shown.
5. Restart the phone once and check that recording starts by itself.

Some makers stop apps in the background. On Huawei and Honor, open **Settings > Battery > App launch**, turn off automatic
management for CCTV and allow all three options. Other makers have similar settings.

Clips are in the `CCTV` folder of the phone's storage, sorted by day.

## Send clips to Telegram

1. In Telegram, message **@BotFather**, send `/newbot` and follow the steps to get a token.
2. Create a **private channel** and add the bot as an **admin** that can post messages.
3. Post a new message in the channel.
4. In the app, open **Settings**, enter the token, tap **Find my channel** and choose it.

Good to know:

- A clip is deleted from the phone only after Telegram confirms a file of the same size. After that, Telegram has the only
  copy.
- If the phone runs low on space, the oldest clips are deleted **even if they have not been uploaded**.
- Clips you delete yourself are not uploaded.
- **Stop recording** does not stop uploads.
- Channels are not end-to-end encrypted. Telegram stores the videos on its servers.
- Anyone who has the bot token can post as your bot. Keep it private. The app keeps it in its own storage.

With the standard settings, expect about 1.8 GB a day when nothing moves and up to about 14 GB a day when something always
does. Check your data plan before using a SIM.

## Settings

Tap a line to change it.

| Setting | Choices (standard in bold) |
|---|---|
| Camera name | any text, or empty for none |
| Camera | **back**, front |
| Video size | **1080p**, 720p, 480p |
| Picture quality | smaller files, **normal**, best |
| Pictures per second when something moves | 5, **10**, 15 |
| Turn picture upside down | on, **off** |
| Clip length | 1, **2**, 5 minutes |
| Show camera name / date and time | **on**, off |
| Record sound / make voices clearer | **on**, off |
| Save space when nothing moves | **on**, off |
| Movement sensitivity | low, **normal**, high |
| Stay at full rate after movement | 5, **10**, 30, 60 seconds |
| Pause when the view is black | **on**, off |
| Check for light every | 5, **15**, 30, 60 seconds |
| Delete oldest clips when free space is below | 1, 2, **5**, 10 GB |
| Record again after a restart, even if it was stopped | on, **off** |
| Upload only on Wi-Fi | on, **off** |

The picture is recorded in landscape, so mount the phone sideways. A clip may end early so that it stays under Telegram's
50 MB limit for bots.

## Please use it responsibly

- **Tell people they are being recorded.** The law on recording video, and especially sound, differs from place to place. You
  are responsible for following it.
- The app always shows a notification while it runs. It is not meant for hidden recording.
- An old phone is not a professional security system. Clips can be lost through a power cut, a full phone or lost internet.
- **Heat and battery:** a phone that is always charging gets warm, and old batteries can swell. Keep it ventilated and out of
  the sun, and stop using it if the back lifts or bulges.

## Build

You need a JDK (11 or newer), `zip`, and the Android SDK build-tools and one platform (34 or newer).

```
./test.sh     # checks for movement, darkness and voice processing
./build.sh    # makes cctv.apk
```

Set `ANDROID_HOME` if the SDK is not in `~/Android/Sdk`. Without your own key the APK is signed with a new test key. To sign
with your own, set `CCTV_KEYSTORE`, `CCTV_KEY_ALIAS` and `CCTV_KEYSTORE_PASS`. Keep the key: Android only accepts updates
signed with the same one.

## How it is put together

| File | Job |
|---|---|
| `RecorderService` | Runs the camera, switches between modes, writes clips, frees space |
| `Scene` | Decides whether something moves and whether the view is black |
| `LightCheck` | Looks for light now and then while the camera is off |
| `Stamper` | Draws the name, date and time on the picture |
| `Sound`, `Voice` | Record and clean up sound |
| `Uploader`, `Telegram` | Send clips and connect the channel |
| `Settings` | Every setting and its standard value |

## Licence

[MIT](LICENSE)
