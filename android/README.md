# Sidle for Android

An installable Android app around the Sidle protocol in `../src/main/java`. The protocol core
is unchanged and stays portable: it never imports an Android class. Everything device-specific is
an adapter behind a core seam.

```
com.sidle.protocol.core        pure protocol: Cell, MeshGossipProtocol, RadioTransport, SelfGating…
com.sidle.protocol.extension   seams: Radio, Battery, Motion, Geolocation
com.sidle.app                  Android adapters + application
```

## Build

Requirements: JDK 17 and the Android SDK with platform + build-tools 36. Gradle comes from the
wrapper (8.14.9). Point the build at your SDK once, from `android/`:

```sh
echo "sdk.dir=/path/to/Android/sdk" > local.properties
```

(`local.properties` is machine-specific and is not part of the source archive.)

```sh
export JAVA_HOME=/path/to/jdk17
./gradlew assembleDebug      # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # signed APK (needs signing/keystore.properties)
./gradlew bundleRelease      # AAB for Play: app/build/outputs/bundle/release/app-release.aab
./gradlew lintDebug          # lint report: app/build/reports/lint-results-debug.html
```

The protocol sources are compiled straight into the app module through
`sourceSets.main.java.srcDirs = ["src/main/java", "../../src/main/java"]`, so there is exactly one
copy of the protocol and no duplicated or forked code.

### Self-test on a device or an emulator

```sh
./selftest.sh                 # first attached device
./selftest.sh emulator-5562   # or one serial
```

The script builds the debug APK, installs it, clears logcat, starts `SelfTestActivity` and waits up to
300 s for a verdict, then prints only the `SELFTEST` lines. It exits non-zero if a case fails.

Seven cases run inside a real Android runtime, which is the point: this is the only place a Keystore
key signs for real and `BitmapFactory` decodes a real JPEG, and the only place two `MeshController`s
run at once, over `LoopbackRadio`, and publish a name and answer a photo request end to end. A passing
run looks like:

```
SELFTEST ok keystore-signs-and-unwraps
SELFTEST ok photo-becomes-a-portrait
SELFTEST ok photo-oversize-and-rubbish
SELFTEST ok store-round-trip-per-phone
SELFTEST ok store-reads-an-old-blob
SELFTEST ok two-phones-name-publish
SELFTEST ok two-phones-photo-waits-for-yes
SELFTEST PASS 7/7
```

Nothing here is in the release build. `LoopbackRadio`, `SelfTest` and `SelfTestActivity` live in
`app/src/debug`, the activity is declared only in `app/src/debug/AndroidManifest.xml`, the JPEGs it
uses are in `app/src/debug/assets`, and the debug build's application id is `com.sidle.app.debug`,
so a self-test build can be installed beside the real app. `MeshController` is what made this possible:
it takes a `MeshRadio` (through `MeshRadioFactory`), a `Time` and a `PhotoFiles`, and its three-argument
constructor still wires the real radio, the system clock and `files/photos`.

### Signing

`app/build.gradle` reads `signing/keystore.properties` if it exists:

```properties
storeFile=signing/sidle-release.jks
storePassword=…
keyAlias=sidle
keyPassword=…
```

The keystore in `signing/` is a **release-candidate** key generated for sideload builds. Replace it
with your own upload key before publishing to Google Play, and keep it out of version control
(`signing/` is git-ignored). Without the properties file, release builds are unsigned and only the
debug variant is installable.

## Platform details

| Item | Value |
| --- | --- |
| applicationId | `com.sidle.app` (debug: `.debug`) |
| minSdk | 26 (Android 8.0) — the floor for the P-256 ECDH, foreground-service, and notification APIs used |
| targetSdk / compileSdk | 36 |
| version | 1.12.0 (code 25) — interface redrawn to match the site’s screens; 1.11.0 renamed the app from FaceNook. See DELIVERY.md |
| dependencies | none (no AndroidX, no Play services, no network libraries) |
| backup | disabled, with `data_extraction_rules` excluding everything from cloud backup and transfer |

### Permissions and why each exists

- `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` (API 31+): the mesh itself.
  `BLUETOOTH`/`BLUETOOTH_ADMIN` are declared with `maxSdkVersion=30` for older devices.
- `ACCESS_FINE_LOCATION`: on API ≤ 30 the platform requires it for BLE scanning; on API 31+ it is
  only requested when the user accepts the optional speed-based driving guard. Coordinates are
  never stored, logged, or transmitted — only `Location.getSpeed()` is read.
- `FOREGROUND_SERVICE` (+ `CONNECTED_DEVICE`, `LOCATION`): `MeshService` keeps discovery alive.
- `POST_NOTIFICATIONS` (API 33+): ongoing and message notifications.

The app does not declare `INTERNET`, so it cannot phone home even by accident.

## Security model in the app layer

- `IdentityVault`: P-256 key pair generated in software (ECDH available from API 26), private key
  persisted encrypted with a non-exportable AES-256-GCM key held in Android Keystore. The public
  key's SHA-256 is the identity. If the vault cannot be decrypted the app shows a fatal screen and
  does **not** silently rotate the identity.
