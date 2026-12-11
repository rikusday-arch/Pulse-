# Pulse

<img src="docs/icon.png" width="128" alt="Pulse icon">

**A Dynamic Island for any Android phone.**

Pulse turns the area around your front camera into a living black island that shows what is happening on your phone right now: your music, calls, timers, downloads, workouts, directions, charging and more. It is built from scratch, with springy animations and a liquid-glass feel.

## Requirements

- Android 13 or newer
- Works on any phone. It finds your front camera automatically (punch-hole, notch or none).
- Wireless PowerShare and Galaxy Buds / Watch alerts need a Samsung phone.

## Download

**[⬇ Download Pulse (APK)](https://github.com/rikusday-arch/Pulse-/raw/main/download/Pulse.apk)**  · latest: **4.0.1**

Open the file on your phone and install it. You may need to allow "Install unknown apps" for your browser or file manager. New versions install over the old one and keep your settings. Pulse tells you in the app when an update is available.

## What it shows

| Activity | In the island |
|---|---|
| Music | Album art, a waveform that follows the beat, play/pause, skip, scrubber |
| Calls | Incoming and active calls |
| Timers, stopwatch & alarms | Live countdown with a draining ring; ringing alarms with Snooze / Dismiss |
| Charging | Wired battery with a moving sheen, or wireless ripples, until unplugged |
| Wireless PowerShare | Energy flowing out while you charge Buds, a watch or a phone |
| Downloads & installs | App icon, live progress bar and %, a tick when done |
| Workouts | A different animation for every sport (run, walk, bike, swim, hike, weights, yoga, rowing, elliptical…) |
| Navigation | Turn arrow, distance to the turn, time left and arrival |
| Rides & deliveries | Uber, Bolt, Uber Eats and more |
| Payments | Samsung Wallet, Google Wallet and banking apps |
| Washer & appliances | Time remaining |
| Privacy | Green dot = camera in use, orange dot = microphone in use |
| System | Airplane mode, silent / vibrate, Do Not Disturb, power saving, Bluetooth, Buds battery, internet lost, overheating, Smart View, lock & unlock |

## Gestures

- **Tap** an activity to open it. **Tap anywhere else** to close it again.
- **Hold** an activity to open its app.
- **Swipe up** on an activity to tuck it into the camera. Tap the camera to bring it back.
- When two activities are showing, **swipe the bubble** to swap them.

## Setup

Open Pulse and follow the setup steps:

1. **Notification access**: lets Pulse see your live activities.
2. **Accessibility**: draws the island around the camera. Pulse does not read what is on your screen.
3. **Unrestricted battery**: stops your phone from putting Pulse to sleep.

Optional: allow the **audio permission** for the beat-synced waveform. Pulse listens to the music that is *playing*, never the microphone.

## Privacy

Pulse works entirely on your phone: no accounts, no analytics, and nothing about you is ever sent anywhere. Its only internet use is checking this GitHub page for a newer version (`update.json`).

## Known limits

- Always On Display screens don't show other apps' windows, so the island isn't visible on AOD.
- Some clock apps (like Samsung Clock) don't always share their timer data with other apps.
- Some phone makers aggressively close background apps. Set Pulse's battery use to "Unrestricted".

## What's new

**4.0.1**: This update contains bug fixes.

## Ideas & bugs

Email **Rikusday@gmail.com**, or use **Ideas & bugs** in the app's Settings tab.

## Building from source

Pulse uses only the Android framework and the Kotlin standard library (no AndroidX, no Compose).

- **Android Studio / Gradle:** open the project and run `assembleRelease`, or use the included GitHub Actions workflow.
- **Without Gradle:** `build.sh` builds with aapt2, kotlinc 1.9, dx and uber-apk-signer. Set `TC` to a folder with those tools.

The package ID is still `com.day.auraglass` (the project's first name), so new versions install over old ones.

## License

[MIT](LICENSE) © 2026 Rikus Day
