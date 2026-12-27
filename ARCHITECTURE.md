# Sidle architecture

Sidle is a messenger for phones that are near each other: no accounts, no servers, no internet
permission. A message leaves one phone over Bluetooth and other phones carry it forward until it
reaches the phone it is addressed to.

This is the root document. It states the hard requirements, then the mechanisms that satisfy them in
enough detail to check the code against them. Sub-documents go deeper where precision beats brevity:
`CONFORMANCE.md` for the closed-defect register and test inventory, `android/README.md` for platform,
dependencies and build.

Where this document and the code disagree, this document is the intended behaviour and the code is the
defect. Changing a hard requirement here is a directional change, not an edit.

## 1. The whole picture

Two planes share one radio and one connection. They are separate because they need different
guarantees: presence must converge and is allowed to be stale; a message must never be silently
rewritten or double-counted.

```
        presence plane                        message plane
   ┌──────────────────────────┐        ┌────────────────────────────────┐
   │ Cell observations        │        │ lines: P Q R E B A             │
   │ MeshGossipProtocol       │        │ LocalStore queues + receipts   │
   │ nodes/seen/outgoing      │        │ envelope: sealed + signed      │
   │ 512 / 2048 / 256         │        │ 160 or 512 KiB, 3 days         │
   └──────────────────────────┘        └────────────────────────────────┘
                    \                    /
                     RadioTransport, BleMesh (GATT), MeshService
```

| | Presence plane | Message plane |
| --- | --- | --- |
| Unit | `Cell` (identity, observation time, distance bucket, relay sender, relay nonce) | wire line, `\|`-separated, first field is the kind |
| Owner | `MeshGossipProtocol` — immutable snapshot, replaced per receive | `LocalStore` — queues, seen ids with digests, owed receipts |
| Bound | 512 nodes, 2048 seen frames, 256 outgoing | 160 envelopes / 512 KiB, 96 broadcasts / 512 KiB, 1200 seen ids, 512 receipts |
| Failure mode | a stale or missing node; presence decays after 30 s | a refused frame; receipt never owed |

A connection is one exchange of line lists. Each side writes its own list, up to 96 lines, in this
order and with these budgets:

| # | Line | Budget | Why this position |
| --- | --- | --- | --- |
| 1 | `P\|` own profile | always | a peer cannot attribute anything until it has the key |
| 2 | `Q\|` hybrid capability | always | a send needs it before any seal can be addressed |
| 3 | `R\|` presence relays | 48 | cheap, and tells the far side who else is around |
| 4 | `E\|` sealed envelopes | 24, frame cap 76 | the traffic that matters |
| 5 | `B\|` room lines | 24, frame cap 84 | broadcast, addressed to nobody |
| 6 | `A\|` receipts | 32, frame cap 96 | confirmations can wait one cycle |
| 7 | `E\|` portrait pieces | leftover room | a large portrait must not evict its own first pieces |

## 2. The hard requirements

Twenty requirements decide everything else. Ids `R1`–`R16` are kept because older discussions refer to
them; the `H` numbers are this document's normative list. Change here is a directional change, not an
edit.

**Content and identity**

| Id | Requirement | How it is enforced | Held by |
| --- | --- | --- | --- |
| **H1** (R1) | Nothing is read, stored, relayed or shown before its author's signature and timestamps check out. | Verify first, in `LocalStore.receiveEnvelope` and the room-line path; an unknown author is `STRANGER`, a bad signature is `FORGED`, and neither is carried. | core signature tests, `RoomLineSignatureTest` |
| **H2** (R2) | Identity is the hash of the P-256 public key, and no other key can claim it. | Derived, not assigned; no rotation protocol exists, so a new key is a new phone. | identity tests, `VaultPersistenceTest` |
| **H3** (R3) | A room message is one message for the room, not one copy per member. | One signed `RoomLine`, broadcast; receivers de-duplicate on its id. | `RoomLine` tests, two-phone room flow |
| **H4** (R4) | Open and named rooms are readable by anyone who hears them. This is deliberate openness, not a leak. | Room lines are signed, never sealed, and carry the room id in clear. | room tests |
| **H5** (R5) | Direct text, private-chat text and portrait transfers are confidential to the two participants, with authenticated sender and recipient. | Every person-to-person payload is a v2 envelope; membership gates send, read and acknowledge. | `HybridMessagingTest`, private-chat flow |

**Moving traffic**