- `CryptoBox`: per-message ephemeral P-256 ECDH → HKDF-SHA256 → AES-256-GCM, with an ECDSA sender
  signature over the envelope header, expiry checks, and an 8 KB plaintext cap.
- `LocalStore`: the whole local state (interests, profiles, chat lines, pending envelopes, seen
  IDs) is one JSON blob sealed with the Keystore wrap key. Caps: 2 000 messages, 160 envelopes,
  1 200 seen IDs, 200 profiles.
- Relaying is opaque: envelopes addressed to another identity are stored and forwarded without
  being decrypted, and a relayed envelope is never re-queued for the identity it belongs to.

## Emulator (headless, software only)

There is no `/dev/kvm` on this machine, so the emulator runs under TCG. **Emulator 37.3.10 works** —
an earlier version of this file claimed it deadlocked under TCG and pinned 33.1.24. That was wrong: it
needs to be told that TCG is wanted, and then it boots headless in about 270 s (about 320 s for a
second guest at once). `-accel off` on its own is refused.

```sh
ANDROID_I_WANT_MY_TCG=yes emulator -avd netsim1 -no-window -no-audio -no-boot-anim \
    -no-snapshot -accel off -gpu off -cores 2 -memory 2048 -port 5562 \
    -packet-streamer-endpoint default
adb -s emulator-5562 wait-for-device
adb -s emulator-5562 shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 5; done'
adb -s emulator-5562 shell svc bluetooth enable
adb -s emulator-5562 install -r app/build/outputs/apk/debug/app-debug.apk
./selftest.sh emulator-5562
```

Write the AVD by hand rather than through `avdmanager`, with `abi.type=x86_64`, `hw.cpu.ncore=2`,
`hw.ramSize=2048`, `hw.gpu.enabled=no`, `hw.lcd=720x1280@320`,
`image.sysdir.1=system-images/android-30/default/x86_64/` and `tag.id=default`. Bluetooth comes up:
`dumpsys bluetooth_manager` reports `state: ON` after `svc bluetooth enable`, and `/dev/vhci` exists.

**Two guests cannot share a radio.** With `-packet-streamer-endpoint default` the virtual controller
lives inside the emulator process, so no host `netsimd` exists for a second guest to join. A standalone
`netsimd --grpc-port 8999 --hci-port 6510` starts and listens, but a second guest started with
`-packet-streamer-endpoint localhost:8999` never registers a client, and both guests come up with the
same adapter MAC (`3C:5A:B4:01:02:03`) — two isolated worlds, not one mesh. Bumble can drive a
controller, but not one that lives inside another process. So the emulator is how the app is
smoke-tested and how `selftest.sh` runs, not how two phones are tested.

## What was verified on this machine

- `./gradlew assembleDebug`, `assembleRelease` (R8 shrinking + resource shrinking) and
  `bundleRelease` all succeed; the release APK verifies with `apksigner` (APK Signature Scheme v2)
  against the release-candidate certificate.
- `./gradlew lintDebug`: **"No issues found."** — 0 errors, 0 warnings, checked in
  `app/build/intermediates/lint_intermediate_text_report/debug/lintReportDebug/lint-results-debug.txt`.
- Protocol core (`..`) still builds and passes its own suite: **310 passed, 0 failed**, with the
  portability gate (no device/framework imports in core). Fifteen of those drive a deterministic
  simulation of the mesh (`src/test/java/com/sidle/protocol/sim/`), so relaying, partitions,
  link delay, fragment loss and the 180 s range boundary are executed, not asserted from reading.
  Sixty-four cover 1.7.0: the photo pipeline as core rules (`PhotoMeta`, `PhotoRequest`,
  `PhotoChunk`, `PhotoInbox`, `PhotoIndex`), `JpegExif`'s orientation reader, affinity groups and
  bulk invites, and the words a Nearby row says. Run it with `../build.sh` before any Gradle build;
  it takes about four seconds.
- `./selftest.sh emulator-5562`: **7 of 7 cases pass** on emulator 37.3.10, API 30, under TCG
  (`SELFTEST PASS 7/7`). It found three store defects that shipped in 1.7.0 and fixed them; see
  `../DELIVERY.md` §52.
- The app launches on an emulator: Android 11 (API 30, x86_64) booted headless under software
  emulation, `adb install -r` succeeded, `am start -W` reported `Status: ok`, and the home screen and
  the You card were captured from the running app.
- `aapt2 dump badging` confirms package id, minSdk 26, targetSdk 36, the BLE feature requirement,
  and the permission set above.

## What was **not** verified here

There is no Android device and no second radio, so the following are implemented but unproven in the
field. The emulator described below is one radio with nobody on the other end: it proves the app
starts and draws, not that two phones talk.

- Two phones actually discovering each other and completing a GATT sync.
- End-to-end message delivery, including store-and-forward through a third phone.
- GATT behaviour on real stacks: MTU negotiation, notification timing, reconnect throttling,
  vendor-specific BLE quirks, and behaviour while the screen is off.
- Battery impact of the 9 s scan / 30 s cycle with low-power advertising.
- Foreground-service policy on OEM builds that kill background services aggressively.

Treat this build as a complete, self-consistent implementation that needs a two-phone field test
before it is treated as a shipping product.
