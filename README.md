# G1 Coordinates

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
