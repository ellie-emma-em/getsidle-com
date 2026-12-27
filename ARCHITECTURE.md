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

A phone's identity is the SHA-256 hash of its encoded P-256 public key. Nothing else may claim that
identity, because nothing else can produce the matching signature. There is no registry, no
account, and no rotation protocol: a new key pair is a new phone.

Alongside the P-256 key sits a companion **ML-KEM-768** key pair. It is announced, never assumed: a
phone broadcasts a signed capability frame naming its identity, its ML-KEM public key and a
generation number. A receiver accepts one only if it already holds a verified P-256 key for that
identity, the signature checks out, and the announcement is not older than the one it has. Two
different keys claimed at the same generation are a conflict and are refused, which is what makes key
substitution an attack that fails rather than one that succeeds quietly.

Both private keys live in the same encrypted state file: the file is sealed with AES-GCM under a
non-exportable Android Keystore wrapping key, and the ML-KEM private key never leaves it. A phone
that cannot read its own state stops and says so rather than minting a new identity behind your back.

## 3. Sealing

Everything person-to-person travels in an **envelope**: a signed, addressed, self-contained frame.

The current envelope version is hybrid. The sender performs an ephemeral P-256 ECDH with the
recipient's identity key and an ML-KEM-768 encapsulation to the recipient's announced key, mixes both
shared secrets with HKDF-SHA256, and encrypts with AES-256-GCM. The envelope names the recipient, the
sender, the message id, its creation and expiry instants, the ML-KEM key id it was sealed to, the
ciphertext, and an ECDSA signature over the lot. The associated data covers the header without the
ciphertext, so a carrier cannot re-address a message, and it names the KEM key id, so an envelope
cannot be opened against a different key than the one it was sealed to.

Five things travel this way: direct messages, private-chat message bodies, room membership frames,
portrait requests and pieces, and profile announcements.

Three things do not. Room lines are signed broadcasts because a room is public by definition.
Receipts are signed, unencrypted frames because they prove delivery rather than carry content.
Capability frames are signed broadcasts because a public key has to be published to be usable.

The rule that matters is the last one: **fail closed**. If a peer has no verified hybrid capability,
sending raises an error. There is no plaintext path and no classical-only path to fall back to, and a
message sealed to an older envelope format is never produced. Older envelopes are still *readable*
when they were addressed to this phone, so an upgrade does not lose traffic already in the air, but
nothing new is ever sealed that way. Queued classical or plaintext material that this phone itself
wrote before the upgrade is dropped instead of being retransmitted.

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
- Queued bodies addressed to a room are purged when this phone leaves or is removed from it.
- A private room is never advertised in the room list, because it is not something to walk into.
- A plaintext room line whose room id happens to match a local private chat is refused outright.
  That is the door the old defect came through, and it is now bolted.

## 5. Forwarding, expiry and duplicate suppression

A message is one logical object with one id, and it may be offered to the air many times. Repeats are
the same message, which is why a store-and-forward mesh can retry without inventing duplicates.

Three limits decide whether a phone passes something on:

- **Hops.** A message starts with three forwards and each logical forward decrements the count once.
  At zero the line is kept but never offered again — on both the direct and the room path, which used
  to differ at exactly this boundary.
- **Age.** A message lives three days from its author's clock. Traffic dated more than five minutes
  in the future is refused rather than trusted, and comparisons are written so that extreme
  timestamps cannot overflow into a false answer. The same rule is applied when a relay admits
  traffic, when a final reader looks at it, and when a pending queue is scanned.
- **Duplicates.** Ids already seen are not forwarded again, within a bounded history. Losing an old
  id to that bound means a very old duplicate could travel again; it cannot mean a message is
  forgotten before its lifetime is up.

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

## 13. Verification

There are three layers, and each is honest about its reach.

**The core suite** (`./build.sh`) compiles the portable core with a plain JDK and runs 340 checks:
identity and signatures, envelope parsing and tampering, forwarding policy including clock and
overflow edges, room membership, transcripts, bounds, mesh simulation. It also runs the portability
gates described in section 1.

**The app suite** (`./apptest.sh`) runs 110 JUnit tests on the JVM under Robolectric, with real
Android classes but no phone: the vault and its encrypted state, hybrid sealing, private-chat
membership and queue migration, receipts, reachability, photo consent and files, copy, and five
two-phone scenarios — a name crossing and being acknowledged, a portrait waiting for consent, a room
being announced and joined, a name and a photo published in the same instant, and a private chat
whose words are proved not to appear in any emitted frame.

**The device smoke test** (`./selftest.sh`) runs seven scenarios on a handset over adb: the real
Keystore signing and unwrapping, the camera-to-portrait path and its size and format refusals, a
store round trip, and the same two-phone name, photo and room flows as the JVM tests. Its remaining
value is exactly what a JVM cannot provide — the real Keystore, real camera and JPEG decoding, and
real BLE — and every flow in it now also runs at build time, so a regression is caught in CI rather
than in a manual run across a desk.

`./verify.sh` runs the first two layers and a clean offline release build in one command. It fails if
either suite reports no tests, which is the failure mode that makes a green build meaningless.

What none of this proves: that BLE works on a given phone, that the radio reaches across a street,
that an OEM's power management leaves the service alive, how much battery the app uses, that the
camera produces what the codec expects, or that the cryptography survives a determined review. Those
are hardware and human questions.

## 14. Requirements and where they stand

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

## 15. The seven conformance gaps, and what closed them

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

## 16. Limits that are decisions

Some of what Sidle does not do is a choice rather than an unfinished job, and it is worth saying so.

- **No forward secrecy.** Envelopes are sealed to long-term keys. A phone's keys plus a recording of
  its traffic would open that traffic; a per-message ratchet is a different design.
- **No metadata protection.** Who is talking, when, how often, from where, and in which room is
  visible to anyone who can hear the radio.
- **Classical signatures.** Confidentiality moves to hybrid post-quantum; authenticity stays on
  ECDSA. A future quantum adversary could forge, not read.
- **Open rooms are public.** That is what they are for.
- **No key rotation.** Losing a phone means becoming a different phone, because there is nowhere to
  publish a rotation that a stranger would have to believe.
- **No independent security review.** The design is argued and tested; it is not audited.
