# Architecture

```
 Phone A (Tactical EUD)                                   Phone B (Tactical EUD)
 ┌───────────────────────────┐                            ┌───────────────────────────┐
 │ UI (Compose + MapLibre)   │                            │                           │
 │ EudRepository (state)     │                            │          same             │
 │ EudService (foreground)   │                            │                           │
 │ MeshtasticBle  ◄──BLE──┐  │                            │  ┌──BLE──► MeshtasticBle  │
 └────────────────────────┼──┘                            └──┼────────────────────────┘
                   Meshtastic radio  ◄─── LoRa mesh ───►  Meshtastic radio
```

## Radio link

The app speaks the [Meshtastic phone API](https://meshtastic.org/docs/development/device/client-api/)
over Bluetooth LE directly, so the official Meshtastic app is not needed day to day:

- write `ToRadio` protobufs to the TORADIO characteristic,
- read `FromRadio` protobufs from FROMRADIO until it returns empty,
- re-read whenever FROMNUM notifies.

Only the handful of protobuf fields we need are encoded by hand (`core/proto`, `core/mesh`),
which avoids code generation and keeps the app small.

## What goes over the air

| Data | Meshtastic port | Why |
| --- | --- | --- |
| Chat | `TEXT_MESSAGE_APP` (1) | Stock Meshtastic users can read and reply |
| Position, waypoints, SOS, SOS cancel, sync request | `PRIVATE_APP` (256) | Our own compact format (`core/wire/EudMessage.kt`) |
| Positions of plain Meshtastic nodes | `POSITION_APP` (3), node DB | Shown on the map as purple markers |

EUD messages are a 2-byte header (magic `0xE7`, version) plus a protobuf envelope.
A full position report is about 30 bytes, well under LoRa's ~230 byte limit, so it uses
little airtime. New fields can be added later without breaking older app versions.

## State

All radio input flows through `TeamState.reduce()` in `core`, a pure function that returns
the new state plus side effects (SOS alarm, chat notification, sync reply). That makes the
logic unit-testable and reusable outside Android.

## Path to an ATAK plugin (option B)

`core` has no Android dependencies on purpose. An ATAK plugin would:

1. depend on `core` unchanged,
2. reuse `MeshtasticBle` (or ATAK's own Meshtastic plugin) for transport,
3. use `core/tak/CotMapper.kt` to turn our team members and waypoints into Cursor-on-Target
   events that ATAK draws natively.

So ATAK users and Tactical EUD users could share one mesh.

## Known limits (v0.1)

- Messages sent while the radio is disconnected are kept locally but not re-sent later.
- Imported map files must be raster tiles (vector MBTiles need a style; planned).
- Not yet tested on real radios: first field test will likely need tuning of Bluetooth
  reconnect timing.
