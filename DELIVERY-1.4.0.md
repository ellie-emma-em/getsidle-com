# FaceNook 1.4.0 — delivery

Version 1.4.0 (versionCode 11) is Phase 4: **a private room now has a key of its own.** Before this
release a room message was written in the clear and then sealed once per member, which meant the
room had no secret — only a set of envelopes. Now a room holds a 32-byte key, every body in a private
room is sealed with it, and the key is replaced when somebody leaves.

The rest of the release is the hygiene that was queued behind it: the Bluetooth code no longer calls
anything deprecated above API 32, `MotionMonitor` lost its dead override, the Gradle wrapper moved to
8.14.9, and `build.gradle` uses assignment syntax. **The lint report reads "No issues found."** — the
first release where that sentence is true rather than nearly true.

What is still *not* done, and is not dressed up: the transport still sends **one envelope per member**.
A room key does not shrink the envelope count yet; it makes the body one ciphertext and the audience
explicit. Group-visible receipts (every member seeing who received what) also remain Phase 4 work and
are deferred with a reason in §37.

Everything below was produced and checked on the build machine in this repository. Nothing was run on
a phone; see "Not verified" at the end.

---

## Files

| Path | What it is |
| --- | --- |
| `src/` | portable Java 8 core, `com.thefacenook.protocol.core` — no Android imports at all |
| `android/` | the app, `com.thefacenook.app`, minSdk 26, targetSdk 36, no INTERNET permission |
| `build.sh` | compiles the core, runs every test, checks portability, emits `build/facenook-core.jar` |
| `ROADMAP.md` | the phases; 1.4.0 is Phase 4, 1.5.0 is Phase 5 |
| `DELIVERY-1.0.6.md` … `DELIVERY-1.3.0.md` | previous delivery notes, kept verbatim |

The source archive leaves out `android/signing/` (the release keystore and its passwords) and
`android/local.properties`, so the zip is shareable without handing out the ability to sign as
FaceNook. Both stay in the repository on this machine, which is what keeps the certificate constant
across releases. The **1.1.0 source zip did include them** — keep that older archive to yourself.

---

## 35. Two layers, and what the second one actually buys

Every envelope was already sealed end-to-end with the per-peer ECDH key: that layer answers *who this
phone is willing to hand this envelope to.* It was never enough for a room, because the room itself
had no secret. A body was a string, wrapped separately for each member.

1.4.0 adds the second layer. In a private room the body becomes:

```
\u0001RS1:<room>:<epoch>:<keyId>:<base64url(iv ‖ ciphertext)>
```

AES-256/GCM, 12-byte IV from `SecureRandom`, 128-bit tag, and **the header is the AAD** — so the room,
the generation and the key id are authenticated, not merely attached. Editing `:0:` to `:1:` in transit
does not produce a readable message under another generation; it produces a failed tag. There is a
test for exactly that.

What this buys, honestly:

- **The audience is explicit and checked.** The words now live under a key that only current members
  hold, so "who can read this" is a property of the room, not of a list built at send time.
- **A departure is enforceable.** The leaver keeps the generation they already had — their own history
  stays readable, which is the right thing — and cannot open anything sealed after the rotation. This
  is the first release where that sentence is true by construction and by test rather than by "we
  stopped sending them envelopes".
- **History survives rotation.** The ring keeps old generations, so a room's transcript does not go
  dark when the key moves. `RoomSeal.open` tries the named generation first and then walks
  newest → oldest.

What it does **not** buy yet: fewer envelopes. One envelope per member is still how a body reaches a
room, and each of those is still per-peer sealed. Collapsing a room message to a single flood-fillable
envelope is the next transport change, not this one.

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
  non-members, and frames for rooms this phone does not have, are logged and dropped:

```
Ignored a room key for a room this phone does not have
Ignored a room key from outside Kitchen
```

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
  recorded, so a phone that missed a departure catches up exactly once and a phone that saw two
  departures does not rotate twice for one of them.
