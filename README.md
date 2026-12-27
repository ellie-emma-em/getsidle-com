# Sidle Protocol

A fresh, dependency-free Java implementation of the Sidle protocol/data-model specification.
The production core is portable: device, radio, sensor, battery, and cryptographic behavior enters
only through injected contracts.

## Build and verify

Requirements: JDK 9 or newer (tested with JDK 17). The compiler targets Java 8 language/APIs.

```sh
./build.sh
```

Or point at a JDK explicitly:

```sh
JAVA_HOME=/path/to/jdk ./build.sh
```

The script compiles production and test sources, enforces portability rules, runs the complete
suite, and creates `build/sidle-core.jar`. The test report is saved to `build/test-report.txt`.

## What is in the tree today

The Android app in `android/` is Sidle 1.13.0. The app was called FaceNook until 1.11.0; the
name, the package (`com.sidle.app`) and every identifier the app writes or puts on the air were changed
together, so 1.11.0 is a fresh install rather than an update of a 1.10.0 phone, and a Sidle phone does
not interoperate with a FaceNook one. The protocol below is the same protocol; only the names in it
changed. 1.10.0 separates the two kinds of conversation by what
they are rather than by how many people are in them: a **room** is a channel any number of people may join
and leave without an invitation, and a **private chat** is two people who invited and answered each other
and nobody else. Rooms announce themselves, so everyone in range sees one deduplicated list of
rooms to walk into; 1.9.6 made a room of three or more a channel with no shared key at all; 1.9.5 keeps
the message box above the keyboard, shows a peer's interests on their profile, draws every portrait at
64 dp, and stops calling a room encrypted; 1.9.4 counted other phones in the nearby total and moved the
app out of the status bar; 1.9.3 added the live room roster; 1.9.2 added JVM tests for the app's own
code): an offline BLE mesh
messenger with three shapes of
conversation — the open **Nearby** room every phone in range is already in, **rooms** anybody may enter
and leave, and **private chats** of exactly two people with a key between them — signed delivery
receipts, presence
markers written into the open room's transcript when a phone drops out of range (180 s of silence) or
comes back, local **block** and per-room **hide**, invitations that say when they went unanswered,
and a **backup** the owner exports to a file of their choosing.

A private room is the shape consent makes: you create it and name it, you invite a phone whose key
you already hold, and they answer yes or no. The room id never changes when the name does; accepted
members who are still in it can rename it; a removal is a leave performed by somebody else, and a
fresh invitation is the only way back in.

A room of any size is one signed line: the author signs the room, the message id, the time and the
body, and the line goes on the air once. Nobody has a key to it, because a line every member is meant
to read costs one line, and sealing it per member would buy no secrecy for one copy per member. What
the signature buys is the half that matters: a carrier may drop a line or carry it on, but it cannot
change a word of it, and it cannot put words in somebody else's mouth. A line whose signature does not
fit the author's key is refused rather than shown.

Forwarding is managed flooding with duplicate suppression. A line carries a count of the forwards it
has left, three to begin with; a phone that passes it on lowers the count by one, passes it on once
whether or not the author is in the room, and stops offering it at zero. Receipts are signed the same
way, so an acknowledgement cannot be forged either.

Every phone keeps a hash as its identity and may add a name of its own choosing, up to 32 characters,
signed with the key it already has. A name is shown only on the phone that received the signature and
checked it against the key it learned from that phone directly; the hash stays the thing every rule
uses.

A phone may also publish a portrait. It is cut down to 1280 px and 220 KB on this phone, hashed, and
the digest is signed into the same name frame that already carried it as a promise. Nobody receives
the image because a name mentioned it: somebody taps you, presses **Ask for photo**, and your phone
asks you first — asking is not consent, and refusing sends nothing. A yes sends the bytes in sealed
pieces of a kilobyte, and a piece that does not match the digest it carries is refused. Tapping
somebody opens the one sheet this phone can honestly fill in: portrait, verified name or hash, whether
the name was signed, whether their photo is here, the consent question, Chat, and Block. Several
people can be ticked at once to found a room, fill one, or be saved as a **group** — a named list of
hashes that lives on this phone and is never announced.

