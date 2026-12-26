# FaceNook 1.3.0 — delivery

Version 1.3.0 (versionCode 10) adds the things that make a messenger liveable rather than the things
that make it bigger: **blocking a phone, hiding a member inside a room, invitations that admit they
went unanswered, and a backup you own.** Nothing regressed: the open room, private rooms, signed
receipts, presence markers and the core protocol are untouched.

The honest headline is unchanged from 1.2.0: **there is still no room-key rotation.** Sealing is per
recipient, one envelope per member. That is Phase 4 and it is described plainly at the end.

Everything below was produced and checked on the build machine in this repository. Nothing was run on
a phone; see "Not verified" at the end.

---

## Files

| Path | What it is |
| --- | --- |
| `src/` | portable Java 8 core, `com.thefacenook.protocol.core` — no Android imports at all |
| `android/` | the app, `com.thefacenook.app`, minSdk 26, targetSdk 36, no INTERNET permission |
| `build.sh` | compiles the core, runs every test, checks portability, emits `build/facenook-core.jar` |
| `ROADMAP.md` | the phases; 1.3.0 is the Phase-3 remainder, Phase 4 is next |
| `DELIVERY-1.0.6.md`, `DELIVERY-1.1.0.md`, `DELIVERY-1.2.0.md` | previous delivery notes, kept verbatim |

The source archive leaves out `android/signing/` (the release keystore and its passwords) and
`android/local.properties`, so the zip is shareable without handing out the ability to sign as
FaceNook. Both stay in the repository on this machine, which is what keeps the certificate constant
across releases. The **1.1.0 source zip did include them** — keep that older archive to yourself.

---

## 29. Blocking a phone is local, silent and total

Blocking is not a room decision, not a membership change, and nothing on the wire announces it. It is
one line in this phone's store:

```json
"blocked": ["3f9a1c02…"]
```

The check happens at the door, in `LocalStore.receiveEnvelope`, before anything else: an envelope
whose sender is blocked and whose recipient is this phone is **not decrypted, not stored, and not
acknowledged**. No receipt goes back, so the blocked phone cannot use receipts to learn it was
blocked — it sees the same silence it would see from a phone that is out of range. That silence is
deliberate: a block that answers is a block that can be measured.

Relays are untouched. If a blocked phone's envelope is addressed to somebody else, this phone still
forwards it; refusing to carry other people's mail would be a different feature with different
consequences, and it would make the mesh lie about its own connectivity.

Unblocking is one tap, and the blocked phone is listed under **Blocked phones** at the bottom of the
conversation list so undoing it never requires remembering a hash. The direct conversation with a
blocked phone says why it cannot be written to, and its title opens the block/unblock sheet.

## 30. Hiding a member is local, per room, and reversible

Hiding is weaker than blocking and says so. The member stays in the room, keeps receiving, keeps
appearing in the roster, and keeps being counted; this phone simply stops showing their lines in
that one room:

```json
"hidden": {"7b21c4d0…": ["3f9a1c02…"]}
```

`messagesIn(roomId)` and `latestInRoom(roomId)` skip a hidden sender, so the transcript and the
conversation preview agree. The roster marks the hidden member `· hidden`, and the member sheet
offers **Hide a member's messages** / **Show hidden members**. Nothing about membership, keys or
receipts changes. This closes the Phase-3 item that was previously listed as not shipped.

## 31. An invitation that went unanswered says so

`InviteLedger.PENDING_TTL_MS` is thirty minutes. Until 1.3.0 the phone knew that and the screen did
not, so an invitation lost to a bad minute looked exactly like one that had never been sent.

Now every invitation this phone sends records `"room|peer" → epochMillis` in the store. Two questions
are answered from that stamp:

- **Still waiting?** (`invitePending`) — a second invite within the window is refused with "That
  invitation is still waiting for an answer…", because two live invites to one phone is how you get
  a room with a member nobody meant to add.
- **Probably lost?** (`inviteExpired`) — past the window the room row in the conversation list says
  *"No answer yet — the invitation may have been lost"* instead of *"Still waiting for an answer"*,
  and inviting again is allowed. A lost frame is not a decision, so nothing is discarded on either
  side: the invitee may still accept the old invitation, and a late `ACCEPT` is honoured.

`DECLINE` also became a real state this release: the inviter marks the member as departed, clears
the invitation stamp, and logs `peer … declined <room>`. Before, a decline was recorded as an
invitation that would never be answered.

## 32. Backup: a file you own, in a place you choose

