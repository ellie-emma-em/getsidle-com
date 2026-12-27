# Sidle architecture

- **Status:** Living normative specification and implementation-conformance record
- **Implementation baseline:** `d4904f1` (`1.13.1`, version code 27)
- **Scope:** The portable protocol core, Android application, BLE transport, local persistence, and tests

This document is the source of truth for Sidle's intended architecture. It also records where the
current implementation does not meet that architecture. Source comments, screen labels, and test
names are not substitutes for the requirements and observed behavior recorded here.

The visitor introduction is in [README.md](README.md). Build, signing, permission, emulator, and
release procedures are in [android/README.md](android/README.md).

## 1. Normative language and change policy

The key words **MUST**, **MUST NOT**, **SHOULD**, **SHOULD NOT**, and **MAY** state intended
requirements. **Current behavior** describes the inspected implementation; it is not silently
promoted to a requirement. A **gap** means code and intent disagree. An **open decision** means the
intended behavior is not yet sufficiently specified.

Requirement IDs **R1–R16** are permanent traceability identifiers. Their IDs MUST NOT be reused for
unrelated behavior. A change to a requirement MUST include its rationale, compatibility effect,
implementation status, and test impact. A conformance gap MUST NOT be closed by weakening the
wording merely to match code. Where a requirement is intentionally clarified, the clarification is
recorded explicitly.

Status values in this document are:

- **Implemented:** the inspected code follows the stated behavior, within the stated scope.
- **Partial:** meaningful behavior exists, but a normative part is missing or inconsistent.
- **Gap:** current behavior contradicts the stated requirement or security claim.
- **Proposed:** the requirement is not implemented.
- **Open:** a product or protocol decision is needed before full conformance can be assessed.

“Implemented” does not mean proven on physical radios, independently audited, or secure against
every threat. Paths and symbols below refer to the implementation baseline; line numbers are
intentionally avoided in this living document.

## 2. Purpose, goals, and non-goals

Sidle is an experimental, offline Android messenger. Phones discover one another using Bluetooth
Low Energy scanning and advertising, exchange frames over GATT, and can carry retained traffic for
other phones. There is no account, central server, or application Internet dependency.

### Goals

1. Provide nearby open communication, named open-membership rooms, and confidential person-to-person
   messaging without a service operator.
2. Bind messages and display-name claims to public-key-derived identities.
3. Separate message carrying from permission to read or display a message.
4. Use bounded, best-effort store-and-forward rather than assuming continuous connectivity.
5. Keep discovery and protocol policy deterministic, portable, and testable without Android.
6. Minimize durable data and make local blocking, hiding, backup, and driving behavior explicit.

### Non-goals

- Anonymity, metadata concealment, Sybil resistance, or proof of a real-world identity.
- Confidentiality for Nearby or named-room broadcasts.
- Guaranteed delivery, global ordering, permanent exactly-once delivery, or proof that every room
  member received a message.
- Internet synchronization, a remote account, or a central membership authority.
- Post-quantum confidentiality in the current release; R15 remains proposed.
- A certified driving-safety mechanism, a formal cryptographic proof, or an independent security
  audit.

## 3. System and component boundaries

### 3.1 Deployment view

```text
Android UI and lifecycle
        |
        v
MeshController ---------------- IdentityVault / CryptoBox
        |                       LocalStore / PhotoFiles
        |                       RangeWatch / RoomDirectory
        v
MeshRadio -> BleMesh <--------> Android BLE scanning, advertising, and GATT
        |
        v
RadioTransport <-------------> MeshGossipProtocol (immutable discovery state)
        |
        v
Portable core values and policies
```

The Android module compiles `src/main/java` directly beside its app sources. Production core code
MUST remain independent of Android and other device frameworks, MUST target Java 8, and MUST NOT
contain a parallel Android-only copy of protocol policy. `build.sh` enforces these portability and
architectural boundaries.

`MeshGossipProtocol` is immutable: receiving an observation returns a new value. The engine MUST NOT
call `Radio.onSend`. `RadioTransport` is the explicit stateful adapter that replaces its engine
snapshot and flushes decoded outgoing `Cell` values through an injected `Radio` when that radio is
available. Unavailable output remains pending in the adapter.

`MeshController` coordinates Android identity, persistence, radio, discovery, presence, room state,
portraits, and motion gating. Its public mutation is serialized on the controller monitor. Immutable
core values limit partially applied transitions; this does not make BLE callbacks, Android lifecycle,
or persistence transactional as one global system.

### 3.2 Trust boundaries

The important boundaries are:

- **Radio to parser:** all frames, identities, timestamps, keys, and claimed membership arrive from
  untrusted nearby devices.
- **Blind relay to final reader:** carrying an opaque or unverified value MUST NOT imply that it is
  authentic, safe to display, or readable by the carrier.
- **Portable core to Android:** wall-clock time, RSSI, motion, Keystore operations, BLE failures, and
  file storage enter through explicit adapters.