| Id | Requirement | How it is enforced | Held by |
| --- | --- | --- | --- |
| **H6** (R6) | A phone forwards traffic for others only within the stated limits. | The admission checklist in §8, applied to every arriving line. | `QueueBoundsTest`, forwarding tests |
| **H7** (R7) | A given message id is forwarded at most once while this phone remembers it. | `seenEnvelopes` records id → digest of accepted bytes, bounded at 1200. | `ReceiptIntegrityTest` |
| **H8** (R8) | A message travels at most three forwards. | `FloodPolicy.MAX_HOPS` travels in the frame; zero-hop traffic is readable but never re-offered. | forwarding tests |
| **H9** (R9) | Traffic expires by age, and clocks that disagree are bounded. | 3 days, 5 minutes of tolerated future skew, 250 ms jitter, overflow-safe arithmetic everywhere. | forwarding edge tests |
| **H10** (R10) | Sending does not require the recipient to be present, and delivery is not guaranteed. | Bounded queues with eviction; a dropped copy is `UNCONFIRMED`, never silently delivered. | `DeliveryStateTest` |
| **H11** (R11) | "In range" means reachable through the mesh, not physically close. | `Presence` and `RangeWatch` are computed from direct observation plus relayed presence. | reachability tests |

**Trust within a conversation**

| Id | Requirement | How it is enforced | Held by |
| --- | --- | --- | --- |
| **H12** (R12) | A receipt proves exactly what it says, and no more. | It answers for a digest of the accepted envelope, comes from the addressing phone, and lives two minutes; a refused frame earns none. | `ReceiptIntegrityTest` |
| **H13** (R13) | Blocking ends a conversation locally and silently. | `VisibilityRules`; a blocked sender's traffic earns no receipt and no reply. | blocking tests |
| **H14** (R14) | An invitation to a public room is a notification, not permission. | Accepting an open-room invitation grants nothing; membership in a named room still needs a seat. | invite tests |

**What the crypto promises**

| Id | Requirement | How it is enforced | Held by |
| --- | --- | --- | --- |
| **H15** (R15) | New confidentiality survives a quantum adversary; authenticity does not have to. | v2 envelope: ephemeral P-256 ECDH + ML-KEM-768, HKDF-SHA256, AES-256-GCM, ECDSA over the whole. | `HybridCryptoTest` vectors |
| **H16** (R16) | Delivery never depends on a server. | No internet permission in the manifest; Bluetooth only. | manifest, `build.sh` gates |

**Structure**

| Id | Requirement | How it is enforced | Held by |
| --- | --- | --- | --- |
| **H17** | The core is portable: no Android, no libraries, Java 8. | `build.sh` enforces the Java 8 target, no device imports, no core `Frame`, no engine send. | portability gates |
| **H18** | Nothing grows without a documented bound and eviction rule. | §13; every collection has both. | `QueueBoundsTest`, bounds tests |
| **H19** | Fail closed: an unverifiable input is refused, not guessed at. | Refusal is the default branch; a refused membership frame can be judged again when it is offered again. | membership refusal tests |
| **H20** | One stateful seam per capability; everything else is a value or a pure function. | `MeshGossipProtocol`, `RadioTransport`, `LocalStore`, `MeshController`; see §1. | code review |

## 3. Wire grammar

Every line is UTF-8 text, fields separated by `|`, first field the kind. Anything malformed is
dropped, logged once, and never half-applied. Envelopes are the only base64url payload.

| Kind | Form | Limit |
| --- | --- | --- |
| `P` | `P\|identityHash\|publicKeyB64\|nowMillis\|interests` | 512 chars |
| `Q` | `Q\|identityHash\|mlKemPublicKeyB64\|generation\|signature` | signed with the identity key |
| `R` | `R\|identityHash\|observedAtMillis\|distanceBucket\|relaySenderHash\|relayNonce` | bucket 0–3 only |
| `E` | `E\|ttlRemaining\|envelopeWire` | 48 KiB of envelope |
| `B` | `B\|roomLineWire` — `\u0001RB1\|room\|id\|author\|created\|body\|signature` | body 4000 chars |
| `A` | `A\|messageIdHex\|ackerHash\|signature` — over `Sidle receipt v1\|messageId\|acker` | 512 bytes |
| `PQ` | `\u0001PQ1\|…` photo request, inside an envelope | 128 chars, expires 10 min |
| `PC` | `\u0001PC1\|…` photo piece, inside an envelope | 1024 bytes, ≤260 pieces, 2400 chars |
| `RF` | `\u0001RF1\|kind\|room\|payload\|stamp` membership frame, inside an envelope | 512 chars |
| `PR` | `\u0001PR1\|…` a peer's own profile text, inside an envelope | 512 chars, name ≤32 chars |