The **Backup** card on the home screen writes and reads a single JSON document through the system
file picker (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`). The app stores nothing and gets no
new permission; the file lives wherever the owner puts it.

```json
{
  "format": "facenook-backup",
  "schema": 4,
  "exportedAt": 1766…,
  "identity": { "hash": "…", "publicKey": "…" },
  "peers":   [ … profiles, public keys … ],
  "rooms":   [ { "id": "…", "name": "…", "members": [ … ] } ],
  "messages":[ … ],
  "blocked": [ … ],
  "hidden":  { "room": [ "peer" ] },
  "invites": { "room|peer": 1766… },
  "envelopes": []
}
```

Three things need saying plainly:

1. **It is not encrypted.** The private identity key is never exported, but messages are. The card
   says so before the picker opens; the file is only as safe as the folder you choose.
2. **Queued envelopes are left out.** They are in-flight state for the transport, not history; a
   restore onto a different phone would otherwise try to deliver somebody else's copies.
3. **Restoring merges, it never replaces.** Messages are merged by id, profiles and rooms are added
   only when absent, then the store is re-sorted and trimmed and saved. Restoring the same file twice
   changes nothing, and restoring an old backup cannot delete a newer conversation. The toast reports
   what happened: `Restored 42 messages, 3 rooms, 5 peers`.

## 33. Storage schema 4

Reading 1.2.0 data (schema 3) and 1.1.0 data (schema 2) still works as it did; the new fields are all
optional on load and default to empty:

| Field | Meaning |
| --- | --- |
| `blocked` | identity hashes this phone refuses at the door |
| `hidden` | room id → identity hashes hidden in that room |
| `invites` | `"room|peer"` → when the invitation was sent |

`LocalStore.save()` was split into `toJson()` and `save()` in the process, so the export and the
encrypted-at-rest store share one serialiser and cannot drift apart.

## 34. What changed in the warnings

| Release | Lint result |
| --- | --- |
| 1.1.0 | 0 errors, 34 warnings (33 × `SetTextI18n`, 1 × Gradle) |
| 1.2.0 | 0 errors, 1 warning (Gradle only) |
| 1.3.0 | 0 errors, 1 warning (Gradle only) |

This release introduced two warnings of its own and both are gone, not suppressed: two new strings
were declared and then not used (`UnusedResources`) — the fix was to write the screen that uses them
(§31), not to delete the strings. Two other notes were resolved while I was in there:

- `Notification.Builder.addAction(int, CharSequence, PendingIntent)` is deprecated since API 23 and
  the "Turn off" action now uses a real `Notification.Action` with an icon. The literal "Turn off"
  moved into `strings.xml` at the same time.
- `SOFT_INPUT_ADJUST_RESIZE` is deprecated from API 30. Keyboard resizing is now a small method that
  sets the flag **only below 30**, where it is still the only spelling that works, and does nothing
  from 30 up, where the system already resizes.

The one warning left is not in the app:

```
gradle/wrapper/gradle-wrapper.properties: Warning: A newer version of Gradle than 8.11.1 is
available: 8.14.9 [AndroidGradlePluginVersion]
```

I did not take it. AGP 8.10.1 pins the Gradle line this project is built and tested against, and
moving the wrapper is a toolchain change with its own risk, not a fix to the app.

**Still outstanding, and now the top hygiene item for 1.4.0:** `BleMesh` uses the pre-API-33 GATT
write and notify calls (`writeCharacteristic`, `setValue`, `getValue`, `writeDescriptor`,
`onCharacteristicChanged`). They compile with a javac deprecation note and they work on every
supported version, but the modern overloads should be used on 33+ with the old ones kept below. I did
not touch the radio code the same day I asked you to test on two phones; it is a mechanical change,
not a redesign, and it deserves its own build.

## Tests

```
$ ./build.sh
Test result: 136 passed, 0 failed
Portability checks: PASS (Java 8 API/language target, no device imports, no core Frame, no engine send)
Artifact: build/facenook-core.jar
```

The count is unchanged from 1.2.0 **on purpose**: nothing in this release changed protocol
behaviour. Blocking, hiding, invitation ageing and backup are storage and screen policy in the
Android layer, and the policy types they lean on (`VisibilityRules`, `InviteLedger`) were already
covered by the core suite when Phase 1 shipped.

That is also the gap to name honestly: **`LocalStore` has no unit tests.** It is `org.json` code
behind an Android `Context`, so the new merge logic in `importJson`, the hidden-sender filters and
the blocked-at-the-door path are covered by review and by the two-phone script below, not by an
automated test. Moving the merge rules into a pure core type — `ChatExport` already exists for
exactly this — is the right fix and is scheduled with Phase 4.

## Verified on the build machine

```
$ ./gradlew assembleRelease bundleRelease lintDebug
BUILD SUCCESSFUL
Lint: 0 errors, 1 warning

$ aapt2 dump badging app-release.apk | head -1
package: name='com.thefacenook.app' versionCode='10' versionName='1.3.0'
        compileSdkVersion='36' targetSdkVersion='36', minSdkVersion:'26'

$ apksigner verify --print-certs app-release.apk
Signer #1 certificate SHA-256 digest:
a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7

app-release.apk   108020 bytes
app-release.aab   191467 bytes
```

The certificate is the same one every release since 1.0.1 has used, so 1.3.0 installs over 1.2.0 and
keeps the identity, the stored conversations and the peer keys. minSdk stays 26; there is still no
INTERNET permission.

## Install and first run

```
adb install -r FaceNook-1.3.0.apk        # over 1.2.0; identity and history are kept
```

Two phones, fifteen minutes, in this order — the order matters because a private room cannot invite
a stranger:

1. **Both phones:** open the app, grant Bluetooth and notification permissions, and stay on the
   home screen until each shows the other under "Nearby". This is the one direct exchange that must
   happen; it is where the public keys come from.
2. **Phone A:** say something in the open room; B should show it with a receipt.
3. **Phone A:** **New room** → *Kitchen* → tap the title → **Invite someone** → **peer <B>**.
   The home row now says *Still waiting for an answer* — that is the new stamp in §31 talking.
4. **Phone B:** **Accept**. Both phones list two members; A's log says `joined Kitchen`.
5. **Both:** send a line. Each appears on the other with `delivered 2 · `, and the counter sheet
   agrees.
6. **Phone B:** tap the title → **Hide a member's messages** → **peer <A>**. B's transcript drops
   A's lines, the roster shows `· hidden`, and the conversation preview goes blank rather than
   showing hidden text. **Show hidden members** puts them back.
7. **Phone A:** tap **peer <B>** under Nearby → open the direct chat → tap the title → **Block this
   phone**. B then sends A a direct message: **nothing** happens on A — no notification, no stored
   row, and B gets no receipt. A's home screen lists B under **Blocked phones**; **Unblock** restores
   the conversation. Say out loud that B cannot tell the difference between blocked and out of range.
8. **Phone A:** **Export backup**, save to Downloads. **Restore backup**, pick the same file:
   `Restored 0 messages, 0 rooms, 0 peers` — a merge with itself changes nothing, which is the point.
   Then rename the file to `.txt` and try to restore it: it refuses rather than half-importing.
9. **Phone A:** rename to *Kitchen table*; B's title changes. Then **Remove member → peer B**: B is
   told, cannot send, and A's roster shows B under departed. B's own history stays on B's phone.

## Known limits, stated plainly

- **No room-key generation yet.** Per-recipient sealing is what ships; `RoomKeyRing` rotation is
  Phase 4. What that costs: N envelopes per message, and a message is exactly as private as the
  number of keys it was sealed to.
- **Blocking is local.** It stops this phone reading and answering one identity. It is not a report,
  nothing is shared with anyone, and the blocked phone is not told. Two phones that both hold its key
  still relay its traffic.
- **Hiding is local and cosmetic.** The hidden member is still in the room, still counted, still
  receiving. It is a courtesy to your own attention span, not a moderation tool.
- **An invitation requires a known key.** You must have met the person before you can invite them.
- **A removed member keeps what they already read.** Removal stops future messages; it cannot
  unlearn history.
- **Renames converge last-stamp-wins.** Two phones renaming within the same second can leave the
  later-stamped name; nothing merges them.
- **The backup is not encrypted**, and the identity key is deliberately not in it. A restored phone
  keeps its own identity and adopts the other phone's history — which is what you want after a
  reinstall and what you must not do if you are trying to impersonate somebody.
- **`LocalStore` is untested by the suite** (see Tests). The merge is reviewed, not proven.
- **Names are still hashes.** The member sheet lists `peer 3f9a1c02`; usernames arrive with signed
  profiles in Phase 5.
- **Prose is still inline.** Long explanatory sentences passed to `UiKit.text(...)` are not
  lint-flagged and not yet in resources; that is Phase-7 polish.
- **Range is not distance.** "In range" means reachable through the mesh, possibly over a relay; 180
  seconds of silence means out of range, and being out of range never removes you from a room.

## Not verified — please read

No phone, no emulator and no `adb` exists on this machine. I compiled, tested the core, ran lint and
signed the APK; I did not watch a single frame cross a radio. Untested on hardware: everything in
1.1.0 and 1.2.0, plus blocking, hiding, the invitation stamp, and backup export/restore. When you run
the script above, the lines to read are:

```
Said it in Kitchen (2 copies)      — sealed once per member, count is the audience
Invited to Kitchen                 — the frame left; the stamp was recorded
joined Kitchen                     — an ACCEPT arrived and was honoured
… declined Kitchen                 — a DECLINE was recorded as a decision
Room renamed: Kitchen table        — a RENAME won the stamp comparison
You were removed from Kitchen      — a REVOKE was about this phone
Blocked peer 3f9a1c02…             — local only, nothing sent
Hid peer 3f9a1c02… in Kitchen      — local only, nothing sent
Receipt from 3f9a1c02              — signed, verified against the stored key
Receipt ignored: no key for ...    — arrived before the key did; it will heal on the next copy
Receipt rejected: bad signature ...— somebody claimed a receipt they did not sign
```

If something fails, paste `adb logcat -s FaceNook:V` and I will work from the log rather than guess.

## Going to Play (when you're ready)

The bundle is included. Nothing about 1.3.0 changes the Play story: no INTERNET permission, Bluetooth
and location-for-Bluetooth declared with the standard wording, and the data safety form says what the
app does — messages stay on the phones, nothing is uploaded, there is no account and no server. The
backup feature adds one Data-safety line worth having ready: *the user can export their own data to a
file they choose, unencrypted, and the app never uploads it.* The privacy policy needs a real change
when photos arrive in Phase 5, not before.