- **Out of range is not a decision.** Silence for 180 seconds removes nobody from anything, so it never
  rotates a key. A key that changed because a radio slept would be a key that leaks to whoever is left
  standing after a bad minute.

**Deferred, with the reason:** receipts are still visible to the sender only. Making them
group-visible means every member's `DeliveryLedger` has to learn the whole audience's confirmations,
which is a receipt-routing change (fan-out plus storage plus a migration of the confirm sheet). Doing
it in the same release as key rotation would have put two unverified transport changes under one
untested-on-hardware build, which is how you lose the ability to tell which one broke.

## 38. Reading, and what happens when the key is missing

`LocalStore.receiveEnvelope` now goes in this order: room frame → key frame → sealed body → plaintext
room line (still accepted, see §39) → plaintext message.

A sealed body names its room in the header, so a phone can tell *which* key it needs before it tries to
open anything, and a message it cannot open is dropped with:

```
Could not read a message in Kitchen: that room's key has not arrived yet
```

It is **not stored**, so it does not appear as a hole in the transcript, and there is no partial state
to clean up. The transport does still acknowledge it, because the ack means "this envelope reached this
phone", which is true. The consequence is worth stating plainly: the sender sees *delivered* while the
receiver sees nothing. Holding an unopenable body until its key arrives is a real option and the right
fix; it needs its own storage and expiry rules, so it is written down here rather than half-built.

## 39. Upgrading from 1.3.0, and the plaintext fallback

Rooms created by 1.3.0 have no key. Nothing breaks, and nothing is silently sent in the clear:

- The first phone to speak in such a room, **if it is the rotator**, mints generation 0 and hands it to
  every member: `Set the key for Kitchen (2 copies)`.
- Any other phone is refused with a sentence that says why: *"This room has no key yet. The member with
  the lowest identity in the room mints it, and it arrives when that phone is in range."*
- A sealed body from a phone that has the key is accepted only if this phone can open it; a 1.3.0 phone
  would see it as an ordinary line of noise, which is exactly the failure mode that made this release
  worth doing.

Plaintext room lines are still *accepted* so two phones on different versions can talk in a room that
has no key yet. That fallback is a deliberate bridge, it is logged, it is the first thing to delete in
1.5.0, and it is the one place where the guarantee is "as good as the other phone".

## 40. Storage schema 5

| Field | Meaning |
| --- | --- |
| `roomKeys` | room id → `{"stamp": "<16 hex>", "keys": [{"epoch": 0, "key": "<base64url>"}]}` |

Old fields are unchanged and old schemas still load. `RoomKeyRing` re-derives key ids from the stored
bytes on load rather than storing them, so a corrupted id cannot survive a restart and quietly point
at the wrong generation.

The **backup now carries room keys**, because a backup that restores a room you cannot read is a
backup that lies. That raises the stake on the sentence the Backup card already says: the file is not
encrypted, and it can now read every room this phone can. Restore union-merges generations and keeps
the stamp the phone already had, so restoring an older file cannot roll a room's key backwards.
Import summary: `Restored 42 messages, 3 rooms, 5 peers, 2 room keys`.

## 41. What changed in the warnings

| Release | Lint result |
| --- | --- |
| 1.1.0 | 0 errors, 34 warnings |
| 1.2.0 | 0 errors, 1 warning (Gradle only) |
| 1.3.0 | 0 errors, 1 warning (Gradle only) |
| 1.4.0 | **0 errors, 0 warnings — "No issues found."** |

Four things closed it, none by suppression:

- **The Gradle version warning is gone because the wrapper moved.** Gradle 8.11.1 → 8.14.9, which is
  the version the lint detector was asking for. `./gradlew help --warning-mode all` is quiet.
- **The Groovy syntax warning it exposed is gone because the build file was fixed.** With 8.14 the
  space-assignment form (`namespace 'x'`, `minifyEnabled true`) is deprecated; all fifteen became `=`.
