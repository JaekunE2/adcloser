<div align="center">

<img src="assets/icon.png" width="112" alt="Ad Auto-Close icon" />

# Ad Auto-Close (AdCloser)

**Automatically taps the close (X) / skip buttons of reward and interstitial ads in the background — so you don't have to.**

한국어 README: [README.ko.md](README.ko.md)

</div>

> ⚠️ Personal utility. Because it uses the accessibility service to auto-operate other apps' ads, it does not fit Google Play policy and is distributed **only as a direct APK (sideload)**. It is not affiliated with or endorsed by any ad network or app.

## Screenshots

| Home | Report a problem | Diagnostics & send |
|:---:|:---:|:---:|
| <img src="assets/screen_main.png" width="230"/> | <img src="assets/screen_report.png" width="230"/> | <img src="assets/screen_report_diag.png" width="230"/> |

<sub>English UI (the app switches to Korean automatically on Korean devices). The device model in the diagnostics preview is blurred in this screenshot only.</sub>

### See it in action

| Corner ✕ close | Full-screen video ad | Behavioral (spin) ad |
|:--:|:--:|:--:|
| <img src="assets/adclose_demo.gif" width="220" alt="AdCloser auto-closing a real ad via its corner X" /> | <img src="assets/demo_video_close.gif" width="220" alt="AdCloser closing a full-screen video ad via its Close button" /> | <img src="assets/demo_behavioral.gif" width="220" alt="AdCloser auto-advancing a behavioral spin-wheel ad" /> |
| A corner **✕** is tapped to close the ad. | A video ad's labeled **Close** is pressed. | A swipe/tap "spin" ad is **advanced for you**. |

<sub>Real ads caught in reward apps, handled by the accessibility service. The ad content is blurred for privacy — only the close button it taps is left visible (the behavioral ad is lightly blurred so the wheel is still recognizable).</sub>

## What it does

- **Auto-taps close buttons** — recognizes and presses real close buttons labeled `close / skip / dismiss / 닫기 / 건너뛰기 / don't show again`, and similar.
- **Closes with a real touch** — for playable/WebView ads that ignore accessibility clicks, it closes the X with a coordinate gesture (a real finger touch).
- **Avoids fake Xs** — ignores decoy X marks drawn inside the ad image and waits for the native close button to appear.
- **Optional auto-advance for interaction ads** — ads that require a swipe/tap to proceed are advanced from a safe zone in the center. (Edge CTAs, banners, and info (i) buttons are left untouched.)
- **Never presses install / reward / download buttons** — avoids ad clicks and fraudulent installs.
- **Recent-close log and per-feature toggles** on the home screen.
- **Ad malfunction report** — report ads that won't close, mis-taps, or app misbehavior, with a screenshot attached. The report is sent securely to the developer; see [Reporting a problem](#reporting-a-problem).
- **Update check** — checks the public GitHub Releases for a newer version and shows a one-tap banner that opens the release page. No token, no personal data — only the device IP reaches GitHub, same as opening the page in a browser.

## How the accessibility service works

The service **only reads the on-screen UI** to find and press close buttons. It:

1. Watches window/content-change events to inspect the current view hierarchy.
2. Matches nodes against a close-label list and a geometry heuristic (small controls near the corners/top), while skipping install/reward/CTA buttons.
3. Presses a match via the accessibility click action or, when that is ignored, via a dispatched tap/swipe gesture at the node's coordinates.

It does not log keystrokes or store input. Its only labeled logs use the logcat tag **`ADCLOSER`**, so you can inspect behavior with `adb logcat -s ADCLOSER`.

## Install & setup

The real end-to-end order most people need (confirmed on a current Samsung device):

