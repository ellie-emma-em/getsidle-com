# PR #20 vs ARCHITECTURE.md — conformance table

- **PR #20**: `fix/queue-and-photo-conformance` → main (removes the photo pipeline and the
  receipt/name/state model, and derives peer names from the core `Persona` API)
- **Arch doc**: `ARCHITECTURE.md` (unchanged by the PR; 225 lines, byte-identical to `main`)
- **Source of truth**: ARCHITECTURE.md

This branch deletes the photo pipeline and the receipt/name/state model, and rewrites peer
names to the core `Persona` API (derived from a peer's identity key, not per-peer signed
frames). It conforms to the architecture on everything the old drift was a deviation on (§2.1
names/pictures and §4 receipts), while introducing no new deviation.

## 1. Information model

| Concept | ARCHITECTURE.md says | PR #20 state | Conformance |
| --- | --- | --- | --- |
| Person (hash of identity key) | §1.1 / §2.1 | Derived from identity key, unchanged | ✅ Conform |
| Room — one shared label, no key, no membership | §3 | `GroupChat` collapsed to open-room-only; `RoomDirectory`/`RoomRecord`/`RoomRoster` deleted | ✅ Conform (improved) |
| Private conversation — two People, no wire id | §4 | `Private` = sealed envelope to one peer; no room, no ledger | ✅ Conform (improved) |
| Carrier | §1.1 / §5 | Forwarding metadata carried on envelopes | ✅ Conform |

## 2. Identity and key material

| Requirement | ARCHITECTURE.md says | PR #20 state | Conformance |
| --- | --- | --- | --- |
| Names/pictures are deterministic functions of the id, never transmitted | §2.1 | Now derived from the core `Persona` API: `Persona.forFingerprint(identityHash).name()` gives the peer's name, glyph and colour with no per-peer signed frame on the wire. The signed-peer-name receipt/name/state model, and the photo pipeline, are deleted. | ✅ Conform (fixed — was §6.1) |
| Private send fails closed with no receiving key | §2.2 | `sendMessage` sends nothing when addressee's key is missing | ✅ Conform |
| PQ authenticity for signatures and announcements | §2.2 | Not implemented (pre-existing) | ⚠️ Deviation (pre-existing) |

## 3. Public room

| Requirement | ARCHITECTURE.md says | PR #20 state | Conformance |
| --- | --- | --- | --- |
| One Room, no roster, presence derived locally, expires by silence | §3 | `broadcastAudience` = everyone in range; presence recomputed | ✅ Conform |
| Blocking removes from presence, never announced | §3 / §5.1 | `blockedIds` drops lines, never transmitted | ✅ Conform |
| Room id is a shared label | §3 | Open room id shared by both phones (tested in SelfTest) | ✅ Conform |

## 4. Private conversations

| Requirement | ARCHITECTURE.md says | PR #20 state | Conformance |
| --- | --- | --- | --- |
| No delivery/read receipts; reply is the only acknowledgement | §4 | Receipts removed: the `A|\u2026` frame branch and `handleAcknowledgement` are gone from `MeshController.onRemoteFrame`; the receipt loop in `localFrames()` is removed; `takeAcknowledgements`/`PendingAck`/`CryptoBox.receiptFrame`/`receiptSignature`/`verifyReceipt`/`validMessageId` are deleted from `LocalStore` and `CryptoBox`. No receipt is ever generated or repeated. A reply is the only acknowledgement. | ✅ Conform (fixed — was §6.2) |
| Reply sealed to latest usable receiving key | §4 | Implemented in envelope sealing | ✅ Conform |
| No third person, no invitations/acceptance frames | §4 | Groups and invites deleted | ✅ Conform (improved) |
| Any non-blocked person's private message opens on this phone | §5.1 | `receiveEnvelope` stores any non-blocked author's body; the first-contact `accepting` gate is dropped, so a stranger's words reach this phone (not only someone you messaged first) | ✅ Conform (fixed — was §6.4) |

## 5. Carrier handling

