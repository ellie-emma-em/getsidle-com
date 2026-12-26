# Sidle 1.11.0 — delivery (renamed from FaceNook)

Version 1.11.0 (versionCode 24) is the same app under a new name. `FaceNook` sat close to two famous
marks at once, and a name is not something a release can argue with, so the app is **Sidle**: a verb for
approaching someone sideways and taking the next stool, which is the shape of conversation this app is
for. Every earlier section of this file keeps the old name, because that is what the app was called when
those releases shipped; this section is where it changes.

The rename is one movement, not a label swap. `applicationId` is now `com.sidle.app`, the namespace and
every Java package moved with it (`com.sidle.protocol.core` for the portable core, `com.sidle.app` for the
Android layer), and the identifiers that are easy to forget went too: the GATT service and characteristic
UUIDs, the open room's seed (`sidle.open-room.v1`), the domain-separation strings that derive a message
key, an envelope salt, a receipt and a profile signature (`Sidle message key v1`, `Sidle envelope salt v1`,
`Sidle receipt v1|`, `Sidle profile v1|`), the preferences names, the keystore aliases, the diagnostic probe
aliases, the notification channel, the small-icon drawable and the backup file name and its `format` field.

That is deliberately a **clean break**, and the cost is worth stating plainly. A 1.10.0 install does not
upgrade into this one — different `applicationId` means a different app to the platform — so messages,
rooms and peer keys stored by 1.10.0 are not visible to 1.11.0 and a 1.10.0 backup will not restore into
it. Two phones also have to be on the same side of the rename to hear each other, because the seed and the
UUIDs are what two phones agree on before they can exchange anything at all. The alternative — keep the
wire constants and the crypto separators, change only the shop sign — was rejected: those constants are
exactly the strings a person finds with `strings` on the APK, so the old name would have survived inside
the product it was removed from. A check now reads the release APK's dex, `resources.arsc` and every
compiled XML and finds zero occurrences of the old name in any casing, which is the test that this release
actually passed.

The important result is what did *not* change. Not one test was edited: the core's 393 tests, the app's 60
JUnit/Robolectric tests and the on-device self-test's 8 cases all pass on the renamed tree, which is the
proof that the names were never load-bearing — the protocol is the same protocol with different words in
it. The signing certificate is also unchanged (`a8e3a8b7…1aa7`), so an install still verifies against the
same release identity. The local signing material was relabelled with it — `signing/sidle-release.jks`,
alias `sidle` — using `keytool -changealias`, which renames the entry inside the keystore while keeping the
same private key and certificate. The rebuilt APK therefore carries the identical certificate digest; the relabel
changed nothing else about it. Nothing about this is durable: `android/signing/` is
excluded from the source archive, and neither a file name nor an alias ever appears in a signed APK — only
the certificate does.

What this release does not do: it does not clear a trademark. `Sidle` is a common English verb, so any
mark on it is narrow, and there are small unrelated apps using the name (a focus timer, a couple of
command-line tools); the app stores will want a listing that is distinguishable, and `sidle.app` and
`sidle.io` are already registered. Clearing classes 9 and 42 properly is a lawyer's job and is not
something a release can claim.

| | 1.10.0 | 1.11.0 |
| --- | --- | --- |
| applicationId | `com.thefacenook.app` | `com.sidle.app` |
| core tests | 393 | 393 |
| app tests | 60 | 60 |
| lint | 0 issues | 0 issues |
| APK | 154680 bytes | 154680 bytes |
| AAB | 271143 bytes | 270350 bytes |
| self-test (emulator) | 8/8 | 8/8 |
| old name in release APK | everywhere | 0 occurrences |

# FaceNook 1.10.0 — delivery

Version 1.10.0 (versionCode 23) separates the two kinds of conversation by what they are, not by how many
people happen to be in them. Until now one object was asked to be both: a "room" of two was a private
conversation with a key, a room of three was a channel with none, and the number of joined people decided
which. That rule was wrong in both directions. A room of two that a third person joined silently became a
channel, and a channel somebody left down to two silently became sealed — the same object changing its
promises while people were using it. Worse, the model the app *says* it has was not the model it had: a
room is a place people walk into, and a private chat is two people who agreed.

**`GroupChat.Kind` now decides, and nothing else does.** `ROOM` is a channel: any number of people, no
key, never sealed, join and leave at will. `PRIVATE` is a private chat: exactly two, invited, answered,
with a key that lasts until one of them leaves or blocks the other. `BROADCAST` is the open Nearby room,
untouched. A room of two is still a channel and says so; a private chat is not a room that got small.
`sealed()` reads the kind and the seat count, so a private chat with one seat filled is *waiting* rather
than encrypted — the header says "1 member · waiting", because "encrypted" is a claim about a key, and an
invitation nobody has answered has no key. The room-key machinery and `RoomSeal` are not gone: they belong
to private chats now, and `RoomPrivacy` — the count that used to decide everything — is deleted.

Rooms exist before anybody joins them, which is the reason for the other half of this release. A phone
holding a room broadcasts that it exists: a `RoomFrame` of kind `ADVERTISE` carrying the room id, its name
and a stamp, re-sent every 30 seconds while the room is held and answered with a `WELCOME` when someone
walks in. `RoomDirectory` in the core is the receiving half — it dedupes by room id, keeps the newest name
for a room (an older advertisement may only refresh how recently it was heard, never rename it back), drops
an entry after 15 minutes of silence, caps the list at 64, sorts it by name, and refuses to show a room
announced by a phone this one has blocked. The home screen draws that list under **Rooms in range** with
the room's name, when it was last heard, and one **Join** button. Joining needs no invitation and no
permission: `joinRoom` creates the local record if this phone has never held the room, marks the announcer
as joined because the announcement is proof enough, sends a `JOIN` frame, and starts advertising the room
itself. Leaving needs no notice either, and a room this phone left keeps a **Join again** button rather
than disappearing from the list, because leaving is a decision and not a ban. An invitation still exists,
but only as what it is: a personal welcome, a `WELCOME` frame, a notification, not a lock on the door. A
phone that receives one joins the room with itself marked invited; a phone that was already a member and
left can be re-invited.

Private chats keep the whole of the old ceremony, which is what they were always for: `createPrivateChat`
takes exactly one peer, invitation and answer are required, and the `ACCEPT` frame hands over the key only
when the chat is sealed — that is, only when the kind is `PRIVATE`. Membership is two seats; `inviteToRoom`
refuses a third name, the roster hides **Invite** once both seats are taken, and a private chat never
appears in anybody's list of rooms to join, because it is not a room.

Stored conversations from before this release are read for what they can only have been. The stored
record gained a `kind` field, and an old record without one is resolved by size: three or more joined
people were already a channel under 1.9.6 and restore as a `ROOM`; one or two were a private, keyed object
and restore as a `PRIVATE` chat, which is faithful to what they were — sealed, invited, and capped at two.
A `PRIVATE` record that somehow holds more than two joined people is read as a `ROOM`, because that is the
only thing it can be. A 1-member room from 1.9.6 therefore comes back as a private chat waiting for an
answer rather than as a joinable channel; nothing is lost (nobody was in it), and the alternative would
have handed an old private conversation to anyone in range. `RoomKindStorageTest` holds each of those cases.

Two bugs were found while testing this on the emulator, and both were copy that claimed more than the code
did. A private chat with one member drew "1 member · encrypted" — no key exists until an invitation is
answered — and now draws "1 member · waiting" (`dm_pending_suffix`), with a test that fails if the waiting
header ever mentions encryption or a key. And `joinRoom` never marked the advertising phone as a member
when it created the local record for a room this phone had only heard, so the room opened showing one
person in it and refused to send; the record now takes the announcer as a joined member at creation.

What is *not* in this release, and is still on the roadmap: room messages are still copied once per member
(`CryptoBox.seal` per recipient) rather than broadcast once with content-hash ids; the `RoomKey` classes
still exist for private chats rather than a per-conversation handshake; and a phone that joins a room
learns who else is in it only from the phones that have spoken since. Blocking is still never announced,
names still never replace hashes, and "in range" still means reachable through the mesh — 180 seconds of
silence and a phone is out of range, however close it is.

| | 1.9.6 | 1.10.0 |
| --- | --- | --- |
| core tests | 377 | **393** |
| app tests | 56 | **60** |
| lint | 0 issues | 0 issues |
| APK | 149236 bytes | 154680 bytes |
| AAB | 262561 bytes | 271143 bytes |
| self-test (emulator) | 7/7 | **8/8** |

The eighth on-device case is the whole room story in one run: phone one creates a room and advertises it,
phone two hears it in `availableRooms()`, joins by id without an invitation, both sides agree on two
members and an unsealed room, a message crosses in each direction, phone two leaves and the count drops
back to one, and phone two joins again. It runs over the loopback radio in one Android runtime — it is not
two phones on a street (§52) — and it is the closest thing to the user's own model that can be checked
inside this container, where the emulator has no Bluetooth.

# FaceNook 1.9.6 — delivery

Version 1.9.6 (versionCode 22) finishes what 1.9.5 started. 1.9.5 corrected the room copy — a room is a
channel, only a one-to-one chat is encrypted — and left the mechanism sealing every room anyway. That is
the wrong way round to leave it: a screen that says "this is not private" over a message that is sealed
under a key is merely cautious, but the app was still handing every member of a three-person room a key to
everything said there, which is an access-control lie rather than a copy edit.

