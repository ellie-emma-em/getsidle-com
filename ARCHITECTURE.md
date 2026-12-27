# How Sidle works

This is the reference for what Sidle promises, how the pieces are arranged, and where its limits
are. It is written to be read by somebody who wants to trust the thing or change it, not to be
diffed against the code line by line. Where a promise is narrower than it first sounds, that is
said plainly rather than hedged.

## 1. The shape of the system

Sidle is two layers with one boundary.

The **portable core** in `src/main/java/com/sidle/protocol/core` holds the rules: identities, rooms,
envelopes, forwarding policy, expiry, receipts, reachability, the gossip engine. It is plain Java 8
with no Android imports, no networking and no dependencies, so it can be compiled and tested with
nothing but a JDK. `./build.sh` enforces that: a framework import, an engine that sends directly
through the radio, or a new frame type in the core fails the build.

The **app** in `android/app/src/main/java/com/sidle/app` holds everything concrete: the BLE stack,
the Android Keystore, the encrypted state file, the photo files, notifications, activities, and
Bouncy Castle for ML-KEM. It reaches the core through small injected seams — a radio, a key wrapper,
a clock, a motion source, a photo folder — so the core's rules can be exercised with fakes and the
fakes can be replaced by hardware without touching a rule.

The radio seam deserves its name: `MeshRadio` hands the core a list of frames to send and delivers
frames it hears, and knows nothing about BLE. A loopback implementation of it drives the two-phone
tests that used to need two handsets.

## 2. Identity and keys

A phone's identity is the SHA-256 hash of its encoded P-256 public key. Signed messages and
capability announcements cannot authenticate as that identity without the matching private key;
relayed discovery cells remain unauthenticated observations. There is no registry, no account, and
no identity-rotation protocol: a new P-256 key pair is a new phone.

Alongside the P-256 key sits a companion **ML-KEM-768** key pair. It is announced, never assumed: a
phone broadcasts a signed capability frame naming its identity, its ML-KEM public key and a
generation number. A receiver accepts one only if it already holds a verified P-256 key for that
identity, the signature checks out, and the announcement is not older than the one it has. Two
different keys claimed at the same generation are a conflict and are refused, so same-generation key
substitution fails rather than succeeding quietly.

The P-256 private key and the 64-byte ML-KEM generation seed (`d || z`) are sealed in the vault's
namespaced preferences with AES-GCM under a non-exportable Android Keystore wrapping key. This is
separate from the similarly wrapped app-state JSON. Reload reconstructs the ML-KEM private/public
pair from the seed and checks it against the stored public material. Damaged or mismatched stored
material fails closed rather than silently minting a replacement under the same identity. Android
backup and device transfer are disabled, so this is not cross-device recovery.

## 3. Sealing

Every person-to-person content or control payload travels in an **envelope**: a signed, addressed,
self-contained frame. Delivery receipts are the explicit exception described below.

The current envelope version is v2. The sender performs an ephemeral P-256 ECDH with the
recipient's identity key and an ML-KEM-768 encapsulation to the recipient's announced key, mixes both
shared secrets with domain-separated HKDF-SHA256, and encrypts with AES-256-GCM. Its fixed wire order
is version, creation/expiry times, message id, sender/recipient identity hashes, sender public key,
ephemeral P-256 public key, 32-byte KEM key id, 1,088-byte KEM ciphertext, 12-byte AES-GCM IV,
ciphertext/tag, and DER ECDSA signature. The canonical header without the signature is AEAD AAD;
ECDSA signs every field including the KEM and AES ciphertexts. The historical v1 order remains
decodable but is never produced for new sends.

The signed capability frame is `Q|identity|KEM-public-key|generation|signature`, with unpadded
Base64url binary fields and ECDSA over `Q|identity|KEM-public-key|generation`. The current generation
is 1. A private inner plaintext is `M|1|roomId|base64url(body)`; direct text carries an authenticated
`D|1|` type prefix so text that resembles a private payload cannot change its routing.