| Requirement | ARCHITECTURE.md says | PR #20 state | Conformance |
| --- | --- | --- | --- |
| Valid → route to Room / this phone / another phone | §5.1 | `receiveEnvelope` routes by `recipientIdHex` | ✅ Conform |
| "this phone": open body, learn key, store + display | §5.1 | Decrypts, learns verified key, stores `MessageRecord` in `LocalStore` for any non-blocked author's body | ✅ Conform |
| Room line: learn key, store, display | §5.1 | `receiveRoomLine` verifies + stores + updates presence | ✅ Conform |
| "another phone": no history, no decryption — relay queue only | §5.1 | Opaque ciphertext, `receiveEnvelope` keeps relay-only, never decrypted here | ✅ Conform |
| Duplicate suppression via bounded processed set | §5.1 | `seenEnvelopeIds` bounded at 1200; a second copy is a duplicate, never re-stored | ✅ Conform |
| Every retained collection has a fixed bound | §5.2 / §7 | Envelopes 160, broadcasts 96, seen 1200 | ✅ Conform |

## 6. Deviations

| # | Deviation | ARCHITECTURE.md clause | Detail | Pre-existing or new? |
| --- | --- | --- | --- | --- |
| 6.1 | **Names/pictures peer-declared, not id-derived** | §2.1 | Now fixed. Names/pictures derive from the core `Persona` API — `Persona.forFingerprint(identityHash).name()`/`.glyph()`/`.color()` — with no per-peer signed frame on the wire. The old signed-peer-name name/state model (`Profile` claim, `PeerProfile.username`/`photoDigest`, `NearbyView`) and the whole photo pipeline were deleted. On `main` and the earlier PR this was a pre-existing drift; the only `PeerProfile` change there (`withKey()`) did nothing to names. | Fixed (was Pre-existing) |
| 6.2 | **Receipts exist despite "no receipts"** | §4 / §7 | Removed: the `A|\u2026` frame branch and `handleAcknowledgement` are gone from `MeshController.onRemoteFrame`, the receipt loop in `localFrames()` is gone, and `takeAcknowledgements`/`PendingAck`/`CryptoBox.receiptFrame`/`receiptSignature`/`verifyReceipt`/`validMessageId` are deleted from `LocalStore` and `CryptoBox`. The doc says "there are no delivery or read receipts. A reply is the only acknowledgement." | Fixed (was Pre-existing) |
| 6.3 | **No post-quantum signatures** | §2.2 | Signatures use the current scheme; PQ authenticity required for signatures and announcements. | Pre-existing |
| 6.4 | **`accepting` gate has no arch home** | §4 "declining… means blocking" | Removed: the `accepting` set (opened on send, closed on block) was a first-contact gate that refused a stranger's private message before it reached this phone. The `receiveEnvelope` gate now opens any non-blocked author's body, matching §5.1. The receipt flow it guarded was part of the deleted model. | Fixed (was New, PR #20) |
| 6.5 | **Relay queue not owned in-repo** | §5.2 / §6 "Relay queue" | `BleMesh` exposes `relayQueueSize()`; the queue lives outside this repository and is not bounded here. The only queue the doc mentions that no repo code manages. | Pre-existing |

## Summary

- **Conform**: one room, two-person DMs, no groups/rooms/invites, blocking, carrier routing (this phone opens+stores, another phone stays relay-only), duplicate suppression, bounded retention, send-fails-closed.
- **Fixed by this branch** (were pre-existing deviations): names/pictures are now id-derived via the core `Persona` API (§6.1, §2.1), and receipts are removed (§6.2, §4).
- **Fixed by this branch** (was a new deviation in this branch): the `accepting` first-contact gate is dropped (§6.4, §5.1), so any non-blocked author's private message opens on this phone.
- **Pre-existing deviations (on `main`, untouched by this branch)**: no post-quantum signatures (§6.3, §2.2), and the relay queue is not managed in-repo (§6.5, §5.2).
- **No new deviation is introduced.**