- **Encrypted app state to explicit exports and portrait files:** the main JSON blob, plaintext user
  exports, and separate portrait JPEGs have different confidentiality properties.

A nearby attacker can observe radio plaintext and metadata, inject malformed frames, replay traffic,
drop or delay anything, and choose faulty clocks. A relay can change the unsigned forwarding TTL but
cannot validly change signed content without the author's key. Blocking and hiding are local policy,
not remote enforcement.

## 4. Data and wire model

### 4.1 Identity and conversation data

- An identity is the lowercase SHA-256 hash of the encoded P-256 public key. It is stable for the
  stored installation identity, but it is not a registered or real-world identity.
- Direct envelopes use random 16-byte message IDs, represented as 32 hexadecimal characters. Room
  and group IDs use the core `GroupId` representation.
- `MessageRecord` distinguishes peer-addressed history from room-addressed history and stores local
  delivery state separately from wire proof.
- `PeerProfile` holds a directly learned or envelope-confirmed public key, signed-name state,
  interests, observations, and an RSSI-derived distance bucket. A relayed identity without a key is
  not equivalent to a fully discovered peer.
- `GroupChat.Kind` distinguishes `BROADCAST` (Nearby), invitation-based two-person `PRIVATE`, and
  open-membership named `ROOM`. The current `PRIVATE` message path is non-conformant; see G-01.

`Distance` buckets are intentionally coarse: NEAR below 50, MEDIUM from 50 through 99, FAR from 100
through 499, and BOTHERSOME at 500 or above. A discovery `Cell` carries a bucket, not coordinates or
an exact measured distance. Android's current direct-discovery handler records an RSSI-derived
profile bucket and creates a locally NEAR cell.

### 4.2 Runtime frame families

| Prefix | Meaning | Protection and use |
| --- | --- | --- |
| `P\|` | Direct profile/discovery announcement | Identity hash, public key, timestamp, and interests are visible; the key-hash binding is checked |
| `R\|` | Relayed discovery `Cell` | An unauthenticated observation with relay sender and nonce; not proof of a public key or UI reachability |
| `E\|` | Addressed encrypted envelope | Direct text, signed names, membership controls, and portrait requests/chunks; metadata remains visible |
| `B\|` | Signed room broadcast | Plaintext `RoomLine` for Nearby and named rooms; currently also incorrectly used by `PRIVATE` chats |
| `A\|` | Signed receipt | Identifies the acknowledged message and signer; interpretation depends on direct versus room state |

Sealed control payloads have their own versioned markers inside an envelope. Room broadcasts are not
nested inside direct envelopes in the current design. Unknown prefixes and malformed values are
ignored or rejected at their parser boundary; they MUST NOT be reinterpreted as another frame type.

### 4.3 BLE session and size boundaries

The Android BLE transport uses newline-delimited US-ASCII sessions terminated by `END`. It rejects
an individual frame longer than 48,000 characters, requests MTU 517 with default 23, chunks writes at
`max(20, mtu - 3)`, and bounds line assembly to 96 KiB. These are transport limits, not proof that
all vendors negotiate or reconnect identically.

Direct plaintext is capped at 8 KiB. `Envelope.MAX_WIRE_BYTES` caps the decoded binary envelope at
48 KiB; `fromWire()` permits at most twice that many Base64 characters before decoding. The separate
48,000-character BLE frame limit can therefore reject an otherwise size-valid encoded envelope. A
`RoomLine` body is capped at 4,000 characters. Portrait limits are defined in section 10.

There is no negotiated protocol-version handshake in the current runtime. Versioned inner payloads
and strict decoders provide only partial evolution support; cross-version compatibility remains an
open design topic (OD-08).

## 5. Identity, authenticity, and confidentiality

### 5.1 Identity storage [R2]

`IdentityVault` generates the P-256 identity key pair in software. The private identity key is
persisted as an AES-GCM-encrypted blob under a non-exportable Android Keystore wrapping key. The
wrapping-key setup tries 256-bit AES and falls back to 128 bits for vendor compatibility. The P-256
private key itself MUST NOT be described as hardware-generated or intrinsically non-exportable.

The main app-state JSON uses the same Keystore-backed protection boundary. Android cloud backup and
device extraction are disabled, but explicit exports and separate portrait files are outside the
main encrypted JSON protection, as detailed in section 12.

### 5.2 Sealed envelopes [R1, R5, R15]

The current peer-addressed envelope uses:

- ephemeral P-256 ECDH;
- HKDF-SHA256 to derive a 256-bit content key;
- AES-256-GCM with a random 96-bit nonce; and
- an ECDSA signature by the sender identity key.

The envelope binds addressing, message identity, timestamps, ciphertext, and sender authentication
through its signed bytes and associated data. Its visible metadata includes sender and recipient
identity hashes, message ID, creation and expiry times, sender public key, and ephemeral public key.
Consequently, sealed content is not metadata anonymity.