Six payload categories travel this way: direct messages, private-chat message bodies, room
membership frames, portrait requests and pieces, and profile announcements.

Three things do not. Room lines are signed broadcasts because a room is public by definition.
Receipts are signed, unencrypted frames because they prove delivery rather than carry content.
Capability frames are signed broadcasts because a public key has to be published to be usable.

The rule that matters is the last one: **fail closed**. If a peer has no verified hybrid capability,
sending raises an error. There is no plaintext path and no classical-only path to fall back to, and a
message sealed to an older envelope format is never produced. A currently running upgraded app can
still read historical v1 envelopes addressed to it and can accept known-format legacy queued state;
legacy private `B|` plaintext and classical pending queue entries are dropped rather than
retransmitted as private bodies.

Compatibility is not end-to-end across mixed versions. Old apps ignore `Q|`, reject v2 envelopes and
do not relay them. Rolling back to an old queue parser may delete queued v2 entries. Old private
plaintext and recorded v1 P-256-only ciphertext cannot be protected retroactively.

## 4. Rooms, membership, and who may speak

The open Nearby room and named rooms are the same mechanism: a message is one signed line addressed
to a room, readable by anyone who hears it, and carried further by phones that never join. Named
rooms are open in the same sense — an invitation is a notification, not permission, and any phone in
range may join.

A private chat is a two-person room with a real roster. It moves through states: invited, accepted
or declined, joined, left, removed. Membership is the gate on everything:

- Only a joined member may send. A pending invitation and a departed member are refused, not
  silently downgraded.
- An incoming body is shown, stored or acknowledged only if the sender is a member of that room
  *now*; a delayed copy cannot resurrect a transcript or a receipt after either person has left.
- Queued bodies addressed to a room are purged when this phone leaves or is removed from it, and
  the transcript stops claiming they are still on their way: a line with no copy left to offer and
  no receipt behind it reads "not confirmed", which is the truth, rather than "sent".
- A private chat has two seats and one lifetime. Once either person leaves or is removed, that id is
  finished: a delayed invitation or an acceptance that overtook its invitation cannot reopen it, and
  an acceptance is only recorded after the message carrying it has a durable copy to retry with.
- A private room is never advertised in the room list, because it is not something to walk into.
- A plaintext room line whose room id happens to match a local private chat is refused outright.
  That is the door the old defect came through, and it is now bolted.

## 5. Forwarding, expiry and duplicate suppression

A message is one logical object with one id, and it may be offered to the air many times. Repeats are
the same message, which is why a store-and-forward mesh can retry without inventing duplicates.

Three limits decide whether a phone passes something on:

- **Hops.** A message starts with three forwards and each logical forward decrements the count once.
  At zero a final recipient can still read it, but it is not retained for relay or offered again —
  on both the direct and the room path, which used to differ at exactly this boundary.
- **Age.** A message lives three days from its author's clock. Traffic dated more than five minutes
  in the future is refused rather than trusted, and comparisons are written so that extreme
  timestamps cannot overflow into a false answer. The same rule is applied when a relay admits
  traffic, when a final reader looks at it, and when a pending queue is scanned.
- **Duplicates.** Ids already seen are not forwarded again, within a bounded history. When that
  history evicts an id, a duplicate can travel again, even if the original lifetime has not elapsed;
  the bound is a replay-suppression limit, not a permanent exactly-once guarantee.

Envelopes for other people are carried without being opened — but only after the signature and the
timestamps have been checked, so a carrier cannot be used as free storage by anyone with a socket.
Room lines from an author whose key this phone does not hold are neither read nor carried: without a
key there is no way to check the signature, and a mesh that amplifies unchecked claims is worse than
one that drops them.

## 6. Receipts

A receipt says "this message id reached this phone". A direct receipt must come from the phone the
message was addressed to, or it proves nothing. A room receipt must come from somebody entitled to
be in that room: for a private chat, a joined member; for the open room, which deliberately has no
roster, a phone that is currently reachable. A receipt stops this phone re-offering a room line, and
a room receipt is never a claim that everybody in the room received it.

