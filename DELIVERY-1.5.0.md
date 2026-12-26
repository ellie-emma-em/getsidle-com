# FaceNook 1.5.0 — delivery

Version 1.5.0 (versionCode 12) is Phase 5: **a phone can say what it is called, and a message that
arrives before its key is no longer thrown away.** Three things changed, and one thing was deleted.

- **Names.** A phone can choose a name up to 32 characters, sign it with its own key, and publish it,
  sealed, to every peer whose key it holds. A name is shown only after the signature checks out
  against the key this phone learned from that phone directly. Every decision in the app still keys
  on the identity hash: a name replaces eight hex characters on a screen and nothing else.
- **Held bodies.** A sealed room body that arrives before its generation did is stored, deduplicated,
  capped at 200 and dropped after seven days, then opened when the key is adopted — instead of being
  logged and lost. That was the last place in the app where a delivery could be silently unrecoverable.
- **Merge rules moved into the core.** Ordering, trimming, the backup union and the room-key union
  now live in `HistoryMerge`, with tests, instead of in `LocalStore` behind an Android `Context`.
- **Deleted:** the plaintext room-line fallback. An unsealed room line is refused, visibly, rather
  than read. Room words are always words a room key opened.

Still **not** done, and not dressed up: photos. The `photoDigest` field ships and is carried in every
name frame, but no image pipeline exists — that is 1.6.0 (§45). The transport still sends **one
envelope per member**; a room key makes the body one ciphertext, it does not shrink the fan-out.
Group-visible receipts remain deferred. **The lint report reads "No issues found."** for the second
release running.

Everything below was produced and checked on the build machine in this repository. Nothing was run on
a phone; see "Not verified" at the end.

---

## Files

| Path | What it is |
| --- | --- |
| `src/` | portable Java 8 core, `com.thefacenook.protocol.core` — no Android imports at all |
| `android/` | the app, `com.thefacenook.app`, minSdk 26, targetSdk 36, no INTERNET permission |
| `build.sh` | compiles the core, runs every test, checks portability, emits `build/facenook-core.jar` |
| `DELIVERY.md` | this file — what 1.5.0 does and does not do |
| `ROADMAP.md` | the phases; 1.5.0 is Phase 5, 1.6.0 is Phase 6 |
| `DELIVERY-1.0.6.md` … `DELIVERY-1.4.0.md` | previous delivery notes, kept verbatim |

The source archive leaves out `android/signing/` (the release keystore and its passwords) and
`android/local.properties`, so the zip is shareable without handing out the ability to sign as
FaceNook. Both stay in the repository on this machine, which is what keeps the certificate constant
across releases. The **1.1.0 source zip did include them** — keep that older archive to yourself.

---

## 35. Two layers, and what the second one actually buys

Unchanged from 1.4.0, restated because everything in 1.5.0 sits on top of it.

Every envelope is sealed end-to-end with the per-peer ECDH key: that layer answers *who this phone is
willing to hand this envelope to.* It was never enough for a room, because the room itself had no
secret. In a private room the body is now a second ciphertext:

```
\u0001RS1:<room>:<epoch>:<keyId>:<base64url(iv ‖ ciphertext)>
```

AES-256/GCM, 12-byte IV from `SecureRandom`, 128-bit tag, and **the header is the AAD** — so the room,
the generation and the key id are authenticated, not merely attached. Editing `:0:` to `:1:` in transit
does not produce a readable message under another generation; it produces a failed tag. There is a
test for exactly that.

What this buys: an explicit, checked audience; an enforceable departure (the leaver keeps the
generation they had, and cannot open anything sealed after the rotation); and history that survives
rotation, because the ring keeps old generations and `RoomSeal.open` walks newest → oldest.

What it does not buy: fewer envelopes. One envelope per member is still how a body reaches a room.

## 36. Where a key comes from

- **Founding.** `createRoom` mints generation 0 from 32 `SecureRandom` bytes. The key id is the first
  eight hex characters of `SHA-256(epoch ‖ key)`, so it can be printed, compared and logged without
  anyone learning the key.