The envelope is base64url over `MAGIC 0x464E3101`, a version byte, `TYPE_MESSAGE`, created and expiry
times, message id, sender, recipient, and for v2 a 32-byte KEM key id and a 1088-byte ML-KEM
ciphertext, then the AES-GCM nonce and ciphertext, then the ECDSA signature. Canonical unpadded
base64url is required on read; a re-encoding that differs is refused.

Inside the sealed payload, a private body is `M|1|…` with an 8 KiB cap; a membership frame is `RF`;
a portrait piece is `PC`; a profile text is `PR`.

An arriving `E` line ends in exactly one of eleven outcomes, and the outcome decides everything else:

| Outcome | Meaning | Queued? | Receipt? |
| --- | --- | --- | --- |
| `MESSAGE` | addressed to this phone, opened | stored | yes |
| `FRAME` | membership frame, not yet judged by the controller | not yet | only if the controller applies it |
| `PROFILE` | a peer's own name text | stored via controller | yes |
| `PHOTO` | a request or one piece | handled by controller | yes |
| `RELAYED` | for somebody else, within limits | yes, as a copy | no |
| `DUPLICATE` | id already handled | no | only when the bytes match the recorded digest |
| `BLOCKED` | sender is blocked | no | no |
| `STRANGER` | author's key is not held | no | no |
| `FORGED` | signature does not match | no | no |
| `FOREIGN` | a room this phone is not in | carried if allowed, never read | no |
| `STALE` | outside the age or skew window | no | no |

## 4. Identity and keys

Identity is the hash of the P-256 public key and never changes. A second key family, ML-KEM-768,
exists only to make sealing quantum-resistant; it is announced in a signed `Q|` frame that is accepted
only from a known identity, only forward in generation, and never when two keys claim one generation.
A new P-256 key is a new phone.

Domain separators are fixed strings: `Sidle message key v1`, `Sidle envelope salt v1`,
`Sidle receipt v1|`, `Sidle profile v1|`, `Sidle hybrid capability v1|`, and the open room seed
`sidle.open-room.v1`. Changing one is a new protocol version, not a tweak.

Key material lives in the vault, sealed with a Keystore-backed wrapping key where one exists
(`KeystoreKeyWrap`), or a local one in tests (`LocalKeyWrap`). A phone that cannot open its own
identity stops instead of inventing a new one.

## 5. Sealing

Sealing is hybrid: an ephemeral P-256 ECDH combined with ML-KEM-768, mixed with HKDF-SHA256, used as
an AES-256-GCM key, with ECDSA over the whole envelope. This build produces v2 only; v1 is decodable
so an older recording can still be read, and nothing downgrades to it. A peer without a verified
capability cannot be sent to — sending fails rather than weakening.

Sealed: direct text, private-chat bodies, membership frames, profiles, portrait requests and pieces.
Clear on the air, because they carry no words: `P`, `Q`, `R`, `B` (room lines, signed not sealed), and
`A` (receipts). A plaintext room line addressed to a private room id is refused, so the old path
cannot be walked back into.

## 6. Messages, queues and receipts

State is a value, `MessageRecord`, and only four states exist:

| State | Means | Leaves it when |
| --- | --- | --- |
| `QUEUED` | this phone may still offer the wire form | a matching receipt arrives, or the copy is dropped |
| `DELIVERED` | an attributed receipt accepted by the application stopped re-offering | never; a receipt is evidence |
| `RECEIVED` | this phone opened it | never |
| `UNCONFIRMED` | the copy was purged, evicted, expired or migrated before any receipt | never; it never overwrites `DELIVERED` |

Queue rules: 160 envelopes or 512 KiB, oldest evicted first, 24 offered per cycle, 3-day lifetime; a
copy's remaining hop count travels outside the signature so any carrier may lower it. Room broadcasts
get 96 entries or 512 KiB.

Receipts: `A|id|acker|signature`, from the addressed phone, for the id *and* the digest of the exact
bytes accepted under it. So a sender that re-signs its own id over different ciphertext earns nothing,
an id inherited from a build that recorded only ids stays unbound and earns nothing, and a repeated
offer renews the two-minute life instead of restarting it. Owed receipts survive a restart; they are
never exported. A membership frame is acknowledged only after the controller applies it, so a refused
invitation or a join from a stranger earns no receipt and is judged again if offered again.

