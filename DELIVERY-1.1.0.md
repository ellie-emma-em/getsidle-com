# FaceNook 1.1.0 — delivery

The version that turns the app from "two phones can talk" into "everyone in range is in one room".
The room needs no invite, has no owner, cannot be renamed, and every message in it says how many
phones hold a copy — with a tap that names them.

Sections 1–18 (versions 1.0.1 → 1.0.6) live in `DELIVERY-1.0.6.md`, shipped alongside this file.

## Files

| File | What it is |
| --- | --- |
| `FaceNook-1.1.0.apk` | Signed release build, sideload or `adb install` |
| `FaceNook-1.1.0.aab` | Android App Bundle of the same build, for Play Console |
| `FaceNook-1.1.0-source.zip` | Full source: portable protocol core + Android app + Gradle project |
| `SHA256SUMS.txt` | Checksums of the three files above |

`FaceNook-1.1.0.apk` is signed with the same **release-candidate** key as 1.0.1 → 1.0.6
(certificate SHA-256 `a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7`), so it
installs straight over 1.0.6 and keeps every stored message and identity.

Package `com.thefacenook.app`, `versionCode 8`, `versionName 1.1.0`, `minSdk 26`, `targetSdk 36`.
Still **no `INTERNET` permission**: there is no server to talk to.

## What changed in 1.1.0

### 19. There is now a room, and nobody has to accept anything

The conversation list opens with **Nearby**, above the one-to-one chats. It is the open room: every
phone in range is already in it, so there is nothing to invite, accept, rename or leave. The row
says so — *"2 phones in range · open to everyone nearby · no invite needed"* — instead of offering
an edit that would be a lie.

The room's identity is a fixed 128-bit id derived from a constant seed (`OpenRoom`, `GroupId`), so
every phone in the world computes the same room id without a server, an account, or a first contact.
Its display name is a constant, `Nearby`, and there is no code path that could change it. Private
rooms (Phase 3) get ids from randomness instead, and their names are freely changeable by members
who accepted — the two rules never mix.

Sending is one sealed copy per member: the room id, the audience and the words all travel inside an
envelope that only that member can open. A phone relaying those copies carries ciphertext it cannot
read, learns nothing about which room they belong to, and sees only that some envelopes went past.
That is also why the open room can be open *and* private: openness is who is in it, not what is on
the wire.

### 20. Every room message says how many phones have it, and tapping says which

An outgoing room line reads `delivered 2 of 3 · 14:22`. The count comes from the recipient's own
receipt, not from the transport having sent bytes. Tap the line and you get the sheet:

- how many of how many have confirmed,
- which peers have confirmed (by identity hash prefix),
- which have not yet,
- and a sentence explaining that a phone out of range has not refused anything, it simply has not
  answered.

The ledger behind it is `DeliveryLedger` in the portable core, rebuilt from the stored facts every
time the screen is drawn (`DeliveryLedger.restored`), so the count survives a restart and cannot
drift from what was actually stored. A line flips to `delivered` only when every sealed copy has
been confirmed.

### 21. "Left range" is a line in the transcript, not a guess

Presence is now a rule, and the rule is the one you asked for: **180 seconds without a word from a
peer and they are out of range.** Nothing has to happen for that to become true, which is why the
controller re-reads the watch every 15 s instead of waiting for a frame — silence is a function of
elapsed time, so both snapshots are read at their own instant (`OpenRoom.notes`).

What lands in the transcript is quiet, centred, and in the order things happened:

```
        peer 3f9a1c02 came into range · 14:19
        peer 3f9a1c02 left range · 14:22
        peer 3f9a1c02 is back in range · 14:31
```

Both phones write these lines for themselves, from what each actually observed: they are local
markers, never sent, never forged, and never a claim about anybody else's view. Restarting the app
writes nothing false: the watch is seeded from the last-seen time in every stored profile before the
first tick, and that first tick is treated as the baseline rather than as a hundred departures.

The same presence decides who the room reaches. A peer that has said nothing for three minutes is
not in the audience, so a message sent then is not addressed to them and the receipt sheet will not
list them — the message is not lost, it is simply not claimed to have reached a phone that was not
there.

### 22. Receipts are signed, and a lost one heals itself

Receipts used to be `A|<message id>`, which proves only that some phone in the mesh said so. In 1.1.0
a receipt is `A|<message id>|<acker id>|<signature>`: ECDSA P-256 over
`FaceNook receipt v1|<message id>|<acker id>`, checked by the sender against the public key it
already holds for that identity. A receipt that cannot be verified is logged and dropped rather
than counted — *"Receipt rejected: bad signature from 3f9a1c02"* — because a count nobody can defend
is worse than no count. The old two-field form is still accepted for direct messages, so a 1.0.6
phone in the mesh keeps working.

Receipts are repeated for 120 s, and now also re-armed: if the sender is *still* offering an envelope
this phone already has, that means the receipt never arrived, so the receipt is offered again. A
lost receipt therefore heals itself instead of leaving a message permanently "unconfirmed".

### 23. The model the next four phases will render — and 123 tests to hold it

Phase 1 of the roadmap is implemented in the portable core, with tests, before any screen depends on
it. Nothing in this list imports a device class; `./build.sh` enforces that, and enforces Java 8.