- **Distribution.** When a phone accepts an invitation, the rotator hands over the current generation
  as a `RoomKeyFrame` (wire: `\u0001RK1|room|epoch|keyId|base64url(key)`), sealed to that member alone.
- **What crosses the wire is the generation, not the material.** The frame carries the key itself, so
  it must already be sealed — and it carries *one* generation. A newcomer gets what the room says from
  now on and cannot derive what it said before they arrived. Tested.
- **Adoption is gated.** `RoomKeyRotation.isNextGeneration` accepts only a strictly newer epoch, so a
  replayed frame cannot roll a room back and make old ciphertext readable again. Frames from
  non-members, and frames for rooms this phone does not have, are logged and dropped.

## 37. Rotation: on departure, and only then

- **Joining does not rotate.** The newcomer is handed the current generation. There is nothing to
  protect from them: they are a member now.
- **Leaving or being removed rotates.** The new generation is wrapped to every remaining member and
  never to the one who left. Log line: `Rotated the key for Kitchen to generation 2 (2 copies)`.
- **The rotator is not elected.** `RoomKeyRing.rotatorOf(room)` is the accepted member with the lowest
  identity hash — a deterministic offline answer, no traffic, no tie-break conversation. If that phone
  is out of range, the rotation happens when it next speaks.
- **A stamp stops double rotation.** The membership stamp is 16 hex characters of SHA-256 over the
  sorted joined identities. A rotator rotates only when the stamp has moved since the rotation it
  recorded, so a phone that missed a departure catches up exactly once.
- **Out of range is not a decision.** Silence for 180 seconds removes nobody from anything, so it never
  rotates a key.

**Deferred, with the reason:** receipts are still visible to the sender only. Making them
group-visible means every member's `DeliveryLedger` has to learn the whole audience's confirmations,
which is a receipt-routing change (fan-out plus storage plus a migration of the confirm sheet). It
stays deferred because it is the one remaining change that alters the envelope format, and it needs a
three-phone test that this machine cannot run.

## 38. Reading: five outcomes, and none of them is "silently lost"

`LocalStore.receiveEnvelope` goes in this order:

1. room frame → 2. key frame → 3. name frame → 4. sealed body → 5. **refused** unsealed room line →
6. plaintext private message.

A sealed body names its room in the header, so a phone can tell *which* key it needs before it tries
to open anything. Three things can then happen:

| Case | What happens |
| --- | --- |
| the key is held and the tag verifies | stored as a room line, `Received.MESSAGE` |
| the key is held and the tag fails | held anyway; it will be retried and will still fail, and it expires in seven days |
| the key is missing | held; `Received.UNKEYED`; log `Could not read a message in Kitchen: that room's key has not arrived yet` |
| the line arrived unsealed | **refused**, `Received.PLAIN`, log `Dropped an unsealed room line from peer 3f9a1c02` |

Held bodies (§43) are flushed the moment a generation is adopted, so the common case — a body racing
the key frame that was sent to the same phone — resolves without anybody pressing anything. What is
left after seven days is dropped, and that is stated in the log rather than left implicit.

The transport still acknowledges an envelope it cannot open, because the ack means "this envelope
reached this phone", which is true. The difference from 1.4.0 is that the words are now kept.

## 39. Upgrading from 1.4.0, and what happened to the plaintext fallback

- **1.5.0 installs over 1.4.0** with the same certificate; identity, conversations, peer keys, room
  keys and room membership are all kept, and the store upgrades from schema 5 to schema 6 in place.
- **The plaintext room-line fallback is gone.** 1.4.0 accepted a room line that had never been sealed,
  as a bridge for phones still on 1.3.0. 1.5.0 refuses it: the room key is the whole point, every
  member of a room holds a generation by now, and accepting unsealed words would let one phone put
  words into a room that no other phone can check. A 1.3.0 phone that speaks in a keyed room is
  therefore dropped with a visible line, which is the honest outcome: it could not have read the
  replies either.
- **A 1.4.0 phone in the same room still works.** Room keys and sealed bodies are unchanged on the
  wire. It simply will not show names, and it drops held bodies instead of keeping them.

## 40. Storage schema 5 (kept for reference)