A recipient MUST validate the key-hash binding, addressing, signature, expiry, and AEAD before
accepting plaintext. Current recipient opening also rejects a creation time more than five minutes
in the future. A relay that is not the recipient keeps the envelope opaque and does not possess the
recipient's decryption key.

All content presented as a private or direct conversation MUST use this sealed-envelope boundary,
including content in `GroupChat.Kind.PRIVATE`. The current invitation-based private-room text path
does not do so; this is G-01 and makes R5 partial. Membership control envelopes being sealed does
not make separately broadcast message bodies confidential.

No forward-secrecy, post-compromise-security, metadata-resistance, independent-audit, or formal-proof
claim is made. R15's hybrid post-quantum confidentiality is not present.

### 5.3 Signed names and room authorship [R1, R2, R4]

A display name is a signed claim accepted only against the directly learned or envelope-confirmed
public key for that identity. A missing or invalid signature leaves the identity hash as the display
fallback. Names do not establish legal identity or uniqueness.

`RoomLine` signs the room ID, message ID, author identity, creation timestamp, and encoded body with
the author's ECDSA key. TTL is deliberately outside the signature so a relay can decrement it. The
signature supplies authorship and integrity; it supplies neither room confidentiality nor membership
proof. Known-author bad signatures MUST be rejected before display or forwarding. Current behavior
carries unknown-author lines under a blind-relay policy but MUST NOT display them without a valid key
and signature. That storage does not conform to R1's absolute verification-before-storage rule;
G-02 and OD-02 record the required implementation or requirement decision.

## 6. Discovery, gossip, and presence [R2, R11]

### 6.1 Direct and relayed discovery

A valid direct `P|` announcement creates or refreshes a keyed profile, records local contact, and
produces a discovery observation. Interest sets and public keys are therefore visible to direct
receivers. Display names are handled as separately signed claims rather than trusted profile fields.

A relayed `R|` value carries a `Cell` with identity, observation time, distance state, relay sender,
and relay nonce. Loop identity is relay sender plus nonce. Origin cells use nonce zero; locally
generated relay cells use positive, increasing nonces. A relayed cell is not a public-key announcement.

Android's direct and relayed handlers discard observations naming the local identity. The immutable
gossip engine suppresses duplicate relay-loop identities and processes direct or relayed cells only
when its injected local-proximity gate is NEAR. It may originate a new relay for a previously unknown
identity from either kind of cell when freshness, motion policy, and radio availability permit it.
Freshness is derived from the observed timestamp, not downgraded merely because a cell was relayed.
The engine's 30-second staleness comparison is inclusive at the threshold, and future observation age
is clamped to zero by `Freshness`.

This discovery relay path is separate from envelope and room-line forwarding. It does not consume
their three-forward TTL or three-day queue lifetime.

### 6.2 Presence is a separate observation

Android `RangeWatch` is updated through `sawPeer`; call sites include profile, receipt, room-line,
and envelope handling. This is receiver-local application evidence, not proof that every observed
identity is currently in direct radio range. Current UI presence becomes unreachable after 180
seconds of recorded silence. Controller presence reevaluation runs every 15 seconds; the watch also
defines a 45-second ping interval. These timers MUST NOT be conflated with 30-second gossip/UI
staleness.

Current `handleRelay()` passes the cell to the gossip engine and can create a keyless profile, but it
does not call `sawPeer` or refresh an existing profile. `nearbyPeers()` exposes the gossip-derived
set, while `nearbyView()` is based on `RangeWatch` contact and available profiles. A keyless relayed
identity also cannot receive a sealed direct message until its key is learned.

R11's claim that gossip-map membership means “reachable through the mesh” is therefore not met as a
single UI or messaging guarantee. G-05 and OD-05 define the required decision.

## 7. Conversation and membership semantics [R3, R4, R5, R14]

| Kind | Membership intent | Required content behavior | Current behavior |
| --- | --- | --- | --- |
| `BROADCAST` / Nearby | Proximity; no invite, leave, or rename | One signed plaintext broadcast | Implemented |
| `ROOM` | Anyone may join or leave; no owner admission decision | One signed plaintext broadcast | Implemented |
| `PRIVATE` | Exactly two people; invite and acceptance; leave/block ends participation | Sealed person-to-person content, with no plaintext room broadcast | **Gap G-01** |

Named-room invitations are welcomes or notifications, not permission to join. Named-room membership
MUST NOT be presented as an access-control boundary. Nearby and named-room bodies are readable by
receivers and relays; a local decision to display a line is separate from permission to carry it.

Private membership controls are sealed in addressed envelopes. This protects the control payload but
does not currently protect subsequent room text. `ChatActivity.send()` routes every room mode to
`MeshController.sendRoomMessage(roomId, text)`, which calls `LocalStore.sendRoomLine()` without a
kind branch. The resulting `B|` line contains the plaintext body. On receipt, the known-room check
uses presence of a local room record (or the Nearby ID), not `isMember(self)`, so an invited or left
record is not a reliable read-admission boundary either. These are implementation facts, not an
accepted reinterpretation of private-chat confidentiality.