- **The BLE deprecations are gone, not ignored.** `BleMesh` now calls
  `writeCharacteristic(ch, value, type)`, `writeDescriptor(d, value)` and
  `onCharacteristicChanged(ch, value)` above API 32, checks the result against
  `BluetoothStatusCodes.SUCCESS`, and keeps the legacy calls below it behind a `@SuppressWarnings`
  that names the reason. `BluetoothAdapter.getDefaultAdapter()` became
  `BluetoothManager.getAdapter()`. `javac -Xlint:deprecation` reports nothing.
- **`MotionMonitor` lost its deprecated `onStatusChanged` override** and the import it needed.

## Tests

```
$ ./build.sh
Test result: 153 passed, 0 failed
Portability checks: PASS (Java 8 API/language target, no device imports, no core Frame, no engine send)
Artifact: build/facenook-core.jar
```

136 → 153. The difference is the security-critical part finally having tests of its own:

- **`RoomSeal` moved from the app into the core** (17 tests now cover it, 9 of them new): round trip,
  history readable after a rotation, a leaver cannot open post-rotation bodies, another room's key
  opens nothing, a changed body character is refused, an edited header does not authenticate, the room
  is readable from the header, typed text is never mistaken for a sealed body, empty and long bodies.
- **`RoomKeyGenerationTests`** (8) cover the frame on the wire, its strict decode, a key handed over for
  one generation being refused at another, the membership stamp moving only when it should, only the
  lowest identity rotating, a newcomer receiving the current generation and none of the past.
- `Harness` gained `assertTrue/assertFalse/assertEquals` overloads that take a sentence, so a failure
  says which of five things broke instead of "expected false".

Still the honest gap, unchanged from 1.3.0: **`LocalStore` has no unit tests.** It is `org.json` code
behind an Android `Context`, so schema 5, the room-key merge and the unopenable-body path rest on
review and the two-phone script, not on the suite. Moving those rules into a pure core type
(`ChatExport` already fits) was scheduled with this phase and did not land; it is now the top item
carried into 1.5.0, and saying so here is the point of writing it down.

## Verified on the build machine

```
$ ./gradlew assembleRelease bundleRelease lintDebug
BUILD SUCCESSFUL
Lint: No issues found.

$ aapt2 dump badging app-release.apk | head -1
package: name='com.thefacenook.app' versionCode='11' versionName='1.4.0'
        compileSdkVersion='36' targetSdkVersion='36' minSdkVersion='26'

$ apksigner verify --print-certs app-release.apk
Signer #1 certificate SHA-256 digest:
a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7

app-release.apk   113164 bytes
app-release.aab   201376 bytes
```

The certificate is the same one every release since 1.0.1 has used, so 1.4.0 installs over 1.3.0 and
keeps the identity, the stored conversations, the peer keys and the room membership. minSdk stays 26;
there is still no INTERNET permission.

## Install and first run

```
adb install -r FaceNook-1.4.0.apk        # over 1.3.0; identity and history are kept
```

Two phones, fifteen minutes. Steps 1–2 are unchanged and still mandatory — a phone must have met the
other phone once before any room message can reach it. Steps 4 onward are the new behaviour.

1. **Both phones:** open the app, grant Bluetooth and notification permissions, and stay on the home
   screen until each shows the other under "Nearby".
2. **Phone A:** say something in the open room; B shows it with a receipt. The open room has no key by
   design and is never sealed.
3. **Phone A:** **New room** → *Kitchen* → invite B; **B** accepts. Log on A: `Invited to Kitchen`,
   then `joined Kitchen` and `Handed the key for Kitchen to peer <B>`.
4. **Phone A:** tap the room title → **Members**. The sheet ends with **Room key: generation 1**.
   A room created after this update starts at generation 1 (epoch 0) and the newcomer received it.