| Type | What it decides |
| --- | --- |
| `GroupId` | 128-bit room identity; `fromSeed` for the open room, random for private ones; names never identify a room |
| `Presence`, `RangeWatch` | the 180 s rule and the exact instant each state began, so a transcript can stamp it |
| `GroupChat` | `BROADCAST` vs `PRIVATE`; invited / joined / left; rename refused for the open room and refused to non-members; one-deep invites; leaving is not deletion |
| `InviteLedger` | outstanding invites per (room, invitee), deduplicated, 30-minute expiry |
| `DeliveryLedger` | addressed set, confirmations, who is missing, `counter()` → `"2 of 3"`, rebuildable from storage |
| `VisibilityRules` | local block (refused at the door) and local hide (stored, exported, not shown) |
| `RoomKey`, `RoomKeyRing` | 32-byte generations with public key ids, full history, `rotatorOf(room)` = accepted member with the lowest identity hash |
| `EncryptionDomain` | OPEN for the open room; SEALED for private rooms, direct messages and requested data |
| `ChatExport` | JSON export, format 2, `hidden` and `sealed` flags, optional exclusion, plus the room keys a backup needs |
| `RoomMessage` | the sealed-plaintext codec a room line travels in: `\u0001RM1|<room>|<audience>|<body>` |

Storage went to schema 2 to hold what the room needs: `room`, `aud` (the sealed audience) and
`parts` (one wire id and confirmation time per member). Loading is tolerant of schema 1, so the
upgrade is in place: open 1.1.0 over 1.0.6 and your direct conversations are still there.

## Tests

```
$ ./build.sh
Test result: 123 passed, 0 failed
Portability checks: PASS (Java 8 API/language target, no device imports, no core Frame, no engine send)
```

123 core assertions, up from 61 in 1.0.6. The new ones are in
`src/test/java/com/thefacenook/protocol/test/GroupModelTests.java` (~26 cases: room identity,
membership, rename rules, invite dedupe and expiry, the range rule, delivery ledger and its restart
behaviour, hiding vs blocking, export shape) and
`src/test/java/com/thefacenook/protocol/test/RoomFlowTests.java` (room message codec round-trips,
audience sealing, presence markers — including that a marker is stamped with the instant the state
began, not the instant it was noticed).

## Verified on the build machine

```
./build.sh                           123 passed, 0 failed, portability PASS
./gradlew assembleRelease \
          bundleRelease lintDebug    0 errors, 34 warnings
apksigner verify                     same certificate SHA-256 as 1.0.1 → 1.0.6
aapt2 dump badging                   versionCode 8, versionName 1.1.0, minSdk 26, targetSdk 36
```

The 34 lint warnings are all `SetTextI18n` (the app builds its English strings in code rather than in
`strings.xml`) plus one note that a newer Gradle exists. No new warning category was introduced.

## Install and first run

```
adb install -r FaceNook-1.1.0.apk
```

On both phones: turn **Nearby mode** on, grant the Bluetooth and notification permissions, and leave
the app open on the lock screen or in the foreground for the first minute.

Then, to see 1.1.0 doing its job:

1. On both phones open **Nearby** from the top of the conversation list.
2. The header should read **2 phones in range**. If it reads 1, the two phones have not heard each
   other yet — wait up to a minute; the scan/connect cycle is deliberate.
3. Send a message from one phone. On the other it appears with `peer <8 hex> · ` and the time; on the
   sender it reads `delivered 1 of 1`.
4. Tap that `delivered 1 of 1` line: the sheet should list exactly one confirmed peer.
5. Walk one phone out of range (or just switch its screen off and leave) for **more than three
   minutes**. On the phone that stayed, the room gets a centred line: `peer <8 hex> left range`, and
   the header drops to **1 phone in range**. Then bring it back: `… is back in range`.

What to expect in `adb logcat -s FaceNook:V`: `Said it in Nearby (1 copies)`, `Receipt from <8 hex>`,
and — when someone crosses the range rule — `Presence: peer <8 hex> left range`.

## Known limits, stated plainly

- **"In range" means reachable through the mesh, not measured distance.** Presence is inferred from
  authenticated traffic, including traffic that arrived by relay, because that is what the room
  actually delivers over. The distance estimate (`Distance.NEAR` < 50 m) is still shown elsewhere in
  the app but is not what decides room membership — a phone heard three hops away is in the room, a
  phone standing next to you that has said nothing for three minutes is not.
- **A room message only reaches peers whose public key this phone has.** That requires one direct
  contact first, exactly as direct messages always have. The send button refuses with a sentence
  saying so rather than silently addressing nobody.
- **Markers are what *this* phone observed.** Two phones in the same room can legitimately have
  slightly different marker lines, because one of them may have been asleep.
- **Leaving range is not leaving the room**, and nothing in this build can make it so: there is no
  "remove member" in the open room because the open room has no membership to edit.
- **Private rooms are not in this build.** Invite, consent, revocation, per-member hide, room-key
  rotation and group-visible receipts are modelled and tested in the core (Phase 1) but have no
  screens yet — that is Phase 3 and 4.

## Not verified — please read

There is no Android device, emulator or `adb` on this machine, so everything above is verified by
compilation, lint, signed-artifact inspection and 123 portable-core assertions. Nothing in this
build has been run on a phone. The parts most worth watching on your two phones are the ones that
need real radios: whether the header reaches **2 phones in range** promptly, whether the receipt
counter moves without a manual refresh, and whether the three-minute range line appears when you
expect it.

If something misbehaves, `adb logcat -s FaceNook:V` is the whole story, as before. The lines that
matter here are `Said it in Nearby (n copies)`, `Receipt from …`, `Receipt ignored: no key for …`,
`Receipt rejected: bad signature from …` and `Presence: …`.

## Going to Play (when you're ready)

1. `android/signing/keystore.properties` and `android/signing/facenook-release.jks` are the current
   release-candidate key. Keep them, or every future update needs a new install.
2. Upload `app-release.aab`. Version 1.1.0 / code 8 is already set.
3. The Play listing needs a privacy policy: the app collects nothing, sends nothing, and stores
   everything encrypted on the device. That is easy to write and worth writing before review.