## 7. Rooms and membership

| Kind | Members | Who may read | Who may send | Advertised |
| --- | --- | --- | --- | --- |
| Open room | everyone in range, no roster | anyone who hears it | anyone | implicitly, it always exists |
| Named room | an explicit roster | anyone who hears it — the words are public | members | in `RoomDirectory`, 15-minute lifetime |
| Private chat | exactly two, one incarnation | the two participants | the two participants | never |

The open room's id is derived from the fixed seed, so every phone computes the same room without
talking to anyone.

Membership is decided per frame, against the current `RoomRecord`:

| Frame | May be sent by | Effect | Refused when |
| --- | --- | --- | --- |
| `invite` | member | adds a pending seat | room is full, subject is blocked, already a member |
| `accept` | pending invitee | seat becomes a member | not invited, room ended, cannot be queued durably |
| `decline` | pending invitee | seat removed | not invited |
| `join` | the member itself | announces arrival | room unknown here, sender not a member |
| `leave` | member | seat removed, queued bodies purged | not a member |
| `revoke` | member | removes another, and tells them | not a member, subject not a member |
| `rename` | member | changes the name | not a member, name invalid |
| `advertise` | member | publishes name and roster hint | not a member |
| `welcome` | member | answers a `join` with the current name | not a member |

Gate: a member may send, read and acknowledge. A pending invitee may send nothing, read no room
traffic and acknowledge nothing — the invitation itself arrives as an addressed envelope, not as room
traffic. A departed member and a stranger may do none of the three. Blocking overrides all of it,
silently.

A private chat has two seats and one incarnation: a departure ends that id permanently, so a delayed
invitation or acceptance cannot reopen it, and a re-invitation creates a new chat. `acceptInvite`
queues the `accept` durably before it records the join, and `revokeFromRoom` tells the person removed,
who in a two-person chat is the only other member.

## 8. Forwarding

Every arriving line passes the same checklist, in this order, and the first failure ends it:

1. Well formed and under its size limit — otherwise dropped and logged.
2. Signature and timestamp window (§2 H1, H9) — otherwise `FORGED`/`STALE`.
3. Id already in `seenEnvelopes` — compare the recorded digest; matching bytes may renew a receipt, different bytes are ignored.
4. Sender blocked — silence, no receipt.
5. Addressed to this phone — open it; membership content is gated by H5.
6. For a room this phone is in — read it; for a room it is not in — `FOREIGN`, carried only if allowed.
7. Relay eligibility: hops left, age, duplicates, driving gate, radio availability, queue room.
8. If nothing above applied, the line is dropped; a dropped line earns no receipt.

## 9. Proximity, presence and the Nearby screen

Signal strength never leaves the transport as a number. `BleMesh` reduces it to a bucket and the core
sees only that: RSSI ≥ −65 → 0, ≥ −80 → 1, ≥ −95 → 2, else 3; distance < 50 m → NEAR, 50–100 →
MEDIUM, 100–500 → FAR, ≥ 500 → BOTHERSOME. Coordinates are never stored and never sent; location is
read only to decide whether the phone is moving.

Reachability is a fact with a time: `Presence` answers "reachable now, since when", `RangeWatch` holds
who is still reachable and since when, `StalenessThreshold` is 30 seconds, and a replayed observation
cannot refresh presence. `NearbyView` decides each row — what to call the phone, whether it is
reachable, whether it is in a room with us — so the layout holds no rules. Interests travel only over
a direct connection and are compared by `InterestMatcher`; `AffinityGroup` is a local label that is
never sent, which is what lets `BulkInvite` invite people without inventing a group on the wire.

## 10. Portraits

A portrait belongs to a person and moves only after they agree. A request names a digest and expires
after 10 minutes; the holder asks its person; pieces travel inside sealed envelopes, 1024 bytes each,
at most 260 per portrait; `PhotoInbox` reassembles keyed by sender and digest, in any order; the result
must be 1280 px on the long edge, between 256 bytes and 220,000 bytes, and is stored content-addressed
by its digest. `PhotoIndex` bounds the cache at 32 portraits or 6 MB, least recently used first;
`PhotoFiles` refuses a name that is not a digest and a file that no longer matches one; `JpegExif`
reads the orientation field, because a camera records which way up it was instead of rotating pixels.

