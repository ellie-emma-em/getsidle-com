# Sidle for Android

The installable Android application around the protocol core in `../src/main/java`. The core stays
portable and never imports Android classes; device capabilities enter through explicit seams.

```text
com.sidle.protocol.core        values, rules, gossip, queues, photos and persistence models
com.sidle.protocol.extension   Radio, Battery, Geolocation, Interest, InterestStore and Motion
com.sidle.app                  BLE, Keystore, Android lifecycle, UI and application coordination
```

`app/build.gradle` compiles both `app/src/main/java` and `../../src/main/java` into the module.
There is no forked Android copy of the protocol. The one runtime library is Bouncy Castle, used only
for its lightweight ML-KEM implementation; everything else comes from the platform providers.

## Build

Requirements: JDK 17, Android SDK platform/build-tools 36, and the included Gradle 8.14.9 wrapper.
Point Gradle at a local SDK once from this directory:

```sh
echo "sdk.dir=/path/to/Android/sdk" > local.properties   # machine-specific; git-ignored
```

```sh
export JAVA_HOME=/path/to/jdk17
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # release APK; signed only when local signing is configured
./gradlew bundleRelease      # app/build/outputs/bundle/release/app-release.aab
./gradlew lintDebug          # app/build/reports/lint-results-debug.html
```

Run `../build.sh` as the core portability and regression gate before packaging the app.

### Tests

```sh
../verify.sh                 # everything below that needs no handset, in one command
../build.sh                  # 342 core checks, Java 8 target and portability gates
../apptest.sh --offline      # 122 app tests on the JVM under Robolectric
../selftest.sh [serial]      # seven debug-only cases on an attached Android runtime
```

The JVM suite uses JUnit 4.13.2 and Robolectric 4.14.1; both are test-only dependencies. It covers
application copy and widgets, the encrypted vault and its failure modes, hybrid sealing against NIST
known-answer vectors, private-chat membership and legacy-queue dropping, receipts, reachability, queue
bounds, portrait consent and transfer, notifications and window insets. `IdentityVault` has a
package-private in-memory constructor so tests can create independent phones without a real
Keystore; the signing, ECDH, ML-KEM and AES-GCM implementations remain the production ones.

Eight of the tests are whole flows between two phones: an inner `Phones` harness builds two
controllers, two stores and a loopback radio in one process. A name crosses and is acknowledged, a
portrait waits for the owner's consent, a room is announced and joined, a photo published in the same
instant as a name still arrives, a private chat is proved not to put its words on the wire, a removal
reaches the person removed, a join assertion cannot stand in for the invitee's acceptance, and an
acceptance that cannot be queued refuses instead of pretending. These are the build-time counterparts
of the two-phone device cases below.

The debug self-test defines these seven cases:

1. `keystore-signs-and-unwraps`
2. `photo-becomes-a-portrait`
3. `photo-oversize-and-rubbish`
4. `store-round-trip-per-phone`
5. `two-phones-name-publish`
6. `two-phones-photo-waits-for-yes`
7. `two-phones-join-a-room-without-asking`

They live in `app/src/debug/`, use the application id `com.sidle.app.debug`, and are excluded from
release builds. The two-phone cases use two controllers and `LoopbackRadio` in one process, not two
physical radios. They exist for what a JVM cannot provide — the real Android Keystore, the camera and
JPEG decoder, the real BLE stack — and each flow they exercise also runs at build time. They were
**not run** in the verification recorded below, because no device was attached.

### Verification for this working tree

- `../verify.sh`: **PASS** — 342/342 core checks, 122/122 app tests, and a clean offline release build.
- `../build.sh`: **342/342 core checks passed**, including Java 8 compilation and portability gates.
- `../apptest.sh --offline`: **122/122 app tests passed**.
- `assembleRelease --offline`: succeeded, including release compilation, `lintVital`, R8, resource
  shrinking, packaging and the locally configured APK signing step.
