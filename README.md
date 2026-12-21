# Gauge Relay for Hondata FlashPro

Live gauges from a Hondata FlashPro on an Android head unit (Joying and similar), using your phone as the bridge.

Many Android head units can't hold a stable Bluetooth connection to the FlashPro. Gauge Relay connects your phone to the FlashPro instead, and the head unit shows the gauges over your phone's Wi-Fi hotspot. One app does both jobs: install the same APK on the phone and on the head unit.

> Not made by, endorsed by or affiliated with Hondata. Hondata and FlashPro are trademarks of Hondata, Inc.
> Use at your own risk. Set it up before you drive and keep your eyes on the road.

![Race style](screenshots/race.jpg)

| Clean, blue | Minimal, green |
|---|---|
| ![Clean style in blue](screenshots/clean-blue.jpg) | ![Minimal style in green](screenshots/minimal-green.jpg) |
| ![Settings](screenshots/settings.jpg) | ![Test tab with custom checks](screenshots/test-tab.jpg) |

**Beta:** tested on a 2017 Civic Type R with the original FlashPro, a Galaxy S25 Ultra and a Joying head unit. Reports from other setups are welcome in Issues.

## What it does

- Race-dash gauges: RPM bar with a shift light, two big arcs, and up to 14 boxes per page, on 3 pages
- Every channel the FlashPro sends, plus boost, AFR and target AFR
- Test tab for checking a tune: AFM voltage, AFR at full boost, fuel trims, knock retard, coolant. Hide the checks you don't want and add your own (any reading, highest or lowest, always / in a pull / warm cruise, with your own limit)
- 0-60 and 0-100 mph timers, top speed, and launch and braking G, with all-time records
- Datalogging to CSV in the phone's `Download/FlashPro` folder
- Read and clear trouble codes (clear needs a double tap)
- Settings: 3 styles (Race, Clean, Minimal), picked separately for the big gauges and the boxes, 7 main colors, 6 shift light colors, imperial or metric

## Setup

1. Install `Gauge-Relay.apk` on your phone and on the head unit. You may need to allow installing from unknown sources.
2. On the phone: pair the FlashPro in Android's Bluetooth settings first, then open Gauge Relay and tap **Start sending**.
3. Turn on the phone's Wi-Fi hotspot and connect the head unit to it. Set the hotspot timeout to never.
4. On the head unit: open Gauge Relay. It detects that it's a head unit and shows the gauges.

**iPhone?** The phone side has to be Android: iPhones don't let outside apps use the kind of Bluetooth the FlashPro talks over. A cheap spare Android phone works as the bridge. Leave it in the car on a charger with its hotspot on, and keep using your iPhone as normal.

The phone shows a notification while it's sending. Tap **Stop** on it to shut everything down.

Tips:
- If the head unit drops Wi-Fi, have it forget other networks so it always joins the phone's hotspot.
- Works alongside wireless Android Auto (tested on the Joying with an S25 Ultra).
- Samsung phones: a Modes and Routines rule (connected to the head unit's Bluetooth → hotspot on) makes it automatic.

## Accuracy notes

- 0-60, top speed and G force come from the car's wheel speed, so wheelspin makes them read high.
- Your dash speedometer reads a few mph high, so the timer runs slightly past "60" on the dash.
- G force is forward and braking only (worked out from speed), about ±0.05 g on flat ground.

## Building from source

Needs only the Android SDK (build-tools 35, platform 35) and a JDK 21. No Gradle.

```
bash build.sh
```

`build.sh` runs the protocol checks in `test/`, then builds and signs `Gauge-Relay.apk` with `signing.jks`.
`signing.jks` is not in the source: make your own with `keytool` and update the password in `build.sh`.
APKs signed with a different key can't update an existing install.

## Credits

Sarpanch font by Indian Type Foundry, SIL Open Font License 1.1 (see `OFL-Sarpanch.txt`).

## License

GPL v3 (see `LICENSE`). You can use, change and share this app, but any version you share must come with its source code under the same license.

Only download Gauge Relay from this page's Releases. Copies from anywhere else may not be the real app.
