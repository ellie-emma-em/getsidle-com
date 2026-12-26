# FaceNook 1.2.0 — delivery

Version 1.2.0 (versionCode 9) builds on 1.1.0. The open room, signed receipts, presence markers and
the Phase-1 protocol model all still work as they did; what is new here is **private rooms**:
invite, consent, rename, remove, leave, and the transcript that goes with them. The one thing this
release does *not* yet do is rotate a room key — that is Phase 4, and it is described plainly at the
end so nobody is surprised by it.

Everything below was produced and checked on the build machine in this repository. Nothing was run
on a phone; see "Not verified" at the end.

---

## Files

| Path | What it is |
| --- | --- |
| `src/` | portable Java 8 core, `com.thefacenook.protocol.core` — no Android imports at all |
| `android/` | the app, `com.thefacenook.app`, minSdk 26, targetSdk 36, no INTERNET permission |
| `build.sh` | compiles the core, runs every test, checks portability, emits `build/facenook-core.jar` |
| `ROADMAP.md` | the phases; Phase 3 is now shipped, Phase 4 is next |
| `DELIVERY-1.0.6.md`, `DELIVERY-1.1.0.md` | the previous delivery notes, kept verbatim |

The source archive deliberately leaves out `android/signing/` (the release keystore and its
passwords) and `android/local.properties`, so the zip is shareable without handing out the ability to
sign as FaceNook. Both stay in the repository on this machine, which is what keeps the certificate
constant across releases. Note that the **1.1.0 source zip did include them** — keep that older
archive to yourself, or delete it now that `DELIVERY-1.1.0.md` carries its text.

---

## 24. A private room is a room you were invited into

The open room is decided by range, so it needs no membership and no consent. A private room is the
opposite: it exists only among phones that each said yes, and every step that changes who is in it
is a message the others receive.

Creating one adds no reader. A room with you in it, alone, is exactly that — one phone. The name is
yours to type, and it is a label, not an identifier: the room id is derived once from your identity
and a random UUID (`GroupId.fromSeed`) and never changes, so a rename is a new name for the same
room, never a new room.

The invite goes out through the same sealed channel as a direct message, because it has to: the
frame carries the room id and the name, and both are only meaningful to the person being invited.
`RoomFrame` is a 512-character, four-field, base64url line:

```
\u0001RF1|kind|room-id|subject|name
```

`kind` is one of `INVITE`, `ACCEPT`, `DECLINE`, `RENAME`, `LEAVE`, `REVOKE`, `JOIN`. `subject` is the
64-hex identity the frame is about (an invitee, a leaver, a removed member); `name` is the room's
name where the frame means to change it. Decoding is strict: wrong marker, wrong field count, bad
base64, or a subject that is not 64 hex characters throws `IllegalArgumentException`, and the
existing "Ignored malformed mesh frame" path in the controller catches it. A frame that cannot be
read is not guessed at.

An invitation needs a public key this phone already holds. That is not a limitation of the frame,
it is the point: the frame is sealed to one recipient, so there must be a recipient to seal it to.
The invite picker therefore lists exactly the peers you have already met, and inviting anybody else
is refused with "FaceNook has no key for this phone yet — say hello to them first".

## 25. What each answer means, and who the room belongs to

- **Accept** sends `ACCEPT` back to the inviter, marks you a member locally, and opens the room. You
  are now in the audience of every later message.
- **Decline** sends `DECLINE` and marks the room declined. The inviter stops offering it. Declining
  is not a block: the invitation can be sent again.
- **`JOIN`** is the inviter telling the other *accepted* members that somebody new arrived. Everyone
  hears about every arrival, and the roster of the room is the same on every phone that is in it.
- **Rename** is allowed to accepted members who have not left. It travels as `RENAME` and is applied
  last-stamp-wins: a frame whose stamp predates the name already stored is ignored, so two phones
  renaming at once converge instead of ping-ponging.
- **Leave** sends `LEAVE` to the joined members. Your own copy of the room and its history stays on
  your phone and in your export; you simply stop being in the audience. Being out of range is *not*
  leaving — the room is kept and you reappear in it when the mesh finds you again.
- **Remove** sends `REVOKE` about one member to the remaining joined members. It is a leave performed
  by somebody else, with the same consequences, and it can be undone only by a fresh invitation.
  A join without an invitation is refused by the receiving phone.

