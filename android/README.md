# Android offline build

This directory turns the v1.6.0 web app into a self-contained Android app: a
single `MainActivity` WebView with every asset packed into the APK. It is a
separate build from the Cloudflare Worker, Tauri desktop app, and Docker
Self-hosting. No server is bundled or contacted.

This whole repository is an **unofficial offline Android port** of
Oyama's HRT Tracker; see the [root README](../README.md). The APK from this
directory is also committed at
[`apk/Oyama-HRT-Tracker-1.6.0-offline.apk`](../apk/Oyama-HRT-Tracker-1.6.0-offline.apk).

## What the offline build keeps

- All local records: doses, plans, supplies, lab results, weight, model
  settings, calibration history
- Local medication reminders in the Plan page: per-medicine times, Android
  notifications, no server, restored after reboot
- The pharmacokinetic models, calibration methods, what-if/forecast pages
- Settings, language/appearance, guides, credits, onboarding
- File import and export (Settings → Data): JSON merge import, complete-backup
  replace, JSON/CSV export, PDF report, image saving, and `.ics` calendar export
- Nine interface languages
- The app's own light/dark theme, with the Android system bars following it

## What is removed in the offline build

The server-backed UI is not reachable and every `/api/*` request is answered by
the local shell with a 404.

- Account creation and sign-in, passkeys, TOTP, sessions, password/profile
  changes, account deletion
- Cloud backup, cloud sync, encryption-key rotation
- Server-hosted share links (local image/PDF/JSON export remains)
- HRT terminal pairing (`hrt-tool` / `hrt/1`), F2F cohorts, admin,
  transparency, funding vote/donations, site notices
- Service worker/PWA caching (the APK's assets are the source of truth)

Local file export/import replaces the former cloud backup path. The UI hides
the removed entries (`src/utils/offlineApp.ts` detects the Android bridge and
`src/hooks/useAppNavigation.ts` refuses the server-only views).
`src/contexts/AuthContext.tsx` also ignores and clears any stale auth token in
the offline build, so no account namespace or cloud sync can activate.

## Data and privacy

- Records live in the WebView's `localStorage` under the fixed virtual origin
  `https://appassets.androidplatform.net`. Updating the APK with the same
  package name and signing key keeps the data.
- Uninstalling the app clears it. Use Settings → Data → Export for a JSON file
  if the data matters.
- `android:allowBackup="false"` keeps Android's cloud backup from copying the
  health records.
- The app declares `INTERNET` because WebView wants it, but
  `MainActivity` intercepts every request: only its own bundled assets are
  served, other hosts get 403, and `/api/*` gets 404. External links open in
  the system browser instead of inside the WebView.
- Files produced by the web app (Blob downloads) are handed to the Android
  bridge and saved in `Downloads/Oyama HRT Tracker` on Android 10+; on older
  Android they go to the app's external Downloads folder.
- Imports use the system file picker (`onShowFileChooser`).

## Build

Prerequisites: Node 24, Android SDK platform 34 and build-tools 35, JDK 17,
native `aapt2`/`zipalign` (this workspace uses the Debian arm64 ones under
`/usr/bin`), and an existing `node_modules`.

```bash
cd ..                    # repository root
./node_modules/.bin/tsc --noEmit
HRT_OFFLINE_BUILD=1 npm run build   # no VitePWA service worker
cd android
./build.sh
```

`build.sh` packages `dist/`, drops the service worker, compiles the manifest/
resources/Java, dexes, zipaligns and signs. It writes:

- `out/Oyama-HRT-Tracker-1.6.0-offline.2.apk`
- `out/verify.txt` and `out/BUILD-INFO.txt` (SHA-256 and certificate info)
- `keystore/offline-release.jks` and `keystore/password.txt` on first run

Keep the keystore and its password: Android only installs an update over an
existing app when the package name and signing certificate match. The key here
is local and self-signed; this build is not distributed through a store.

If you do not have a finished `dist/`, run:

```bash
REBUILD_WEB=1 ./build.sh
```

The `REBUILD_WEB` path sets `HRT_OFFLINE_BUILD=1` for you. The web build's
service-worker generation is skipped: it needs extra memory and would only
cache shell assets that the APK already owns.

## App details

- Package: `com.smirnovayama.hrttracker.offline`
- Label: `Oyama's HRT Tracker Offline`
- Version: `1.6.0-offline.2` (versionCode 1601)
- minSdk 26 (Android 8), targetSdk 34
- One activity, one WebView, no third-party libraries
- `configChanges` keeps the WebView alive across rotation and keyboard changes
- Notifications: `POST_NOTIFICATIONS`; local alarms use `AlarmManager` and are
  restored after boot or an APK update. When exact-alarm access is not granted
  the scheduler falls back to `setAndAllowWhileIdle` (may fire a few minutes late).

## Testing notes

`android/build.sh` verifies the APK signature with `apksigner verify`. The web
UI can be smoke-tested in headless Chromium with an injected
`window.AndroidOffline` stub:

```bash
CHROME_BIN=/path/to/chrome-headless-shell node smoke-test.mjs
```

The script serves `dist/` with the same CSP as `MainActivity`, seeds an English
profile, and checks: the app mounts without any `/api` or external request;
the account, support and transparency entries are absent; a complete-backup
JSON file chosen through `<input type=file>` imports and survives a reload;
Blob downloads reach `AndroidOffline.saveBase64`; `window.open` reaches
`AndroidOffline.openExternal`; and theme colour changes reach the system-bar
hook. The test does not replace a physical-device install check.