## 8. Forwarding, expiry, and duplicate suppression [R3, R6–R10]

### 8.1 Logical forwarding versus radio offers

**Clarification D-01:** “sent once” and “forwarded at most once” refer to one logical message and at
most one initial queue admission/TTL decrement per carrier while duplicate state is retained. They
do not mean one physical radio transmission. A retained item MAY be offered on later radio
opportunities until a receipt or qualifying duplicate observation retires it, or expiry or eviction
removes it. Repeated offers are not new logical messages.

This clarification reconciles R3 and R7 with R10. It does not guarantee exactly-once delivery:
seen-message history is bounded to 1,200 IDs, queues evict, applications restart, and radios drop
frames.

### 8.2 Forwarding eligibility

A node MUST apply the relevant eligibility checks before retaining or forwarding traffic:

- the message is not still represented in duplicate history;
- its claimed age is within the accepted lifetime and future-skew policy;
- forwarding budget remains;
- a known-author room signature is valid;
- applicable local blocking and driving policy allows carrying;
- queue count and byte budgets admit it; and
- a radio is available before an actual transmission attempt.

An addressed recipient opens a valid direct envelope rather than blindly relaying it. Room members
can also carry a room line because room delivery has no single recipient. Queue admission while
offline and later radio availability are separate states.

Direct relay admission clamps an incoming TTL to the maximum, decrements it once, and rejects a
resulting TTL of zero from the relay queue. Room relay admission uses the same decrement function but
can retain a zero-TTL line. The exact terminal-hop behavior is non-conformant and unresolved under
R8/G-03; no uniform “exactly three relays” claim is valid.

### 8.3 Lifetime and clocks

`FloodPolicy` defines a maximum of three forwards, a three-day claimed lifetime, and deterministic
jitter of less than 250 milliseconds derived from the message ID. `nextTtl()` saturates at zero.
Expired entries are removed when pending queues are scanned; this is not a guarantee of instantaneous
deletion at the expiry instant.

Current `withinLifetime()` rejects non-positive creation times and ages greater than three days, but
accepts negative ages. Direct recipient opening applies a five-minute future limit; blind relay
admission does not. Arithmetic and author-clock trust are not uniform across all paths. R9 is
therefore partial, and OD-04 MUST define future skew and overflow behavior before an exact three-day
rule relative to every claimed timestamp can be promised.

### 8.4 Queue admission and persistence

Direct envelopes and room broadcasts use separate bounded persisted queues. An incoming relay ID is
marked seen as part of admission processing, including cases where capacity or terminal TTL prevents
retention. The originator also marks its own message seen. These rules suppress immediate loops; they
are not a global consensus protocol.

The queue tables in section 13 are normative current limits. Changing them requires considering both
memory/storage use and delivery expectations.

## 9. Receipts and delivery state [R12]

A receipt is an `A|` frame signed by a stored identity key. A receipt MUST NOT be treated as valid
merely because its message ID is known; the signature and the relationship to the queued traffic
matter.

For a direct envelope, only the addressed recipient's valid signed receipt retires that queue entry.
A blind relay or another identity MUST NOT be able to acknowledge on the recipient's behalf.

For room broadcasts, R12's recipient rule requires a valid signed receipt from a member of that
room to mark the broadcast delivered. Current `applyReceipt()` instead accepts a valid receipt
attributed to any known profile; it does not check membership in that room. This is G-06. One
receipt does not prove delivery to every member. Hearing a duplicate room line can also retire a
local broadcast via `dropBroadcast()` without proving any particular audience.

Delivery state is therefore local and best-effort. UI wording and tests MUST preserve that distinction.

## 10. Portrait request, consent, and transfer

A profile can announce a portrait digest without sending the image. Image transfer requires this
sequence:

1. A recipient sends a live, sealed portrait request naming the announced digest.
2. The owner explicitly approves that request.
3. The owner sends sealed chunks for the approved digest.
4. The recipient accepts only the expected sender/digest transfer, validates chunk indexes and bounds,
   and verifies the completed JPEG's SHA-256 digest before publishing it to the local index.

The long edge MUST be at most 1,280 pixels and the JPEG at most 220,000 bytes. Raw chunks are at most
1,024 bytes, with at most 260 chunks per transfer. Requests live for ten minutes; request expiry fails
closed when the local clock is earlier than the request timestamp. Completed images must also pass
JPEG structure and minimum-size inspection.

The portrait cache is bounded to 32 photos and 6,000,000 bytes with least-recently-used eviction.
Incoming progress reports distinct received-piece counts rather than duplicate arrivals.

Approval state is transient controller state; restarting does not preserve every in-flight approval.
Portrait JPEGs are content-addressed, app-private files and are not separately encrypted by Sidle.
Export includes portrait-index metadata, not those separate files.

