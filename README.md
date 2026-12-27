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
- **Start a private chat.** Two people, sealed end to end. The invitation, the answers, the words
  and the portraits travel in envelopes only the addressed phone can open. Signed delivery receipts
  are separate, unencrypted frames.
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
- A private chat has two seats and one lifetime. Once either person leaves or is removed, that chat
  is finished, so a delayed invitation or acceptance cannot reopen it.
- A receipt answers for a message this phone actually opened, not merely for an identifier it saw,
  and it keeps being repeated until the sender stops asking. A message whose queued copy was dropped
  or purged says "not confirmed" instead, because this phone no longer knows whether it arrived.
- There is no weaker fallback. If the other phone has not supplied an authenticated ML-KEM
  capability, sending fails and says so; it never quietly falls back to plaintext or v1.
- Legacy private `B|` plaintext and classical pending queue entries are dropped during upgrade, so a
  plaintext private body written before the upgrade is never offered to the air again.

## Quantum-resistant confidentiality

Message content is protected with a **hybrid** key exchange: the classical P-256 ECDH that Sidle
already used, combined with **ML-KEM-768**, the key-encapsulation standard from NIST FIPS 203. The
two shared secrets are mixed with HKDF-SHA256 into an AES-256-GCM key, and every message carries a
fresh ephemeral key and a fresh ML-KEM encapsulation. For a v2 envelope sealed to authentic recipient
keys, recovering its plaintext is designed to require defeating both cryptographic components.

What that does and does not mean:

- **New message confidentiality is hybrid.** Correctly sealed v2 traffic is intended to remain
  confidential if either P-256 ECDH or ML-KEM-768 remains secure. This is not a guarantee of
  "quantum-proof" security.
- **Authenticity is not post-quantum.** Signatures and key-capability announcements still use
  classical ECDSA. A future adversary able to forge ECDSA could impersonate a sender or substitute a
  future capability bundle; correctly sealed recordings are not thereby decrypted, but active key
  substitution could compromise future conversations.
- **Metadata is visible.** Envelope identity hashes, message ids, timings, sizes, KEM key ids and
  the fact that two phones are talking are in the clear. Private room ids and bodies are encrypted;
  open and named-room ids and bodies are not. Sidle does not provide metadata anonymity.
- **There is no forward secrecy or post-compromise security.** The recipient's ML-KEM key is static.
  Recorded traffic plus both relevant recipient private keys can open that traffic while those keys
  remain available.
- **Nothing historical is retroactively protected.** Old private `B|` bodies were plaintext, and v1
  P-256-only ciphertext remains vulnerable to harvest-now-decrypt-later attacks.
- **Nobody has audited this.** "Hybrid post-quantum confidentiality" describes the design and its
  known-answer/protocol tests, not an independent security review.

## What travels in the clear

| Traffic | Who can read it | What is still visible |
| --- | --- | --- |
| Private chat, direct messages, membership controls, portrait requests and pieces | The sender and addressed phone | Envelope sender/recipient identity hashes, message ids, times, sizes, KEM key id and the shape of the exchange |
| Nearby and named-room messages | Anyone in range, and any phone carrying them | Author, room, time, message id and the text |
| Receipts and key announcements | Anyone in range | A message id was delivered, and whose keys belong to whom |
| Discovery | Anyone in range | Identity hashes, timing, rough distance, declared interests |

Your display name and portrait digest are not broadcast: they travel sealed to each phone that
already knows you, which is why a stranger sees a hash rather than a name.

An identity is the SHA-256 hash of a phone's public key, so two phones can recognise each other
without a registry. Signed messages and capabilities cannot authenticate as that identity without
the corresponding key; relayed discovery cells are only unauthenticated observations. This also
means Sidle is **not anonymous**. A name is only ever what its owner signed.

## On your phone

- The software P-256 identity key, the 64-byte ML-KEM generation seed and the app's state JSON are
  encrypted with AES-GCM under non-exportable Android Keystore wrapping keys. The P-256 private key
  and KEM seed are stored in the encrypted vault, separately from the encrypted app-state JSON;
  neither private key is claimed to be hardware-generated or included in a manual export.
- Portrait JPEGs are ordinary app-private files. They are not separately encrypted.
- Settings and crash diagnostics live outside the encrypted state file.
- Android cloud backup and device extraction are disabled for app data. A manual export is still
  plaintext: it holds conversations and peer public keys, and deliberately omits the private
  identity key. Exporting does not empty the live queues.
- Blocking is local and unannounced. It removes what this phone holds about that person and refuses
  their traffic; it does not recall anything, and it does not touch rooms shared with other people.
- The driving guard reads speed, never coordinates.

## Upgrade and compatibility limits

Old apps ignore the new `Q|` capability frames and reject v2 envelopes, so old endpoints cannot read
them and old relays do not forward them. Rolling back to an old queue parser may also delete queued
v2 entries. Upgraded endpoints and relays are therefore both needed; historical traffic cannot be
protected after the fact.

## Limits worth knowing before you rely on it

Delivery is best effort. A phone out of range for longer than a message lives (three days) never
receives it. Rooms are open, so treat anything said in one as public in principle. Two phones that
pass each other once may never meet again. The radio is Bluetooth: tens of metres, walls, battery
savers and the other phone's screen being off all matter.

Hybrid messages are much larger on the radio. A minimal v2 envelope and a signed capability
announcement are each roughly 2 KiB on the wire; at the default 20-byte GATT write payload, either
can take about 100 writes. Discovery and capability frames are currently emitted every cycle, and
per-cycle queue selection is item-count-based rather than MTU/byte/write-budgeted. Low-MTU delivery,
15-second sync-timeout pressure, fragmentation, physical BLE interoperability and multi-device
lifecycle behavior remain unverified.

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

The protocol flows from that script also have JVM/loopback coverage, but those tests do not
reproduce a real Android Keystore, camera, JPEG decoder or physical BLE radio.

The recorded verification for this revision is **342/342 core checks**, **122/122 app tests**, and a
successful clean offline minified release build. No physical device or emulator was attached, so the
on-device checks were not run.

## Requirements

Android 8.0 (API 26) or newer, a device with Bluetooth Low Energy, and the permissions the app asks
for on first launch: nearby devices, and location, which older Android versions insist on before
they will scan. Nothing else, and notably not the internet.

## More

[ARCHITECTURE.md](ARCHITECTURE.md) is the whole design in one place: the twenty hard requirements and
where each one is enforced, the wire grammar, how a message travels and what a receipt proves, room
membership, every bound, and what is deliberately not promised.
[CONFORMANCE.md](CONFORMANCE.md) is the record behind it: each defect that was found and closed, and
which suite proves what.
