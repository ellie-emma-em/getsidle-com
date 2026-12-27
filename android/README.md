# Sidle for Android

The installable app around the protocol core in `../src/main/java`. The core stays portable and
never imports an Android class; everything device-specific is an adapter behind a core seam.

```
com.sidle.protocol.core        pure protocol: Cell, MeshGossipProtocol, RoomLine, Envelope, SelfGating…
com.sidle.protocol.extension   seams: Radio, Battery, Motion, Geolocation
com.sidle.app                  Android adapters + application
```

The protocol sources are compiled straight into the app module through
`sourceSets.main.java.srcDirs = ["src/main/java", "../../src/main/java"]`, so there is exactly one
copy of the protocol and no forked code.

## Build

Requirements: JDK 17 and the Android SDK with platform + build-tools 36. Gradle comes from the
wrapper (8.14.9). Point the build at your SDK once, from `android/`:

```sh
echo "sdk.dir=/path/to/Android/sdk" > local.properties   # machine-specific, not committed
```

```sh
export JAVA_HOME=/path/to/jdk17
./gradlew assembleDebug      # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # signed APK (needs signing/keystore.properties)
./gradlew bundleRelease      # AAB: app/build/outputs/bundle/release/app-release.aab
./gradlew lintDebug          # lint report: app/build/reports/lint-results-debug.html
```

Run `../build.sh` first: it takes a few seconds and gates the core the app is compiled against.

### Tests

```sh
../apptest.sh                 # this module's JVM tests (JUnit 4 + Robolectric), no device needed
../selftest.sh [serial]       # the on-device cases, against an attached device or emulator
```

The JVM tests cover the app layer itself: the copy on screen, the store's conversation rules, the
room-line signatures, notifications, photos, window insets. `IdentityVault` has a package-private
in-memory constructor for them, so two phones can be stood up without a keystore; the signing,
agreement and local encryption are the real ones.

`selftest.sh` builds the debug APK, installs it, starts `SelfTestActivity` and waits for a verdict,
printing the `SELFTEST` lines. Seven cases need a real Android runtime: a Keystore key signing and
unwrapping, `BitmapFactory` decoding real JPEGs, the store through its encrypted blob, and two
`MeshController`s over `LoopbackRadio` publishing a name and answering a photo request. The
self-test lives in `app/src/debug` with its own manifest and the application id
`com.sidle.app.debug`, so it installs beside the real app and never ships in a release build.

### Signing

`app/build.gradle` reads `signing/keystore.properties` if it exists:

```properties
storeFile=signing/sidle-release.jks
storePassword=…
keyAlias=sidle
keyPassword=…
```

`signing/` is git-ignored. Replace the release-candidate key with your own upload key before
publishing anywhere; without the properties file a release build is unsigned and only the debug
variant is installable.

## Platform

| Item | Value |
| --- | --- |
| applicationId | `com.sidle.app` (debug: `.debug`) |
| minSdk | 26 (Android 8.0) — the floor for the P-256 ECDH, foreground-service and notification APIs used |
| targetSdk / compileSdk | 36 |
| version | 1.13.1 (code 27) |
| dependencies | none (no AndroidX, no Play services, no network libraries) |
| backup | disabled; `data_extraction_rules` excludes everything from cloud backup and transfer |
| launcher icon | the site's favicon mark, as an adaptive icon (`mipmap-anydpi/ic_launcher.xml`) |

### Permissions and why each exists

- `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` (API 31+): the mesh itself.
  `BLUETOOTH`/`BLUETOOTH_ADMIN` are declared with `maxSdkVersion=30` for older devices.
- `ACCESS_FINE_LOCATION`: on API ≤ 30 the platform requires it for BLE scanning; on API 31+ it is
  requested only when the user accepts the optional speed-based driving guard. Coordinates are
  never stored, logged or transmitted — only `Location.getSpeed()` is read.