## 11. Blocking, hiding, and local groups [R13]

Blocking is local and unannounced. For the blocked peer it removes local direct-message history,
direct private-room records and their transcripts, queued envelopes involving that peer, and
portrait-request/transfer state. It refuses direct envelopes addressed to the local blocker and room
lines authored by the blocked identity. It does not erase remote copies, remove ordinary named-room
history, or guarantee that relay-only traffic between other parties is never carried. Unblocking does
not restore deleted state.

Per-room hiding is only a display filter. It MUST NOT change membership, signatures, forwarding, or
the remote room. Named local lists are local organizational data, not wire rooms or access-control
groups.

## 12. Persistence, export, and restore

### 12.1 Main state and separate files

The main `LocalStore` JSON is AES-GCM encrypted under the Keystore-backed wrapping-key boundary. It
contains local profiles, messages, rooms, queues, visibility state, and related app data within the
implemented limits. Settings and crash diagnostics are outside that JSON blob. Portrait JPEGs are
separate app-private files and are not separately encrypted by Sidle.

Android cloud backup and device extraction are disabled in the manifest and extraction rules. This
does not protect a file the user explicitly exports, files copied by a compromised device, or remote
copies held by other phones.

### 12.2 Explicit export

Export writes readable plaintext JSON to a user-selected destination. It contains readable
conversations and peer public keys. It MUST NOT contain the private identity key. Current behavior:

- writes an empty `envelopes` array without clearing the live direct-envelope queue;
- retains queued room broadcasts in the export;
- includes portrait-index metadata but not separate JPEG files; and
- leaves the user responsible for protecting the exported file.

The export is not an encrypted backup or a complete device clone.

### 12.3 Merge restore

Restore merges rather than replacing the store. Current `importJson()` merges messages and adds
previously unknown profiles and rooms; it does not restore every exported collection, settings,
portrait files, or a private identity. Documentation and UI MUST NOT imply that every serialized
field is re-imported.

## 13. Lifecycle, driving policy, and resource bounds

### 13.1 Android lifecycle and driving policy

Nearby operation is owned by a foreground `MeshService`, which returns `START_STICKY` only after a
successful start. This does not prove OEM background behavior or field battery performance.

The driving guard is best-effort. Manual driving mode or a recent speed of at least 15 m/s disables
messaging, relaying, and interest updates; local discovery and freshness observations may continue.
`SelfGating` uses measured speed and does not trust a device-supplied driving boolean alone.

`MotionMonitor` consumes speed from Android location callbacks. It retains only the latest speed and
fix freshness, not coordinates; the guard does not store, log, or transmit coordinates. A speed fix
becomes stale after 15 seconds. Automatic speed requires fine location; approximate-only or denied
permission leaves the manual driving fallback. This is a safety-oriented restriction, not a certified
vehicle detector.

### 13.2 Current resource limits

| Resource | Current bound or lifetime |
| --- | --- |
| Stored messages | 2,000 |
| Stored profiles | 200 |
| Seen-message ID history | 1,200 IDs |
| Pending direct envelopes | 160 entries and 512 KiB; oldest-first eviction |
| Pending room broadcasts | 96 entries and 512 KiB; oldest-first eviction |
| Pending acknowledgements | 512 entries; 120-second repeat lifetime |
| Local named groups | 12 |
| Room-directory entries | 64; 15-minute lifetime |
| Joined-room advertisements | Every 30 seconds |
| Portrait cache | 32 photos and 6,000,000 bytes; LRU eviction |
| Controller event log | 20 entries |
| Controller presence reevaluation | Every 15 seconds |
| `RangeWatch` unreachability | After 180 seconds of recorded application contact |
| Gossip/UI staleness | 30 seconds, inclusive at threshold |
| `RangeWatch` ping interval constant | 45 seconds |
| `RangeWatch` contact history | No general count or age eviction (G-07) |

The direct-envelope and room-broadcast queue bounds apply to persisted queues, including bounds
checks after reload. Oldest-first eviction occurs when either count or byte budget is exceeded.
Expiry and eviction can discard traffic before its nominal three-day lifetime.

The immutable gossip engine's `nodes` and `seenFrames` maps, and the controller's `RangeWatch`
contact history, currently have no equivalent general count or age eviction. They are in-memory and
reset with a new engine or controller, but a long-lived process can grow them. This is
resource-hardening gap G-07, not a claim that the explicitly bounded persisted queues are unbounded.

## 14. Verification and test architecture

### 14.1 Test layers

- `build.sh` compiles production core with `--release 8`, runs dependency-free core tests, checks
  portability and architectural boundaries, and creates `build/sidle-core.jar`.
- `apptest.sh` runs Android app JVM tests with JUnit 4.13.2 and Robolectric 4.14.1. These libraries
  are test-only; the app declares no runtime library or AndroidX runtime dependency.
