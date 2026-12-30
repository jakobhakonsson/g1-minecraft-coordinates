# G1 Coordinates

This is an app for the Even Realities G1 glasses I vibe coded to find my way around without a map with minimal UI. The idea is inspired by the F3 menu in Minecraft, showing a simplified coordinate system to show location data.

Set your base as 0,0 and wander off. To find your way back, walk until both numbers are 0 again.

**What it does**
- Shows your position in metres. x is east, y is north.
- Shows which way you're heading while you walk.
- Saves places. Pick one, and its coordinates show up under yours.
- Lets you share a place from Google Maps straight into the app.
- Has a compass on the phone, with a dot pointing to 0,0 or the place you picked.

**Good to know**
- GPS is often 5 m or more off, and worse between tall buildings.
- You need internet to get updates and to add places from Google Maps. The rest works offline.
- It's a hobby project, not made or supported by Even Realities. Don't rely on it as your only way home.

**Try it**

You need G1 glasses and a phone with Android 13 or newer. Download the APK from the [`apk` branch](https://github.com/jakobhakonsson/g1-minecraft-coordinates/tree/apk) and open it on your phone. After that, the app tells you when there's a new version.

## How it works

- `core`: plain Kotlin, tested without a phone. Turns latitude and longitude into metres from 0,0, steadies GPS, lays out the two lines and reads shared map links.
- `app`: Android screens, location, compass, the Bluetooth link to the glasses and updates.

x is east and y is north, in metres. Places and 0,0 are stored as latitude and longitude, and stay on the phone. Going online is only needed for updates and for places shared from Google Maps.

## Build

Needs JDK 17 or newer, the Android SDK (platform 36) and Gradle 8.14.

    gradle :core:test :app:testReleaseUnitTest
    gradle :app:assembleRelease

Signing needs `g1coordinates.keystore` and `signing.properties` in this folder. Neither belongs in the repository. Without them the build uses a debug key and won't install over a released version.

## Release

Raise `versionCode` and `versionName` in `gradle.properties`, then run `./make-update.sh`. It puts the APK and `update.json` in `dist`. Replace the `apk` branch with a single commit that holds those two files, and the app offers the new version. GitHub can take about five minutes to show it.

## Credits

- Glasses protocol: Even Realities EvenDemoApp and MentraOS; font widths: MentraOS (Apache-2.0)