The rule is now one line, `RoomPrivacy.isPrivate(joinedMembers)`: a room of two is a private conversation
and keeps its key and its sealing; a room of three or more mints no key, seals nothing, and accepts a plain
room line. Each copy is still sealed inside the envelope that carries it to one member, so a relay or a
stranger carrying the frame reads none of it — what a channel does *not* have is privacy inside the room,
which is exactly what its own copy says. The receive path lost its old refusal of unsealed room lines, and
the `PLAIN` outcome that existed only to drop them is gone. **377 core tests and 56 app tests pass**, lint
reads "No issues found." (§59)

# FaceNook 1.9.5 — delivery

Version 1.9.5 (versionCode 21) is four reports from someone using the app, and two of them are the same
kind of report as last time: a sentence that says something true in a way that reads as false, and a piece
of the screen the system draws on top of.

The message box stayed underneath the keyboard while typing, so a message could only be written blind.
`SafeArea` already moved the content up for the keyboard; nobody was telling it the keyboard had arrived.
A window drawn edge to edge is not resized for the keyboard by the system, and `adjustResize` is what turns
the keyboard into an inset that a listener can see — the flag had been set in code only below API 30, and
never in the manifest. Both activities now declare it, the transcript scrolls its newest line into view
when the padding changes, and `SoftInputModeTest` reads the manifest so the declaration cannot go missing
again.

Tapping somebody's profile showed a name, a hash, a verified line and a photo state — and nothing about the
interests the app asks everyone to type on the home screen. They were stored all along; nothing drew them.
The sheet now has an **Interests** section, sorted so the same person always reads the same way, with the
interests the two phones share marked "you share this", because the question a person is really asking is
whether there is anything to talk about. `InterestCopyTest` holds the empty case to words rather than a
blank space: interests travel only over a direct connection, so nothing heard means nothing heard.

Every portrait is now **64 dp**, in both places a face appears: a peer's sheet drew theirs at 180 dp, which
is a billboard for the one piece of data here that a person cannot change if it leaks.

And the fourth report is the one with the longest shadow. A room's header said "encrypted end to end",
and a room's empty transcript said every message is "sealed once per member". Neither is the model this
app is moving to: a room is a channel for specific people, and only a one-to-one chat is encrypted. The
words are corrected now, and `RoomCopyClaimsTest` fails if a room ever claims to be encrypted, sealed or
keyed again — including the key-generation line that used to sit in the member sheet. What is *not* fixed
here is the mechanism: rooms still seal per member under a room key, and that key ring is deleted in
1.10.0, when rooms broadcast once and a one-to-one chat gets its own session handshake. Fixing the claim
before the mechanism is the honest order — understating what a room protects is safe; overstating it is
how somebody says the wrong thing to the wrong room. **377 core tests and 52 app tests pass**, the
self-test reads 7/7, and lint reads "No issues found." (§58)

# FaceNook 1.9.4 — delivery

Version 1.9.4 (versionCode 20) fixes two things a person could see, and neither was a wrong idea — both were
the app saying something true in a way that read as something false.

The first: an empty street, and the line above the Nearby room said "1 phone in range". The number was right
and the sentence was wrong, because `peopleInRange` counted the phone doing the reading; the count exists so
the app can refuse to send into silence, and adding this phone back in turned that guard into a promise of
company. The core now answers the question a screen actually asks — `OpenRoom.othersInRange(watch, rules,
self, now)` — and `peopleInRange` is defined as that plus one, so the two can never drift apart. Zero is now
said in words rather than as a number: "no one else nearby", then "1 other phone nearby", then "2 other
phones nearby".

The second: the top of the app was drawn underneath the clock and the status icons, and part of it was
unreadable. From Android 15 the system draws every window edge to edge whether the app asks for it or not,
and ignores `statusBarColor` while doing it, so the opt-out this app never used is also no longer available.
`SafeArea` makes the layout explicit instead: it hands the window to the system edge to edge from API 30 up
and pads the root view by the status bar, the notch and the navigation bar, re-applying the same paddings
whenever the system reports new ones. The keyboard is measured in the same call — a window drawn edge to edge
is no longer resized for it — so the message box still sits above the keys. **377 core tests and 37 app tests
pass**, the self-test reads 7/7, and lint reads "No issues found." (§57)

Version 1.9.3 (versionCode 19) gives a private room a roster of its own, and the roster is live. Opening the
room's title now shows every member with either **in range now** or **out of range** beside their name,
under a heading that reads "Members · 2 of 4 in range now", redrawn once a second while the sheet is open.
The two kinds of fact are kept apart on purpose: membership is a decision somebody made and it stands, and
being in range is this phone's observation, which expires after the same 180 seconds of silence as
everything else. A member out of range stays on the list, because they are still a member. **376 core tests
and 21 app tests pass**, the self-test reads 7/7, and lint reads "No issues found." (§56)

Version 1.9.2 (versionCode 18) adds no feature and changes no behaviour on the phone. It adds the second
kind of test this project was missing: the app's own code, which needs a real `Context` and real widget
classes, is now covered on the JVM by JUnit 4 and Robolectric — 18 tests over the widget kit, the photo
folder and the notification — so `./gradlew testDebugUnitTest` says whether a 48 dp button is still 48 dp
and whether a photo whose bytes no longer match its name is still refused. **364 core tests and 18 app
tests pass**, the self-test reads 7/7, and lint reads "No issues found." (§55)

Version 1.9.1 (versionCode 17) fixes one defect and corrects one misreading. The defect: a room key
rotates when somebody leaves, and the new generation is only handed to the members who were in range at
that moment, so a member who was away kept a key the room had moved past — every word written since
was unreadable to them, and their own words were unreadable to everybody else, with no error anywhere.
`KeyCatchUp` now says when to hand the current generation to a member who is behind: only to a phone
that was invited, accepted, and is still joined, once per generation, never from a phone that itself
left. The misreading: a group was described as if the app admits people by their interests. It does
not. A group is a saved selection; tags are a filter you use while choosing whom to invite, and
matching tags never put anybody in a group. **364 core tests pass** (348 + 16), the self-test reads
7/7, and lint reads "No issues found." (§54)

Version 1.9.0 (versionCode 16) is Phase 8, part one: **the words and the touch targets.** Nothing about
what FaceNook does changed; what changed is what the screen says and who can reach it. The sentences
that carry a promise -- the line under a Nearby row, "delivered 2 of 5", the battery reading, and the
one sentence a screen reader says for a whole row -- used to be built by string concatenation inside
`MainActivity` and `ChatActivity`, where no test could reach them. They are now a pure core class,
`UiText`, with **38 tests**: the interest count no longer says "one interests", a missing battery
reading no longer prints "0%", a tally can never claim more confirmations than there were recipients,
and the spoken row is `Ruth. direct, near, 12 s ago, 3 interests. shared: tea.` instead of a bare name
with the facts in three separate unswept lines. Touch targets are 48 dp, every Nearby and Info/Chat
button says what it is about, the app declares `supportsRtl`, and a transcript scrolls smoothly only
when the system animations are on, because that is the setting people with motion sensitivity turn off
first (§53). It shipped with 348 core tests, the self-test at 7/7, and lint clean.

1.8.0 was Phase 7: **a seam, and the harness it made possible.** It changed no screen. The controller now reaches its radio, its clock and its photo folder through interfaces
(`MeshRadio`, `Time`, `PhotoFiles`), so two of them can run in one process over a loopback radio, and
`./selftest.sh` installs the debug build on a device or an emulator and runs seven cases inside a real
Android runtime: a keystore that signs and unwraps, `BitmapFactory` on real JPEGs, the store through
its encrypted blob and an upgrade, and the two-phone name and photo flows. It prints `SELFTEST PASS
7/7` on this machine's emulator. On its first runs it found three defects that 1.7.0 shipped and the
core suite could not see — a verified name erased a frame after it arrived, receipts for control
frames thrown away as malformed, and those envelopes then never retired. All three are fixed, with
checks that fail if they come back (§52). It shipped with 310 core tests, the self-test at 7/7, and
lint clean.

1.7.0 was Phase 6: **photos, one person's sheet, and groups kept on this phone.** A phone could pick a
portrait, have it cut down to 1280 px and 220 KB, and publish its digest in the name frame it already
sent; another phone asks for it and receives it in pieces, sealed, only because it asked. A tap on
somebody opened what this phone actually knows about them, with the consent question and the Block
button in the same place, and several people could be ticked at once to make a room, fill a room, or be
saved as a group that exists only on this phone. §50 and §51 are that release.

1.6.0, in case you are reading these in order, was the release with no app change at all: a
deterministic simulation harness (§49) that drives the real engine over a simulated radio, 246 tests.
`DELIVERY-1.6.0.md` is that document as shipped, and `DELIVERY-1.5.0.md` is the one before it.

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

Still **not** done, and not dressed up: a photo that was asked for is only sent while both phones are
in range, and the transport still sends **one envelope per member** — a room key makes the body one
ciphertext, it does not shrink the fan-out. One portrait per profile is not a gap: it is the design, and
publishing a second replaces the first.
Group-visible receipts remain deferred. **The lint report reads "No issues found."** for the third
release running.

Everything below was produced and checked on the build machine in this repository. Nothing was run on
a phone; see "Not verified" at the end.

---

One thing about hashes, since it is easy to get wrong: this APK is not bit-reproducible across build
locations. Two forced rebuilds in the same directory produce the same bytes, but the same source built
after the project directory was renamed produces a different file hash. The difference sits entirely
inside one 278-byte metadata entry (id `SDKP`) of the APK signing block: all ten ZIP entries and the
certificate are identical, and the app installs and behaves identically. So the certificate digest — not
the file hash — is what identifies a release; verify with `apksigner verify --print-certs` rather than
comparing SHA-256 of the file.