- The deterministic simulation uses virtual time, directed links, range, delay, loss, partitions, and
  injected radio faults. It exercises real discovery-gossip transitions, not physical Android BLE or
  end-to-end application delivery over two radios.
- `selftest.sh [serial]` defines seven debug-only Android-runtime cases. Its “two-phone” scenarios
  use two controllers and `LoopbackRadio` in one process; they are not physical-radio interoperability
  tests.

Tests such as `QueueBoundsTest`, `PhotoConsentTest`, `RoomKindStorageTest`, and `RoomCopyClaimsTest`
provide useful regression evidence for their specific assertions. Kind persistence and UI-copy
assertions do not prove wire confidentiality. In particular, there is no adequate test preventing
`PRIVATE` text from taking the plaintext `B|` path; G-01 requires such a test.

Every normative requirement SHOULD have a focused test or an explicit rationale for why JVM testing
cannot establish it. Security-sensitive tests MUST inspect actual emitted frames and receiver state,
not only labels, model kinds, or comments.

### 14.2 Reproduced verification at the baseline

Using the documented local JDK configuration at code revision `d4904f1`:

- `./build.sh`: **310 passed, 0 failed**, including Java 8 portability and boundary gates.
- `./apptest.sh --offline --rerun-tasks`: **80/80 app tests passed**.
- `cd android && ./gradlew clean assembleRelease --offline --console=plain`: succeeded, including
  release compilation, `lintVital`, R8, resource shrinking, packaging, and assembly.
- No Android device was attached. The seven debug-only runtime cases were not run.

These results do not close the conformance gaps below. Physical two-phone discovery/GATT/delivery,
third-phone forwarding, vendor interoperability, reconnect and MTU behavior, field battery use, and
OEM background behavior remain unverified. No independent security review or formal cryptographic
proof is documented.

## 15. R1–R16 requirements and traceability

The requirement column preserves the architectural intent while making established terminology
explicit. The status column applies to the implementation baseline, not to aspirational text.