The room's name is changeable only by members who accepted and have not been removed — that is the
decision you made, and it is enforced on the receiving side, not just hidden in the UI.

## 26. Sealing stays per recipient, on purpose

There is no shared group key in this release. A private-room message is sealed once per member, with
the same ECDH + AES-GCM path direct messages use, and the audience travels inside the sealed
`RoomMessage` (`\u0001RM1|room|csv|body`). Two consequences are worth stating because they are
choices:

1. **The set that can read a message is exactly the set it was sealed to.** No key ceremony can
   leave a stale copy readable by somebody who was removed.
2. **Revocation needs no re-keying.** Removing a member stops sealing to them; there is nothing to
   rotate afterwards.

The cost is one envelope per member per message, and the counter on each line says how many copies
went out (`Said it in <room> (3 copies)`). `RoomKey` and `RoomKeyRing` already exist in the core,
tested, with `rotatorOf()` and generations; Phase 4 is where they get used, once relaying makes a
shared key the cheaper option.

## 27. Storage schema 3, and what an upgrade does to 1.1.0 data

Rooms are a new top-level key, and the loader tolerates everything older:

```json
"rooms": [{"id": "...", "name": "Kitchen", "at": 1735, "named": 1735,
           "by": "<64 hex>", "members": [{"id": "<64 hex>", "state": "member"}]}]
```

`state` is `invited`, `member` or `left`. A missing `rooms` key (a 1.1.0 store) reads as "no private
rooms yet"; missing message fields still read as they did. The core test *"a room restored from
storage behaves like the room that was saved"* exists precisely to hold that line.

## 28. Screens

- **Home** gains an invitation row per pending invite: the room's name, who invited you, **Accept**
  and **Decline**. Accepting opens the room. Accepted rooms appear in the same list as the open
  room, each with `<n> members` and its latest line as the preview. **New room** is a button that
  asks for a name and opens the room it made.
- **Room** titles itself with the room's name — tapping the title opens the member sheet: the
  joined, the invited and the departed, each as `peer 3f9a1c02` with `(you)` where it applies, and the
  actions Rename, Invite someone, Remove member and Leave room. Leave asks first and says what it
  means. Every room change reports refusal as a toast rather than crashing a dialog.
- The input line explains why it is disabled: not a member, nobody in the room whose key is known,
  or offline (queued). Driving still overrides all of it — the reason shown is the one that matters.
- Notifications now name the room (`Kitchen · peer 3f9a1c02`) and deep-link into it, not into a
  direct conversation.

---

## Tests

```
$ ./build.sh
Test result: 136 passed, 0 failed
Portability checks: PASS (Java 8 API/language target, no device imports, no core Frame, no engine send)
```

Up from 123. The thirteen new tests cover `RoomFrame` (round-trip per kind, name escaping, every
rejection path: marker, field count, base64, subject length, oversize) and the private-room
lifecycle in `GroupChat` (invite → accept → join, decline, rename by a member vs. by an outsider,
rename on the open room refused, leave keeps history, revoke, re-invite after revoke, join without
invite refused, duplicate invites dropped).

## Verified on the build machine

```
$ ./gradlew assembleRelease bundleRelease lintDebug
BUILD SUCCESSFUL
Lint: 0 errors, 1 warning
```

The 34 warnings of 1.1.0 are gone: 33 were `SetTextI18n` literals, and all user-facing text now lives
in `strings.xml` (about a hundred resources, including the plurals `fresh_peers`, `relays_queued`,
`phones_in_range`, `room_members`, `queued_envelopes`). The remaining warning is not in the app:

```
gradle/wrapper/gradle-wrapper.properties: Warning: A newer version of Gradle than 8.11.1 is
available: 8.14.9 [AndroidGradlePluginVersion]
```

I did not take it. AGP 8.10.1 pins the Gradle line this project is built and tested against, and
moving the wrapper is a toolchain change with its own risk, not a fix to the app; lint offers no way
to say "yes, I know". It is the one warning left, and I would rather tell you why it is there than
bump a build tool the day before you put this on two phones. If you want it gone, say so and I will
do the upgrade deliberately and re-run everything.

```
$ apksigner verify --print-certs app-release.apk
Signer #1 certificate SHA-256 digest:
a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7

$ aapt2 dump badging app-release.apk | head -1
package: name='com.thefacenook.app' versionCode='9' versionName='1.2.0'
        compileSdkVersion='36' targetSdkVersion='36'
```

