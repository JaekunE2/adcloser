# Ad Auto-Close (AdCloser)

한국어 README: [README.ko.md](README.ko.md)

An Android accessibility app that **automatically taps the close (X) / skip buttons of reward and interstitial ads in the background** so you don't have to. It uses no network, collects and transmits no data, and does everything on-device.

> ⚠️ This is a personal utility. Because it uses the accessibility service to auto-operate other apps' ads, it does not fit Google Play policy, so it is distributed **only as a direct APK install (sideload)**. It has no affiliation with, and is not endorsed by, any ad network or app.

## What it does

- **Auto-taps close buttons** — recognizes and presses real close buttons labeled `close / skip / dismiss / 닫기 / 건너뛰기 / don't show again`, and similar.
- **Closes with a real touch** — for playable/WebView ads that ignore accessibility clicks, it closes the X with a coordinate gesture (a real finger touch).
- **Avoids fake Xs** — ignores decoy X marks drawn inside the ad image and waits for the native close button to appear.
- **Optional auto-advance for interaction ads** — ads that require a swipe/tap to proceed are advanced from a safe zone in the center of the screen. (Edge CTAs, banners, and info (i) buttons are left untouched.)
- **Never presses install/reward/download buttons** — avoids ad clicks and fraudulent installs.
- **Recent-close log and toggles** — the app screen shows the current status and a history, with per-feature toggles.
- **Ad malfunction report** — lets you report ads that won't close, mis-taps, or app misbehavior, with a screenshot/video attached. **Nothing is sent to a server** — the report leaves only through the email app configured on your device or a share app you choose (see "Reporting a problem").

## How the accessibility service works

The accessibility service **only reads the on-screen UI** to locate and press close buttons. Concretely it:

1. Watches window/content-change events to inspect the current view hierarchy.
2. Matches nodes against a close-label list and a geometry heuristic (small controls near the corners/top), while skipping install/reward/CTA buttons.
3. Presses a match either via the accessibility click action or, when that is ignored, via a dispatched tap/swipe gesture at the node's coordinates.

It does not log keystrokes, store input, transmit anything, or communicate externally. The only labeled logs it emits use the logcat tag **`ADCLOSER`** so you can inspect its behavior with `adb logcat -s ADCLOSER`.

## Install

1. Download the latest `app-release.apk` to your phone from [Releases](../../releases).
2. Allow "install from unknown sources" when prompted.
3. Open the app, tap **"Open accessibility settings"**, and enable **Ad Auto-Close** in the list.
4. That's it. From then on, ads are closed automatically in the background.

## Toggles

| Toggle | Default | Description |
|---|---|---|
| Service ON/OFF | ON | Master switch for auto-close |
| Auto-advance interaction ads | ON | Advances swipe/tap-gated ads from the center (touches ad content, so turn OFF if unwanted) |
| Aggressive mode | OFF | Also taps unlabeled corner-X images (higher chance of a mis-tap) |

## Reporting a problem

If an ad won't close, something that isn't an ad gets tapped, or the app misbehaves, tap **"⚠ Report ad malfunction"** on the app's main screen.

1. Enter a **recipient email** once — it is stored **on this device only** and is not baked into the app or source anywhere (no specific email ships in the public APK).
2. Choose a problem type and write a description.
3. Take a **screenshot or screen recording** first, then **attach** it (images/videos only, up to 5 files, 50 MB each).
4. Tap **"Send by email"** or **"Share to another app"** to hand the report to your chosen mail/share app.

The report contains only: app version, device model, Android version, accessibility on/off, the last ad's package/flags, and a recent-close history (package names). **It does not include personal data (accounts, contacts, screen contents, or anything you typed), and you can review and edit everything on screen before sending.**

### Security design of the report feature

The report feature is deliberately built to be **resilient to malicious input** from the ad apps it observes:

- **There is no receiving server.** The report is never uploaded over HTTP anywhere; it is handed off only through an Android share/mail intent. With no server, there is simply **no server-side attack surface** for "weird data transmission" or malicious-payload injection.
- **No internet permission was added.** Even with the report feature, the app still has zero network permissions (the actual sending is done by the app you pick, under its own permissions).
- **Outgoing text is sanitized** — control characters and newlines are stripped and the length is capped. This blocks a malicious label planted by an ad app from injecting a newline into the mail subject header (header injection).
- **Attachments are taken only through the system file picker (SAF)**, and the app does not open or parse the file bytes (no execution, no deserialization). The image/video MIME type, count, and size are validated and anything unexpected is discarded.

## Privacy / permissions

- **No internet permission.** No server communication, analytics, or ad SDK. (The report feature, too, works without a server — only via a mail/share app.)
- The only special permission is the **accessibility service**, used solely to read the screen UI and tap close buttons.
- All settings, logs, and the report recipient email are stored **on the device only** (SharedPreferences).
- The only labeled diagnostic output is the logcat tag **`ADCLOSER`**; nothing leaves the device.

## Build from source

- JDK 17+, Android SDK (API 34), Gradle 8.x
- Set `sdk.dir=<Android SDK path>` in `local.properties`
- Debug: `gradle :app:assembleDebug`
- Release signing: place a `keystore.properties` (`storeFile/storePassword/keyAlias/keyPassword`) at the repo root and run `gradle :app:assembleRelease`

(It does not use AndroidX, so it has almost no dependencies.)

## License

MIT — see [LICENSE](LICENSE).
