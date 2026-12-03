# Omnifarious OBDII

An Android app that talks to an ELM327 OBD-II adapter or Arduino MEGA2560 and logs vehicle data together with GPS location. Over time it builds trip statistics and driving-behavior history.

## Panels
- **Gauges**: a customizable mobile-friendly grid of dial or digital gauges. Use **Gauges** to search and toggle individual gauges on or off so only the ones you want are displayed, **Edit** to reorder or switch dial/digital styles, and the column toggle (`1c`/`2c`/`3c`) to adjust layout density. "Show all live values" lists every PID the vehicle reports with one-tap pinning to your dashboard.
- **3D**: an animated isometric pixel-art 2015 Jeep Wrangler JK Sahara driven by live data. Speed and RPM pick parked / idle / driving animations (wheel spin follows tire-corrected speed, idle exhaust follows RPM), steering follows GPS heading, and doors, tailgate, hood, rear glass, headlights, fog lights, brake and reverse lights, blinkers, hazards and wipers follow custom CAN/Arduino PIDs or manual toggles. Paint swatches recolor the body.
- **Stats**: totals for 7 days, 30 days, 90 days or all time: distance, drive time, fuel used, average economy, driving score and idle %. It also shows behavior event counts per 100 mi or km, charts for economy and score per trip, distance per day, time at speed, time at RPM and time of day, and the trip list. Each trip has a detail view with the GPS track colored by speed, event markers, speed/RPM/coolant/fuel/altitude charts, and CSV/GPX export.
- **Diagnostics**: read stored, pending and permanent codes (modes 03/07/0A) with descriptions and history; clear codes (mode 04); readiness monitors (PID 01 and 41); freeze frame (mode 02); vehicle info (mode 09: VIN, CAL ID, CVN, ECU name, in-use performance counters); mode 06 on-board tests, including misfire counts per cylinder; an enhanced mode 22 PID scanner; and a raw terminal.
- **Profiles**: vehicle profiles and adapter setup (Bluetooth classic, BLE).

## What it reads
- Every SAE J1979 mode 01 PID from 0x01 to 0xC8, found by walking the support bitmasks. On CAN vehicles up to 6 PIDs are batched per request.
- Battery voltage (`ATRV`) and multiple ECUs. Headers stay on, so ECM 7E8 and TCM 7E9 responses are kept separate.
- Derived channels: tire-corrected speed, fuel flow, instant and average MPG, range, estimated gear (including 4-Lo detection), manifold vacuum, estimated airflow and power, and longitudinal g.
- Custom/enhanced PIDs per profile: header + command + a formula like `A-40` or `(A*256+B)/4`.

## Default profile: 2015 Jeep Wrangler JK Sahara
3.6L Pentastar V6, W5A580 5-speed auto (3.59/2.19/1.41/1.00/0.83), 3.21 axles, NV241 4-Lo 2.72:1, 255/70R18 (32.1"), 18.6 gal tank (set 22.5 for an Unlimited), CAN 11-bit 500k.
The Pentastar has no MAF sensor, so fuel use is estimated from MAP, IAT and RPM using the profile's volumetric efficiency. If you upgrade tires, update the tire size so speed, distance and MPG stay correct.

## Driving behavior
1 Hz trip samples (GPS + OBD) go into SQLite. Events: hard acceleration (>0.30 g), hard braking (>0.35 g), harsh cornering (>0.40 g lateral from GPS heading), speeding, over-rev, long idle and high coolant. Each trip gets a 0–100 score normalized by distance.

## Build
```
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest # parser / simulator / behavior / sprite tests
```
Builds without a signing key use the standard Android debug key. Official builds are signed with a release key that is **not** in this repository: locally it is read from `local.properties` (`omnifarious.storeFile`, `omnifarious.storePassword`, `omnifarious.keyAlias`, `omnifarious.keyPassword`), and in CI from the repository secrets `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD`.

GitHub Actions (`.github/workflows/build.yml`) builds and tests every push. Pushes to `main` publish a GitHub Release only when the signing secrets are present, so the in-app updater never gets an APK it can't install.

## Jeep sprites
The pixel art is generated and reviewed outside the repo. Only approved batches are copied into `app/src/main/assets/jeep_sprites_iso/`:
```
pip install pillow numpy
python tools/sync_approved_sprites.py --src <image-gen outputs folder containing APPROVED_SAFE/>
```
The script also writes `manifest.json`, including the per-frame body bounce that overlays follow.
