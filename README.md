# Sidle

Sidle is an offline messenger for Android. Phones find each other over Bluetooth Low Energy and
carry each other's traffic, so a conversation works with no internet, no account and no server.
The app does not even request the `INTERNET` permission.

This repository holds three things that must agree with each other:

- `src/main/java` — the portable protocol core. Pure Java, no Android imports, no dependencies.
- `android/` — the app: BLE radio, encrypted local store, screens, foreground service.
- `docs/` — the website, published at <https://getsidle.com>.

[ARCHITECTURE.md](ARCHITECTURE.md) states the message-passing requirements once. Where the code,
the app or the site disagrees with it, the code, the app or the site is what changes.

## What it does

- **Nearby** — the open room every phone in range is already in. Walk up, read, write.
- **Rooms** — named channels any number of people may join and leave. A room has no key: a line
  everybody is meant to read costs one line. Instead the author signs the room, the message id,
  the time and the body, so a carrier can drop a line or pass it on but cannot change a word or
  put words in somebody else's mouth. A line whose signature does not fit the author's key is
  refused, not shown.
- **Private chats** — exactly two people, sealed end to end with ephemeral P-256 ECDH, HKDF and
  AES-256-GCM, and signed. Blocking somebody ends the conversation on your phone: their frames
  were already refused before decryption; now the chat, its transcript and anything of theirs
  still queued go too, and unblocking is a door, not an undo.
- **Carrying** — managed flooding with duplicate suppression. A line leaves its author with three
  forwards to spend; each carrier spends one, passes it on once, and stops offering it at zero.
  Carrying is not reading: a phone that has never met the author still owes the line to the air.
  Envelopes, queued lines and forwarding all share one lifetime of three days.
- **Receipts** — signed, like everything else. A delivered private message says who confirmed it.
- **Names and portraits** — a phone's identity is the SHA-256 of its public key. A name is shown
  only where its signature was checked against the key learned from that phone directly. A
  portrait is sent only after you ask for it and its owner says yes, in sealed pieces that must
  match the digest the name frame promised.
- **Local controls** — block, hide a room, save a group of people as a named list that never goes
  on the air, and export a backup through the system file picker. The identity key never leaves
  the phone.

## Build and verify

The core needs a JDK and nothing else (JDK 17 is used; the compiler targets Java 8):

```sh
./build.sh                 # compiles core + tests, runs the suite, writes build/sidle-core.jar
./apptest.sh               # the app's own tests on the JVM, under JUnit 4 and Robolectric
./selftest.sh [serial]     # debug build on a device or emulator: the cases a JVM cannot run
```

`build.sh` also enforces the portability rules: no device imports in the core, no core `Frame`
type, no engine call to `Radio.onSend`. Its report lands in `build/test-report.txt`.

The suites currently stand at **344 core tests** and **67 app tests**, plus seven on-device
cases (keystore signing and unwrapping, real JPEG decoding, the store through its encrypted
blob, and two controllers talking over a loopback radio).

The core suite includes a deterministic mesh simulation in `src/test/java/com/sidle/protocol/sim/`:
a virtual clock, a network with directed links, range, delay, loss and partitions, the real engine
behind the real transport, and invariants checked after every run — no frame delivered twice, no
delivery log walking backwards, no dead radio holding frames. Relaying and the three-minute range
timeout are executed rather than argued.

## Layout

```text
src/main/java/com/sidle/protocol/
├── extension/   Radio, Encryption, Motion, Geolocation, Interest, Battery contracts
└── core/        immutable values, pure rules, gossip engine, codecs, adapters, metrics

src/test/java/com/sidle/protocol/
├── test/        dependency-free unit and integration tests
└── sim/         the simulated mesh

android/app/src/main/    the application
android/app/src/test/    JVM tests for the app layer
android/app/src/debug/   the on-device self-test; never in a release build

docs/                    the site
```

Protocol values and rule transitions are immutable; `RadioTransport` and `InMemoryRadio` are the
deliberately stateful adapters at the edge. The core sources are compiled straight into the app
module, so there is exactly one implementation of the protocol.

## Load-bearing boundaries

### Radio

```java
void onReceive(Object frame);
void onSend(Object frame);
Object onTransmit(Object frame);       // null = not measured
Object onReceiveDelayMs(Object frame); // null = unsupported
boolean isAvailable();
```

`Cell` is the gossip unit; there is no `Frame` class. The immutable engine never calls
`Radio.onSend`: `RadioTransport` receives a `Cell`, replaces its engine snapshot, and later flushes
`outgoingFrames()` through the injected radio.

`Cell.toString()` and `FrameCodec.encodeToString(cell)` are identical, and the codec also converts
to and from a five-field map: `identity`, `observedAtMillis`, `distance`, `relaySender`,
`relayNonce`. Relay metadata travels inside the `Cell`, so sender+nonce loop prevention survives
encoding and hops. Origin cells use nonce `0`; relayed cells use positive, increasing nonces.

### Privacy and proximity

- Raw identity inputs are SHA-256 hashed immediately and not retained; only `identityHash()` is
  exposed in values, logs and wire payloads.
- No coordinates and no exact measured distance are stored in a `Cell` or emitted by its codec.
- `Distance` owns the boundaries: NEAR `<50`, MEDIUM `50–99`, FAR `100–499`, BOTHERSOME `>=500` m.
- Unknown or non-NEAR local proximity fails closed in the engine.

### Motion, freshness, battery

- `SpeedDetector` owns the injected driving threshold (default 15 m/s); `SelfGating` does not trust
  the device's boolean driving hint. While DRIVING, messaging, relaying and interest updates stop;
  local discovery and freshness may still be recorded.
- Freshness age is clamped to zero for future timestamps and is stale when `age >= threshold`.
- `BatteryMetrics` starts no timer, scan, thread or polling loop: idle cost is exactly zero.

## The app

`android/` is the installable application: BLE transport, Keystore-backed identity, encrypted
store-and-forward messaging, a foreground service and a driving guard. `MeshController` reaches the
radio, the clock and the photo folder through `MeshRadio`, `Time` and `PhotoFiles`, which is what
lets two controllers run in one process under test. Build, signing, permissions and the security
model are described in [android/README.md](android/README.md).

## What is not proven

The suites prove the rules, and the emulator proves the app starts and draws. Two phones finding
each other over real Bluetooth, and a message crossing a real third phone, still need a field test.