Blocking is local and silent: an envelope from a blocked phone is refused before it is decrypted and
never acknowledged, so a blocked phone cannot tell a block from a phone that is out of range. Hiding
is weaker by design — the member stays in the room and the roster, this phone just stops showing
their lines. A backup is one JSON document written through the system file picker: unencrypted, the
identity key never included, and restoring merges by id instead of replacing what is already there.

`DELIVERY.md` describes the build; `ROADMAP.md` lists the phases still to come, and the portable
rules they will render are already implemented and tested in `core/` (room identity, membership,
invites, frames, delivery ledger, visibility, export).

## Layout

```text
src/main/java/com/sidle/protocol/
├── extension/   Radio, Encryption, Motion, Geolocation, Interest, Battery contracts
└── core/        Immutable values, pure rules, gossip engine, codec, adapters, metrics

src/test/java/com/sidle/protocol/test/
└── Dependency-free unit and integration harness (FakeTime, InMemoryRadio, fake motion/battery)
```

## Ten-task implementation map

| Task | Implemented |
|---|---|
| 1 — Extension points | `Radio`, `Encryption`, `Motion`, `Geolocation`, `Interest`/`InterestStore`, `Battery` |
| 2 — Data model | `Identity`, `Interest`, `Beacon`, `Message`, `Node`, `Cell`, `Freshness`, `StalenessThreshold`, `Time` |
| 3 — Freshness | `FreshnessCalculator`; non-negative age and inclusive 30,000 ms boundary |
| 4 — Privacy | `Distance`, `BucketedDistance`; NEAR/MEDIUM/FAR/BOTHERSOME buckets |
| 5 — Interests | `InterestSet`, `InterestMatcher`; deterministic immutable intersections |
| 6 — Mesh gossip | `MeshGossipProtocol`; discovery, relay, asymmetry, sender+nonce loop prevention |
| 7 — Motion safety | `SpeedDetector`, `SelfGating`; immutable IDLE/MOVING/DRIVING transitions |
| 8 — Transport | `RadioTransport`, `InMemoryRadio`, `FrameCodec` |
| 9 — Encryption buffer | `MessageBuffer`; immutable FIFO and injected encrypt/decrypt operations |
| 10 — Battery | `BatteryMetrics`; nullable telemetry and zero-cost idle model |

## Load-bearing boundaries

Message-passing requirements are stated once, in [ARCHITECTURE.md](ARCHITECTURE.md), and
the code, the app and the site must agree with them.

### Radio

```java
void onReceive(Object frame);
void onSend(Object frame);
Object onTransmit(Object frame);       // null = not measured
Object onReceiveDelayMs(Object frame); // null = unsupported
boolean isAvailable();
```

`Cell` is the gossip unit; there is no `Frame` class. The immutable engine never calls
`Radio.onSend`. `RadioTransport` receives a `Cell`, replaces its immutable engine snapshot, and
later flushes `outgoingFrames()` through the injected radio.

```java
RadioTransport endpoint = new RadioTransport(radio, initialEngine) { };
endpoint.onReceive(incomingCell);       // void Radio callback
int sent = endpoint.flushOutgoingFrames();
MeshGossipProtocol current = endpoint.protocol();
```

The pure engine can also be used without an adapter:

```java
MeshGossipProtocol next = current.receive(incomingCell, observedInterests);
List<Cell> pending = next.outgoingFrames();
```

### Canonical Cell wire value

`Cell.toString()` and `FrameCodec.encodeToString(cell)` are identical. `FrameCodec` also converts
to/from a five-field map: `identity`, `observedAtMillis`, `distance`, `relaySender`, `relayNonce`.
Relay metadata is carried by the `Cell` itself so sender+nonce loop prevention survives encoding
and transport hops. Origin cells use nonce `0`; relayed cells use positive, monotonically
increasing nonces.

### Privacy and proximity

- Raw own/peer identity inputs are SHA-256 hashed immediately and are not retained. Only
  `identityHash()` is exposed in values, logs, and wire payloads.
- No coordinates or exact measured distance are stored in a `Cell` or emitted by its codec.
- `Distance` alone owns the boundaries: NEAR `<50`, MEDIUM `50–99`, FAR `100–499`, and
  BOTHERSOME `>=500` metres.
- The historical `Geolocation.bucketedDistanceMeters()` method returns a **bucket index** (`0–3`),
  not an exact metre value. Unknown or non-NEAR local proximity fails closed in the engine.