| Field | Meaning |
| --- | --- |
| `roomKeys` | room id → `{"stamp": "<16 hex>", "keys": [{"epoch": 0, "key": "<base64url>"}]}` |

`RoomKeyRing` re-derives key ids from the stored bytes on load rather than storing them, so a corrupted
id cannot survive a restart and quietly point at the wrong generation.

## 41. What changed in the warnings

| Release | Lint result |
| --- | --- |
| 1.1.0 | 0 errors, 34 warnings |
| 1.2.0 | 0 errors, 1 warning (Gradle only) |
| 1.3.0 | 0 errors, 1 warning (Gradle only) |
| 1.4.0 | **0 errors, 0 warnings — "No issues found."** |
| 1.5.0 | **0 errors, 0 warnings — "No issues found."** |

Nothing new was suppressed to get there. The two unused private helpers this release created
(`shortHash` in both activities, once `displayName` replaced them) were deleted rather than left to
rot, the string they used went with them, and `javac` reports no warnings at all for core or app.

## 42. A name is a claim, signed by the phone that makes it

`Profile` is the whole of it, in the core, with 16 tests.

```
\u0001PR1|<identityHash>|<name>|<updatedAtMillis>|<photoDigest|->|<base64url signature>
```

The signature covers `FaceNook profile v1|<identityHash>|<name>|<instant>|<digest>` — the wire form
minus the signature itself — so the name, the instant and the photo digest are all bound together.
SHA256withECDSA over the phone's existing P-256 key: no new key material, no new trust anchor.

Four refusals, in order, and each one is a line in the log rather than a crash:

1. **The frame must decode.** A malformed frame is `Ignored an unreadable name from peer 3f9a1c02`.
2. **It must name its sender.** `Ignored a name that claims to belong to someone else` — a name for
   somebody else is not a name, it is an attempt to be someone else.
3. **The signature must check out** against the key this phone learned from that phone **directly**.
   No key, no check, no name: an unchecked name is a rumour, and it is not stored.
4. **It must be newer.** A frame claiming an instant at or before the name already held is ignored, so
   a replay cannot walk a name backwards.

Names are checked by `Profile.decode` and by `Profile.cleanName`, the same function the person typing
sees, so nobody can choose a name another phone would have to refuse: trimmed, 1–32 characters, no
control characters, no `|`.

**What a name is not.** It is not an identity, not a proof of anything except that this key said this
word at this instant, and not a substitute for the hash anywhere that decides anything — blocking,
hiding, rooms, keys, receipts and range all still key on the identity hash. Every screen that shows a
name still shows the hash in the identity footer. And because a phone's key never changes, a name is
only as trustworthy as the phone it came from: FaceNook does not verify that the person typing is who
they claim, and it never will without an account, which is the thing this app does not have.

How a name travels: as an ordinary sealed envelope addressed to one peer, so it is delivered, relayed
and acknowledged like a message. It is published when the name is set, and again for each peer the
first time this phone sees it after a change. A peer that is out of range learns the name when the
mesh next reaches it — names do not expire, so a late one is still true.

## 43. Held bodies: what is kept, for how long, and what is thrown away

`SealedHold` in the core: an immutable value, 11 tests.

| Rule | Value | Why |
| --- | --- | --- |
| cap | 200 bodies | a phone that is handed a hundred keyless bodies by a stranger must not grow without bound |
| lifetime | 7 days | a key that has not arrived in a week is not coming; the sender has long since seen "delivered" |
| dedupe | by the sealed text itself | the same body relayed by three phones is one body, and it opens once |
| order | arrival order | a released line keeps the order it arrived in, and is stored at that instant |
| naming | the envelope's wire id | so a line recovered later is stored under the id its receipt already used |

A body that is not a sealed body is never held; a body that cannot parse is dropped rather than kept
for a week to fail again. When the key is adopted, the hold is drained and every body that opens
becomes a normal room line — same code path as a live arrival (`roomLine`), so a recovered message and
a timely one cannot drift apart. Log:

```
Read 3 messages in Kitchen that had been waiting for this key
```

