# Sidle

**Experimental offline messaging for Android over Bluetooth Low Energy.**

Sidle lets phones that are near each other find one another and swap messages with no account, no
server and no internet connection. Phones talk directly over BLE, and a message can be handed from
one phone to the next until it reaches someone further away. The app does not ask for Android's
`INTERNET` permission, because it has nothing to talk to.

This is research software. Delivery is a best effort, there is no anonymity, and the cryptography
has not been independently reviewed. Please read the boundaries below before relying on it.

[Project website](https://getsidle.com/) · [Source code](https://github.com/ellie-emma-em/getsidle-com)

## What you can do

- **Talk in a room.** The open Nearby room needs no invitation, and a named room is a label rather
  than a lock: anyone in range can see it, join it and read what is said in it. Room messages are
  signed by their author and readable by anyone who hears them — that is what a room is.
- **Start a private chat.** Two people, sealed end to end. The invitation, the answers, the words,
  the acknowledgements and the portraits all travel in envelopes only the addressed phone can open.
- **Message one person directly.** Same sealing, without the room around it.
- **Let other phones carry your message.** A phone that hears traffic for somebody else keeps it and
  offers it again later, within a hop budget, a lifetime and a queue size. Delivery is still not
  guaranteed: the other phone may never come near.
- **Publish a name, interests and a portrait.** Your name is a signed statement, not a claim about
  who you are in real life. A portrait leaves your phone only after somebody asks and you agree, and
  the bytes that arrive must match the digest your name announced.
- **Block a person, hide an author in one room, keep local lists.** These controls act on your phone
  and are not announced to anybody.
- **Export and restore.** Export writes a readable file wherever you choose. Restore merges what it
  finds into what the phone already holds.
- **Use the driving guard.** When it is on, speed from Android's location callbacks, or a manual
  switch, suspends sending and relaying.

## Private chats are private now, and were not before

Until this change, a private chat was only private in name. The invitation and the membership
notices were sealed, but the words themselves went out as a signed room broadcast: any phone in
range could read the text and pass it on, while the screen called the conversation encrypted. That
was a defect in the code, and the earlier documentation pass recorded it as a known gap instead of
fixing it. It is fixed now.

- Every private-chat body is sealed in an envelope addressed to one phone, and only that phone's
  key opens it.
- Membership decides who may send, read or acknowledge. An invitation that has not been accepted,
  and a member who has left or been removed, can do none of the three. Leaving purges queued bodies
  that were waiting to be sent.
- There is no weaker fallback. If the other phone has not proved a post-quantum key, sending fails
  and says so; it never quietly sends something breakable.
- Queues left behind by older builds are migrated or dropped, so a plaintext private body written
  before the upgrade is never offered to the air again.

## Quantum-resistant confidentiality

Message content is protected with a **hybrid** key exchange: the classical P-256 ECDH that Sidle
already used, combined with **ML-KEM-768**, the key-encapsulation standard from NIST FIPS 203. The
two shared secrets are mixed with HKDF-SHA256 into an AES-256-GCM key, and every message carries a
fresh ephemeral key and a fresh ML-KEM encapsulation. An attacker has to break both halves to read
the message.

What that does and does not mean:

- **Confidentiality** is post-quantum: traffic recorded today should stay closed to a future
  quantum computer, as far as the ML-KEM-768 parameters hold.
- **Authenticity is not.** Signatures are still classical ECDSA. A future quantum adversary could,
  in principle, forge a message; it could not read one.
- **Metadata is visible.** Identity hashes, message ids, timings, sizes, room identifiers and the
  fact that two phones are talking are all in the clear. Sidle protects what you said, not that you
  said it.
- **There is no forward secrecy.** Envelopes are sealed to long-term keys, so a phone's keys plus a
  recording of its traffic would open that traffic.
- **Nobody has audited this.** "Hybrid post-quantum" is a design claim backed by test vectors and
  protocol tests, not by an independent review.

## What travels in the clear

| Traffic | Who can read it | What is still visible |
| --- | --- | --- |
| Private chat, direct messages, membership controls, portrait requests and pieces | Only the two phones | Identity hashes, message ids, times, sizes, the room id, the shape of the exchange |
| Nearby and named-room messages | Anyone in range, and any phone carrying them | Author, room, time, message id and the text |
| Receipts and key announcements | Anyone in range | A message id was delivered, and whose keys belong to whom |
| Discovery | Anyone in range | Identity hashes, timing, rough distance, declared interests |

Your display name and portrait digest are not broadcast: they travel sealed to each phone that
already knows you, which is why a stranger sees a hash rather than a name.

An identity is the SHA-256 hash of a phone's public key, so two phones can recognise each other
without a registry — and a phone cannot claim an identity it does not hold the key for. It also means
Sidle is **not anonymous**. A name is only ever what its owner signed.

## On your phone

- The identity key and the app's state file are encrypted with AES-GCM under a non-exportable
  Android Keystore wrapping key. The identity key is generated in software, so it is protected as
  data rather than by hardware; the post-quantum private key sits inside the same encrypted state
  and is never exported anywhere.
- Portrait JPEGs are ordinary app-private files. They are not separately encrypted.
- Settings and crash diagnostics live outside the encrypted state file.
- Android cloud backup and device extraction are disabled for app data. A manual export is still
  plaintext: it holds conversations and peer public keys, and deliberately omits the private
  identity key. Exporting does not empty the live queues.
- Blocking is local and unannounced. It removes what this phone holds about that person and refuses
  their traffic; it does not recall anything, and it does not touch rooms shared with other people.
- The driving guard reads speed, never coordinates.

## Limits worth knowing before you rely on it

Delivery is best effort. A phone out of range for longer than a message lives (three days) never
receives it. Rooms are open, so treat anything said in one as public in principle. Two phones that
pass each other once may never meet again. The radio is Bluetooth: tens of metres, walls, battery
savers and the other phone's screen being off all matter.

## Building and checking

You need a JDK (9 or newer) and the Android SDK. Then, from the repository root:

```sh
./verify.sh
```

That one command runs everything that can be proved without a handset: the portable core suite with
a plain JDK, the app's own tests on the JVM under Robolectric, and a clean offline release build.

`./verify.sh` cannot tell you whether the radio works. Real BLE scanning and connections, the real
Android Keystore, camera and JPEG decoding, OEM lifecycle behaviour and battery use are properties
of hardware and of Android itself. Those live in an optional on-device smoke script:

```sh
./selftest.sh          # with a phone attached over adb
```

Each scenario in that script now also runs at build time against a real controller, so a regression
shows up in CI rather than in a manual run across a desk.

## Requirements

Android 8.0 (API 26) or newer, a device with Bluetooth Low Energy, and the permissions the app asks
for on first launch: nearby devices, and location, which older Android versions insist on before
they will scan. Nothing else, and notably not the internet.

## More

[ARCHITECTURE.md](ARCHITECTURE.md) describes how the pieces fit, what each requirement means, and
where the remaining limits are.