- The release manifest contains no `INTERNET` permission; release output retains the manifest entry
  points and does not contain the debug self-test or JUnit/Robolectric classes.

No physical-device or emulator case was run during this verification. JVM tests, loopback tests and
a successful release build are not substitutes for field testing.

### Signing

`app/build.gradle` reads `signing/keystore.properties` when that file exists:

```properties
storeFile=signing/sidle-release.jks
storePassword=…
keyAlias=sidle
keyPassword=…
```

`signing/` is git-ignored and no signing material is tracked. Supply a private key and properties
file locally to sign release output. Without the properties file, release outputs are unsigned.
Never commit a keystore, password or signing properties.

## Platform

| Item | Value |
| --- | --- |
| applicationId | `com.sidle.app` (debug: `com.sidle.app.debug`) |
| minSdk | 26 (Android 8.0) |
| targetSdk / compileSdk | 36 |
| version | 1.14.0 (code 28) |
| runtime dependencies | Bouncy Castle 1.87 (ML-KEM only); no AndroidX runtime, Play services or network library |
| declared test dependencies | JUnit 4.13.2 and Robolectric 4.14.1 |
| Android backup / transfer | disabled; cloud backup and device transfer exclude app data |
| user export | separate, user-initiated plain JSON; not encrypted by Sidle |
| launcher icon | adaptive icon at `mipmap-anydpi/ic_launcher.xml` |

### Permissions

- `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` (API 31+): discovery, advertising and
  GATT connections. `BLUETOOTH` / `BLUETOOTH_ADMIN` have `maxSdkVersion=30` for older devices.
