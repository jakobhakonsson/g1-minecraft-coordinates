#!/bin/sh
# Builds a signed release into dist/, with the update.json that the app checks.
set -eu
cd "$(dirname "$0")"
[ -f g1coordinates.keystore ] && [ -f signing.properties ] || { echo "Signing key missing; see README." >&2; exit 1; }
code=$(sed -n 's/^versionCode=//p' gradle.properties)
name=$(sed -n 's/^versionName=//p' gradle.properties)
grep -q '^updateUrl=https://' gradle.properties || echo "Warning: updateUrl is empty, so this version cannot update itself." >&2
gradle -q :app:assembleRelease
rm -rf dist && mkdir dist
apk="G1-Coordinates-$name.apk"
cp app/build/outputs/apk/release/app-release.apk "dist/$apk"
printf '{"versionCode":%s,"versionName":"%s","file":"%s","sha256":"%s","bytes":%s}\n' \
    "$code" "$name" "$apk" "$(sha256sum "dist/$apk" | cut -d' ' -f1)" "$(wc -c < "dist/$apk" | tr -d ' ')" > dist/update.json
cat dist/update.json
