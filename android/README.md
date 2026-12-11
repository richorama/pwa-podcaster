# Podcaster Native for Android

This is the native Android version of Podcaster. It uses Android Media3's
`MediaSessionService` and a `mediaPlayback` foreground service so playback can
continue reliably while the screen is locked.

## Samsung Galaxy S24 installation

1. Open the latest `Podcaster Native` release at
   https://github.com/richorama/pwa-podcaster/releases.
2. Download the `podcaster-native-*.apk` file.
3. Open it from **My Files > Downloads**.
4. If Samsung blocks it, open **Settings > Security and privacy > More security
   settings > Install unknown apps**, select **My Files**, and enable
   **Allow from this source**.
5. If **Auto Blocker** prevents installation, temporarily turn off Auto Blocker
   in **Settings > Security and privacy**, install the APK, then turn it back on.
6. Android may show a Play Protect warning because the APK is not from Play
   Store. Confirm only when the file came from this repository's Releases page.

Future APKs can be installed over the existing app because releases use the
same signing key. Subscriptions from the PWA are not automatically transferred;
add the RSS feeds again in the native app.

To check for updates, tap the update icon in the Podcasts toolbar. If a newer
version is available, open its release page and download the APK. Android will
ask you to approve the installation; updates are not installed silently.

## Samsung battery settings

The app uses Android's supported foreground media service, but Samsung battery
settings can still be made more permissive:

1. **Settings > Apps > Podcaster Native > Battery > Unrestricted**.
2. **Settings > Battery > Background usage limits > Never auto sleeping apps**.
3. Add **Podcaster Native** and make sure it is absent from Sleeping and Deep
   sleeping apps.

## Features

- Add and refresh RSS or Atom podcast feeds directly, without CORS proxies.
- Native Media3 playback with persistent notification and lock-screen controls.
- Resume position, completion tracking, ±30-second seek, and variable speed.
- Resumable foreground episode downloads for offline playback.
- Automatic feed refresh and auto-download of up to three new episodes.
- Local SQLite storage; no account or backend required.

## Developer build

Requirements: JDK 17 and Android SDK 36.

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```