Receipts repeat while the message repeats, so a lost acknowledgement heals itself on the next
opportunity instead of leaving a queue entry to expire.

Three details keep that sentence honest. A receipt answers for bytes, not merely for an id: the
sender chooses the id, so a handled id is stored with a digest of the whole signed envelope accepted
under it, and a repeat earns a receipt only when those bytes match. The same id over different
ciphertext is a duplicate that earns nothing, and an id carried over from a build that recorded only
ids stays unbound and earns nothing either. A suppressed repeat costs one retransmission, while a
false receipt tells a sender that words nobody opened were delivered.

A membership control is answered for only once the controller has applied it. Storage hands the
frame over without recording anything, and the controller calls back when it accepts it, so an
invitation to somebody else's chat or a join from a stranger earns no receipt and is judged afresh
if it is offered again. That is what lets a join which overtook the invitation it depends on still
take effect, and it is why a refused frame leaves no receipt behind.

An owed receipt survives the app being closed and expires two minutes after it was last renewed;
the sender re-offering the accepted bytes is what renews it. Receipts and their bindings are left out
of a backup, because they are transient traffic and a different phone restoring the file would be
answering questions it never asked.

## 7. Discovery and presence

Phones learn about one another in two ways. A direct profile frame carries a public key and binds it
to an identity hash, and that binding is what makes signatures checkable later. A relayed cell — "I
could reach this phone, at this distance, at this time" — is an observation and carries no key at
all.

Reachability therefore means *reachable through the mesh*, not *close by*. A phone two hops away is
in range; a phone ten metres away behind a Faraday cage is not. Presence is derived from
observations with a decaying window, so a single old sighting fades instead of sticking. Being
reachable is not the same as being safe to write to: that needs a verified hybrid capability, which
is a separate and stronger fact.

## 8. Portraits

A name announcement may carry the digest of a portrait the owner chose. A portrait is never pushed:
somebody asks, the owner agrees, and only then do sealed pieces travel, each piece checked, and the
reassembled bytes checked against the digest in the name. A portrait that does not match the digest
of the name that announced it is refused, so a peer cannot substitute a picture.

## 9. Blocking, hiding, local lists

Blocking is a local decision that is never announced. It drops the person's traffic to this phone,
ends the direct conversation and the private chat with them, removes this phone's copies of that
history and queued traffic, and forgets their portrait state. It does not recall messages already
delivered, does not erase what other people hold, and does not stop relaying traffic between other
parties, which was never this phone's conversation to police. Hiding an author in a room is a display
filter. Named local lists are labels this phone keeps.

## 10. Storage, export, restore

Conversations, rooms, profiles and queues live in one JSON state file sealed with AES-GCM under the
Keystore wrapping key; portraits live next to it as content-addressed files in an app-private folder.
Android cloud backup and device extraction are disabled for app data.

Export is deliberately plaintext and deliberately partial: messages, profiles, rooms and queues, but
never the private identity key, and never the portrait bytes. Restore merges: it adds messages and
previously unknown profiles and rooms, and does not clone a device or restore what the export left
out.

## 11. What is bounded

Nothing in this system is allowed to grow without limit. The numbers are small and they are the
policy:

| What | Limit |
| --- | --- |
| Envelope queue | 160 entries or 512 KiB, oldest evicted first |
| Room-broadcast queue | 96 entries or 512 KiB |
| Pending receipts | 512 |
| Remembered message ids | 1200 |
| Transcript | 2000 messages per store |
| Known profiles | 200 |
| Named local lists | 12 |
| Gossip nodes / seen frames / outgoing frames | 512 / 2048 / 256 |
| Presence observations | 512 |
| Hop budget | 3 forwards |
| Message lifetime | 3 days |
| Tolerated future clock skew | 5 minutes |

## 12. Lifecycle and the driving guard