## 11. What is stored

| Where | Holds | Protection |
| --- | --- | --- |
| Vault | identity and KEM keys | Keystore-wrapped key; cloud backup and device extraction disabled |
| State file | messages, profiles, rooms, queues, handled ids with digests, owed receipts, settings | sealed with the vault |
| Portrait folder | content-addressed JPEGs | app-private; bounded by count and age |

Export is deliberately plaintext and deliberately partial: messages, profiles, rooms and queues; never
the identity key, never portraits, never owed receipts or handled-id digests. Restore is a union, never
a replacement: `HistoryMerge` adds what is missing and cannot exceed 2000 messages or 200 profiles per
store, does not clone a device, and does not bring back what the export left out.

## 12. Radio and lifecycle

`SidleApp` builds one controller per process; `MeshService` is a sticky foreground service of type
`connectedDevice|location` that owns the radio, so the mesh keeps working with the screen off, and its
notification says what it is doing. Messages arriving while the UI is hidden raise a
visibility-private notification that shows no content on the lock screen.

| Parameter | Value |
| --- | --- |
| Scan window / period | 9 s of every 30 s |
| Connect timeout | 25 s |
| Per-connection sync ceiling | 15 s, 96 KiB per session |
| Notify attempts | 3, 350 ms apart |
| Re-dial | 60 s after an attempt, 5 s when a peer has pending data, at most 4 urgent tries |
| Default GATT write payload | 20 bytes, so a minimal v2 envelope is ~100 writes |
| Relay frames per cycle | 48 |

The driving guard suspends sending and relaying while motion says the phone is in a moving vehicle or
while the manual switch is on: `SelfGating` over `SpeedDetector`, reading speed and fix age only.

## 13. Bounds

| What | Limit |
| --- | --- |
| Envelope queue | 160 entries or 512 KiB, oldest evicted first |
| Room-broadcast queue | 96 entries or 512 KiB |
| Pending receipts | 512, each ≤ 512 bytes, two-minute life |
| Remembered message ids | 1200 |
| Transcript | 2000 messages per store |
| Known profiles | 200 |
| Named local lists | 12 |
| Portrait cache | 32 portraits or 6 MB, least recently used evicted |
| Gossip nodes / seen frames / outgoing frames | 512 / 2048 / 256 |
| Presence observations | 512 |
| Invite pending | 30 minutes |
| Room directory lifetime | 15 minutes |
| Photo request | 10 minutes |
| Portrait | 1280 px, 220,000 bytes, 260 pieces of 1024 bytes |
| Hop budget | 3 forwards |
| Message lifetime | 3 days |
| Tolerated future skew | 5 minutes |
| Staleness | 30 seconds |

## 14. Verification

`./verify.sh` runs everything that can run without a phone: the core suite (`./build.sh`, 342 checks,
plain JDK, plus four portability gates), the app suite (`./apptest.sh`, 122 JUnit tests under
Robolectric), and a clean offline release build. Each suite fails if it reports no tests, because a
green run that tested nothing is the failure worth guarding against.

`./selftest.sh` runs seven scenarios on a handset over adb: real Keystore signing and unwrapping, the
camera-to-portrait path with its refusals, a store round trip, and the two-phone name, photo and room
flows with real Bluetooth. `CONFORMANCE.md` lists what each suite covers line by line.

## 15. Sub-documents, and what is deliberately not promised

| Document | Holds |
| --- | --- |
| `CONFORMANCE.md` | closed defects, test inventory, device-test scope |
| `android/README.md` | platform versions, dependencies, build and signing |
| `README.md` | what Sidle is, for somebody deciding whether to use it |

Not promised, by decision:

- **Forward secrecy or post-compromise security.** Envelopes are sealed to static keys, so recorded
  traffic plus both private keys opens it.
- **Metadata anonymity.** Identities, ids, timing, sizes and exchange shapes are visible.
- **Post-quantum authenticity.** Signatures, discovery and receipts stay classical; a forgery could
  impersonate somebody or substitute a capability, though it does not decrypt correctly sealed records.
- **Privacy of open and named rooms.** They are broadcasts.
- **Identity rotation, and recovery without the device.** There is none.

Hardware and human questions, outside the code's control: whether Bluetooth works on a given phone,
whether the radio reaches across a street, whether an OEM keeps the service alive, battery use, and
whether the design survives independent review.
