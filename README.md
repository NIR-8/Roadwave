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

## Android signing and release status

Automatic GitHub Release publication is temporarily paused. The current signing keystore is tracked in this public repository and must be treated as compromised. Existing releases remain available, but new APKs must not be distributed until a package-preserving signing-lineage rotation has been tested on physical devices. Do not replace the keystore or change the application ID as a quick fix; either can prevent existing installations from updating.

## Rider features
- Crash alert (off by default): hard impact while moving, then no movement. 30 s countdown, then alerts friends in your group and opens Share.
- Network lost / back alerts, fuel reminder (own odometer, "Just filled up" resets it).
- Friends who crash show a warning on every member's screen.

## Developer tools
- `node tests/check.js` – parses every inline script and tests the motion tracker (runs in CI before each build).
- Radio tab > Rider safety & tools > **Share diagnostics** – version, device, GPS state and the last 15 script errors.
- **Test crash alert** previews the countdown screen without an impact.