A foreground service owns the radio, so messages keep moving while the screen is off, and the
service's notification says what it is doing. Scanning and advertising stop when the app goes away.
The driving guard suspends sending and relaying while motion says the phone is in a moving vehicle,
or while the manual switch is on; it reads speed and fix freshness from location callbacks and never
stores or sends coordinates.

## 13. Radio-size limits

A minimal v2 envelope and a signed `Q|` capability are each roughly 2 KiB on the wire. At the default
20-byte GATT write payload, either takes about 100 writes; larger negotiated MTUs reduce that count.
`P|` discovery and `Q|` capabilities are currently emitted every cycle, and `localFrames()` selects
queued work by item count rather than encoded bytes, negotiated MTU or write count. Low-MTU
fragmentation, 15-second sync-timeout pressure and physical interoperability therefore remain open
validation work, not properties established by the JVM suite.

## 14. Verification

There are three layers, and each is honest about its reach.

**The core suite** (`./build.sh`) compiles the portable core with a plain JDK and runs 342 checks:
identity and signatures, envelope parsing and tampering, forwarding policy including clock and
overflow edges, room membership, transcripts, bounds, mesh simulation. It also runs the portability
gates described in section 1.

**The app suite** (`./apptest.sh`) runs 122 JUnit tests on the JVM under Robolectric, with real
Android classes but no phone: the vault and its encrypted state, hybrid sealing, private-chat
membership and legacy-queue dropping, receipts and the bytes they answer for, reachability, photo
consent and files, copy, and eight two-phone scenarios — a name crossing and being acknowledged, a
portrait waiting for consent, a room being announced and joined, a name and a photo published in the
same instant, a private chat whose words are proved not to appear in any emitted frame, a removal
reaching the person removed, a join assertion that cannot stand in for the invitee's acceptance, and
an acceptance that is refused when it cannot be queued.

**The device smoke test** (`./selftest.sh`) runs seven scenarios on a handset over adb: the real
Keystore signing and unwrapping, the camera-to-portrait path and its size and format refusals, a
store round trip, and the same two-phone name, photo and room flows as the JVM tests. Its remaining
value is exactly what a JVM cannot provide — the real Keystore, real camera and JPEG decoding, and
real BLE. The protocol flows also have JVM/loopback coverage, but those tests are not evidence of
physical-device behavior and no CI/device run is claimed here.

`./verify.sh` runs the first two layers and a clean offline release build in one command. It fails if
either suite reports no tests, which is the failure mode that makes a green build meaningless.

What none of this proves: that BLE works on a given phone, that the radio reaches across a street,
that an OEM's power management leaves the service alive, how much battery the app uses, that the
camera produces what the codec expects, or that the cryptography survives a determined review. Those
are hardware and human questions.

## 15. Requirements and where they stand

Ids are kept so old discussions still refer to something. Each row is what the requirement means in
plain terms and how the current code meets it.