| ID | Normative requirement | Status | Evidence, gap, or decision |
| --- | --- | --- | --- |
| **R1 — Authenticity** | Every message MUST be signed by its author. A receiver MUST verify the signature and author identity before storing or showing it and refuse failures. | **Gap** | Final readers perform the applicable identity/key/signature/AEAD checks, and known-author forgeries are rejected. Unknown-author room lines and opaque direct envelopes can nevertheless be stored for blind relay. G-02 / OD-02. |
| **R2 — Identity** | A phone's identity MUST be the hash of its public key; another value MUST NOT claim that identity. A new key pair is a new identity, not rotation of the old one. | **Implemented** | `IdentityVault`, direct profile key-hash checks, envelope sender-key checks, and export omission of the private identity. There is no key-rotation protocol. |
| **R3 — One copy per room message** | A room message is one logical message addressed to the room, not one copy per member. | **Implemented, scoped** | Nearby and named `ROOM` traffic uses one signed `B\|` value. D-01 defines repeated radio offers as the same logical message. `PRIVATE` content is governed by R5 and currently fails it (G-01). |
| **R4 — Unencrypted rooms** | Nearby and named-room traffic MUST be readable by anyone who can hear it; these rooms have no encryption key at any size. | **Implemented, scoped** | `B\|` carries signed plaintext for `BROADCAST` and `ROOM`. `Kind.PRIVATE` is person-to-person traffic under R5, not a key-bearing public room; its current plaintext path is G-01. |
| **R5 — Encrypted person-to-person** | Direct messages and approved portrait transfers MUST be confidential to the two participants, with authenticated sender and recipient. Every conversation represented as direct/private, including `Kind.PRIVATE`, MUST seal message content for the intended peer. | **Partial** | Peer-addressed text, controls, and portrait requests/chunks use classical P-256 ECDH/HKDF/AES-GCM/ECDSA in `E\|`. Invitation-based `PRIVATE` text uses plaintext `B\|`. G-01. R15 is separate. |
| **R6 — Forwarding duty** | Every eligible phone that hears a message for another recipient MUST forward it, whether or not it belongs to the destination room, subject to duplicates, expiry/TTL, known-bad signatures, blocking, driving, radio availability, proximity where applicable, and queue capacity. | **Implemented, conditional** | `LocalStore`, `MeshController`, `MeshGossipProtocol`, and `RadioTransport`; eligibility exceptions are normative, not optional extras. |
| **R7 — Forward once** | Every send MUST carry a fresh unique ID. A phone logically forwards a given ID at most once while duplicate state is retained; duplicate decisions use that ID, not per-member bookkeeping. | **Implemented, bounded** | D-01 reconciles this with R10: one admission/TTL decrement can lead to repeated radio offers. Bounded seen history means this is not permanent global exactly-once behavior. |
| **R8 — Distance limiter** | A message has a maximum initial budget of three forwards. The count is carried in the frame and decremented by each relay; traffic MUST NOT be reoffered beyond that budget. Final delivery remains distinct from relay retention. | **Gap** | Direct and room paths differ at the zero-TTL boundary; drops and topology also prevent an exact hop guarantee. G-03 / OD-03. |
| **R9 — Age limiter** | Traffic MUST expire by age even while still offered, and nothing may live indefinitely in a queue. The current intended claimed lifetime is three days under a defined author-clock and future-skew policy. | **Partial** | Positive-age expiry and bounded queues exist; negative ages and relay-side future timestamps are not uniformly bounded. G-04 / OD-04. |
| **R10 — Store and forward** | Sending MUST NOT require recipient presence. Senders and relays retain traffic for later opportunities until receipt, expiry, or bounded eviction; delivery is not presence, queues are count/byte bounded, and holding encrypted traffic implies neither readability nor endorsement. | **Implemented, with R8/R9 caveats** | Separate envelope/broadcast queues, seen-ID bounds, repeat offers, signed receipts, and expiry implement the mechanism. D-01 governs repeats; terminal TTL and clock gaps remain G-03/G-04. In-memory gossip/presence bounds are G-07. |
| **R11 — Reachability, not distance** | Range MUST mean reachable through the mesh rather than physically close; a phone across intermediaries can be in range. Discovery, keyed-message readiness, and UI presence MUST consistently implement that defined reachability semantics. | **Gap** | Relay handling can create keyless profiles but does not update `RangeWatch`; gossip and presence views differ, and other traffic can update contact without proving direct proximity. G-05 / OD-05. |
| **R12 — Signed receipts** | A recipient MUST confirm delivery with a signed receipt so the sender learns that the message arrived and from whom. A direct receipt must come from the addressed recipient; a room-delivery receipt must come from a member of that room and never proves all-member delivery. | **Gap** | Direct recipient binding exists. Room receipts currently accept any valid receipt attributed to a known profile without a room-membership check. G-06 / OD-06. |
| **R13 — Blocking** | Blocking a person MUST drop their incoming messages to the local user and end the direct-message conversation with them, if one exists. Blocking is local and unannounced. | **Implemented, scoped** | Direct messages to the blocker and room lines from the blocked author are refused; direct history/private-room state, related envelopes, and portrait state are removed. Ordinary-room history and relay-only traffic between other parties remain outside that promise. D-03. |
| **R14 — Open membership** | An invitation to a public room is a notification, not permission. Anyone in range MUST be able to join a public room without an admission decision. | **Implemented** | `GroupChat.withJoin()` permits open `ROOM` joins without invitation; invitations are welcomes/notifications. `PRIVATE` invitation semantics belong to R5, not public-room membership. |
| **R15 — Post-quantum direct messages** | Direct-message confidentiality SHOULD evolve to a specified hybrid key exchange so traffic recorded today resists a future quantum adversary. This is confidentiality-only; authenticity remains on the current signature scheme unless separately revised. | **Proposed** | No hybrid/PQ mechanism is implemented; current confidentiality and signatures are entirely classical. OD-09. |
| **R16 — No infrastructure** | Delivery MUST NOT depend on a server. Exchanges use the local radio, and the application holds no network permission. | **Implemented** | BLE scanning/advertising/GATT, no account or central server, and no main-manifest `INTERNET` permission. The Android 8.0+/portable Java 8/no-runtime-dependency boundaries support this design but do not prove device/OEM behavior. |

## 16. Conformance gaps

### G-01: Private-chat confidentiality and membership

- **Severity:** High; a user-facing confidentiality label does not match emitted traffic.
- **Requirements:** R5, with membership consequences for the `PRIVATE` model.
- **Required:** Private-chat bodies MUST be sealed for the other joined member, MUST NOT be emitted as
  plaintext room broadcasts, and MUST honor invitation/leave membership semantics.
- **Current:** The invitation/control flow is sealed, but `ChatActivity.send()` →
  `MeshController.sendRoomMessage(roomId, text)` → `LocalStore.sendRoomLine()` signs a plaintext
  `RoomLine` and queues `B|`. Any radio receiver can read that body. Known-author receive handling
  checks for a local room record rather than requiring local `JOINED` membership.
- **Evidence:** `ChatActivity.java`, `MeshController.java`, `LocalStore.java`, `RoomLine.java`, and
  `GroupChat.java`. Existing kind-storage and UI-copy tests do not establish confidentiality.
- **Required resolution:** Define a versioned sealed private-chat payload or an equivalent design that
  preserves room identity and transcript semantics; define pending, accepted, left, offline, and
  re-invite behavior; correct UI claims until implemented. Add tests proving emitted text is not in
  `B|`, only the intended member can open it, and membership transitions enforce the chosen policy.

### G-02: Blind-relay admission versus R1

- **Required decision:** Either retain R1's absolute verification-before-storage rule, or explicitly
  replace it with role-based reader and relay requirements without weakening final-reader checks.
- **Current:** Known-author bad room signatures are dropped. Unknown-author lines can be queued but
  never displayed. Opaque direct envelopes are parsed and relayed without recipient opening or sender
  signature verification.
