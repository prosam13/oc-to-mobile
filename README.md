# OC to mobile

**A full AI agent — opencode — right on your phone, and also a client for opencode on your computer.**

This Android app runs the real opencode locally: the same agent, the same tools, the same terminal you get on a desktop, but on your phone. The agent reads and edits files on the device, runs commands and talks to models with your own keys. Everything runs and stays on the phone — no computer, no accounts, no cloud, no telemetry.

If opencode is already running on your computer, you can connect the app to it and work with the same sessions from your phone — the interface is identical.

*Русская версия: [README.ru.md](README.ru.md).*

## What it does

- **Works entirely on the phone** — the agent reads and edits your files, runs commands and does the work. Nothing else to install.
- **Keeps going in the background** — the task continues after you switch apps or lock the screen, and you get a notification when the agent finishes. A separate notification appears when the agent asks for permission.
- **Gives you a terminal** — run commands yourself when you need to.
- **Works with your phone's files** — you choose the working folder, including shared storage.
- **Connects to opencode on your computer** — add the server on the start screen and work with the same sessions.
- **Speaks your language** — the interface is fully localised in Russian as well.

## Installation

1. Download the APK from the [Releases](https://github.com/prosam13-ui/opencode_android/releases/latest) page.
2. Allow installation from this source if Android asks.
3. Open the app and tap "Connect".

| | |
|---|---|
| Android | 9.0 or newer |
| CPU | arm64 (all modern phones) |
| APK size | ~134 MB |
| Free storage | ~1 GB — the app unpacks its components on first launch |

The first launch takes up to a minute; after that everything opens instantly.

**Installation warning.** Android may say the app "was built for an older version of Android", or that it comes from an unknown source. This is expected: the app is not distributed through Google Play. Choose "Install anyway".

**Upgrading from a very old version** may require uninstalling the app first. Uninstalling erases app data — opencode settings and sessions. Back up anything you need beforehand.

## Known limitations

- **arm64 phones only.** The app will not run on devices with a different CPU architecture.
- **Does not share components with Termux** — the app uses its own isolated copy.
- **Battery optimisation.** ROMs like MIUI/HyperOS tend to stop background apps. If tasks get interrupted, allow the app to run in the background and remove its battery restrictions.

## License

The app code is MIT, see `LICENSE`. Third-party components and their licenses are listed in `NOTICES.md`.