### Motion, freshness, and battery

- `SpeedDetector` owns the injected driving threshold (default 15 m/s); `SelfGating` does not trust
  the device's boolean driving hint.
- While DRIVING, messaging, relaying, and interest updates are disabled. Local discovery/freshness
  may still be recorded.
- Freshness age is clamped to zero for future timestamps and is stale when `age >= threshold`.
- `BatteryMetrics` starts no timer, scan, thread, or polling loop; idle cost is exactly zero.

## Verification

```sh
./selftest.sh [serial]      # debug build, on a device or emulator: 7 cases, prints a verdict
```

`selftest.sh` is the second harness. It builds the debug APK, installs it, runs `SelfTestActivity` and
waits for a verdict: a keystore that signs and unwraps, `BitmapFactory` on real JPEGs, the store through
its encrypted blob, and two controllers publishing a name and requesting a photo over a loopback radio.
It ships nothing — the sources are in `android/app/src/debug` and the package id is
`com.sidle.app.debug`. It exists because this core cannot reach an Android keystore or a JPEG
decoder, and it earns its place: on its first runs it found three defects in the app's store wiring that
the suite below could not see (a verified name erased a frame after it arrived, receipts for control
frames dropped as malformed, and those envelopes never retired). See `DELIVERY.md` §52.

The suite has **344 tests**, covering contract signatures, value semantics, privacy, all bucket
edges, the inclusive freshness boundary, deterministic matching, motion gating, discovery/relay,
loop prevention, immutable state transitions, map/string codec round-trips, multi-hop integration,
FIFO encryption round-trips, battery telemetry, the room-line and room-frame codecs, a signature that covers the
author, the room, the id, the time and the body, a body edited on the wire, a line attributed to the
wrong key, and a hop count a carrier may lower and change nothing else, signed names, the backup merge
rules (messages by id, delivery state never downgraded), the move of
five value types into the core, and — since 1.6.0 — the **mesh itself**: fifteen deterministic
simulation tests run the real engine and the real transport over a simulated radio in virtual time,
so relaying, partitions, link delay, lost fragments and the three-minute range timeout are checked by
execution instead of by argument. Since 1.7.0 it also covers the photo pipeline as rules: a JPEG
measured and hashed without a decoder, too wide and too heavy refused, a request asked for rather than
broadcast, pieces that must agree with the digest they carry, a transfer that expires, the 32-photo /
6 MB cache, groups and who a bulk invite must skip, and `JpegExif`, the one EXIF field a portrait needs,
read from the APP1 segment in the core rather than by a device library — twelve tests build those
segments by hand, including an APP1 that runs past the end of the file and an IFD that claims thousands
of entries, and every failure answers "no idea" rather than throwing. The build also rejects device
imports, a core `Frame` type, and any engine call to `Radio.onSend`.

The harness lives in `src/test/java/com/sidle/protocol/sim/`: a `VirtualClock` where one tick is
one simulated second, a `SimulatedNetwork` with directed links, range, delay, loss and partitions, a
`SimulatedRadio` that can fragment a Cell and reassemble it only when whole, a `SimulatedPhone` that
puts the real `MeshGossipProtocol` behind the real `RadioTransport`, a seeded fault injector, and
`MeshInvariants` checked at the end of every run (no frame delivered twice, no delivery log that walks
backwards in time, no dead radio holding frames). It never ships: Gradle compiles `src/main/java`. No
sleeps, no threads, no wall clock in any assertion except the one wall-clock budget that guards the
fast-forward test.

`RadioTransport` and `InMemoryRadio` are deliberately stateful adapters; protocol values and rule
transitions are immutable. `ReverseEncryption` is a reversible **test fake only**, not cryptography.
Production Android/BLE and real cryptographic adapters are intentionally outside this portable core.

## Android app

`android/` is a complete Android application built on this core: BLE gossip transport, encrypted
store-and-forward messaging, Keystore-backed identity, a foreground service, and a driving guard.
The core sources are compiled into the app module directly, so there is exactly one implementation
of the protocol. `MeshController` reaches the radio, the clock and the photo folder through `MeshRadio`,
`Time` and `PhotoFiles`, which is what lets two of them run in one process under test. See `android/README.md` for the build, and `DELIVERY.md` for what ships, what was
verified on this machine, and what still needs a two-phone field test.