The honest cost: a body released from the hold is dated by **when it arrived**, not when it was sent,
because the envelope's own instant died with the envelope. It is behind the words by however long the
key took, and the transcript says so by placing it there.

## 44. Merge rules, now proven rather than reviewed

1.4.0's tests ended with an admission: `LocalStore` had no tests, so the backup union, the ordering,
the caps and the room-key merge rested on review. Two things fixed that.

**The rules moved into the core.** `HistoryMerge` (12 tests) holds:

- `merge`: union of messages by id, existing wins, and a stored line is upgraded only by a stronger
  delivery state (`STATE_DELIVERED`), never downgraded — so restoring an old backup cannot un-deliver
  a message. Parts stay local.
- `ordered`: by `(createdAtMillis, id)`. The id tie-break matters: two lines in the same millisecond
  must not swap places between launches.
- `trimmed`: keeps the newest 2000 and drops the oldest.
- `mergeKeys`: union of room-key generations by epoch, existing wins, and **no stamp downgrade**, so an
  older backup cannot roll a room's key backwards.
- `profilesToForget`: which peers to drop when the profile cap (200) is exceeded — those with no
  conversation on this phone first, oldest first.

`LocalStore` now calls these instead of repeating them, and its import reports the count the merge
actually added, so `Restored 42 messages, 3 rooms, 5 peers, 2 room keys` is computed rather than hoped.

**Five value types moved into the core too** — `Envelope`, `MessageRecord`, `PeerProfile`,
`RoomRecord`, `BucketedRssi` — which is what made the merge rules portable in the first place. The
app compiles the core as a second source root; nothing in the core imports Android.

What is still true: `LocalStore` itself — `org.json`, files, `Context` — is exercised by the two-phone
script, not by the suite. The difference from 1.4.0 is that the rules it applies are now the ones
with tests.

## 45. Names on screen, and photos not yet

- **Rendering.** `MeshController.displayName(identityHash)` returns the verified name, else
  `peer 3f9a1c02`, `You` for this phone, `unknown` for a missing id. Every list, transcript,
  members sheet, receipt sheet and invitation now goes through it; every place that used to paste
  `"peer " + shortId` is gone, and so are the two private helpers that did the pasting.
- **Setting one.** A **You** card on the home screen shows the current name with the hash beside it,
  and **Set your name** opens a one-field dialog. A refusal is shown as its own sentence, because the
  same refusal would come back from every phone that received the frame.
- **Photos: deferred to 1.6.0, deliberately.** The frame has a `photoDigest` field and `PeerProfile`
  stores it; no image is captured, resized, stored or sent in this release. A 720p JPEG at ~150 KB is
  an image pipeline, a storage decision and a privacy decision (a portrait is identifying in a way a
  name is not), and none of those belong in the same release as a new wire frame. The field ships now
  so the frame does not have to change when the pipeline arrives.

## 46. Storage schema 6

| Field | Type | Meaning |
| --- | --- | --- |
| `version` | 6 | bumped from 5; old files still load |
| `myProfile` | string | this phone's own signed name frame, empty until a name is chosen |
| `myProfileAt` | long | when it was set, by this phone's clock |
| `profiles[].name` | string | the peer's claimed name |
| `profiles[].ver` | boolean | true only when this phone checked the signature |
| `profiles[].pat` | long | when the peer said it set the name |
| `profiles[].photo` | string | the announced digest, or empty; no image is stored |
| `held` | array | `{sealed, room, sender, at}` — at most 200, gone after seven days |
| `roomKeys` | map | unchanged from schema 5 |
| `messages[].audience` | array | unchanged: who a room line was addressed to |

The backup carries names and held bodies along with everything else, because a backup that restores
a conversation without the names in it is a backup that loses something. It remains unencrypted, and
§"Known limits" says so again.

## 47. What 1.5.0 changed in numbers

| | 1.4.0 | 1.5.0 |
| --- | --- | --- |
| core tests | 153 | **231** |
| lint | 0 errors, 0 warnings | 0 errors, 0 warnings |
| schema | 5 | 6 |
| APK | 113164 bytes | 121556 bytes |
| AAB | 201376 bytes | 210210 bytes |