1. **Pause Google Play Protect first**, so the install isn't blocked: **Play Store → your profile → Play Protect → ⚙ → "Scan apps with Play Protect" → OFF.** ([why](#why-play-protect-and-restricted-settings-get-in-the-way))
2. On your phone, open [**Releases**](../../releases) and download the latest `adcloser-vX.Y.apk`.
3. Tap the APK and install it. Allow **"install unknown apps"** for your browser/file manager if asked.
   - **If you see "Potentially harmful app detected / 잠재적으로 유해한 앱이 감지됨"** (a red/full-screen Play Protect block on recent Android): this is expected for this app — see [why](#why-play-protect-and-restricted-settings-get-in-the-way). Tap **More details / 자세히 보기**, then **"Install without scanning" / "그래도 설치"** (sometimes shown as **Install anyway**). If the dialog only offers *OK* with no install option, go back to step 1 and make sure **Play Protect scanning is turned OFF first** — the newest Play Protect hides the "install anyway" path until scanning is disabled.
4. Open the app and tap **"Open accessibility settings (turn the service on)"** — it jumps straight to the right page.
5. If the toggle is **greyed out as a "Restricted setting"** (Android 13+): go to **Settings → Apps → Ad Auto-Close → ⋮ (top-right) → "Allow restricted settings,"** then come back.
6. Turn **Ad Auto-Close** on. The home screen shows **● Accessibility service: ON** when it's working.
7. Re-enable Play Protect if you turned it off.

Steps 2–5 on the phone — allowing the install (your device's system screens appear in your phone's language; the callouts are in English):

<img src="assets/setup_install.png" width="620" alt="Install permission steps" />

**If Play Protect full-screen-blocks it ("Potentially harmful app detected / 잠재적으로 유해한 앱")** — this is expected (an accessibility auto-tapper installed outside the Play Store), and the app is safe (open source, no internet except the opt-in report). Open it anyway:

<img src="assets/setup_playprotect.png" width="760" alt="Play Protect block: open anyway and allow restricted settings" />

Steps 4–6 on the phone — turning the service on:

<img src="assets/setup_accessibility.png" width="760" alt="Accessibility setup steps" />

> Prefer adb? `adb install -r -g adcloser-vX.Y.apk` skips the Play Protect install prompt. You still do steps 4–6 on the phone by hand — accessibility can't be enabled over adb on Android 13+ (see below).

### Why Play Protect and "Restricted settings" get in the way

Both are Android's defenses against the exact capability this app needs: a **sideloaded app that drives the screen through the accessibility service** looks identical to how real malware behaves. So Play Protect warns on install, and Android locks the accessibility toggle behind **"Allow restricted settings."** For this app it is a **false positive** — the code is open-source here, it only closes ads on-device, and it sends nothing except a report you tap to send. (This is also why accessibility cannot be force-enabled via adb and must be turned on once by hand.)

**About the "Potentially harmful app detected / 잠재적으로 유해한 앱이 감지됨" screen (recent Android):** On Android 14+ Play Protect no longer shows a mild "unverified developer" notice — it classifies *any* unknown app that requests the **accessibility service** as **potentially harmful** and shows a stern full-screen block, because accessibility is the permission real banking-trojan malware abuses. It is flagging the **capability**, not anything actually malicious in this app. That is why pausing Play Protect scanning **before** installing (step 1) is the reliable path: once scanning is off, the block becomes a simple "install anyway." You can re-enable Play Protect right after (step 7) — it won't uninstall an app that's already installed, it only gates new installs.

> Why accessibility at all: to find an ad's close/X button the app has to read the on-screen UI and tap it. No other Android API can do that across other apps.

## Toggles

| Toggle | Default | Description |
|---|---|---|
| Service ON/OFF | ON | Master switch for auto-close |
| Auto-advance interaction ads | ON | Advances swipe/tap-gated ads from the center (touches ad content, so turn OFF if unwanted) |
| Auto-tap "Visit Google Play" on a stuck reward ad | ON | Taps only the visit button, never Install |
| Aggressive mode | OFF | Also taps unlabeled corner-X images (higher chance of a mis-tap) |

## Reporting a problem

If an ad won't close, something that isn't an ad gets tapped, or the app misbehaves, tap **"⚠ Report an ad problem"** on the home screen, then:

1. (Optional) enter a **reply contact** — stored on your device only, included in the report just so the developer can reply.
2. Pick a **problem type** and describe what happened.
3. Optionally **attach a screenshot** (take it first). One image is sent with the report; for a **video**, use **"Share with another app."**
4. Tap **"Send report."**

**How it reaches the developer:** the app reads the current relay address from a fixed pointer, then **POSTs the report over HTTPS** to a small relay, which **creates a GitHub issue** and immediately forgets it. **Nothing about your report is stored on the relay** — the issue and any screenshot live only on GitHub. The report contains only: app version, device model, Android version, accessibility on/off, the last ad's package/flags, and a short recent-close history. **No accounts, contacts, screen contents, or anything you typed is included, and you can review everything on screen before sending.**

### Security design of the report feature

Built to be **resilient to malicious input** from the ad apps it observes, and to **keep no secrets in the app**:

- **The app holds no secret keys or tokens.** The GitHub credential lives only on the relay server, never in the APK. The shared key the app does send is only a lightweight speed-bump; the real defense is the server's rate-limiting and validation.
- **Stateless relay.** The relay keeps no report data at all (only short-lived, in-memory rate-limit counters). Reports become GitHub issues and nothing else.
- **Outgoing text is sanitized** (control characters/newlines stripped, length capped), and the server re-sanitizes everything, so a malicious label planted by an ad app cannot inject anything.
- **Attachments only through the system picker (SAF).** The app never executes or deserializes file bytes; one image is validated by MIME, size, and magic bytes (PNG/JPEG/WebP) on both ends.
- **Server hardening:** HTTPS only, per-IP and global rate limits, strict body/image size caps, and a locked-down systemd sandbox.

The relay's source is in [`report-proxy/`](report-proxy/) — it contains no secrets (`.env` is git-ignored; only `.env.example` ships).

## Privacy / permissions

- **Internet** is used **only** to send a report you tap to send (and to read the relay's address). There is **no analytics and no ad SDK**, and the app never sends anything on its own.
- The only special capability is the **accessibility service**, used solely to read the screen UI and tap close buttons.
- All settings, logs, and the optional reply contact are stored **on the device only** (SharedPreferences).
- The only labeled diagnostic output is the logcat tag **`ADCLOSER`**.

## Build from source

- JDK 17+, Android SDK (API 34), Gradle 8.x
- Set `sdk.dir=<Android SDK path>` in `local.properties`
- Debug: `gradle :app:assembleDebug`
- Release signing: place a `keystore.properties` (`storeFile/storePassword/keyAlias/keyPassword`) at the repo root and run `gradle :app:assembleRelease`

(No AndroidX, so almost no dependencies.)

## License

MIT — see [LICENSE](LICENSE).
