# Try Tactical EUD on a PC (no radios needed)

The app runs in the free Android emulator that comes with Android Studio. Demo mode adds
pretend teammates so you can see the map, team list, chat and SOS working.

## 1. Install the emulator (one time, ~15 minutes)

1. Install **Android Studio** from <https://developer.android.com/studio> (Windows, Mac or Linux).
   Accept the defaults; it downloads the Android SDK and emulator.
2. On the welcome screen open **More Actions → Virtual Device Manager**.
3. Click **+** (Create device) → pick **Pixel 8** → Next → pick the **API 35** system image
   (download it if asked) → Finish.
4. Press the ▶ play button next to the new device. A phone appears on screen.

## 2. Install the app

1. On GitHub open **Actions → Build**, click the newest green run, and download the
   **tactical-eud-apk** artifact at the bottom. Unzip it.
2. Drag `app-debug.apk` onto the emulator window. It installs in a few seconds.

## 3. Run the demo

1. Open **Tactical EUD** in the emulator and allow the permissions.
2. **Setup** tab: type a callsign and tap Save, then turn on **Demo mode**.
3. Optional, give the emulator a GPS position: click **⋯** on the emulator's side bar →
   **Location** → search for a place (e.g. your hunting area) → **Set location**.
   Without one, the demo puts you in Rocky Mountain National Park.
4. Things to try:
   - **Map**: Bravo walks a loop around you, Charlie sits in a stand, Delta (purple) is a plain
     Meshtastic radio. Tap a marker for range/bearing, then **Navigate**.
   - Layers button → switch to **USGS Satellite**, or **Save this area offline**.
   - **+ pin** button drops a shared waypoint at the crosshair.
   - **Chat**: send a message; it shows "delivered" and Bravo answers.
   - **Setup → Charlie sends SOS**: alarm notification, red banner, red marker.
   - **SOS** button: long-press to send your own; tap it again to cancel.
   - **Detect**: a pretend drone circles south-east of you (orange triangle on the map, with a
     dashed line to its pilot's X). After a few seconds you also get a "possible tracker
     following you" warning from a simulated AirTag.
   - **Aircraft** (Detect tab and map): a small plane crossing, a medical helicopter circling
     low nearby (red, with a "low aircraft" alert) and an airliner at 36,000 ft, as if an
     ADS-B receiver box were connected.
   - **Tools**: compass pointer to your target, MGRS, legal shooting light.
   - **Tools → Ballistics**: pick an example rifle (e.g. 6.5 Creedmoor), type a range or tap
     "Use distance to ..." after choosing a target, set the wind, and read the hold and range card.
   - **Setup → Night mode** for the red UI.

Turning demo mode off removes the pretend team. The compass needs a real phone's sensors.
