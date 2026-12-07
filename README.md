# Tactical EUD

An off-grid team awareness app for Android. Each person carries a phone paired over
Bluetooth to a small [Meshtastic](https://meshtastic.org) LoRa radio. The radios talk
directly to each other (typically 1 to 5+ miles, more from high ground), so the team can
see each other on a map, chat, share waypoints and send SOS alerts with **no cell
service, no internet and no subscription**.

Built for emergency prep, hiking and hunting.

## Features (v0.1)

- **Offline maps**: USGS Topo, USGS satellite and hybrid. Save an area for offline use at
  home on Wi-Fi, or import your own `.mbtiles` / `.pmtiles` file.
- **Team tracking**: everyone's position on the map with range and bearing, battery,
  last-heard time, and stale markers for anyone not heard from in 10 minutes.
- **Chat** with one-tap quick messages. Interoperates with stock Meshtastic apps.
- **SOS**: long-press to alert the whole team with your position, repeated every minute
  until cancelled. Incoming SOS sounds an alarm notification and shows a red banner.
- **Shared waypoints**: camp, vehicle, water, stand, game, blood trail, hazard, rally, cache.
- **GPX/KML import and export**: property lines, hunting units and routes from onX, Gaia,
  CalTopo or Google Earth.
- **Tools**: compass with a pointer to any teammate or waypoint (true north), position in
  lat/lon, DMS and MGRS, sunrise/sunset and legal shooting light.
- **Drone and signal monitor** (listen-only): picks up drone Remote ID broadcasts (drone
  position, height, speed and the pilot's location) over Bluetooth and Wi-Fi, shares sightings
  with the team over the mesh, warns when an AirTag/SmartTag/Tile seems to be following you,
  and shows how busy the airwaves around you are.
- **Aircraft** (with an ADS-B receiver box such as a Stratux on the phone's Wi-Fi): planes and
  helicopters on the map with altitude above you, and an alert for low aircraft nearby.
- **Ballistics calculator** (Tools → Ballistics): rifle/load profiles (G1/G7), holdover and
  wind hold in MOA/MIL, velocity, energy and a range card. Uses the phone's barometer, GPS
  altitude and the distance/angle to a map target. Fully offline.
- **Night mode**: red-on-black UI to keep your night vision.
- Works on de-Googled phones (no Google Play Services needed).

## Getting the app

Every push builds an APK on GitHub Actions. Open the latest run under
**Actions → Build**, download the `tactical-eud-apk` artifact, unzip it, and install the
APK on each phone (allow "install unknown apps" for your browser or file manager).

## First-time setup (each phone)

1. Set up both radios once with the official Meshtastic app: same **region** (US), and the
   same **primary channel name and key**. A private key keeps strangers off your channel.
2. Open Tactical EUD, allow location, Bluetooth and notifications.
3. **Setup** tab: enter your callsign, tap **Find radios**, pick yours, and enter the PIN shown
   on the radio's screen (123456 for radios without a screen).
4. At home on Wi-Fi: **Map** tab → layers button → **Save this area offline** for each area
   you hunt or hike.

## Project layout

| Module | What it is |
| --- | --- |
| `core/` | Pure Kotlin, no Android. Meshtastic protocol, the EUD message format, team state, geo math, MGRS, sun times, GPX/KML, CoT (ATAK) mapping. Unit tested. |
| `app/` | The Android app: Bluetooth radio link, GPS, foreground service, map and screens. |

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for how it fits together and the path to an ATAK plugin.

**No radios yet?** [docs/DEMO.md](docs/DEMO.md) shows how to run it on a PC with a simulated team.

## Building locally

Needs JDK 17 and the Android SDK (or Android Studio):

```sh
./gradlew :core:test :app:assembleDebug
```