The 78 new tests are the price of the three new core types and the five value types that moved in:
`ProfileTests` 16, `SealedHoldTests` 11, `HistoryMergeTests` 12, `EnvelopeTests` 12,
`MessageRecordTests` 10, `RoomRecordTests` 8, `PeerProfileTests` 10 (two new for names).

## Tests

```
$ ./build.sh
Test result: 231 passed, 0 failed
Portability checks: PASS (Java 8 API/language target, no device imports, no core Frame, no engine send)
Artifact: build/facenook-core.jar
```

What the new tests actually press on:

- **`ProfileTests` (16)** — a name round-trips; a tampered name, instant or digest fails verification;
  a signature lifted from one identity does not verify for another; a frame that names somebody else
  is refused at decode; control characters and `|` are refused; leading and trailing control
  characters are trimmed away; 32 characters pass, 33 do not; an empty name is refused; a frame longer
  than 512 characters is refused before parsing; `sign` uses the injected seam, so the same frame
  verifies with a fake checker and fails with a fake that lies.
- **`SealedHoldTests` (11)** — a body opens once its key arrives and leaves the hold; a body whose key
  is still missing stays; the same sealed text twice is one body; a body older than a week is dropped;
  the cap drops the oldest; opened bodies come back in arrival order with their sender; another room's
  body does not open with this room's key; a body that can never parse is dropped rather than kept; an
  empty hold opens nothing; the envelope a body arrived in is remembered.
- **`HistoryMergeTests` (12)** — a restore that contains nothing new changes nothing; a duplicate id
  keeps the stored line; only a delivered state upgrades; ordering ties are broken by id; trimming
  keeps the newest; a room key union never loses a generation and never lets an older file overwrite a
  newer key; a key with a lower epoch than the stored one is refused; the profile cap drops a peer with
  no conversation before one with one.
- **`PeerProfileTests` (10)** — a name is shown only after a signature has been checked; a claim is
  kept but not shown until then; a name survives a later sighting and new interests; the profile a name
  was added to is untouched; the key travels as a copy in both directions.

Still the honest gap: **`LocalStore` itself has no unit tests.** It is `org.json` code behind an
Android `Context`, so files, migrations and the receive order rest on review and the two-phone script.
What changed is that the policy it applies is now tested; what did not change is that the wiring
around it is not.

## Verified on the build machine

```
$ ./gradlew assembleRelease bundleRelease lintDebug
BUILD SUCCESSFUL
Lint: No issues found.

$ aapt2 dump badging app-release.apk | head -1
package: name='com.thefacenook.app' versionCode='12' versionName='1.5.0'
        compileSdkVersion='36' targetSdkVersion='36' minSdkVersion='26'

$ apksigner verify --print-certs app-release.apk
Signer #1 certificate SHA-256 digest:
a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7

app-release.apk   121556 bytes
app-release.aab   210210 bytes
```

The certificate is the same one every release since 1.0.1 has used, so 1.5.0 installs over 1.4.0 and
keeps the identity, the stored conversations, the peer keys, the room keys and the room membership.
minSdk stays 26; there is still no INTERNET permission.

## Install and first run

```
adb install -r FaceNook-1.5.0.apk        # over 1.4.0; identity and history are kept
```

Two phones, twenty minutes. Steps 1–2 are unchanged and still mandatory — a phone must have met the
other phone once before any room message can reach it.

1. **Both phones:** open the app, grant Bluetooth and notification permissions, and stay on the home
   screen until each shows the other under "Nearby".
2. **Phone A:** say something in the open room; B shows it with a receipt.
3. **Names:** on A, **You → Set your name** → `Ruth` → Save. A's log: `Your name is now Ruth`. Within a
   few seconds B's Nearby list shows `Ruth` instead of `peer 3f9a1c02`, and B's log says
   `Now calling 3f9a1c02 "Ruth"`. On B's Members sheet and transcripts the same name appears.
4. **A name that lies:** type 33 characters, then a name containing `|`, then nothing at all. Each is
   refused with its own sentence; nothing is published and the old name stays.
