# Sidle

Sidle is an offline messenger for Android. Phones discover one another over Bluetooth Low Energy
and carry each other's traffic, with no account, server or internet connection. The app does not
request the `INTERNET` permission.

The repository contains three parts:

- `src/main/java` — the portable protocol core: pure Java, no Android imports and no dependencies.
- `android/` — the BLE transport, Android adapters, Keystore-backed storage and user interface.
- `docs/` — the website published at <https://getsidle.com>.

[ARCHITECTURE.md](ARCHITECTURE.md) is the authoritative message-passing specification. One
requirement is deliberately called out here because it is not yet implemented: **R15 hybrid
post-quantum direct-message confidentiality is not available.** Current direct messages and
portrait transfers use classical P-256 ECDH, HKDF-SHA256 and AES-256-GCM.

## What it does

- **Nearby** — an open room for phones in range. Room traffic is signed but not encrypted.
- **Rooms** — named, open-membership channels. One signed broadcast serves the whole room rather
  than one encrypted copy per member. The signature covers the room, message id, author, time and
  body. A line from an unknown author can be carried but is not shown; a bad signature is refused.
- **Private chats** — person-to-person messages sealed with ephemeral P-256 ECDH, HKDF-SHA256 and
  AES-256-GCM, and signed by the sender. Blocking someone ends direct rooms involving that peer,
  removes direct-message history and queued envelopes involving them, and refuses their incoming
  frames. Unblocking does not restore what was removed.
- **Store and forward** — valid traffic is flooded with duplicate suppression, a three-hop limit
  and a three-day lifetime. Each relay decrements the forwarding count once; its pending copy may
  then be offered repeatedly until a receipt arrives or it expires. Bounded queues evict oldest
  entries first when their count or byte budget is exceeded.
- **Receipts** — signed confirmations identify who received a message. A private-chat receipt
  counts only when it comes from the envelope's recipient.
- **Names and portraits** — identity is the SHA-256 hash of the phone's public key. A display name
  is trusted only after its signature is checked against the directly learned key. A portrait is
  sent only after the recipient requests it and its owner approves; sealed pieces must match the
  digest announced by that profile and the completed JPEG is digest-checked before use.
- **Local controls** — block a person, hide a member's messages in one room, and keep named lists
  of people locally. User-initiated backup uses the system file picker. The backup is plain JSON,
  not encrypted by Sidle, and contains readable conversations and peer public keys. It excludes
  the private identity key and transient queued envelopes.

## Build and verify

The core needs only a JDK. JDK 17 is used for development; `build.sh` compiles with `--release 8`.

```sh
./build.sh                 # core + tests; writes build/sidle-core.jar
./apptest.sh               # Android app tests on the JVM
./selftest.sh [serial]     # debug-only cases on an attached Android device or emulator
```

`build.sh` enforces the portability boundaries: no device/framework imports in production core
sources, no core `Frame` type, and no send call from the immutable gossip engine to `Radio`. Its
report is written to `build/test-report.txt`.

Verification for this working tree:

- **310 core checks passed**, including the portability gates.
- **80 app JUnit tests passed** under JUnit 4.13.2 and Robolectric 4.14.1.
- `assembleRelease` completed with Android lint, R8 and resource shrinking.
- Seven debug-only Android-runtime cases are defined under `android/app/src/debug/`; they were not
  run in this verification and are excluded from release builds.

The core suite includes a deterministic mesh simulation with a virtual clock, directed links,
range, delay, loss and partitions. It runs the real gossip engine and checks invariants such as
duplicate suppression, monotonic delivery logs and forwarding behavior. This is simulation, not
proof of behavior on physical Bluetooth stacks.

## Layout

```text
src/main/java/com/sidle/protocol/
├── extension/   Radio, Battery, Geolocation, Interest, InterestStore and Motion contracts
└── core/        values, rules, gossip, persistence models and radio transport

src/test/java/com/sidle/protocol/
├── core/        test-side FrameCodec and InMemoryRadio helpers
├── test/        dependency-free unit and integration checks
└── sim/         deterministic simulated mesh

android/app/src/main/    application and production Android adapters
android/app/src/test/    JVM tests for the app layer
android/app/src/debug/   debug-only self-test and loopback radio; never in release builds

docs/                    website
```

Core message/value types and gossip-rule transitions are immutable. Stateful concerns are explicit:
for example, `RadioTransport` flushes pending `Cell`s to an injected `Radio`, while `PhotoInbox`
and `PhotoIndex` manage transfer/cache state. `FrameCodec` and `InMemoryRadio` belong to tests and
simulation, not the production core. The Android module compiles the same core source directory
directly, so app and core tests do not use divergent protocol copies.

## Core boundaries

### Radio

```java
void onReceive(Object frame);
void onSend(Object frame);
boolean isAvailable();
```

`Cell` is the gossip unit; there is no `Frame` class. `MeshGossipProtocol` never calls
`Radio.onSend`: `RadioTransport` receives cells, replaces its engine snapshot and later flushes
`outgoingFrames()` through the injected radio.

`Cell.toString()` is the readable representation round-tripped by the test-side `FrameCodec`. The
codec also handles a five-field map containing `identity`, `observedAtMillis`, `distance`,
`relaySender` and `relayNonce`. Relay metadata stays inside the `Cell`, preserving sender+nonce
loop prevention across encoding and hops. Origin cells use nonce `0`; relayed cells use positive,
increasing nonces.

### Privacy and proximity

- Raw identity inputs are SHA-256 hashed immediately; values expose identity hashes rather than
  retaining the original input.
- A `Cell` contains neither coordinates nor an exact measured distance.
- `Distance` owns the proximity boundaries: NEAR `<50`, MEDIUM `50–99`, FAR `100–499`, and
  BOTHERSOME `>=500` metres.
- Unknown or non-NEAR local proximity fails closed in the gossip engine.

### Motion, freshness and battery

- `SpeedDetector` owns the injected driving threshold (15 m/s by default); `SelfGating` does not
  trust a device's boolean driving hint. While driving, messaging, relaying and interest updates
  stop, while local discovery and freshness observations may continue.
- Freshness age is clamped to zero for future timestamps and is stale at `age >= threshold`.
- `AndroidBattery` reads battery telemetry on demand and starts no timer or polling loop itself.
  This is not a claim that BLE scanning or the app has zero idle energy cost.

## Android application

`android/` contains the installable app: BLE GATT transport, Keystore-backed identity and encrypted
local state, store-and-forward queues, portrait files, a foreground service and the driving guard.
`MeshController` reaches the radio, clock and portrait storage through `MeshRadio`, `Time` and
`PhotoFiles`, allowing two controllers to run together under test without physical Bluetooth.

The app has no runtime library dependencies or AndroidX runtime. Build, signing, permissions,
storage limits and the security model are documented in [android/README.md](android/README.md).

## What is not proven

JVM tests and simulation do not prove real two-phone discovery/GATT sync or delivery, third-phone
store-and-forward, reconnect and MTU behavior on vendor Bluetooth stacks, field battery use, or OEM
background-service behavior. Those require physical-device testing. The classical cryptography
also does not satisfy the architecture's unimplemented R15 post-quantum confidentiality target.
