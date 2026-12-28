# Sidle

Sidle is an offline messenger. It lets phones that are physically near one another talk directly
and carry each other's messages when they fall out of range — without an account, a server, or a
connection to the internet.

That last clause is not a feature, it is the design. Every widely used messenger sits around a
service you must trust: it holds your messages, it knows who you message, it stands in the path
between you and everyone else. Sidle removes that middleman entirely. There is no backend to
compromise, no address book to scrape, no message log to leak. The only phones that ever touch a
Sidle message are phones that were, at some point, within radio range — and the ones that carry a
message along see only its sealed outer layer — an encrypted envelope they cannot open, never the
message it carries.

## How it works

Sidle behaves the way nearby people do.

**Discovery.** Phones find each other over Bluetooth Low Energy. No login, no permission to your
contacts, no directory that records who is online. A phone simply learns who is near it, and stops
noticing them when they leave.

**The open room.** Every phone carries a single shared public conversation. Anyone in range can
post or read it, and any phone that carries one of those messages along can read it too. Messages
in the open room are signed — so you always know who posted them — but not encrypted by design. It
is a public square, not a private conversation.

**Private messages.** When you write to one person, the message is sealed with their key. Only
they can open it. Phones that relay it to extend its range never see the contents.

**Store and forward.** When your recipient is out of range, your message does not go to anything in
the cloud. It passes from phone to phone until it reaches them, with duplicates suppressed and a
bounded lifetime. Delivery is never guaranteed, and Sidle says so plainly. A message that actually
reaches your recipient is confirmed by a signed receipt, but if nobody is in range to carry it the
message simply fails to arrive, and nothing will tell you until the other person writes back. There
is no read receipt, and no promise of delivery.

**Names and pictures.** What everyone else sees of you is a hash of your public key — the same on
every phone, so no one can impersonate you. Your display name and picture are derived from that hash
by a fixed function, so every phone that has your key shows the same name and picture with no room
to claim something unusual about you, and nothing for anyone to intercept in transit. They are never
transmitted, requested or fetched from a peer — only ever computed locally.

**Identity.** A phone's identity is a key pair that exists only on that phone — never copied,
never recovered, never rotated. Its identifier is a hash of the public key, so anyone holding that
key can verify it without a directory. Reinstalling Sidle starts a fresh identity; nothing links
one installation to the next.

## What you can do

- **See who is around you.** Your phone shows the people in range right now and drops them when they
  move away. No roster, no "last seen" pulled from a server.
- **Take part in the open conversation.** Anyone within range can post and read freely.
- **Talk one to one.** Messages that only the other person can open. To block someone is a local act
  — their messages stop reaching your phone and nothing else changes.
- **Keep your own history.** Everything stays on your phone; nothing about it lives anywhere Sidle
  could reach — no cloud copy, no mirror, no path to leave the device it arrived on.

## Why it's offline by design

The design choices, stated plainly.

**No accounts.** Identity is a key pair on your phone. Lose it and that identity is gone for good —
on purpose. That permanence is what makes the signatures trustworthy: no two installations can pose
as the same person.

**No internet.** Sidle never opens a connection to the internet — the app does not even request the
permission to. It reaches other phones over Bluetooth and local Wi-Fi only.

**No central failure.** There is no company to shut down, no database to leak, no update that could
turn your privacy back off. The protocol is your code, and its core is pure Java — portable enough
to run anywhere, not tied to any one platform.

**Bounded by design.** Every phone keeps a fixed amount of state and clears it by a fixed policy.
Nothing grows without limit, so a broken connection or a crowd can't turn the app into a black hole
for data.

## The code

Three parts share this repository.

**The protocol core.** Pure Java, no dependencies, no Android imports. Every rule — how phones
discover, sign, seal, relay and suppress duplicates — lives here, in code that runs on a plain JDK.
This is the whole of Sidle's behavior; everything else exists to connect it to a phone.

**The Android app.** The Bluetooth transport, storage, interface and application around the core.
It compiles the same core that the standalone tests use, so the app and the core can never drift
apart.

**The website.** The home page and documentation at <https://getsidle.com>.

## Build and verify

The core needs only a JDK. JDK 17 is used for development; the build targets Java 8 for
portability.

```sh
./build.sh                  # core + tests; writes build/sidle-core.jar
./apptest.sh                # Android app tests on the JVM
./selftest.sh [serial]      # debug-only cases on an attached device or emulator
```

Verification for this working tree: **310 core checks passed** (including the portability gates),
**80 app JUnit tests passed**, and a release build with Android lint, R8 and resource shrinking all
clean. The core suite runs a deterministic mesh simulation — a virtual clock, directed links,
range, delay, loss and partitions — against the real gossip engine. Simulation is not a substitute
for two phones on one Bluetooth stack; the real discovery, delivery and battery behavior require
physical-device testing.

## Code layout

```text
src/main/java/com/sidle/protocol/
├── extension/   Radio, Battery, Geolocation, Interest, InterestStore and Motion contracts
└── core/        values, rules, gossip, persistence models and radio transport

src/test/java/com/sidle/protocol/
├── core/        test-side helpers (a mock radio and codec)
├── test/        dependency-free unit and integration checks
└── sim/         deterministic simulated mesh

android/app/src/main/    application and production Android adapters
android/app/src/test/    JVM tests for the app layer
android/app/src/debug/   debug-only self-test and loopback radio; never in release builds

docs/                    website
```

## More detail

For the intended architecture, wire formats and message behavior — what every concept means, the
keys and identities, the public room, private conversations, carrier handling, component boundaries
and guarantees — read **[ARCHITECTURE.md](ARCHITECTURE.md)**; it is the authoritative
specification. For how the Android app is built, signed and packaged, see **[android/README.md](android/README.md)**.

One honesty note: the architecture calls for hybrid classical and post-quantum confidentiality for
private messages. The current implementation uses classical P-256 ECDH, HKDF-SHA256 and AES-256-GCM;
the post-quantum target (R15) is not yet implemented.