The certificate is the same one every release since 1.0.1 has used, so 1.2.0 installs over 1.1.0 and
keeps the identity, the stored conversations and the peer keys. minSdk stays 26; there is still no
INTERNET permission.

## Install and first run

```
adb install -r FaceNook-1.2.0.apk        # over 1.1.0; identity and history are kept
```

Two phones, ten minutes, in this order — the order matters because a private room cannot invite a
stranger:

1. **Both phones:** open the app, grant Bluetooth and notification permissions, and stay on the
   home screen until each shows the other under "Nearby". This is the one direct exchange that must
   happen; it is where the public keys come from.
2. **Phone A:** say something in the open room and confirm B's phone shows it with a receipt.
3. **Phone A:** **New room**, call it *Kitchen*. The room opens, one member: you.
4. **Phone A:** tap the title → **Invite someone** → **peer <B>**. The invite frame goes out sealed.
5. **Phone B:** home shows the invitation row. **Accept**. Both phones now list two members, and
   `adb logcat -s FaceNook:V` on A says `joined Kitchen`.
6. **Both:** send a line. Each should appear on the other with `delivered 2 · ` and tapping the
   counter opens the sheet: confirmed 2, not yet 0.
7. **Phone A:** rename to *Kitchen table*. B's title changes and the transcript keeps reading the
   same. Then **Remove member → peer B**: B is told it was removed, cannot send, and A's roster
   shows B under departed. B's own history stays on B's phone — say that out loud when you test it,
   it is the honest behaviour.
8. **Phone A:** **Leave room**. A's home still shows nothing of it; the transcript is still in A's
   export. Re-invite from A is impossible now (A is not a member) — B can invite A back.

## Known limits, stated plainly

- **No room-key generation yet.** Per-recipient sealing is what ships; `RoomKeyRing` rotation is
  Phase 4. What that costs: N envelopes per message, and a message is exactly as private as the
  number of keys it was sealed to.
- **An invitation requires a known key.** You must have met the person (their profile in your store)
  before you can invite them. There is no way to invite a stranger by id.
- **A removed member keeps what they already read.** Removal stops future messages; it cannot
  unlearn history, and it does not wipe their copy of the room.
- **Renames converge last-stamp-wins.** Two phones renaming within the same second can leave the
  later-stamped name; nothing merges them.
- **No per-member hide inside a private room yet** (roadmap Phase 3 remainder), and the member sheet
  lists identities, not names — usernames arrive with signed profiles in Phase 5.
- **A private room's messages only reach members whose key the sender holds.** Invited-but-never-met
  is impossible by construction, but a member whose key was lost stops receiving, silently, until
  you re-meet.
- **`SetTextI18n` is gone but prose is still inline.** Long explanatory sentences passed to
  `UiKit.text(...)` are not lint-flagged and not yet externalised; that is Phase-7 polish.
- **Range is not distance.** "In range" means reachable through the mesh, possibly over a relay; 180
  seconds of silence means out of range, and being out of range never removes you from a room.

## Not verified — please read

No phone, no emulator and no `adb` exists on this machine. I compiled, tested the core, ran lint and
signed the APK; I did not watch a single frame cross a radio. Specifically untested on hardware:
two-phone room messages, an invitation accepted on a second phone, rename propagation, removal, and
notifications from a private room. When you try step 5 above, the lines to read are:

```
Said it in Kitchen (2 copies)      — sealed once per member, count is the audience
Invited to Kitchen                 — the frame left
joined Kitchen                     — an ACCEPT arrived and was honoured
Room renamed: Kitchen table        — a RENAME won the stamp comparison
You were removed from Kitchen      — a REVOKE was about this phone
Receipt from 3f9a1c02              — signed, verified against the stored key
Receipt ignored: no key for ...    — arrived before the key did; it will heal on the next copy
Receipt rejected: bad signature ...— somebody claimed a receipt they did not sign
```

If something fails, paste `adb logcat -s FaceNook:V` and I will work from the log rather than guess.

## Going to Play (when you're ready)

The bundle is included. Nothing about 1.2.0 changes the Play story from 1.1.0: no INTERNET
permission, Bluetooth and location-for-Bluetooth declared with the standard wording, and the data
safety form says what the app does — messages stay on the phones, nothing is uploaded, there is no
account and no server. The privacy policy does not need to change for private rooms; it does need to
change when photos arrive in Phase 5.
