# Sidle

**Experimental offline messaging for Android, using Bluetooth Low Energy (BLE).**

Sidle lets nearby phones discover one another and exchange messages without an account, central
server, or internet connection. It scans and advertises over BLE and uses GATT connections to
exchange protocol frames. The app does not declare Android's `INTERNET` permission.

Sidle is a research-quality project, not a promise of guaranteed delivery, anonymity, or audited
security. Read the security boundaries below before relying on it.

[Project website](https://getsidle.com/) · [Source code](https://github.com/ellie-emma-em/getsidle-com)

## What you can do

- **Join the Nearby room or create named rooms.** Room messages are signed broadcasts. Named rooms
  have open membership: an invitation is a welcome or notification, not permission to join.
- **Send person-to-person messages.** The peer-addressed direct path encrypts and signs message
  contents; the separate invitation-based private-chat flow has the confidentiality gap described
  below.
- **Carry messages across other phones.** Bounded store-and-forward queues can retain traffic and
  offer it again on later radio opportunities until a receipt, expiry, or eviction. Delivery is not
  guaranteed.
- **Publish a signed display name, interests, and an optional portrait.** A portrait is transferred
  only after a request and the owner's explicit approval, and its bytes must match the announced
  digest.
- **Block a peer, hide an author in one room, and organize local named lists.** These controls are
  local to your phone.
- **Export and restore data explicitly.** Export writes a file you choose; restore merges supported
  records rather than replacing the current store.
- **Use the optional driving guard.** When enabled, speed from Android location callbacks can suspend
  messaging and relaying. A manual driving switch remains available when no fine-location speed fix
  is available.

## Security and privacy boundaries

### On the radio

| Traffic | Protection | What nearby receivers can learn |
| --- | --- | --- |
| Peer-addressed direct messages, sealed control traffic, and requested portraits | Ephemeral P-256 ECDH, HKDF-SHA256, AES-256-GCM, and ECDSA signatures | Contents are intended for the addressed recipient; envelope metadata remains visible |
| Nearby and named-room messages | ECDSA author signatures; no encryption | The room, author identity, timestamp, message ID, and message body are readable by receivers and relays |
| Invitation-based private-chat messages | Currently the same signed plaintext room-broadcast path | Message bodies are readable by receivers and relays; do not rely on the encrypted UI label |
| Discovery and profile information | Direct profiles bind a public key to its identity hash; relayed cells are observations only | Identity hashes, public keys, timing, distance/presence information, and declared interests may be observed |

An identity is the SHA-256 hash of an encoded public key. Sidle has no account registry, but it is
**not anonymous**: direct envelopes expose participant identity hashes, message IDs, timestamps, and
sender/ephemeral public keys. A display name is only a signed claim, not proof of a real-world
identity.

The current confidentiality mechanisms are entirely classical. **R15 hybrid post-quantum direct
confidentiality is proposed but not implemented.** Recorded traffic is not protected by Sidle against
a future quantum adversary, and the design does not provide metadata anonymity.

Blind relays do not authenticate every payload before carrying it. They can carry opaque encrypted
envelopes and room lines from unknown authors; unknown-author room lines are not displayed. A
known-author room line with a bad signature is not forwarded.

**Known private-chat gap:** creating an invitation-based private chat and exchanging its membership
controls use sealed envelopes, but sending text in that conversation currently creates a signed
plaintext room broadcast. Its receiver-side room check also does not enforce `JOINED` membership.
The conversation's “encrypted” label therefore does not describe its current message-body protection.
This is [conformance gap G-01](ARCHITECTURE.md#g-01-private-chat-confidentiality-and-membership),
not a property visitors should assume from the private-chat name.

### On your phone

- The software-generated P-256 private identity key and the main app-state JSON are encrypted at rest
  with AES-GCM under a non-exportable Android Keystore wrapping key. The P-256 key itself is not
  claimed to be hardware-generated or non-exportable.
- Portrait JPEGs are separate app-private, content-addressed files and are **not separately encrypted
  by Sidle**. Settings and crash diagnostics also live outside the main encrypted JSON state.
- Android cloud backup and device extraction are disabled for app data. This does not make a manual
  export confidential.
- **A manual export is readable plaintext JSON.** It contains conversations and peer public keys. It
  omits the private identity key and separate JPEG files. The exported `envelopes` array is empty;
  queued room broadcasts and portrait-index metadata are still serialized. Exporting does not clear
  the live direct-envelope queue.
- Restore currently merges messages and adds previously unknown profiles and rooms. It is not a full
  device clone and does not restore every exported collection or the private identity.
- Blocking is local and unannounced. It removes local direct-chat history, queued envelopes involving
  that peer, and portrait-request/transfer state. It does not erase remote copies or ordinary-room
  history, and unblocking does not restore deleted state. Relay-only traffic between other parties
  may still be carried. Per-room hiding is only a display filter.
- The optional driving guard reads speed, not coordinates, from location callbacks. It retains only
  speed and fix freshness; coordinates are not stored, logged, or transmitted by it.

No independent security review or formal cryptographic proof is documented.

## Requirements

- **Phone:** Android 8.0 (API 26) or newer with Bluetooth Low Energy hardware.
- **Runtime permissions:** Bluetooth/nearby-device permissions are required for discovery and GATT.
  Android 11 and older also require fine location for BLE scanning. On newer versions, location is
  requested for the optional speed guard; approximate-only permission leaves the manual driving
  fallback. Notifications require permission on Android 13 and newer.
- **Source builds:** JDK 17, Android SDK platform/build-tools 36, and the included Gradle wrapper.
  The current app version is 1.13.1 (version code 27).

## Install or build

The [project website](https://getsidle.com/) contains the installation entry point. The hosted APK
was not downloaded or validated during the source verification recorded below.

To build a debug APK from a repository checkout:

```sh
cd android
./gradlew assembleDebug
```

Output: `android/app/build/outputs/apk/debug/app-debug.apk`.

For release builds, use `./gradlew assembleRelease` or `./gradlew bundleRelease` from `android/`.
Release output is signed only when local `signing/keystore.properties` configuration exists;
otherwise it is unsigned. See the [Android contributor guide](android/README.md) for SDK setup,
signing, permissions, and release checks. Never commit signing material.

## Verify

From the repository root:

```sh
./build.sh                 # portable core tests and Java 8/portability gates; JDK 9+
./apptest.sh               # Android app tests on the JVM; JDK 17 and Android SDK
./selftest.sh [serial]     # seven debug-only checks on an attached Android runtime
```

Latest recorded source verification at code revision `d4904f1`:

- **310/310 core checks passed**, including portability and boundary gates.
- **80/80 app JUnit tests passed** under Robolectric.
- A clean offline `assembleRelease` build passed, including release compilation, `lintVital`, R8,
  resource shrinking, packaging, and assembly.
- No device was attached, so the seven debug-only runtime cases were **not run**. Their “two-phone”
  scenarios use two controllers and `LoopbackRadio` in one process, not two physical radios.

## Current limitations

Sidle is best-effort and experimental. Physical two-phone discovery/GATT/delivery, third-phone
forwarding, reconnect and MTU behavior across vendors, field battery use, and OEM background-service
behavior remain unverified. Queue limits can discard traffic before its three-day forwarding
lifetime, and a receipt does not guarantee delivery to every room member.

The private-chat confidentiality gap and the forwarding, expiry, discovery-presence, and room-receipt
semantics that still need conformance decisions are recorded explicitly in
[ARCHITECTURE.md](ARCHITECTURE.md#16-conformance-gaps); they are not presented as completed guarantees.

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — normative intended architecture, implementation status,
  requirement traceability, conformance gaps, and open decisions.
- [android/README.md](android/README.md) — contributor build, signing, permission, storage, test,
  emulator, and release details.