- **Risk:** Unauthenticated objects consume bounded queue capacity; calling relay admission “verified”
  would be misleading.
- **Resolution test:** Exercise known-author forgery, unknown-author storage/display, opaque direct
  relay, malformed frames, and the final recipient's independent validation.

### G-03: Terminal TTL behavior

- **Required:** A common terminal rule for direct envelopes and room broadcasts, including whether a
  zero-TTL item may be retained for local reading and when it may be reoffered.
- **Current:** Direct relay admission rejects a decremented TTL of zero. Room queues can retain and
  offer zero-TTL entries because `pendingBroadcasts()` does not filter TTL zero.
- **Resolution test:** Cover incoming TTL 3, 1, 0, excessive values, final-recipient delivery, reload,
  and repeated pending scans for both traffic families.

### G-04: Future clocks and expiry

- **Required:** A maximum tolerated future skew, saturating arithmetic, and consistent admission and
  recipient behavior.
- **Current:** Negative age passes the three-day check; only recipient opening applies a five-minute
  future limit. Relay admission can therefore retain traffic whose claimed creation is arbitrarily
  far in the future.
- **Resolution test:** Use backward/forward clock movement, timestamps near arithmetic limits, and
  exact expiry boundaries for direct and room paths.

### G-05: Relayed discovery and reachability

- **Required:** Decide whether R11 means “discovered through gossip,” “recently reachable through an
  unspecified path,” or “shown as currently present.” Define when a public key is required.
- **Current:** Relay handling can add keyless profiles and gossip nodes without updating `RangeWatch`;
  gossip-derived and presence-derived views disagree, and keyless peers cannot receive sealed DMs.
  Separately, envelope handling can call `sawPeer` for a newly processed opaque relay or an envelope
  addressed to the local identity, so that contact signal is not proof of current physical proximity.
- **Resolution test:** Distinguish direct contact, first relayed observation, repeated relay, silence,
  key acquisition, timeout, and each public UI/API view.

### G-06: Room-receipt membership

- **Required:** Enforce the chosen relationship between receipt signer and room, or explicitly rename
  the signal so it does not claim member delivery.
- **Current:** Any valid receipt attributed to a known profile can retire a room broadcast; membership
  is not checked. One receipt still cannot prove all-member delivery.
- **Resolution test:** Cover the addressed direct recipient, another direct identity, joined/invited/
  left room members, nonmembers, unknown signers, bad signatures, duplicates, and queue retirement.

### G-07: In-memory discovery and presence bounds

- **Required:** Resource limits and eviction/freshness rules for long-lived discovery and presence state.
- **Current:** Core `nodes` and `seenFrames` maps and Android `RangeWatch` contact history have no
  general count or age bound. Restart resets them, but a long-lived process can accumulate identities,
  observations, contact times, and relay-loop IDs.
- **Resolution test:** Soak with distinct identities and nonces, verify memory bounds, and prove that
  eviction does not reintroduce relay loops, make stale identities appear fresh, or incorrectly retain
  a peer as present.

## 17. Open decisions and established clarifications

| ID | Decision | State |
| --- | --- | --- |
| **D-01** | “Once” refers to logical queue admission/TTL consumption, not one radio offer. Retained messages can be reoffered until retired or removed. | Established clarification for R3/R7/R10 |
| **D-02** | Nearby and named rooms are signed plaintext, open-membership communication; membership is not confidentiality. `Kind.PRIVATE` is person-to-person traffic under R5, not an exception allowing a key for a public room. | Established design for R4/R5/R14 |
| **D-03** | Blocking and hiding are local, unannounced controls; they do not erase remote state. | Established design |
| **OD-01** | Select the sealed private-chat payload, room identity binding, migration, and membership-state behavior for G-01. | Open; blocks R5 conformance |
| **OD-02** | Retain absolute R1 relay verification or adopt an explicit role-based blind-relay policy. | Open; G-02 |
| **OD-03** | Define terminal TTL zero uniformly for direct and room traffic. | Open; G-03 |
| **OD-04** | Define future-clock skew, saturating arithmetic, and expiry semantics. | Open; G-04 |
| **OD-05** | Define gossip reachability, keyed-profile readiness, and UI presence as separate or intentionally unified states. | Open; G-05 |
| **OD-06** | Enforce member receipts or redefine the room-delivery signal without an all-member claim. | Open; G-06 |
| **OD-07** | Choose discovery-map, relay-history, and presence-contact bounds with loop-safe eviction. | Open; G-07 |
| **OD-08** | Define protocol-version negotiation, unknown-version behavior, and compatibility/migration policy. | Open |
| **OD-09** | Specify R15 algorithms, hybrid combiner, key/ciphertext formats, authentication, migration, and interoperability before implementation. | Proposed; not implemented |

Until an open decision is made and implemented, documentation MUST describe the limited current
behavior rather than silently choosing a stronger guarantee.
