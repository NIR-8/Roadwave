# Roadwave

**See the Road. Find Your Way.**

Smarter signals. Better journeys.


Android app: a WebView UI (`app/src/main/assets/signalfinder/index.html`) with native helpers in Kotlin.

- `MainActivity.kt` – WebView host and JS bridge
- `DriveService.kt` – foreground GPS service (adaptive rate)
- `TileCache.kt` – on-device map tile cache (120 MB, 30 days)
- `SignalReader.kt` / `WifiReader.kt` – cellular and Wi-Fi signal readers
- `Speech.kt` – text-to-speech queue

Build: push to `main` or run **Build RoadWave APK** in GitHub Actions. Set the repository variable `RW_DB_URL` for friend sharing.

## Rider features
- Crash alert (off by default): hard impact while moving, then no movement. 30 s countdown, then alerts friends in your group and opens Share.
- Network lost / back alerts, fuel reminder (own odometer, "Just filled up" resets it).
- Friends who crash show a warning on every member's screen.

## Developer tools
- `node tests/check.js` – parses every inline script and tests the motion tracker (runs in CI before each build).
- Radio tab > Rider safety & tools > **Share diagnostics** – version, device, GPS state and the last 15 script errors.
- **Test crash alert** previews the countdown screen without an impact.