## Files

| Path | What it is |
| --- | --- |
| `src/` | portable Java 8 core, `com.thefacenook.protocol.core` — no Android imports at all |
| `android/` | the app, `com.thefacenook.app`, minSdk 26, targetSdk 36, no INTERNET permission |
| `build.sh` | compiles the core, runs every test, checks portability, emits `build/facenook-core.jar` |
| `selftest.sh` | builds and installs the debug APK, runs the on-device self-test, prints a verdict; see §52 |
| `src/test/java/com/thefacenook/protocol/sim/` | the simulation harness (§49) — test sources only, never in the APK |
| `android/app/src/debug/` | `LoopbackRadio`, `SelfTest` and `SelfTestActivity` — in no release APK (§52) |
| `DELIVERY.md` | this file — what 1.8.0 does and does not do |
| `ROADMAP.md` | the phases; 1.6.0 is the test suite, 1.7.0 is Phase 6 (photos), 1.8.0 is Phase 7 (the seam) |
| `DELIVERY-1.0.6.md` … `DELIVERY-1.6.0.md` | previous delivery notes, kept verbatim |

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

What is still true: `LocalStore` itself — `org.json`, files, `Context` — is not reachable from the
suite, which stays Android-free. Since 1.8.0 it is exercised on a device by `./selftest.sh` instead
(§52), and the rules it applies have been the ones with tests since 1.6.0.

## 45. Names on screen, and the photo frame that waited for a pipeline

- **Rendering.** `MeshController.displayName(identityHash)` returns the verified name, else
  `peer 3f9a1c02`, `You` for this phone, `unknown` for a missing id. Every list, transcript,
  members sheet, receipt sheet and invitation now goes through it; every place that used to paste
  `"peer " + shortId` is gone, and so are the two private helpers that did the pasting.
- **Setting one.** A **You** card on the home screen shows the current name with the hash beside it,
  and **Set your name** opens a one-field dialog. A refusal is shown as its own sentence, because the
  same refusal would come back from every phone that received the frame.
- **Photos were deferred here, deliberately.** The frame has a `photoDigest` field and `PeerProfile`
  stores it; no image was captured, resized, stored or sent in 1.5.0. A 720p JPEG at ~150 KB is an
  image pipeline, a storage decision and a privacy decision (a portrait is identifying in a way a name
  is not), and none of those belonged in the same release as a new wire frame. The field shipped then
  so the frame did not have to change when the pipeline arrived — and it did not: 1.7.0 fills it
  (§50).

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

## 48. What 1.6.0 changed in numbers

| | 1.5.0 | 1.6.0 |
| --- | --- | --- |
| core tests | 231 | **246** |
| full suite wall clock | ~1 s | 4.3 s, compile included |
| lint | 0 errors, 0 warnings | 0 errors, 0 warnings |
| schema | 6 | 6 |
| APK | 121556 bytes | 121556 bytes |
| AAB | 210210 bytes | 210213 bytes |

**No production class changed in 1.6.0.** Fifteen tests, eight harness classes and a version bump are
the whole release: the APK is the same size because the app code is the same code, and the bundle grew
three bytes because the version string in it grew.

## 49. A radio you can run in a test

Until now the suite could test the rules and could not test the mesh. Every engine test drove one
phone; anything about relaying, partitions, timeouts or delivery was argued, not checked. 1.6.0 adds a
deterministic simulation harness so the mesh itself runs before anything is installed.

Everything lives in `src/test/java/com/thefacenook/protocol/sim/`. Gradle compiles `src/main/java` only,
and the portability gate scans `src/main/java` only, so no part of it can reach the APK; checked by
grepping `classes.dex` in the signed release for the harness class names: zero hits.

| class | what it stands in for |
| --- | --- |
| `VirtualClock` | `Time`; one tick is one simulated second, and nothing advances without a tick |
| `SimulatedNetwork` | the air: directed links with range, delay, loss, partitions and radio-off; one ordered delivery queue |
| `SimulatedRadio` | the `Radio` seam; can split a Cell into MTU-sized fragments, paced one per tick, released only when whole |
| `SimulatedPhone` | one phone: the real `MeshGossipProtocol` behind a real `RadioTransport`, with only the hardware faked |
| `Simulation` | the cluster and its single-threaded tick loop, the fault helpers, `tickUntil` |
| `SeededFaults` | one `Random` drawn in a fixed order: isolate, radio down, radio up, heal |
| `MeshInvariants` | the safety properties every run must keep, checked by every test that runs a mesh |

The rules that make it worth having, in the words of the pattern rather than of this codebase:

- **One thread, one clock.** No sleeping, no `currentTimeMillis`, no threads. A rule that says "180 s of
  silence means out of range" runs in 180 loop iterations instead of three real minutes, and a failure
  reproduces from its seed instead of from a lucky re-run.
- **Faults come from a seeded generator**, drawn in a fixed order, with a heal on a fixed interval. A run
  that can be partitioned forever cannot show recovery.
- **The seams are the real seams.** `Time`, `Radio`, `Geolocation` and `Motion` already existed; the
  harness implements them rather than adding test-only hooks to production code.
- **Invariants, not just scripts.** Every mesh test finishes by asking `MeshInvariants` whether a frame
  was delivered twice, whether the delivery log walked backwards in time, whether a phone stored a peer
  under the wrong identity, whether a dead radio is holding frames it cannot send.

What the suite proves now: a sighting crosses one relay to a phone that cannot hear the origin; the
mesh goes quiet when it has converged rather than relaying forever; a duplicate relayed frame is
admitted once and burns no nonce; a stale sighting is stored but never relayed; the geolocation gate
admits nothing outside near range; a partition hides the mesh and healing restores it; a phone with its
radio off neither sends nor receives and queues nothing; link delay is counted in whole ticks; 600
ticks of seeded faults keep every invariant and the mesh recovers; a fragmented cell reassembles
byte-identically; a frame missing one fragment is dropped whole rather than half-parsed; 180 ticks is
exactly 180 000 ms and range flips exactly there while the member stays known; and eight phones over
3 000 ticks — fifty simulated minutes — finish well inside a twenty-second budget.

What it cannot prove, and the reason the phone test below still matters: there is no PHY here, so no
collisions, retransmissions, congestion or real loss; advertising intervals and connection parameters
are not honoured; Doze and standby scan limits do not exist; OEM stack quirks do not exist; RSSI has no
antenna or body in the model; the battery model stays a model. The harness tests the rules of the mesh,
which is what the app has; it does not test the radio, which is what Android has.

## 50. Photos, one person's sheet, and groups kept on this phone

Three things arrive in 1.7.0, and they obey one rule between them: **nothing here is broadcast.** A
photo is asked for and then sent; a group is a list on one phone; a name is still a signed claim.

**A portrait, measured before it is a picture.** `PhotoMeta` is core code, and it never decodes
anything. It walks the JPEG's start-of-frame marker to learn the dimensions, checks
`MAX_LONG_EDGE = 1280` and `MAX_BYTES = 220 000` (`MIN_BYTES = 256` refuses a stub), and computes the
SHA-256 hex digest that everything downstream keys on. `PhotoFiles` — app side, because only the app
has a decoder — reads the picked file on a worker thread with a 24 MB guard, samples it down to 1280 px,
applies the EXIF rotation, walks the JPEG quality down until the bytes fit, and writes it to
app-private storage. The result is one photo per phone, and its digest goes into the same name frame
that already carried `photoDigest` as a promise. Tests: a JPEG is measured and hashed without being
decoded; a portrait knows which side is longer; too wide and too heavy are refused; not-a-JPEG and a
truncated header are refused rather than guessed.

**JpegExif: the one field a portrait needs, read in the core.** A phone camera stores the sensor's
orientation and leaves the pixels as they fell, so a portrait shown from those bytes is often on its
side. `JpegExif.orientation(byte[])` walks the APP1 segment — big or little endian, IFD0, tag `0x0112` —
and answers one of eight constants, or `NORMAL` for anything it does not understand. Twelve tests build
the segments by hand, including the ways real files go wrong: an APP1 that runs past the end, an IFD
that claims thousands of entries, a number outside the eight. In every one of them the answer is "no
idea", and the app shows the picture as it fell rather than losing it. This replaced
`android.media.ExifInterface`, which lint had already marked for removal.

**Asking is not consent, and asking twice is one ask.** The receiver sends `PhotoRequest`
(`\u0001PQ1|…`, at most 128 characters, ten minutes to live) naming the digest it wants. The phone
whose photo it is shows that request on the sender's own sheet — *this phone asked for your photo,
send it?* — and only a yes produces pieces. `PhotoChunk` is `\u0001PC1|…`, 1 024 bytes of image per
piece, at most 260 pieces, at most 2 400 characters on the wire. A piece that disagrees with the digest
it carries is refused; a contradictory piece count drops the whole transfer; the same index with
different bytes is refused; an unfinished transfer expires after fifteen minutes and six transfers may
be in flight at once. Arriving is shown as *Arriving: 3 of 7*, so a slow link looks slow rather than
broken.