- `FOREGROUND_SERVICE` (+ `CONNECTED_DEVICE`, `LOCATION`): `MeshService` keeps discovery alive.
- `POST_NOTIFICATIONS` (API 33+): ongoing and message notifications.

The app does not declare `INTERNET`, so it cannot phone home even by accident.

## Security model in the app layer

- `IdentityVault`: a P-256 key pair generated in software, the private key persisted encrypted with
  a non-exportable AES-256-GCM key in Android Keystore. The public key's SHA-256 is the identity.
  If the vault cannot be decrypted the app shows a fatal screen rather than silently rotating the
  identity.
- `CryptoBox`: a private message is ephemeral P-256 ECDH → HKDF-SHA256 → AES-256-GCM, with an ECDSA
  sender signature over the envelope header, an 8 KB plaintext cap and a three-day lifetime — the
  same `FloodPolicy.MAX_AGE_MILLIS` the queue and forwarding use.
- `RoomLine`: a room line is not encrypted, it is signed — room, message id, author, time and body.
  Verification needs the author's key, so a line from somebody this phone has never met is carried
  but not read, and a bad signature from a known author is dropped rather than forwarded.
- Receipts are signed by whoever confirmed delivery, and a private-chat receipt counts only when
  the signer is the person the message was addressed to.
- `LocalStore`: the whole local state (interests, profiles, chat lines, pending envelopes, seen ids)
  is one JSON blob sealed with the Keystore wrap key. Caps: 2 000 messages, 160 envelopes, 1 200
  seen ids, 200 profiles, 32 cached portraits / 6 MB. Every stored room names its kind; a missing or
  unknown kind is refused rather than guessed.
- Relaying is opaque: envelopes addressed to another identity are stored and forwarded without being
  decrypted, and a relayed envelope is never re-queued for the identity it belongs to.

## Emulator (headless, software only)

Where there is no `/dev/kvm`, the emulator runs under TCG and has to be told so — `-accel off` alone
is refused. With `ANDROID_I_WANT_MY_TCG=yes` it boots headless in a few minutes:

```sh
ANDROID_I_WANT_MY_TCG=yes emulator -avd netsim1 -no-window -no-audio -no-boot-anim \
    -no-snapshot -accel off -gpu off -cores 2 -memory 2048 -port 5562 \
    -packet-streamer-endpoint default
adb -s emulator-5562 wait-for-device
adb -s emulator-5562 shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 5; done'
adb -s emulator-5562 shell svc bluetooth enable
adb -s emulator-5562 install -r app/build/outputs/apk/debug/app-debug.apk
../selftest.sh emulator-5562
```

**Two guests cannot share a radio this way.** With `-packet-streamer-endpoint default` the virtual
controller lives inside the emulator process, so a second guest has no shared controller to join and
both come up with the same adapter MAC: two isolated worlds, not one mesh. The emulator is how the
app is smoke-tested and how `selftest.sh` runs, not how two phones are tested.

## What is verified here, and what is not

- `../build.sh`: **344 core tests pass**, with the portability gate (no device imports in the core,
  no core `Frame`, no engine send).
- `../apptest.sh`: **67 app tests pass** on the JVM.
- `assembleDebug`, `assembleRelease` (R8 + resource shrinking) and `bundleRelease` succeed, and the
  release APK verifies with `apksigner` (APK Signature Scheme v2) against the release-candidate
  certificate.
- `aapt2 dump badging` confirms the package id, minSdk 26, targetSdk 36, the BLE feature requirement
  and the permission set above.

There is no second radio here. Two phones discovering each other and completing a GATT sync,
end-to-end delivery including store-and-forward through a third phone, MTU and reconnect behaviour
on real stacks, battery cost of the scan cycle, and OEM background-service policy are implemented
but unproven in the field. Treat a build as a complete, self-consistent implementation that still
needs a two-phone field test before it is called a shipping product.
