# Sidle — roadmap to a group-first, production UI

Shipped: **1.0.6** (connects, sends within seconds, receipts for one-to-one messages, runs with the
app closed), **1.1.0** (the open room, signed receipts, presence markers, the whole Phase-1 model in
the core), **1.2.0** (private rooms: create, invite, accept, decline, rename, remove, leave, and
schema 3 storage), **1.3.0** (block, per-member hide, invitation ageing, backup and restore,
schema 4), **1.4.0** (a room key per private room, generations, rotation on departure, room keys
in the backup, schema 5, and a clean lint report), **1.5.0** (signed names, held bodies, the merge
rules moved into the core with tests, the plaintext room-line fallback deleted, schema 6), **1.6.0**
(the deterministic simulation harness — no app change at all, 231 → 246 tests), **1.7.0** (photos
asked for rather than broadcast, the peer sheet, affinity groups and multi-select invites, storage
schema 7, 246 → 310 tests) and **1.8.0** (the `MeshRadio`/`Time`/`PhotoFiles` seam, an on-device self-test
that runs inside a real Android runtime, and the three store bugs it found). **1.9.0–1.9.2** were production-UI and testing
releases (the sentences moved into `UiText`, 48 dp targets, spoken rows; room-key catch-up; and JUnit 4 +
Robolectric tests for the app's own code), **1.9.3** gave a room its live roster, **1.9.4** stopped counting
this phone in the nearby total and moved the app out of the status bar, **1.9.5** kept the message box
above the keyboard, put a peer's interests on their profile, and stopped a room claiming to be encrypted,
**1.9.6** took the room key away from rooms of three or more, which are channels, **1.10.0** made a
room and a private chat two different kinds of conversation rather than one conversation of two sizes
(a room is a channel anybody may join and leave, announced so that everyone in range sees one list of them,
and a private chat is two people who invited and answered each other and hold a key until one of them
leaves or blocks), and **1.11.0** renamed the app to **Sidle** — name, package, wire identifiers and
stored keys all at once, so that no part of the binary or the air carries the old name. Everything below is the next product, in dependency order. Each phase lands with portable-core logic and tests
first, then the Android adapters, then the screens.

## Decisions taken

1. **Group keys rotate on every membership change** — a join and a revocation both start a new
   generation. The room id never changes; only the key does.
2. **Everything except the open room is sealed**: private rooms, direct messages, and any data handed
   over on request (a profile photo). `EncryptionDomain` is the single place that answers which.
3. **Photos: JPEG, long edge ≤ 1280 px (720p), ≈150 KB.** Requested first, shared explicitly, never
   broadcast.
4. **The open room is fixed**: no rename, no invites, no leaving. Range decides who is heard, and
   being out of range is not a decision.
5. **A private room's name is changeable only by accepted members who have not revoked.**
6. **A group is a saved selection; tags are only a filter.** You can filter Nearby by interest to find
   people to invite, but matching tags never put anybody in a group and never will: a group admits
   nobody, grants nothing and is never announced. Anybody joining a conversation is invited one to one
   and has to accept.
7. **One image per profile, by design.** A phone publishes one portrait; publishing another replaces
   it in place. There is no album, no gallery and no second slot — the frame that carries a name carries
   one digest, so "which of their photos do you have" is never a question, and a person cannot be
   identified by a set of pictures they forgot they posted.

## Phase 1 — model in the core (done, 123 tests green, shipped in 1.1.0)

Pure types, no framework imports. These are the rules the screens will merely render.

| Type | Responsibility |
| --- | --- |
| `GroupId` | 128-bit, unchangeable room identity; names never identify a room |
| `GroupChat` | `Kind.BROADCAST` / `Kind.PRIVATE`; membership ledger (invited / joined / left); rename by accepted members only, refused for the open room; one-deep invites; leaving is not deletion; broadcast audience |
| `RangeWatch` + `Presence` | the 180 s out-of-range rule plus the exact instant each state began, so transcripts can mark it; ping cadence 45 s |
| `InviteLedger` | outstanding invites per (room, invitee); duplicates dropped; 30 min expiry so a lost invite can be retried |
| `DeliveryLedger` | addressed set, confirmations, who is still missing; feeds the counter, the sheet and the in-room receipt markers |
| `VisibilityRules` | local block (refused at the door) and local hide (stored, exported, not shown) |
| `RoomKey` / `RoomKeyRing` | 32-byte generations with public key ids; history keeps old generations; `rotatorOf(room)` = accepted member with the lowest identity hash |
| `EncryptionDomain` | OPEN for the open room, SEALED for private rooms, DMs and requested data |
| `ChatExport` | JSON of every room, `hidden` and `sealed` flags, optional exclusion, plus the room keys a backup needs |

## Phase 2 — the open room in the app (done, shipped in 1.1.0)

- One shared room per `GroupId` (`OpenRoom` derives it from a fixed seed, so every phone agrees).
  Membership is reachability under the 180 s rule rather than a distance bucket: a phone that has
  said nothing for three minutes is out, whatever the estimate says, and a phone heard through a
  relay is reachable through the mesh — which is what the room actually delivers over.
- Broadcast to the room's audience, one sealed copy per member, receipts fan back through
  `DeliveryLedger`: a live counter on every line, tap for the sheet of who confirmed and who has not.
- Presence markers in the transcript, written by every phone that saw the change: "peer 3f9a1c02
  left range · 14:22", "peer 3f9a1c02 is back in range · 14:31". Seeded from stored profiles at
  start-up so a restart writes no false markers.
- No rename affordance anywhere for this room; the title is a constant, and the row in the
  conversation list says so.

Closed in 1.11.0: the name. `FaceNook` was too close to two famous marks at once, so the app is now
**Sidle** — a verb for approaching someone sideways and taking the next stool, which is the shape of the
conversation the app is for. The rename is a clean break and was done as one movement rather than a label
change: `applicationId` and every package moved to `com.sidle.app`, the GATT service and characteristic
UUIDs, the open room's seed and every domain-separation string that derives a key or a receipt now say
`sidle`, and so do the preferences, the keystore aliases, the notification channel and the backup format.
Nothing of the old name survives in the release APK, which is the point: a brand that can be read out of
the binary with `strings` is not gone. The cost is stated plainly — 1.11.0 is a new install, stored
messages and backups from 1.10.0 cannot be read by it, and a 1.10.0 phone in range speaks a protocol that
no longer matches. Every test carried over unchanged, which is itself the proof that the names were never
load-bearing: the core's 393 tests, the app's 60 and the on-device self-test's 8 all pass on the renamed
tree without an edit beyond the names. What this does not do: it does not clear a trademark search, and the
store listing still has to be distinguishable from the small `Sidle` apps that already exist.

Closed in 1.10.0: rooms and private chats as two kinds of thing, not two sizes of one thing. `GroupChat.Kind`
now decides everything that matters — a `ROOM` never mints a key and never seals, a `PRIVATE` chat of two
does and does until one of them leaves or blocks — so a room of two is still a channel and a private chat
is not defined by a member count that happens to equal two. Anyone holding a room broadcasts that it
exists; receivers dedupe by room id, keep the newest name for fifteen minutes of silence, drop anything
announced by a phone they blocked, and hide rooms they are already in, so what a person sees is one
honest line per room they may walk into. Joining needs no permission and leaving needs no notice, while a
private chat still needs an invitation, an answer, and the key that arrives with the answer. Old stored
groups are read for what they can only have been: three or more joined people were already a channel and
restore as a room; one or two were private and keyed and restore as a private chat. What is still open:
room messages are still copied once per member rather than broadcast once with content-hash ids, the
`RoomKey` classes are still there for private chats rather than a per-conversation handshake, and a phone
that joins a room learns the roster only from the phones that have spoken to it.

Closed in 1.9.6: the mechanism behind 1.9.5's words. A room of two — you and one other person, invited and
accepted — keeps its key and its sealing, because that is a private conversation. A room of three or more
now mints no key, seals nothing and accepts a plain room line, because a channel is about who is
interested, not about keeping a secret; each copy is still sealed to the member it was sent to, so relays
and strangers read none of it. `RoomPrivacy` holds the number, and its test holds the boundary. What is
still open after 1.10.0: the copy-per-member fan-out for room messages (broadcast once, with content-hash
ids), the room-key classes that 1.10.0 kept for private chats and could yet replace with a per-conversation
handshake, and a private conversation that re-handshakes instead of holding one key for as long as it
exists.

Closed in 1.9.5: four things a person hit. The message box stayed under the keyboard, because an
edge-to-edge window is not resized for it and no activity had asked for `adjustResize`, so the keyboard
was reported to nobody; `SafeArea` now hears about it and moves the content, and the transcript keeps its
newest line in view while it moves. A peer's profile showed a name, a hash and a photo state but not the
interests the app asks everyone to type, so the sheet now lists them sorted and marks the ones you share.
Every portrait is 64 dp in both places a face appears. And a room said "encrypted end to end" in its
header: rooms are channels, not vaults, and only a one-to-one chat is encrypted — `RoomCopyClaimsTest`
now fails if a room ever says otherwise. What is *not* closed: a room still seals each copy per member
under a room key, which 1.10.0 gated to private chats and which a later release can replace with a session
handshake.

Closed in 1.9.4: two things a person could see. The line above the Nearby room said "1 phone in range" with
nobody else on the street, because it counted the phone doing the reading — screens now say "no one else
nearby" or "2 other phones nearby", and `OpenRoom.othersInRange` is the number they use. And the top of the
app drew underneath the clock and the status icons, because from Android 15 a window is drawn edge to edge
whether the app asks for it or not; `SafeArea` now pads the root view by the bars, the notch and the
keyboard.

Closed in 1.9.3: the room has a roster of its own, and it is live. `RoomRoster` in the core keeps the two
kinds of fact apart — membership is a decision that stands, and being in range is an observation that
expires after the same 180 seconds as everything else — so the sheet shows "Members · 2 of 4 in range
now", marks each member in range or out of range, and redraws once a second while it is open. A member
out of range stays on the list, because they are still a member.

Still open in Phase 2, deliberately: markers record only the phones this phone observed, and the roster is
that same partial view — no phone can honestly show a room's reachability for anybody but itself.

## Phase 3 — private rooms: invite, consent, multi-member, revocation (done, shipped in 1.2.0)

- Invite carries the room id and the name, sealed to one recipient; the invitee sees accept /
  decline on the home screen.
- Nothing is exchanged before both sides agreed, because the invitation itself is the only thing
  that crosses before consent — and it is sealed to the person being invited.
- Revoke = leave: remaining members keep the room and its name, history stays on every phone, the
  departed member can be invited back (a fresh invite is required — a join without one is refused).
- `RoomFrame` in the core, strict decode, 13 new tests; the app renders it as the member sheet.
- **Per-member hide inside a private room** was the one item left open here; it shipped in 1.3.0
  (see Phase 3.5).

## Phase 3.5 — courtesy and custody (done, shipped in 1.3.0)

Not in the original plan, added because a messenger with rooms but no way to quiet one person or
carry your own data is not usable yet.

- **Block**, local and silent: refused at the door before decryption, never acknowledged, never
  announced; relays of other people's envelopes unaffected; listed and undoable from the home screen.
- **Hide**, local and per room: the member stays in the roster and the audience, this phone stops
  showing their lines in that room and marks them `· hidden`.
- **Invitation ageing**: the store keeps when each invite was sent, so the screen can say "still
  waiting" versus "may have been lost", refuse a duplicate while one is live, and allow a retry
  afterwards. `DECLINE` became a recorded decision rather than a silence.
- **Backup**: one JSON document through the system file picker, unencrypted and said to be, identity
  key never included, restore merges by id instead of replacing.
- **Schema 4**, backwards compatible; `save()` split into `toJson()` + `save()` so export and storage
  cannot drift.

## Phase 4 — sealing that survives relaying (done, shipped in 1.4.0)

What shipped:

- **`RoomSeal` in the core**, not the app: AES-256/GCM, 12-byte IV, 128-bit tag, header
  `\u0001RS1:<room>:<epoch>:<keyId>:<payload>` and the header itself as associated data, so the
  room and the generation are authenticated rather than merely written down. Nine tests, including a
  leaver failing to open a post-rotation body and an edited header failing to authenticate.
- **`RoomKeyFrame`**: one generation crosses the wire, sealed to one member, strict decode, key id
  re-derived and compared so a frame that disagrees with itself is refused rather than repaired.
- **`RoomKeyRotation`**: `stamp(chat)` is 16 hex of SHA-256 over the sorted joined identities;
  `shouldRotateOnDeparture` rotates only when the stamp moved and only for `rotatorOf(room)` — the
  accepted member with the lowest identity hash; `isNextGeneration` refuses a replayed generation;
  `forNewcomer` hands over the current one and nothing else.
- **The app**: `createRoom` mints generation 0, ACCEPT hands the current generation over, LEAVE and
  REVOKE rotate, sealed bodies are opened newest → oldest through the ring, and the members sheet
  shows **Key: generation n**. Rooms restored from 1.3.0 heal when their rotator next speaks.
- **Schema 5**: `roomKeys` with the rotation stamp, union-merged on restore.
- **Hygiene that belonged to this phase**: the BLE API-33 GATT overloads with the legacy calls kept
  below, `BluetoothManager.getAdapter()`, `MotionMonitor`'s dead override removed, Gradle 8.11.1 →
  8.14.9, and the Groovy space-assignment syntax replaced with `=`. Lint: **No issues found.**

Still open, deliberately, and carried into 1.6.0:

- **Group-visible receipts.** Every member seeing who received what needs receipt fan-out, storage
  and a new confirm sheet. Two unverified transport changes in one release is how you lose the
  ability to tell which broke.
- **One envelope per room message.** The room key made the body one ciphertext; the envelope count is
  still the member count. It needs a three-phone test.

Two Phase-4 debts were paid in 1.5.0 and are recorded under Phase 5.

## Phase 5 — identity and custody (done, shipped in 1.5.0)

What shipped:

- **Signed names.** `Profile` in the core: wire `\u0001PR1|hash|name|updatedAt|photoDigest|signature`,
  SHA256withECDSA over the phone's existing key, strict decode, 1–32 characters, no control
  characters, no `|`. Shown only after the signature checks out against the key this phone learned
  from that phone directly; every decision still keys on the identity hash. 16 tests.
- **Held bodies.** `SealedHold` in the core: 200 bodies, seven days, deduplicated by the sealed text
  itself, drained the moment a generation is adopted, stored under the envelope's wire id so a
  receipt still names the line. 11 tests. A message that arrives before its key is no longer lost.
- **Merge rules in the core.** `HistoryMerge` (12 tests) now owns the backup union, the ordering by
  `(createdAtMillis, id)`, the 2000/200 caps, the room-key union by epoch and the "no stamp
  downgrade" rule; `LocalStore` calls it instead of repeating it.
- **Five value types moved into the core** — `Envelope`, `MessageRecord`, `PeerProfile`,
  `RoomRecord`, `BucketedRssi` — which is what made the rules portable.
- **The plaintext room-line fallback is gone.** An unsealed room line is refused with
  `Dropped an unsealed room line from …` rather than read; `Received.PLAIN` is the new outcome.
- **The app**: a **You** card with **Set your name**, `MeshController.displayName` used by every
  screen instead of pasting `peer xxxxxxxx`, names published to each peer as sealed frames, and the
  held bodies flushed with `Read n messages in <room> that had been waiting for this key`.
- **Schema 6**: `myProfile`, `myProfileAt`, `profiles[].name/ver/pat/photo`, `held`.
- 78 new core tests, 153 → 231. Lint still **No issues found.**

Deferred out of this phase, with the reason:

- **Photos.** The `photoDigest` field ships in every name frame and nothing fills it: a 720p JPEG
  pipeline (pick → transcode ≤ 1280 px → seal → send only after a request) is an image pipeline, a
  storage decision and a privacy decision, and none of them belonged in the release that introduced
  a new wire frame. Phase 6, and it will change the privacy policy, not before.
- **Tapping a message to open a profile sheet** — the data is now there (name, hash, likes, photo
  digest, verified flag); the sheet is a screen, not a rule, and moves with the photos.
- **One envelope per room message**, and **group-visible receipts** — both change the envelope format
  and both need a three-phone test this machine cannot run.

## Phase 5.5 — the mesh in a test (done, shipped in 1.6.0)

Not a phase of the product: the release where the protocol stopped being verified by argument.

What shipped:

- **A deterministic simulation harness** in `src/test/java/com/sidle/protocol/sim/`, test
  sources only: `VirtualClock` (one tick is one simulated second), `SimulatedNetwork` (directed
  links with range, delay, loss, partitions, radio-off, one ordered delivery queue), `SimulatedRadio`
  (the `Radio` seam; can split a Cell into MTU-sized fragments paced one per tick, released only when
  whole), `SimulatedPhone` (the real `MeshGossipProtocol` behind the real `RadioTransport`),
  `Simulation` (the single-threaded tick loop, fault helpers, `tickUntil`), `SeededFaults` (one
  `Random`, fixed draw order, heal every 40 ticks) and `MeshInvariants` (no duplicate delivery, no
  delivery log that walks backwards in time, no peer stored under the wrong identity, no dead radio
  holding frames it cannot send).
- **15 `SimulationMeshTests`** covering one-hop and two-hop relaying, convergence without a relay
  storm, duplicate-relay suppression, the 30 s staleness rule, the geolocation gate, partition and
  heal, radio outage, link delay in whole ticks, seed reproducibility, 600 faulted ticks with recovery,
  fragment reassembly, whole-frame loss on a missing fragment, the exact 180 000 ms range boundary,
  and eight phones × 3 000 ticks (fifty simulated minutes) inside a twenty-second budget.
- 231 → 246 tests; no production class changed, so the APK is the same size as 1.5.0's.

Still not covered, and not pretendable: the PHY (collisions, retransmission, congestion), real
advertising intervals and connection parameters, Doze/standby scan limits, OEM stack quirks, RSSI
physics and the battery model. The harness tests the rules of the mesh; a two-phone run still tests
the radio.

## Phase 6 — photos, reachability views and affinity groups (done, shipped in 1.7.0)

What shipped:

- **The photo pipeline**, in two halves that meet at a digest. Core: `PhotoMeta` measures and hashes a
  JPEG by walking its start-of-frame marker (`MAX_LONG_EDGE = 1280`, `MAX_BYTES = 220 000`,
  `MIN_BYTES = 256`) without decoding anything; `PhotoRequest` (`\u0001PQ1|`, 10-minute expiry) and
  `PhotoChunk` (`\u0001PC1|`, 1 024-byte pieces, at most 260) are the two frames; `PhotoInbox`
  reassembles per digest, refuses a piece that disagrees with the digest it carries, refuses a
  contradictory count, and expires an unfinished transfer after fifteen minutes; `PhotoIndex` caps the
  cache at 32 photos and 6 000 000 bytes and evicts the oldest. App: `PhotoFiles` reads the picked file
  on a worker thread with a 24 MB guard, samples to 1280 px, applies the EXIF rotation and walks JPEG
  quality down until the bytes fit. Filling the `photoDigest` field that 1.5.0 has carried since then
  needed **no wire change**, which was the point of shipping the field early.
- **`JpegExif`**, orientation read from the APP1 segment in the core — big or little endian, IFD0, tag
  `0x0112`, `NORMAL` for everything it does not understand — replacing `android.media.ExifInterface`
  and unit-tested with twelve hand-built segments, including the ways real files go wrong.
- **Request, then consent, then bytes**: nobody receives an image because a name mentioned it. A phone
  that wants one asks; the phone that owns it is shown the request on its own sheet and answering yes
  is the only thing that produces pieces. Asking is not consent, declining sends nothing, and a
  request that is never answered simply expires.
- **The peer sheet** from a tap: portrait if it is here, verified name or `peer 3f9a1c02`,
  `Identity <hash>`, "Name signed by this identity", the photo state (none / here / arriving n of m /
  offered), the consent block, **Ask for photo**, **Chat** and **Block**/**Unblock**. Nothing on it is
  a guess and looking at it announces nothing.
- **Affinity groups**: a name and up to 32 identity hashes kept on this phone, never announced;
  `BulkInvite.plan` decides who to ask (not this phone, not already in the room, not already invited,
  not blocked, at most 20 per action) and reports how many were skipped.
- **Multi-select in Nearby**: tick rows, then found a room, fill a room, or save the group — with the
  toast stating the true count rather than the flattering one.
- Storage schema 7 (`photos`, `affinity`), loading schema 6 unchanged; 246 → 310 tests
  (`PhotoTests` 27, `JpegExifTests` 12, `AffinityGroupTests` 10, `PhotoIndexTests` 8,
  `NearbyViewTests` 7); lint still "No issues found."; APK 121556 → 143100 bytes.

Not in this phase, and named as such: a transfer has no retry across a partition, so a request made as
someone walks away ends as nothing; a group is a selection you saved, not a membership that admits
people; and a portrait is identifying in a way a name is not, which is why the request exists at all. One portrait per phone is not on this list
because it is a decision, not a gap (see "Decisions taken", 3a).

## Phase 7 — a seam and a harness (done, shipped in 1.8.0)

No feature, no screen, one argument: the app could only be tested on two phones, and there were no two
phones. This phase made the app testable without a radio and then used the ability.

- **`MeshRadio`** — `start`, `stop`, `requestSync`, `relayQueueSize`, `takeRelays`, `requeueRelays` on
  top of `Radio`, plus `MeshRadioFactory`. This is the whole of what `MeshController` needs from a
  radio, and the one place `BleMesh` is constructed. The controller also takes a `Time` and a
  `PhotoFiles`; the three-argument constructor is unchanged, so the release build behaves exactly as
  it did.
- **`LoopbackRadio`** and **`SelfTest`** in `app/src/debug`, `SelfTestActivity` declared only in the
  debug manifest, package id `com.sidle.app.debug`: seven cases on a real Android runtime, two
  controllers in one process, a verdict on stdout.
- **`./selftest.sh [serial]`** — build, install, clear logcat, run, poll 300 s, print only the SELFTEST
  lines, exit non-zero on failure. This is the check to run before any release that touches storage,
  the keystore or photos.

Three defects found on the harness's first runs, all shipped in 1.7.0, all fixed here with a check that
fails if they return: a verified name erased a frame after it arrived (three rebuilds with
`PeerProfile`'s seven-argument constructor), receipts for control frames rejected as malformed (the id
rule expected 64 hex, the store mints 32), and those frames never retired because `applyReceipt` only
knew message records. See `DELIVERY.md` §52.

Still not covered: two real radios, a real camera's JPEG, a real crash mid-write. The emulator boots
under TCG with `ANDROID_I_WANT_MY_TCG=yes` (the old "37.3.10 deadlocks" note was wrong), but two guests
cannot share a virtual controller, so a two-radio test stays a hardware job.

## Phase 8 — production UI (part one done, shipped in 1.9.0; the rest is next)

Accessibility, motion, empty states, dark/light, large text and screen-reader passes. A clickable
prototype of the whole surface is reviewed before any layout XML is touched — and this app builds its
whole UI in code, so there is no XML to touch: the prototype review is about the screens themselves.

Done in 1.9.0: the sentences that carry a promise moved into the pure core as `UiText` with 38 tests
(plural agreement, the battery line, the delivery tally, the empty Nearby state, the spoken row); one
`contentDescription` sentence per Nearby row; `Info about Ruth` / `Chat with Ruth` on the row's buttons;
48 dp touch targets; `supportsRtl`; and a transcript that only eases when system animations are on.

Still open: a translation and large-text pass on a real screen, a TalkBack walk-through on hardware,
and the prototype review. Those need a person and a device.