5. **Rooms, as before:** A creates *Kitchen*, invites B, B accepts. Log: `Handed the key for Kitchen to
   peer <B>`. Members sheet ends with **Room key: generation 1**.
6. **Held body:** on A, remove B, then send a line before B's phone has noticed (or simply start B with
   its radio off, let A send, then bring B back). A's log says
   `Rotated the key for Kitchen to generation 2`; when B's key frame arrives on B, B's log says
   `Read 1 message in Kitchen that had been waiting for this key` and the line appears.
7. **Refused unsealed line:** only reproducible with a 1.3.0 build, so treat it as a code path to read
   rather than a script step. The line is `Dropped an unsealed room line from peer …`.
8. **Backup:** export on B, restore the same file: `Restored 0 messages, 0 rooms, 0 peers, 0 room keys`
   — a merge with itself changes nothing. Export on A and restore on B: B gains A's name, because a
   name is just a frame and the peer key that checks it is in the file too.

## Known limits, stated plainly

- **One envelope per member, still.** The room key makes the body one ciphertext and the audience
  explicit; it does not reduce the number of envelopes a room message becomes.
- **Photos are not in this release.** `photoDigest` ships without an image pipeline (§45).
- **A body held for seven days is dropped.** The sender saw "delivered" a week earlier; the receiver
  sees a log line and no message.
- **A recovered line is dated by arrival**, not by when it was sent (§43).
- **The rotator has to be reachable for a rotation to happen.** If the lowest-identity member is out of
  range when somebody leaves, the room keeps working on the old generation until that phone is back.
- **A 1.3.0 phone is refused in a keyed room** (§39). It could not read the replies anyway.
- **Blocking and hiding are local** and never announced: no frame, no receipt, nothing on the wire.
- **A removed member keeps what they already read.** The rotation stops future messages; it cannot
  unlearn history.
- **A name is a claim.** It proves which key said it, not who is holding the phone, and it never
  replaces the hash anywhere that decides anything.
- **The backup is not encrypted**, and it now carries names and held bodies as well as room keys.
- **`LocalStore` is untested by the suite** (§Tests). Its rules are tested; its wiring is not.
- **Range is not distance.** "In range" means reachable through the mesh, possibly over a relay; 180
  seconds of silence means out of range, and being out of range never rotates a key.

## Not verified — please read

No phone and no emulator is available on this machine. The `adb` binary is installed but has nothing
to talk to: there is no device on this host, and no `/dev/kvm`, so an Android virtual device could only
run under software emulation. What an emulator calls Bluetooth is a virtual controller (`rootcanal`),
experimental and not installed here; it is not two real radios and not a substitute for the field test.
I compiled, ran 231 core tests, ran lint and
signed the APK; I did not watch a single frame cross a radio. Untested on hardware: everything in
1.1.0–1.4.0, plus name publishing and verification between two real phones, a held body released by a
real key frame, and the schema 5 → 6 upgrade of an existing install. The two-phone script above is the
outstanding check, and it is the single biggest risk in this delivery — a signature that fails on a real
keystore looks exactly like a name that never arrived. Lines to read:

```
Your name is now Ruth                        — this phone signed and stored its own name
Now calling 3f9a1c02 "Ruth"                   — a name verified against a key learned directly
Ignored a name from 3f9a1c02: the signature did not match   — a frame that lied
Ignored a name that claims to belong to someone else       — a frame that named another phone
Read 1 message in Kitchen that had been waiting for this key  — the hold paid off
Dropped an unsealed room line from peer 3f9a1c02           — 1.5.0 refusing what 1.4.0 accepted
Rotated the key for Kitchen to generation 2                — somebody left
Received the key for Kitchen                               — a generation was adopted
```

If something fails, paste `adb logcat -s FaceNook:V` and I will work from the log rather than guess.

## Going to Play (when you're ready)

The bundle is included. Nothing about 1.5.0 changes the Play story: no INTERNET permission, Bluetooth
and location-for-Bluetooth declared with the standard wording, no account, no server, nothing
uploaded. The Data-safety answer gains one item — a user-chosen name that is shared with peers — and
nothing else. The privacy policy needs a real change when photos arrive in 1.6.0, not before.