- `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION`: on API 30 and below, fine location is required
  for BLE scanning. On API 31+, both are requested together only after the user accepts the optional
  speed-based driving guard. Approximate-only permission leaves the manual driving switch as the
  fallback because `MotionMonitor` requires fine location. Only speed is read; coordinates are not
  stored, logged or transmitted.
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` and
  `FOREGROUND_SERVICE_LOCATION`: the discovery/messaging service and its declared service types.
- `POST_NOTIFICATIONS` (API 33+): ongoing-service and message notifications.

The app does not declare `INTERNET`; delivery uses only the local radio.

## Security and storage

- **Identity:** `IdentityVault` generates a software P-256 key pair. The private identity key is
  persisted under a non-exportable Android Keystore AES-GCM wrapping key (256-bit, with a 128-bit
  vendor-compatibility fallback). The SHA-256 hash of the public key is the identity. Failure to
  decrypt the vault is fatal rather than silently rotating the identity.
- **Hybrid key persistence:** the 64-byte ML-KEM generation seed is sealed in the same namespaced
  vault preferences, separately from app-state JSON. Reload reconstructs the key pair and checks the
  stored public half; missing, damaged or mismatched material fails closed.
- **Direct messages, private chats and portraits:** `CryptoBox` produces only envelope v2: fresh
  ephemeral P-256 ECDH plus ML-KEM-768 encapsulation, domain-separated HKDF-SHA256 and AES-256-GCM,
  with ECDSA signatures over the complete canonical envelope. The recipient's announced 1,184-byte
  ML-KEM public key and 1,088-byte encapsulation ciphertext make minimal envelopes roughly 2 KiB on
  the wire. Historical v1 envelopes remain readable, but new sends fail closed when no authenticated
  hybrid capability is available. Private plaintext is capped at 8 KiB before encoding, and
  envelopes expire after three days. **H15 (R15) hybrid confidentiality is implemented
  for new v2 direct/private bodies.** Signatures, capabilities and receipts remain classical ECDSA; static KEM
  keys provide no forward secrecy or post-compromise security, and historical plaintext/v1 traffic
  is not retroactively protected.
- **Rooms:** `RoomLine` signs the room, message id, author, time and body but does not encrypt open
  or named-room content. Unknown-author lines are neither displayed nor relayed; known-author
  signature failures are likewise dropped. Private-chat bodies instead use encrypted `M|1|` payloads
  in addressed v2 envelopes and require exactly two JOINED participants for sending and receipt.
- **Receipts:** signed by the confirming identity. A private/direct queue is retired only by the
  addressed recipient's valid receipt; a named-room receipt requires a JOINED member, and an open-room
  receipt requires a currently reachable observer. Relays cannot invent delivery by signing their
  own acknowledgement.
- **Portrait consent:** sending requires a live request for the currently announced digest and
  explicit owner approval. Receiving requires a matching local request and the sender's announced
  digest. Completed bytes are hash-checked; unrequested, expired and wrong-digest pieces are refused.
- **Blocking:** blocks incoming frames before decryption, clears photo requests/transfers and removes
  direct-room history and queued envelopes involving that peer. Ordinary rooms stay in place;
  hiding a member in a room is a separate local display filter.
- **Local state:** `LocalStore` seals its JSON state — chats, profiles, room metadata, queues and the
  portrait index — with the Keystore wrapping key. Portrait JPEGs are separate app-private,
  content-addressed files and are not separately encrypted by Sidle. Settings and crash diagnostics
  also live outside that JSON blob.

### Upgrade compatibility

Old apps ignore `Q|`, reject v2 envelopes and do not relay them. Rolling back to an old queue parser
may delete queued v2 entries. The upgraded app drops legacy private plaintext and classical pending
queues rather than replaying them, and historical private `B|` plaintext or v1 ciphertext cannot be
protected retroactively.

### Storage bounds

| Data | Bound / policy |
| --- | --- |
| Messages | 2,000 |
| Peer profiles | 200 |
| Pending envelopes | 160 entries and 512 KiB of encoded data |
| Pending room broadcasts | 96 entries and 512 KiB of encoded data |
| Seen envelope ids | 1,200 |
| Pending acknowledgements | 512; repeated for up to two minutes |
| Local named groups | 12 |
| Cached portraits | 32 files and 6,000,000 bytes; least-recently-used eviction |

Envelope and room queues evict oldest entries first when either count or byte budget is exceeded,
and remove expired entries when scanned for sending. Envelopes carry direct messages and sealed
profile, membership, photo-request and photo-piece control traffic. Envelopes and room broadcasts
share a three-day lifetime; reaching a queue bound can discard traffic sooner.

### Backup and restore

Android cloud backup and device-to-device transfer are disabled by the manifest and extraction
rules. This is separate from the user's explicit **Export backup** action.

That action writes readable JSON containing messages, rooms and peer public keys. It is not encrypted
by Sidle and must be stored somewhere the user trusts. The private identity key is never exported,
and transient queued envelopes are omitted. Restore merges profiles, messages and rooms into the
current store without replacing existing keys or history; it does not import a private identity.

## Headless emulator

Where `/dev/kvm` is unavailable, a software-only emulator can run under TCG. `-accel off` alone is
refused; `ANDROID_I_WANT_MY_TCG=yes` is also required:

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

**Two guests cannot share a radio this way.** With `-packet-streamer-endpoint default`, each emulator
owns an isolated virtual controller; a second guest does not join a shared Bluetooth network. This
setup can exercise Android runtime behavior, but it cannot validate a physical two-phone mesh.

## What remains unproven

Real two-phone discovery and GATT sync, direct-message delivery on physical devices, third-phone
store-and-forward, reconnect and MTU behavior across vendor stacks, field battery consumption and
OEM background-service policy remain unverified. The seven debug-only runtime cases were not run in
this verification. Real Android Keystore execution and minified runtime behavior are likewise
unverified: JVM tests use injected software wrapping, and a successful R8 build is not a device test.
Minimal v2 envelopes and `Q|` capabilities are roughly 2 KiB each (about 100 default 20-byte writes),
while discovery/capability announcements repeat every cycle and queue selection is item-count-based.
Low-MTU delivery and 15-second sync-timeout pressure therefore remain open transport risks.