5. **Phone B:** send a line. It appears on A. A's log says nothing about keys — B used the generation it
   was handed. Then A sends a line; B receives it. Two members, one key.
6. **Phone A:** **Remove member → peer B**. A's log: `Rotated the key for Kitchen to generation 2
   (1 copy)`. The members sheet now says **generation 2**.
7. **The check that matters:** B, still holding the old generation, sends a line. A cannot read it —
   A's transcript shows nothing and the log says `Could not read a message in Kitchen: that room's key
   has not arrived yet`. Say out loud that the removal is now cryptographic and not merely polite, and
   that B's older history stays readable on B's phone.
8. **Phone B:** open the backup card, export, then restore the same file: `Restored 0 messages, 0 rooms,
   0 peers, 0 room keys` — a merge with itself changes nothing.
9. **Upgrade path:** if a room was created before this update it shows **Room key: none yet** until the
   rotator next speaks; on that phone the first send logs `Set the key for <room> (n copies)`.

## Known limits, stated plainly

- **One envelope per member, still.** The room key makes the body one ciphertext and the audience
  explicit; it does not reduce the number of envelopes a room message becomes. A room of six is six
  wrapped copies.
- **A message that arrives before its key is lost.** It is logged and not stored (§38). Holding it is
  the next fix, not this one.
- **The rotator has to be reachable for a rotation to happen.** If the lowest-identity member is out of
  range when somebody leaves, the room keeps working on the old generation until that phone is back.
  The alternative — electing a rotator over the air — is more traffic and more ways to disagree.
- **Plaintext room lines are still accepted** for phones still on 1.3.0 (§39). That is a bridge, and it
  is the first thing to remove.
- **Blocking and hiding are local** and never announced: no frame, no receipt, nothing on the wire.
- **A removed member keeps what they already read.** The rotation stops future messages; it cannot
  unlearn history.
- **The backup is not encrypted**, and it now carries room keys. It is exactly as safe as the folder
  you choose.
- **`LocalStore` is untested by the suite** (§Tests). Review is not proof.
- **Names are still hashes.** `peer 3f9a1c02`; signed usernames are Phase 5.
- **Range is not distance.** "In range" means reachable through the mesh, possibly over a relay; 180
  seconds of silence means out of range, and being out of range never rotates a key.

## Not verified — please read

No phone, no emulator and no `adb` exists on this machine. I compiled, ran 153 core tests, ran lint and
signed the APK; I did not watch a single frame cross a radio. Untested on hardware: everything in
1.1.0–1.3.0, plus key distribution on accept, rotation on removal, generation display, and the
backup's room keys. The two-phone script above is the outstanding check, and it is the single biggest
risk in this delivery — a GCM tag that fails on a real radio looks exactly like a message that never
arrived. Lines to read:

```
Set the key for Kitchen (2 copies)             — a legacy room was given its first generation
Handed the key for Kitchen to peer 3f9a1c02    — one generation, sealed to one newcomer
Rotated the key for Kitchen to generation 2    — somebody left and the rotator noticed
Received the key for Kitchen                   — a generation was adopted from the rotator
Ignored a room key because it is not newer     — a replay or a stale frame, refused
Could not read a message in Kitchen            — the key for that body has not arrived
Said it in Kitchen (2 copies)                  — still one envelope per member
Receipt from 3f9a1c02 …                        — signed, verified against the stored key
```

If something fails, paste `adb logcat -s FaceNook:V` and I will work from the log rather than guess.

## Going to Play (when you're ready)

The bundle is included. Nothing about 1.4.0 changes the Play story: no INTERNET permission, Bluetooth
and location-for-Bluetooth declared with the standard wording, no account, no server, nothing
uploaded. The Data-safety answer gains nothing new — the backup file is still the only thing that
leaves the app, it is written where the user chooses, and the app itself does not transmit it. The
privacy policy needs a real change when photos arrive in Phase 5, not before.