| Id | Requirement | Status |
| --- | --- | --- |
| **R1** | Every message is signed by its author, and the signature is checked before the message is stored or shown. | Met. Forgeries from a known author are refused and not forwarded; traffic from an unknown author is neither read nor carried, and an unverified envelope is never stored. |
| **R2** | A phone's identity is the hash of its public key; another value cannot claim it. A new key pair is a new phone, not a rotated one. | Met. No rotation protocol exists. |
| **R3** | A room message is one logical message for the room, not one copy per member. | Met. |
| **R4** | Open and named rooms are readable by anyone who can hear them, at any size. | Met, by design. |
| **R5** | Direct messages, private-chat messages and approved portrait transfers are confidential to the two participants, with authenticated sender and recipient. | Met. Every person-to-person payload is sealed in a hybrid envelope; membership gates reading and acknowledging. |
| **R6** | A phone that hears traffic for somebody else forwards it, within the stated limits. | Met. Limits are hops, age, duplicates, blocking, driving, radio availability and queue capacity. |
| **R7** | Every send has a unique id, and a phone forwards a given id at most once while it remembers it. | Met, bounded: the remembered-id set is finite, so this is not global exactly-once for ever. |
| **R8** | A message travels at most three forwards, counted in the frame. | Met. Zero-hop traffic is still readable by a final reader but never retained or re-offered. |
| **R9** | Traffic expires by age, and clocks that disagree are bounded. | Met. Three days, five minutes of tolerated skew, overflow-safe comparisons, applied on every path. |
| **R10** | Sending does not require the recipient to be present; queues are bounded and delivery is not guaranteed. | Met. |
| **R11** | Range means reachable through the mesh, not physically close. | Met. Discovery, presence and message readiness now agree on that meaning. |
| **R12** | A recipient confirms delivery with a signed receipt, which never proves more than it says. | Met. Direct receipts come from the addressed phone; room receipts require membership, or reachability in the rosterless open room. |
| **R13** | Blocking drops a person's incoming messages and ends the conversation with them. | Met, scoped: local, unannounced, and not a claim about what others hold. |
| **R14** | An invitation to a public room is a notification, not permission. | Met. |
| **R15** | Direct-message confidentiality should survive a future quantum adversary. | Met as specified: hybrid P-256 + ML-KEM-768 confidentiality. Authenticity stays classical, and this is not a claim that the whole protocol is post-quantum. |
| **R16** | Delivery does not depend on a server. | Met. No account, no network permission, BLE only. |

## 16. The seven conformance gaps, and what closed them

The previous pass published these as known defects. Each is now fixed and held by a test, and that
is the difference between a gap list and a to-do list.

| Id | What was wrong | What it is now |
| --- | --- | --- |
| **G-01** | Private-chat bodies went out as signed plaintext room broadcasts, and receivers did not require membership. | Bodies are sealed per recipient in hybrid envelopes; membership gates send, read and receipt; leaving purges queued bodies. Held by the private-chat tests in both suites. |
| **G-02** | Opaque envelopes and unknown-author room lines could be stored for relay before authentication. | Nothing is queued or read until its signature and timestamps check out; an unknown author's line is neither carried nor read. |
| **G-03** | The direct and room paths disagreed at zero hops. | One rule for both: kept and readable, never retained, never re-offered. |
| **G-04** | Clock and future-skew checks differed between relay admission, final read and queue scans, with overflow hazards. | One policy, applied everywhere, with overflow-safe arithmetic. |
| **G-05** | Relayed discovery, profile recency, presence and message readiness told different stories. | Reachability, keyed readiness and profile recency are now separate facts with one meaning each, and a replayed observation cannot refresh presence. |
| **G-06** | A room receipt could retire a broadcast without proving room membership. | Room receipts require membership, or reachability in the open room, which has no roster. |
| **G-07** | Discovery, replay, presence and relay bookkeeping could grow without limit. | Every collection has a documented bound and an eviction rule; relay and presence tables fail closed when full. |

## 17. Limits that are decisions

Some of what Sidle does not do is a choice rather than an unfinished job, and it is worth saying so.

- **No forward secrecy or post-compromise security.** Envelopes are sealed to the recipient's static
  P-256 and ML-KEM keys. Recorded traffic plus both relevant private keys opens that traffic while
  the keys remain available; a per-message ratchet is a different design.
- **No metadata anonymity.** Envelope identities, message ids, timing, sizes, KEM key ids and
  exchange shape are visible. Private room ids and bodies are encrypted; open and named-room ids and
  bodies are public.
- **Classical signatures.** v2 confidentiality is hybrid, but authentication, discovery and receipts
  remain classical. ECDSA forgery could enable impersonation or active capability substitution and
  thereby compromise future conversations; it does not by itself decrypt correctly sealed
  recordings.
- **Open rooms are public.** That is what they are for.
- **No identity rotation.** A new P-256 key pair is a new identity. KEM generation handling prevents
  rollback and equal-generation substitution, but static KEM keys are not a forward-secret ratchet.
- **No retroactive protection.** Historical private `B|` plaintext and v1 ciphertext cannot be made
  confidential after they were emitted.
- **No independent security review.** The design is argued and tested; it is not audited.