**Storage is a cache, and says so.** `PhotoIndex` caps this phone at 32 photos and 6 000 000 bytes and
evicts the oldest first, because a photo nobody looks at should not push out a conversation. Storage
schema 7 adds `photos` (digest, owner, bytes, when) and `affinity` (a group's id, name and members) and
loads a schema 6 file unchanged.

**The sheet.** `showPeerSheet` reads what this phone actually holds: the portrait if one is here, the
verified name or `peer 3f9a1c02`, `Identity <hash>` under it, "Name signed by this identity", the photo
state (none / here / *Arriving: x of y* / offered), the consent block when a request is pending, an
**Ask for photo** button when a digest is known and the bytes are not, then **Chat** and
**Block**/**Unblock**. Nothing on that sheet is a guess and nothing is announced by looking at it.

**Groups are a list, not a membership.** `AffinityGroup` is a name and a set of identity hashes kept in
this phone's store, never on the wire, at most 32 of them. `BulkInvite.plan(group, inRoom, alreadyInvited, self,
MAX_INVITES)` decides who to ask: not this phone, not somebody already in the room, not somebody
already invited, not somebody blocked — a blocked phone must not be reachable through a group.
One invitation action asks at most 20 phones (`BulkInvite.MAX_INVITES`). Removing a group removes a
list; it tells nobody anything.

**Ticking several people.** Nearby grows a **Select** button; each row becomes a checkbox and a
selection bar offers **Create room**, **Save group**, **Invite to room** and **Cancel**. Creating a
room from a selection founds it and invites everyone in it; inviting to a room counts the phones that
were actually asked, so the toast can say *Invited: 2. The rest were already in the room, already
invited, or blocked.* rather than pretending.

## 51. What 1.7.0 changed in numbers

| | 1.6.0 | 1.7.0 |
| --- | --- | --- |
| core tests | 246 | **310** |
| full suite wall clock | 4.3 s, compile included | 3.5 s, compile included |
| lint | 0 errors, 0 warnings | 0 errors, 0 warnings |
| core classes | 51 | **57** (six new: `PhotoMeta`, `PhotoRequest`, `PhotoChunk`, `PhotoInbox`, `PhotoIndex`, `JpegExif`) |
| storage schema | 6 | **7** (`photos`, `affinity`) |
| APK | 121556 bytes | **143100 bytes** |
| AAB | 210213 bytes | **249474 bytes** |

The 64 new tests are `PhotoTests` 27, `JpegExifTests` 12, `AffinityGroupTests` 10, `PhotoIndexTests` 8
and `NearbyViewTests` 7, in the order they were written: the pipeline as rules, then the EXIF reader,
then groups, then the cache, then what the lists say.

## 52. What 1.8.0 changed: a seam, and a harness that found three bugs

1.8.0 adds no feature a phone can see. It adds two things that let this app be tested without a radio,
and it paid for itself immediately: the harness found three real defects in code that 1.7.0 shipped.

**The seam.** `MeshRadio` — `start`, `stop`, `requestSync`, `relayQueueSize`, `takeRelays`,
`requeueRelays`, on top of the `Radio` methods — is the whole of what `MeshController` needs from a
radio, and `MeshRadioFactory` is the one place a real one is made. The controller also takes a `Time`
and a `PhotoFiles`, so nothing under it calls `System.currentTimeMillis()` or reaches for a `Context`
to find a file. The three-argument constructor is unchanged and still builds a `BleMesh`, a
`SystemTime` and the app's photo folder, so every existing caller compiled untouched, and the release
build's behaviour is the behaviour of 1.7.0.

**The harness.** `./selftest.sh [serial]` builds the debug APK, installs it, clears logcat, starts
`SelfTestActivity` and waits up to 300 s for a verdict. The activity runs the cases on a background
thread inside a real Android runtime:

- `keystore-signs-and-unwraps` — a hardware-backed key signs, verifies, and wraps and unwraps a store
  blob; a signature from another identity does not verify.
- `photo-becomes-a-portrait` — `BitmapFactory` on a 1200×800 JPEG carrying EXIF orientation 6, which
  must come out as an 800×1200 portrait under the caps.
- `photo-oversize-and-rubbish` — a 2200×1650 photograph is cut down; a 1.4 MB noise photograph walks the
  quality and scale steps until it fits; text is refused with `null`, not an exception.
- `store-round-trip-per-phone` — an interest, a photo index entry and a **checked name** survive a save
  and an encrypted reload, stay on the phone that stored them, and are not erased by a later sighting
  that says nothing about a name.
- `store-reads-an-old-blob` — a blob stamped `version: 5` is read, and rewritten as version 7.
- `two-phones-name-publish` — two controllers, two identities, two stores, two photo folders, over a
  `LoopbackRadio`: a name is published, verified against the key learned directly, and the receipt
  comes back and retires the envelope.
- `two-phones-photo-waits-for-yes` — a request arrives as a question, the answer sends pieces, the
  bytes that arrive are byte for byte what was sent, and nothing moved before the yes.

Each case prints `SELFTEST ok <name>` or `SELFTEST FAIL <name>: <why>`; the run ends `SELFTEST PASS n/7`
or `SELFTEST FAIL n/7` and the script exits non-zero on failure. None of it ships: the sources are in
`app/src/debug`, the activity is declared only in the debug manifest, and the package id is
`com.thefacenook.app.debug`, so a self-test APK can sit beside the real app.

**The three bugs it found**, all shipped in 1.7.0 and all invisible to the core suite because they are
in `LocalStore`'s wiring rather than in a rule:

1. **A verified name was erased a frame after it arrived.** Three places rebuilt a `PeerProfile` with
   the seven-argument constructor, whose last four fields are the name, the portrait digest, the
   timestamp and the verified flag: the P-frame handler, `upsertProfile`'s interest merge, and
   `receiveEnvelope`'s "this peer is here" update. A P frame carries a key and interests and says
   nothing about a name, so every cycle blanked a name that had just been checked. The screen showed
   `peer 3f9a1c02` one moment after the log had said `Now calling 3f9a1c02 "Ruth"`. `upsertProfile` now
   carries the name fields across any rebuild by hand, and the sighting paths use `withSeen`, which was
   always safe. `store-round-trip-per-phone` keeps a name through a restart and through a later
   sighting.
2. **Receipts for control frames were thrown away as malformed.** `handleAcknowledgement` checked the
   message id against the identity rule (`[0-9a-f]{64}`), but an envelope id is 32 hex characters in
   this store and was 64 in older builds. Every acknowledgement of a name was logged `Ignored malformed
   mesh frame` and dropped, so the sender re-sent the same envelope on every cycle for ever.
   `validMessageId` accepts 32 hex, 64 hex or a UUID, which is what three released stores contain
   between them.
3. **An envelope with no message record was never retired.** `applyReceipt` only knew message records,
   and a name frame is a control frame, so a receipt for one had nothing to mark and the envelope
   stayed in the outbox. `pendingEnvelopeCount()` never fell. A receipt now retires a control envelope
   directly, and `two-phones-name-publish` asserts the count reaches zero.

Nothing in the core changed: 310 tests, the same 310.

| | 1.7.0 | 1.8.0 |
| --- | --- | --- |
| core tests | 310 | 310 (no core class changed) |
| on-device self-test | none | **7 of 7 cases** on emulator 37.3.10, API 30 |
| lint | 0 errors, 0 warnings | 0 errors, 0 warnings |
| seams in `MeshController` | — | `MeshRadio`, `Time`, `PhotoFiles` |
| bugs found by the harness | — | **3**, all fixed, all with a check that fails if they return |
| APK | 143100 bytes | **143504 bytes** |
| AAB | 249474 bytes | **252294 bytes** |
| source archive | 184 files | **201 files** (the debug sources and four JPEGs the self-test needs) |

## 53. What 1.9.0 changed: the words a row says, and who can reach it

Phase 8 is the production UI pass, and it is deliberately split. This release is the half that can be
done without design review: the sentences and the touch targets. The other half -- a clickable
prototype of every surface, reviewed before anything else moves -- is still the gate on layout work,
and there is no layout XML in this app to move.

- **The words moved into the core.** `com.thefacenook.protocol.core.UiText` is a pure, static,
  Android-free class. It owns `plural(count, one, many)`, `interests(count)`, `meta(...)` (the second
  line of a Nearby row), `shared(likes)`, `battery(level, minutes)`, `emptyNearby(scanning)`,
  `deliveryWord(state)`, `confirmed(counter)`, `unconfirmed(counter)`, `receiptsSummary(received,
  expected)` and `rowDescription(title, meta, shared, selected)`. Pure because every one of them is a
  rule, not a preference: two of the strings had already drifted while they lived in an activity, and
  the row a screen reader read out had lost the facts entirely.
- **Three defects the tests caught on the way in.** The Nearby meta line said "1 interests" (the plural
  was appended by hand). A battery level outside 0-1 would have printed "170%". The receipt sheet said
  "4 of 3 phones have confirmed" if the ledger ever over-counted -- now clamped, because a claim about
  confirmations is the last place to be generous. A room with one recipient also got "phones have".
- **Accessibility.** The labels of a Nearby row carry one `contentDescription` sentence, so TalkBack
  says "Ruth. direct, near, 12 s ago, 3 interests. shared: tea." rather than a bare name with the facts
  stranded on separate lines; the middot separators become commas because "·" is either silent or
  "middle dot" in a screen reader. The Info and Chat buttons say `Info about Ruth` and `Chat with Ruth`,
  so a row of identically-labelled buttons is no longer a guess. The app declares `android:supportsRtl`.
- **Touch targets and motion.** `UiKit.button` has a 48 dp minimum height; 40 dp was a miss with a
  thumb. `UiKit.scrollToEnd` eases the transcript only while
  `ValueAnimator.areAnimatorsEnabled()` is true, and otherwise jumps -- the same helper the "remove
  animations" accessibility setting is meant to reach.
- **Empty states and dark/light were already there** (1.1.0-1.3.0 shipped `no_conversations`,
  `empty_room`, `empty_private_room`, `empty_conversation`, the `guard_*` lines and `values-night`),
  and this release only made the Nearby empty state come from the same place as the rest.

What 1.9.0 does **not** do, and this is the honest half: no translation pass, no large-text layout
review on a real screen, no TalkBack walk-through on hardware, and no prototype review. Those need a
person and a device, and the phase stays open until they exist.

## 54. What 1.9.1 changed: a member who slept through a rotation

Rooms are sealed per generation and the key rotates when membership changes. Rotation is deliberately
not sent to everybody forever — that is what makes a revocation mean something — but the distribution
had a hole: `handKeyToMembers` runs once, at the moment of the rotation, and reaches only the phones
that are reachable then. A joined member who was out of range kept the older generation. They could
still read what they had been part of; they could not read a word written since, and their own words
were sealed under a generation the rest of the room had moved past. Nothing reported it.

- **`KeyCatchUp` is the rule, in the core.** `shouldHand(ring, record, memberId, selfId, lastHanded)`
  is true only when the peer is a joined member of a room this phone is also joined to, the peer is not
  this phone, and the peer has been handed nothing newer than the generation in hand. An invitee who
  has not accepted gets nothing; a phone that left or was removed gets nothing, and keeps the history
  it was part of; a phone in a room this phone has left gets nothing, because it is no longer a
  sender worth trusting. `keyToHand` is always the newest generation, never one in between, so the
  promise "you read from the moment you arrived" survives a long absence.
- **The app remembers only an epoch.** `MeshController.handKeysIfBehind` walks this phone's rooms when
  a peer is observed, and records `roomId|peerId -> epoch` after a successful hand, so a returning
  member is caught up once rather than on every frame. The record is an epoch, not a key: no second
  copy of a room secret is kept, and the whole table dies with the process. `handKeyToNewcomer` writes
  the same record, so a newcomer is not immediately handed the same generation twice.
- **Receiving a jump is already safe.** `RoomKeyRotation.isNextGeneration` compares against the newest
  epoch held, not against "one more", and the frame's key id is a digest of the key and its epoch, so a
  member three generations behind adopts the current one and a lying or replayed frame is still
  refused. The tests now pin both: a gap of three is adopted, and catching up keeps the generations the
  member already had.
- **16 tests** in `KeyCatchUpTests`: never handed, already handed this generation, handed an older one,
  an invitee, somebody who left, a stranger, this phone itself, a phone that has left the room, no
  ring, no room, an empty identity, the newest-generation rule, the epoch recorded, the empty-ring
  refusal, the three-generation jump, and history surviving the catch-up.

Not covered by these tests: the three-phone flow on a real radio (one member leaves, one is deaf during
the rotation, then returns). The rule is tested and the wiring is compiled and reasoned about, but no
frame has crossed a real radio in this project yet, and that remains true here.

## 55. What 1.9.2 changed: the app gets tests, and where the accepted tooling stops

The core has been tested from the start: `build.sh` compiles `src/main` and `src/test` with plain `javac`
and runs a harness of this project's own, no dependency, no Gradle, nothing downloaded. That was a choice
and it has paid for itself — the portable half of this codebase is provably portable because the thing
that tests it needs nothing but a JDK.

It left a hole. Everything under `com.thefacenook.app` — widgets, the photo folder, the notification —
was exercised only by the on-device self-test, which needs an emulator with Bluetooth and takes minutes.
So: what does the Android world actually do?

- **Local unit tests run on the JVM.** Android's own guide puts logic in `src/test`, run by
  `./gradlew test`, with JUnit 4 as the runner and **Robolectric** as the industry-standard simulator of
  the framework. Robolectric advertises itself as exactly that, and its tests "routinely run 10x faster
  than those on cold-started emulators".
- **Instrumented tests run on a device or emulator**, with AndroidX Test's `AndroidJUnitRunner` and
  Espresso for UI. Google's guidance keeps those for what only a device can answer.
- **JUnit 5 is not the Android default.** The runner, the tooling and the samples are JUnit 4; picking 5
  means fighting the platform for no gain here.

So this release adopts the accepted stack where it fits: `testImplementation "junit:junit:4.13.2"` and
`org.robolectric:robolectric:4.14.1`, `testOptions.unitTests.includeAndroidResources = true`, and
`@Config(sdk = 34)` on the three new classes, because Robolectric cannot simulate the SDK this app
compiles against (36) and does not need to: the widgets it builds are ordinary and old.

- **`UiKitTest` (7 tests)** — dp rounding, the clock using the phone's own short time format, both button
  styles at least 48 dp tall with their text, a text view's size and colour, the height of a spacer, the
  layout parameters the screens rely on, and `scrollToEnd` actually reaching the last line (with the
  animator off, so it jumps).
- **`PhotoFilesTest` (7 tests)** — a stored photo comes back byte for byte; a digest this phone does not
  hold reads as nothing; bytes that are not what the digest names are refused with
  `IllegalArgumentException`; a name that is not a digest cannot become a path (`../../escape` and
  friends); a file overwritten with other bytes is not served, because the name is a claim about the
  contents; deleting is once and then never; deleting everything leaves an empty folder.
- **`NotificationHelperTest` (4 tests)** — both channels exist, Nearby stays at `IMPORTANCE_LOW` and
  Messages can badge; creating them twice is harmless; the ongoing notification carries its text, its
  channel, the ongoing and only-alert-once flags, the service category and its one stop action; a null
  status falls back to the default words.

Two things had to be said plainly rather than worked around.

**`android.useAndroidX` had to become true.** Robolectric needs `androidx.test.monitor` at runtime, and
Gradle refuses a build where such a dependency appears while the flag is false. The app declares no
dependency at all, so nothing AndroidX reaches the phone: the release dex was unpacked and searched for
`Landroidx/`, and the answer is zero occurrences. The flag is about the test classpath; the APK is
unchanged in kind, and the check is repeatable (`unzip -p app-release.apk classes.dex | strings -a | grep -c
Landroidx/`).

**`MeshController` cannot be tested this way, and that is the vault's fault in the best sense.** A first
spike did exactly what `SelfTest` does — two controllers, a loopback radio, a fake clock — and it fails at
the first line of `IdentityVault`: `AndroidKeyStore not found`. Robolectric does not emulate the
keystore, and this vault refuses to fall back to a software key kept in the clear, which is the right
refusal. Making the controller JVM-testable would mean putting a fake vault behind an interface and
shipping two implementations of the one piece of code where a wrong one is a catastrophe. That trade is
not worth taking for test convenience, so the two-phone flows — a name published, a body held until a key
arrives, a photo that waits for a yes, a member caught up after a rotation — stay in the self-test, on a
device, where the keystore is real.

That is the honest split, and it is the shape Google's own guidance describes: logic on the JVM, the
framework and the device in the instrumented layer. The commands are `./build.sh` for the core,
`./apptest.sh` for the app's JVM tests (or `cd android && ./gradlew testDebugUnitTest`), and
`./selftest.sh emulator-5562` for the device flows.

## 56. What 1.9.3 changed: a room's roster, and the difference between a decision and an observation

Phase 2 left one thing open on purpose, and the roadmap said so in as many words: a room had no member
list of its own. The conversation list showed a count. The members sheet existed, but it was a block of
text built once when you tapped the title — the in-range story in it was a number, not a person-by-person
answer, and it did not change while you looked at it.

The reason it was left alone is that the honest version is not a list of members. It is two lists that
look like one. **Who is in the room** is a decision: somebody accepted an invitation, and that stands until
they leave or are removed — it is the same fact in the backup, in the key ring and on every phone in the
room. **Who can be heard** is not a decision at all: it is this phone's observation, it expires, and no
phone can honestly answer it for another phone. A room screen that mixes the two teaches people the wrong
thing — that somebody disappeared from the room when they walked to the kitchen.

So the core got `RoomRoster`, and it is the whole feature:

- `RoomRoster.of(room, nearby, hidden, selfId)` joins the room's joined ids to this phone's `NearbyView`
  snapshot, which already applies the silence rule. `NearbyView` was not extended; the roster reads it.
- Each `Entry` says `inRange()`, `lastHeardMillis()`, `verified()`, `hasName()`, `hidden()`, `self()`.
  A name appears only when a signature checked out — an unverified claim is dropped here rather than
  displayed, which is the same rule as every other screen.
- Order is in range first, then this phone, then verified names, then freshest, then hash. The top of the
  list is people you can reach now; the bottom is people you can reach later.
- Invited and departed ids are *not* in the roster. They are not members, and the sheet still lists them
  under their own headings, so nothing was lost by adding this.
- Counts: `joinedCount()`, `inRangeCount()` (counting this phone), `othersInRangeCount()` (what a send
  would actually reach). Those three answer three different questions and the tests check all three.

**Twelve tests** in `RoomRosterTests` hold the line: only joined members appear; a member heard now is in
range and comes first; a member silent past the window is out of range and *still listed*; this phone is
always in range and never carries a name; a member never heard is listed with no name; an unverified name
is not shown; a hidden member is still a member; the three counts; lookup by hash; a room with only this
phone; a null snapshot meaning "only me"; and the ordering rule itself.

On the phone, `MeshController.roomRoster(roomId)` is the only new controller method — it reads the store,
the same `nearbyView()` the Nearby screen uses, and the local hide set. `ChatActivity`'s members sheet now
paints from it and repaints every second until it is dismissed, so somebody stepping out of range updates
the row while you are looking at it. The sheet keeps every action it had: rename, invite, remove, hide,
unhide, leave.

Two small things came out of writing a test for the words. The roster heading is `Members · 2 of 4 in range
now` — format, not arithmetic, so `RosterCopyTest` pins the assembled sentence rather than trusting it. And
`hidden_marker` had been written with a leading space in XML that aapt trims, so a hidden member had always
read "Ruth· hidden" with the dot welded to the name; the string is quoted now and the space survives. That
is a cosmetic bug found by a test about something else, which is the cheapest kind of bug to find.

## Tests

```
$ ./build.sh
Test result: 310 passed, 0 failed
Portability checks: PASS (Java 8 API/language target, no device imports, no core Frame, no engine send)
Artifact: build/facenook-core.jar

$ ./selftest.sh emulator-5562
selftest: building the debug APK
selftest: installing app-debug.apk
selftest: waiting for a verdict
SELFTEST START
SELFTEST ok keystore-signs-and-unwraps
SELFTEST ok photo-becomes-a-portrait
SELFTEST ok photo-oversize-and-rubbish
SELFTEST ok store-round-trip-per-phone
SELFTEST ok store-reads-an-old-blob
SELFTEST ok two-phones-name-publish
SELFTEST ok two-phones-photo-waits-for-yes
SELFTEST PASS 7/7
SELFTEST DONE
```

The second block is a run on this machine's emulator: a real Android runtime, a real keystore, a real
JPEG decoder, and two controllers talking over a loopback radio. It is not two phones; see §52 and
"Not verified".

What the new tests actually press on:

- **`PhotoTests` (27)** — the pipeline as rules, with no decoder anywhere. A JPEG is measured and
  hashed without being decoded; a portrait knows which side is longer; too wide, too heavy, not a JPEG
  and a truncated header are refused rather than guessed; digests are lowercase hex and change with the
  bytes; a request survives the wire and a request with three fields does not; a request ages out after
  ten minutes; a photo is split into numbered pieces that rebuild it; a piece that disagrees with its
  digest is refused; pieces may arrive out of order and twice; a contradictory count drops the whole
  transfer; a transfer that stops arriving expires; a transfer says how many pieces it is made of. The
  last test puts the whole pipeline through the §49 simulated network with a quarter of the frames
  lost.
- **`JpegExifTests` (12)** — orientation read from bytes: big endian and little endian APP1, a JFIF
  segment walked past to reach it, an orientation found after other tags, an APP1 cut off by the end of
  the file, a TIFF header that is not one, an IFD claiming too many entries, a value outside the eight,
  EXIF present with no orientation tag, a PNG, and a null file — every failure answering `NORMAL`
  instead of throwing.
- **`AffinityGroupTests` (10)** — a group is a name and hashes, capped and trimmed, with no duplicate
  members and no self; removing one removes a list and nothing else; `BulkInvite` skips a phone already
  in the room, already invited, or blocked, and never invites the inviter; a group whose members have
  all gone still plans nothing.
- **`PhotoIndexTests` (8)** — the cache keeps 32 and evicts the oldest; 6 000 000 bytes is a real
  ceiling; a photo already stored is replaced rather than doubled; the index survives a round trip
  through the store's JSON; an entry with no bytes is refused.
- **`NearbyViewTests` (7)** — what a row says: distance words, freshness words, a name when it is
  verified and a hash when it is not, "in range" meaning reachable rather than near, and a quiet phone
  sorting below a talkative one.
- **`SimulationMeshTests` (15)** — the mesh, in virtual time: a relay reaches a phone that cannot hear
  the origin; two hops carry a sighting past a gap; the mesh quiets down instead of relaying forever; a
  duplicate relayed frame is admitted once; a 31 s old sighting is stored and never relayed; a peer at
  medium distance is admitted by nothing; a partition hides and healing restores; a silent radio sends
  and receives nothing and queues nothing; five ticks of link delay means five ticks; the same seed
  replays the same trace and a different seed does not; 600 faulted ticks keep every invariant and every
  phone recovers; 40-character fragments reassemble; a frame missing one fragment is dropped whole;
  180 ticks is exactly three minutes and out of range; eight phones × 3 000 ticks in seconds (§49).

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

The honest gap is narrower than it was: **`LocalStore`'s wiring is exercised by the on-device
self-test, not by the suite.** It is `org.json` code behind an Android `Context`, so the suite cannot
reach it, and `./selftest.sh` is what runs it now: a save and encrypted reload per phone, an old blob
read as an upgrade, a checked name kept through a restart, and two stores driven by two controllers.
What is still untested is a real crash mid-write, a real disk that fills, and a real upgrade of a
years-old install.

## Verified on the build machine

```
$ ./gradlew assembleRelease bundleRelease lintDebug
BUILD SUCCESSFUL
Lint: No issues found.

$ aapt2 dump badging app-release.apk | head -2
package: name='com.thefacenook.app' versionCode='14' versionName='1.7.0'
        compileSdkVersion='36' targetSdkVersion='36' minSdkVersion='26'

$ apksigner verify --print-certs app-release.apk
Signer #1 certificate SHA-256 digest:
a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7

app-release.apk   143100 bytes
app-release.aab   249474 bytes

$ aapt2 dump permissions app-release.apk
uses-permission: name='android.permission.BLUETOOTH' maxSdkVersion='30'
uses-permission: name='android.permission.BLUETOOTH_ADMIN' maxSdkVersion='30'
uses-permission: name='android.permission.BLUETOOTH_SCAN'
uses-permission: name='android.permission.BLUETOOTH_ADVERTISE'
uses-permission: name='android.permission.BLUETOOTH_CONNECT'
uses-permission: name='android.permission.ACCESS_FINE_LOCATION'
uses-permission: name='android.permission.ACCESS_COARSE_LOCATION'
uses-permission: name='android.permission.FOREGROUND_SERVICE'
uses-permission: name='android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE'
uses-permission: name='android.permission.FOREGROUND_SERVICE_LOCATION'
uses-permission: name='android.permission.POST_NOTIFICATIONS'
```

No INTERNET permission, as in every release. The certificate is the same one every release since 1.0.1
has used, so 1.7.0 installs over 1.6.0 and keeps the identity, the stored conversations, the peer keys,
the room keys, the room membership, names and held bodies — and now the photo cache and the groups.
minSdk stays 26.

The simulation harness is still absent from the APK: grepping every `classes*.dex` for
`SimulatedNetwork|SimulatedRadio|SimulatedPhone|SeededFaults|MeshInvariants` finds zero hits, because it
lives in `src/test/java` and the portability gate only ever scans `src/main/java`.

## Install and first run

```
adb install -r FaceNook-1.7.0.apk        # over 1.6.0; identity, history, photos and groups are kept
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
8. **A photo:** on A, **You → Choose photo** (a name is asked for first, because a name is what the
   digest is signed into), pick something, and watch A's log: `Your photo is now 1280 px, 168 KB`. On
   B, tap A in Nearby: the sheet shows A's name, `Identity <hash>`, and the photo state. Press **Ask
   for photo**; A's sheet asks whether to send it, and only a yes starts the pieces. B's log then reads
   `Received 7 of 7 pieces for …` and the portrait appears. Refusing on A leaves B at *offered* and
   sends nothing.
9. **Several people:** on B, **Select** in Nearby, tick two phones, **Save group** → name it; the group
   appears under conversations as `2 people · kept here only`. **Invite to room** on that group, pick a
   room, and read the count in the toast — the phones already in the room are not invited twice.
10. **Backup:** export on B, restore the same file: `Restored 0 messages, 0 rooms, 0 peers, 0 room keys`
   — a merge with itself changes nothing. Export on A and restore on B: B gains A's name, because a
   name is just a frame and the peer key that checks it is in the file too.

## Known limits, stated plainly

- **One envelope per member, still.** The room key makes the body one ciphertext and the audience
  explicit; it does not reduce the number of envelopes a room message becomes.
- **A photo is one per profile, and requested for.** `PhotoFiles` keeps a face card, not an album: one
  published photo (publishing another replaces it), 1280 px on the long edge, 220 KB at most, and it is
  sent only to a phone that asked
  and only while both phones can reach each other — there is no retry across a partition, so a request
  made just before the sender walks away ends as nothing.
- **The photo cache is a cache.** 32 photos and 6 000 000 bytes, oldest evicted; a photo evicted here
  can be asked for again, and the peer's name frame still carries the digest.
- **A group is a local list.** It is not a membership, it grants nothing, it is not announced, and
  deleting it does not tell anyone they were in it.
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

No phone is attached to this machine, so nothing in this delivery has crossed a real radio. There is an
emulator — Android 11, API 30, x86_64 — and 1.8.0 builds, installs and passes its seven self-test checks
on it. An earlier note in this document said emulator 37.3.10 "deadlocks under TCG" and that the AVD had
to be pinned to 33.1.24. **That was wrong, and it is corrected here:** 37.3.10 boots headless under
software emulation in about 270 s when the emulator is told that TCG is wanted
(`ANDROID_I_WANT_MY_TCG=yes`; `-accel off` on its own is refused), and 1.8.0 runs on it. No pin is
needed.

What an emulator calls Bluetooth is still a virtual controller, and two guests cannot share one. With
`-packet-streamer-endpoint default` the controller runs inside the emulator process, so no host
`netsimd` exists for a second guest to join. A standalone `netsimd --grpc-port 8999 --hci-port 6510`
starts and listens, but a second guest pointed at it never registers a client, and both guests come up
with the same adapter MAC — two isolated worlds rather than one mesh. Bumble can drive a controller,
but not one that lives inside another process, and stubbing `BitmapFactory` for a JVM test would have
added a dependency this app does not have. So the radio stays hardware-only, and the emulator proves
the app runs and that these seven checks pass on a device runtime — not that two phones talk.
I compiled, ran 310 core tests, ran lint and signed the APK; I did not watch a single frame cross a
real radio, and no two-device run has happened. Untested on hardware: everything in 1.1.0–1.8.0, plus name publishing and verification between two
real phones, receipts between two real phones, a held body released by a real key frame, the schema
5 → 6 and 6 → 7 upgrades of an existing install, and **the whole photo path between two handsets**:
`BitmapFactory` and the keystore now run in the self-test, but no image was ever transcoded from a real
camera's JPEG, no signature ever crossed a real radio, and no portrait was ever sent from one phone to
another. The pieces are tested and the seams are tested; the pixels and the radios are not. The simulation suite of §49 covers the mesh rules those runs would exercise, which lowers the
risk that the code is wrong and leaves the risk that the radio is different. The two-phone script above is the
outstanding check, and it is the single biggest risk in this delivery — a signature that fails on a real
keystore looks exactly like a name that never arrived, and a photo that never arrives looks like a photo
nobody asked for. Lines to read:

```
Your name is now Ruth                        — this phone signed and stored its own name
Now calling 3f9a1c02 "Ruth"                   — a name verified against a key learned directly
Ignored a name from 3f9a1c02: the signature did not match   — a frame that lied
Ignored a name that claims to belong to someone else       — a frame that named another phone
Read 1 message in Kitchen that had been waiting for this key  — the hold paid off
Dropped an unsealed room line from peer 3f9a1c02           — 1.5.0 refusing what 1.4.0 accepted
Rotated the key for Kitchen to generation 2                — somebody left
Received the key for Kitchen                               — a generation was adopted
Your photo is now 1280 px, 168 KB                          — a pick became a portrait
3f9a1c02 asked for your photo                            — consent is asked, never assumed
Sending your photo to 3f9a1c02 in 7 piece(s)             — and only after a yes
Asked 3f9a1c02 for their photo                           — a request went out, not a photo
Photo from 3f9a1c02 arrived: 1280 px, 168 KB             — the bytes matched the digest
Refused a photo piece from 3f9a1c02: it does not match the photo that was asked for
Group Walkers with 2 people                              — a list, kept here only
Invited 2 of 3 from Walkers (1 already here or without a key)
```

If something fails, paste `adb logcat -s FaceNook:V` and I will work from the log rather than guess.

## Going to Play (when you're ready)

The bundle is included. Nothing about 1.7.0 changes the Play story: no INTERNET permission, Bluetooth
and location-for-Bluetooth declared with the standard wording, no account, no server, nothing
uploaded. The Data-safety answer gains two items and one honest paragraph: **a portrait you choose**,
which is more identifying than a name and is shared only with a phone that asked while you were both
in range, and **a group of people you saved**, which never leaves this phone. Say both plainly in the
policy — a face is the one piece of data here that a person cannot change if it leaks — and say that
declining a request sends nothing.

## 57. What 1.9.4 changed: a count that read as company, and a window that had no margin

Both fixes in this release are the same kind of defect. Nothing computed a wrong number and nothing crashed.
In each case the app told the truth in a way that a person could only read as a lie, and the reading is what
mattered.

### The count

The line above the Nearby room said "1 phone in range" with nobody else on the street. It was arithmetically
correct: `OpenRoom.peopleInRange` was `audience(...).size() + 1`, and the audience is every phone in range
that is not this one. The `+ 1` was there because the count has a second job — the transcript refuses to
send into silence, and the guard read `people > 1`, which is a confusing way of saying "there is at least
one other phone" and is exactly what made the sentence wrong when the same number reached a screen.

The repair separates the two questions. `OpenRoom.othersInRange(watch, rules, self, now)` is what a send
would reach, which is what a screen should say. `peopleInRange` is now defined as `othersInRange(...) + 1`
rather than recomputing the audience, so the inclusive number cannot drift away from the exclusive one. The
send guard became `others > 0`, which says the same thing as `people > 1` and stops inviting the mistake.

The words changed too, because a number is the wrong shape for zero. `NearbyCopy.othersNearby` builds that
one sentence and nothing else does: "no one else nearby" at zero, then "1 other phone nearby", then "3 other
phones nearby". Saying "0 phones nearby" would be a readout; saying "no one else" is what a person looking at
an empty street needs to hear. The plural `phones_in_range` is gone, so the old wording cannot come back.

### The window

From Android 15, `targetSdk 35` and above means the system draws the window edge to edge whether the app asks
for it or not, and `statusBarColor` — which this app did set, to its background colour — is ignored while it
does. The result is a layout laid out underneath the clock and the status icons, which is what the top of the
app looked like. The opt-out that existed for one release (`windowOptOutEdgeToEdgeEnforcement`) is deprecated
and does not survive `targetSdk 36`, so opting out was not the repair; making room was.

`SafeArea` does it in one place for both activities. From API 30 up it asks for the edge-to-edge layout
explicitly — the same thing the system would have done, said out loud — and then pads the root view by the
insets the system reports for the bars, the notch and the keyboard. Below 30 the window is still laid out
between the bars, so nothing changes there, and the platform's own `SOFT_INPUT_ADJUST_RESIZE` still handles
the keyboard.

Three details worth keeping:

- **One union, not a sum.** `getInsets(systemBars() | displayCutout() | ime())` returns one rectangle. Adding
  the keyboard height to the navigation bar height would leave a gap the height of the bar above the keys,
  because the keyboard is drawn on top of the bar rather than beside it.
- **The padding is re-applied, not accumulated.** The listener sets absolute padding on every dispatch, so
  the keyboard opening and closing cannot walk the layout up the screen one press at a time.
- **The keyboard had to move.** A window drawn edge to edge is not resized for the keyboard, so the message
  box would have sat underneath it on the very phones that force this layout. That was not reported yet,
  because the reporter had not typed a message; it would have been the next bug.

The theme grew a base style so the one attribute that arrived in API 27 — dark navigation icons for a light
navigation bar — lives in `values-v27` instead of being dropped or lint-suppressed. Lint reads "No issues
found." again, which is how the attribute was caught.

### One dependency, added and measured

Not a feature of this release, but part of the same delivery: the app module now depends on **Bouncy Castle
1.87** for the post-quantum half of the direct-conversation handshake that 1.10.0 will use. It is the
lightweight API, imported directly rather than registered as a security provider, and it lives in the app
module only — the core stays dependency-free.

The cost was measured rather than assumed, and the first measurement was the useful one: an unused library
that R8 strips entirely still added **19 KB**, because a jar carries Java resources as well as classes —
Bouncy Castle ships X.509 diagnostic message bundles and per-version OSGi manifests, and `shrinkResources`
does not see into them. Excluding them in `packaging.resources` put the release APK back to the byte at
147,796. With the handshake's classes actually reachable it is **220,092 bytes**, so the whole hybrid costs
about **72 KB**, and the release is once again identical to 1.9.3's size while nothing uses it.

The spike that proved the library works is five JUnit tests in the app module (`HybridHandshakeSpikeTest`):
encapsulate and decapsulate agree on the same 32 bytes, a different key pair cannot open it, X25519 with
ML-KEM-768 derives the same session key on both phones and nothing for a third, the derivation is
order-sensitive and domain-separated, and the sizes are the FIPS 203 ones — 1184-byte public key, 1088-byte
encapsulation, 32-byte secret. The last of those is a design constraint, not a curiosity: 1088 bytes does not
fit a BLE frame, so the handshake will have to be chunked like a photo.

| | 1.9.3 | 1.9.4 |
| --- | --- | --- |
| core tests | 376 | **377** |
| app tests | 21 | **37** |
| self-test | 7/7 | 7/7 |
| lint | 0 issues | 0 issues |
| APK | 147796 bytes | 148824 bytes |
| AAB | 259608 bytes | 261233 bytes |
| schema | 7 | 7 |

## 58. What 1.9.5 changed: four reports, and the one that was a mechanism

Three of the four reports were the app getting in its own way. The fourth was the app promising something
the design has already stopped promising, and it is the one worth writing down.

### The keyboard was never reported

The message box sat under the keyboard, so a message was written blind and its text could not be read back
before sending. The previous release had already taught `SafeArea` to pad the root view by the keyboard's
inset, and on the emulator — which has a hardware keyboard, so no soft keyboard ever appeared — that looked
finished. It was not, and the reason is a sentence in the framework's own guidance that is easy to read
past: with `setDecorFitsSystemWindows(false)`, the window is no longer resized for the keyboard, so the
app must ask for `adjustResize` **and** consume the IME inset itself. The app was doing the second half
only, and `adjustResize` had been set programmatically below API 30 — where the window is still resized —
and never in the manifest, where it actually matters.

Three changes, each small: `adjustResize` on both activities in the manifest; `SafeArea.apply` given an
optional action that runs after every padding change; and the transcript passing an action that scrolls
to the last line. The last one is the part that is easy to miss even after the box moves: opening the
keyboard shrinks the message list, and without a second scroll the newest line ends up below the fold, so
the box is visible but the conversation it belongs to is not.

`SoftInputModeTest` reads `AndroidManifest.xml` from the unit tests and fails if either activity stops
declaring `adjustResize`. It reads a file rather than reflecting on a running activity because the thing
that broke was a declaration, and a test that constructs an activity would pass on a phone where the
manifest is right for other reasons.

### The interests were stored and never drawn

The home screen asks for up to twelve short labels, publishes them over a direct connection, and stores
what it hears back in `PeerProfile.interests()`. The peer sheet — the one screen that is about a person —
drew a portrait, a name, a hash, a verified line and a photo state, and none of the labels. So the app
collected something it never showed, which is worse than not collecting it: a person types "cycling" and
concludes the app lost it.

The sheet now lists them, sorted with `String.CASE_INSENSITIVE_ORDER` so arrival order cannot reorder a
person, trimmed, and marking the ones this phone also holds as "cycling · you share this". The marking is
the useful half: the question behind opening somebody's profile before an invite is whether there is
anything to say to them. The empty case is a sentence, not an empty space — interests travel only over a
direct connection, so nothing heard means nothing heard, and the sentence says which of those it is.

### A face at 64 dp

The peer sheet drew a portrait at 180 dp. A face is the only piece of data in this app that a person cannot
change if it leaks, and it was the largest thing on the screen. `UiKit.profileSize` is now the one number
both places use — 64 dp on the sheet and on this phone's own card — so the same photo looks like the same
photo wherever it appears, and `UiKitTest` holds it.

### "Encrypted end to end" on a room

The room header said "3 members · encrypted end to end", and a room's empty transcript said every message
is "sealed once per member". Read against the design this app is moving to, both are false: a room is a
channel that segments who you are talking to, and **only a one-to-one chat is encrypted**. A room can
still be sealed per member today — under a room key that every member holds and that rotates when somebody
leaves — but that is exactly the mechanism 1.10.0 deletes, because a shared key is not a private room; it
is a room with a lock whose key is passed around.

So this release corrects the words and leaves the mechanism alone, in that order on purpose. Overstating
what a room protects is the failure that costs somebody something: it invites a sentence into a three-person
room that only belonged in a one-to-one chat. Understating it costs nothing but a little caution.

What the screens say now: the header is a count and nothing more ("2 members"), the open room says every
phone in range can read what is said there, a private room says everyone invited reads it and no room is
encrypted, and the key-generation line is gone from the member sheet. `RoomCopyClaimsTest` reads the string
resources and fails if a room ever claims to be encrypted, sealed, or keyed again — while asserting the
other direction too, that a one-to-one chat still says it is encrypted, because that part is true.

Two consequences worth stating plainly, because 1.10.0 will have to live with them:

- **A clear room frame is readable by a relay.** Broadcast-once without room encryption means the message
  travels once and any phone carrying it can read it. That is coherent — a room is a channel — but no
  screen may imply otherwise, which is why the copy moved first.
- **The room key ring is still here.** `RoomSeal`, `RoomKeyRing`, `RoomKeyRotation`, `RoomKeyFrame`,
  `KeyCatchUp` and `RoomKeyGeneration` all still run, and the backup note still mentions room keys.
  1.10.0 deletes them, drops `RoomMessage.MAX_AUDIENCE` with the audience field, ids messages by the hash
  of the sealed plaintext, dedups invitations by (room, invitee) plus a counter, and gives a direct
  conversation a real handshake: X25519 with ML-KEM-768 into HKDF-SHA256 and AES-256-GCM, a session key per
  meeting, a 180-second expiry, and a rekey that is signed by the long-term key and rate-limited.

The bulk invite that shows each person's interests while you choose is the other half of that release, and
it is now one screen away: the interests are on the profile sheet, which is where they had to be first.

| | 1.9.4 | 1.9.5 |
| --- | --- | --- |
| core tests | 377 | 377 |
| app tests | 37 | **52** |
| self-test | 7/7 | 7/7 |
| lint | 0 issues | 0 issues |
| APK | 148824 bytes | 149284 bytes |
| AAB | 261233 bytes | 262648 bytes |
| schema | 7 | 7 |

## 59. Rooms and conversations, and why the number is two

There are two kinds of group in this app and they only look alike.

A **private conversation** is two people. It is started by an invitation and an acceptance like a room,
it is encrypted, and it lasts until one of the two revokes it. Its words are sealed with a key those two
people hold, and a third phone in range sees an envelope addressed to somebody else and nothing it can
read.

A **room** is a channel, like a list you subscribe to. It can hold any number of people, it is not
encrypted, and it is about who is interested rather than who is allowed. Being in it is what lets you
listen; a phone that is not in it never receives a copy at all, but nothing inside the room is a secret
from the other people in the room.

Those are different promises and the app spent several releases making the second promise with the first
one's machinery. 1.9.5 fixed the words. 1.9.6 fixes the mechanism:

- `RoomPrivacy.isPrivate(n)` is the boundary, in one class with one test: two or fewer joined members is a
  private conversation, three or more is a channel.
- A channel asks for no key at all — `MeshController` skips the key ring entirely for it, so no generation
  is minted, nothing is wrapped for anybody, and `RoomSeal` never runs. No key was being used to keep a
  secret, so the honest thing is not to hold one.
- Receiving accepts both shapes. An unsealed room line used to be refused outright — that rule made sense
  when every room had a key; it would now mean a channel's messages arriving nowhere. The envelope has
  already proved who sent the line, and the line names its own room, so an unsealed body is a channel
  message rather than an unverifiable one. Sealed lines are still opened when a key exists, so a phone
  from 1.9.5 speaking in a room still gets through.
- The `PLAIN` receipt kind and the controller branch that logged "Dropped an unsealed room line" are
  deleted, along with the storage comment that said an unsealed line never reaches storage.

Two consequences, both worth writing down rather than discovering later:

- **A 1.9.5 phone in a room of three or more drops what a 1.9.6 phone says there.** The old rule refuses
  unsealed lines, and there is no way to send a sealed one without minting a key this release deliberately
  stops minting. The failure is one-directional and visible to that phone alone: it sees nothing arrive.
  Anybody updating both phones sees it disappear.
- **The fan-out stays.** A channel still sends one envelope per member rather than broadcasting once,
  because broadcast-once needs content-hash ids and acknowledgement-based receipts to know it arrived —
  that pairing is 1.10.0's job, together with deleting `RoomSeal`, `RoomKeyRing`, `RoomKeyRotation`,
  `RoomKeyFrame` and `KeyCatchUp`, and giving the private two-person case a real session handshake
  (X25519 with ML-KEM-768, HKDF-SHA256, AES-256-GCM, a key per meeting, 180 seconds of silence ending it).

### The emulator, and how it runs without a hypervisor

The machine this was built on has no `/dev/kvm` and no way to create one: the CPU reports `svm`, but the
container is uid 1000 with no `CAP_MKNOD`, so `mknod /dev/kvm c 10 232` is refused and the Android
emulator aborts with "x86_64 emulation currently requires hardware acceleration". The emulator's own
message names the way through: `ANDROID_I_WANT_MY_TCG=yes` together with `-accel off` runs the guest on
QEMU's software CPU. It is slow — minutes to boot rather than seconds — but it is the same system image,
the same density and the same screen, so the checks that need a screen keep working:

```sh
ANDROID_I_WANT_MY_TCG=yes emulator -avd facenook -no-window -no-audio \
    -no-snapshot-save -no-boot-anim -port 5562 -accel off -gpu swiftshader_indirect
```

The other half of last release's keyboard bug was invisible here for a different reason: this AVD has a
hardware keyboard, so no soft keyboard ever appeared and `adjustResize` had nothing to show. The AVD's
`config.ini` is therefore the place to look, not the code — with `hw.keyboard=no` and
`show_ime_with_hard_keyboard=1` the on-screen keyboard does appear, and the message box moves with it.

What was actually run on it, once booted (four cores, software CPU, a new AVD with `hw.keyboard = no`):

- `./selftest.sh emulator-5564` — **SELFTEST PASS 7/7**: keystore signing and unwrapping, a camera JPEG
  becoming a portrait, oversize and rubbish images refused, a store round-trip per phone, an older store
  blob read, two phones publishing names, and a photo waiting for a yes.
- The on-screen keyboard appeared for the first time in this environment — `ITYPE_IME frame=[0,394][320,640]
  visible=true`, with the interests field still above it. That is the 1.9.5 keyboard fix doing its job, on
  the one screen the emulator can reach.
- A room was created and opened: the subtitle reads "1 member", the guard reads "Nobody else in this room
  can be heard right now", and the empty state says a room is a channel, that everyone in it reads what is
  said, that no room is encrypted and only a one-to-one chat is. Nothing on that screen mentions a key,
  because there is no room key to mention.

- The signed, minified release APK — not the debug build — installs and starts on it, so R8 shrank
  nothing the app needs to open its first screen.

What the emulator still cannot show is a chat with a keyboard over it: this image has no Bluetooth, so
nobody is ever in range, so no chat is ever sendable, so the message box never takes focus. That check
belongs on two real phones.

| | 1.9.5 | 1.9.6 |
| --- | --- | --- |
| core tests | 377 | 377 |
| app tests | 52 | **56** |
| lint | 0 issues | 0 issues |
| APK | 149284 bytes | 149236 bytes |
| AAB | 262648 bytes | 262561 bytes |
| self-test (emulator) | 7/7 | 7/7 |
| schema | 7 | 7 |
