# Sidle architecture

Sidle is a messenger for phones that are near each other. It has no accounts, no servers and no
internet permission. A message leaves one phone over Bluetooth, and other phones in range carry it
forward until it reaches the phone it is addressed to.

Almost everything in this document follows from that sentence: what the system can promise, what it
has to bound, and why the code is split the way it is. Read it before changing behaviour. Where this
document and the code disagree, this document is the intended behaviour and the code is the defect.

## 1. The commitments

Six decisions shape everything else.

**A portable core.** `com.sidle.protocol.core` is plain Java 8 with no Android imports and no
libraries. It holds the protocol's values and its rules: what a message is, when it may be forwarded,
who may read it, what a room is, what a receipt proves. Because it is portable it is tested by a
plain JDK in seconds, with a simulated mesh and an injected clock, without a phone or a build server
plugin.

**Injected adapters.** The core asks for the capabilities it does not implement and never constructs
them: a radio (`Radio`), a clock (`Time`), motion (`Motion`). The app supplies `BleMesh`,
`SystemTime`, `AndroidMotion`. Tests supply a loopback radio and a fixed clock. Nothing in the core
reads the wall clock or opens a socket.

**Immutable values, rules that return values.** Envelope, Cell, RoomLine, RoomFrame, GroupChat,
RoomRecord, Presence, Freshness, SelfGating, HistoryMerge and the rest are immutable, and every
transition returns a new value rather than mutating one. A rule that needs history takes the history
as a value and returns a decision; the caller owns the current value.

**One stateful seam per capability.** Four objects hold mutability, each with a single job:
`MeshGossipProtocol` holds the gossip snapshot, `RadioTransport` is the only core class allowed to
send and flushes relays, `LocalStore` holds what survives a restart, and `MeshController` orchestrates
the phone's side. Everything else is a value or a pure function.

**Fail closed.** An unverified signature is not stored, not shown and not relayed. Traffic from an
unknown author is neither read nor carried. A peer without a verified hybrid key cannot be sent to.
An invitation that cannot be checked is refused and judged again if it is offered again.

**Bounded by construction.** Every collection has a documented limit and an eviction rule, listed in
section 13. Nothing in the system is allowed to grow without one.

## 2. The shape of the system

```
   MainActivity, ChatActivity                      screens: presentation and its state
              |
        MeshController                            orchestration: one per app process
       /      |        \
  MeshRadio  LocalStore  PhotoFiles, NotificationHelper, MotionMonitor
  (BleMesh)     |  \
          IdentityVault, KeyWrap                   identity, vault, key wrapping
                    |
   ---------------- portable core ----------------
   MeshGossipProtocol   RadioTransport             gossip engine and its adapter
   Envelope  Cell  RoomLine  RoomFrame             wire values
   FloodPolicy  Freshness  VisibilityRules         admission rules
   GroupChat  RoomRecord  RoomRoster  RoomDirectory  InviteLedger  OpenRoom
   Presence  RangeWatch  NearbyView  Interest*     reachability and the Nearby screen
   HistoryMerge  MessageRecord  UiText             history, state labels, wording
```

A send starts in a screen, becomes a core value in the controller, is persisted by the store and
handed to the radio. A receive does the reverse: the radio decodes a `Cell`, `RadioTransport` offers
it to the engine, the controller verifies and decides, the store keeps the result, and a receipt may
be owed back. Nothing skips the core to reach the radio, and the core cannot reach the radio except
through the adapter.

## 3. What the core decides

| Concern | Values and rules |
| --- | --- |
| Message format and integrity | `Envelope` (sealed, signed, versioned), `Cell` (gossip unit with hop metadata), `RoomLine` (signed room message), `RoomFrame` (membership), `Profile` (announcement), `Identity` |
| Admission and lifetime | `FloodPolicy` (hops, age, skew), `Freshness`, `StalenessThreshold`, `MessageRecord` |
| Rooms and membership | `GroupChat`, `GroupId`, `RoomRecord`, `RoomRoster`, `RoomDirectory`, `InviteLedger`, `OpenRoom`, `BulkInvite` |
| Reachability and the Nearby screen | `Presence`, `RangeWatch`, `NearbyView`, `Node`, `Interest`, `InterestSet`, `InterestMatcher`, `AffinityGroup`, `BucketedRssi`, `BucketedDistance`, `Distance` |
| What may reach this phone | `VisibilityRules` (blocking, hidden rows) |
| Driving guard | `SelfGating`, `SpeedDetector` |
| History and backup | `HistoryMerge` |
| Portraits | `PhotoMeta`, `PhotoChunk`, `PhotoInbox`, `PhotoIndex`, `JpegExif`, `PhotoRequest` |
| Wording | `UiText` — the sentences that carry a promise, so they can be tested |
| Injected capabilities | `Time`, `Radio`, `RadioTransport`, `MeshGossipProtocol` |

## 4. What the phone provides

| Class | Job |
| --- | --- |
| `SidleApp` | Composition root: builds the vault, the store and the controller once per process |
| `MeshService` | Foreground service (`connectedDevice\|location`, sticky) that keeps the radio alive |
| `BleMesh` | GATT transport: advertising, scanning, connecting, reading and writing frames |
| `MeshRadio` | The seam the controller needs from a radio, extending the core `Radio` contract |
| `MeshRadioFactory` | Lets a test inject a loopback radio instead of Bluetooth |
| `MeshController` | Orchestration: turns app actions into frames, adjudicates what arrives, raises events |
| `LocalStore` | Everything that survives a restart, plus the queues and receipts |
| `IdentityVault` | Identity keys, the vault, and its sealed state |
| `KeystoreKeyWrap`, `LocalKeyWrap` | Key-wrap seam: hardware-backed in production, a local key in tests |
| `CryptoBox`, `HybridKem`, `HybridCapability` | Sealing, verification, ML-KEM, the `Q\|` capability |
| `PhotoFiles` | Content-addressed portrait storage and the camera-to-JPEG conversion |
| `MotionMonitor`, `AndroidMotion`, `AndroidBattery` | Speed, fix freshness, battery state |
| `NotificationHelper` | Lock-screen-private notifications for messages that arrive while the UI is hidden |
| `UiKit`, `SafeArea`, `InterestCopy`, `NearbyCopy` | Programmatic layout helpers, inset handling, and the wording the lists use |
| `Diagnostics` | The on-device self-test behind `./selftest.sh` |

## 5. Identity

A phone's identity is the hash of its P-256 public key. Nothing else can claim that value, and there
is no rotation: a new key pair is a new phone, not the same one with a new key.

Two key families exist. The P-256 key signs everything the phone emits and identifies it. An
ML-KEM-768 key is a companion that makes sealing quantum-resistant; it is announced in a signed,
versioned `Q|` frame that receivers accept only from a known identity, only forward in generation,
and never when two keys claim the same generation. The ML-KEM key never changes the identity hash.

Key material lives in the vault, sealed with a key from the Android Keystore where one is available.
A phone that cannot open its own identity stops rather than inventing a new one.

## 6. Sealing

Everything sent from one person to another is sealed: direct text, private-chat bodies, membership
frames, portrait requests and pieces, and capability announcements. Sealing is hybrid — an ephemeral
P-256 ECDH combined with ML-KEM-768, mixed with HKDF-SHA256, used as an AES-256-GCM key, with the
existing ECDSA signature over the whole envelope. Envelope v2 is what this build produces; v1 is
still decodable so an older recording can be read, and nothing downgrades to it.

Four things deliberately remain readable, and they are the four that do not carry words:

- `P|` discovery announcements (name, identity, interests, presence).
- `Q|` capability announcements (the ML-KEM public key, signed).
- `A|` receipts.
- `RB1|` room lines, which are signed but not sealed, because a room is a broadcast: the open room
  and named rooms are readable by anyone who can hear them. Private-chat bodies never use this path,
  and a plaintext room line addressed to a private room id is refused.

## 7. What a message does

**Sending.** The controller builds a message value, the store queues the wire form with its id and
expiry, and the radio carries it on the next cycle. A queued message stays queued while the phone
looks for the recipient and becomes "not confirmed" if it is dropped: purged, evicted, expired or
migrated. "Not confirmed" never replaces a delivery receipt.

**Receiving.** A frame that arrives is decoded, its signature and timestamps are checked, and only
then is it read, stored or relayed. A handled message id records a digest of the bytes accepted under
it, so a repeat is recognised and forwarded at most once while it is remembered.

**Relaying.** A phone that hears traffic addressed to somebody else carries it forward if the frame
still has hop budget, is not too old, is not a duplicate, is not from a blocked identity, is not being
suppressed by the driving guard, and fits the relay queue. Three forwards is the budget, three days the
lifetime, five minutes the tolerated clock skew.

**Receipts.** A receipt answers for bytes, not for an id. The sender chooses the id, so a handled id
also records a digest of the whole signed envelope that was accepted under it; a repeat earns a
receipt only when the bytes match, and an id inherited from a build that recorded only ids stays
unbound and earns nothing. A membership frame is acknowledged only after the controller applies it, so
a refused invitation or a join from a stranger earns nothing and is judged again if it is offered
again. An owed receipt survives a restart, lives two minutes from its last renewal, and is left out
of an export.

## 8. Rooms

**The open room** is the one room nobody creates. Every phone shares it by being nearby, so a message
said there needs no membership and no invitation. Everyone in range can read it.

**A named room** is a `GroupId` with a name, announced by its members in `RoomDirectory`. Joining is
announced with a `join` frame, which is what lets a member of a room recognise a new arrival. Named
rooms are public: the name and the words are readable by anyone who can hear them.

**A private chat** has two seats and one incarnation. Its id is derived from the pair, membership is
the gate for sending, reading and acknowledging, and the room is never advertised. A departure ends
that id for good: a delayed invitation or acceptance cannot reopen it, so a re-invitation creates a
new chat rather than reviving the old one.

Membership is expressed in `RoomFrame`s: invite, accept, decline, join, leave, revoke, rename,
advertise, welcome. Each is decided against the current `RoomRecord` and returns the record that
follows, or a refusal. A recipient who receives an invitation can accept or decline; a member can
leave; a member can remove somebody else, and the removed person is told, because in a two-person chat
that person is the only other member and otherwise never learns that the room ended.

## 9. Proximity, presence and the Nearby screen

Signal strength never leaves the transport layer as a number: `BleMesh` reduces it to a bucket and the
core only ever sees `BucketedRssi` and `BucketedDistance`. Coordinates are never stored, never sent,
and only used to keep the driving guard honest about whether the phone is moving.

Reachability is a fact with a time on it. `Presence` answers "is this member reachable now, and since
when", computed from direct observation and from traffic carried through the mesh, so a member three
hops away counts as reachable. `RangeWatch` holds who this phone can still reach and since when;
`StalenessThreshold` and `Freshness` decide when a fact has gone stale, against an injected clock.

The Nearby screen is decided in `NearbyView`, not in a layout: what to call a phone, whether it is
reachable, and whether it is in a room with us. Interests are compared in `InterestMatcher`.
`AffinityGroup` is a local label for a handful of people, kept on this phone and never sent, which is
what makes `BulkInvite` able to invite five friends without inventing a group on the wire.

## 10. Portraits

A portrait is a JPEG that belongs to a person and is only transferred after they agree to it. A
request names the digest, the phone that has it asks its person, and the pieces travel as
`PhotoChunk`s of 1024 bytes inside sealed envelopes; `PhotoInbox` reassembles a transfer keyed by
sender and digest, and `PhotoIndex` decides what stays on disk. The limits are in `PhotoMeta`: 1280
pixels on the long edge, between 256 bytes and 220,000 bytes. A portrait that is not exactly what its
digest names is refused, and a name that is not a digest cannot reach outside the photo folder.
`JpegExif` reads the one EXIF field that matters — which way up the camera was — because a phone
camera writes the sensor orientation into the file instead of rotating the pixels.

## 11. What is stored

Three kinds of state, all in app-private storage:

- **The vault** — identity keys, sealed. Android cloud backup and device extraction are disabled for
  app data.
- **The state file** — messages, profiles, rooms, queues, handled ids with their digests, owed
  receipts, settings. Written by `LocalStore`, sealed with the vault.
- **Portrait files** — content-addressed, next to the vault, with the cache bounded by count and age.

Export is deliberately plaintext and deliberately partial: messages, profiles, rooms and queues, but
never the identity key, never the portrait bytes, never owed receipts or handled-id digests. Restore
is a union and never a replacement, decided by `HistoryMerge`: it adds what is missing and does not
clone a device or bring back what the export left out.

## 12. Lifecycle

`SidleApp` builds one controller per process. The radio is owned by a foreground service so the mesh
keeps working while the screen is off, and the service notification says what it is doing. Scanning
and advertising stop when the service stops. Messages that arrive while the UI is hidden raise a
notification that shows no content on the lock screen and opens that person's chat when tapped.

The driving guard suspends sending and relaying while motion says the phone is in a moving vehicle, or
while the manual switch is on; the state machine is `SelfGating` over a `SpeedDetector`, and it only
ever reads speed and fix age.

## 13. What is bounded

| What | Limit |
| --- | --- |
| Envelope queue | 160 entries or 512 KiB, oldest evicted first |
| Room-broadcast queue | 96 entries or 512 KiB |
| Pending receipts | 512, each at most 512 bytes, expiring after two minutes |
| Remembered message ids | 1200 |
| Transcript | 2000 messages per store |
| Known profiles | 200 |
| Named local lists | 12 |
| Gossip nodes / seen frames / outgoing frames | 512 / 2048 / 256 |
| Presence observations | 512 |
| Room directory lifetime | 15 minutes |
| Portrait | 1280 px long edge, 220,000 bytes, 260 chunks |
| Hop budget | 3 forwards |
| Message lifetime | 3 days |
| Tolerated future clock skew | 5 minutes |

## 14. What is promised, and what is not

Promised: messages are signed by their author and checked before use; direct and private-chat content
is confidential to the two participants, with quantum-resistant confidentiality for new traffic; a
room message is one message for the room; blocked people cannot reach this phone; a receipt means
exactly what it says; delivery does not depend on a server.

Not promised, by design: forward secrecy or post-compromise security — envelopes are sealed to static
keys, so recorded traffic plus both private keys opens it; metadata anonymity — identities, ids,
timing, sizes and exchange shapes are visible; post-quantum authenticity — signatures, discovery and
receipts stay classical, and a forgery could impersonate someone or substitute a capability, though it
does not decrypt correctly sealed recordings; privacy of open and named rooms, which are public;
identity rotation, which does not exist; retroactive protection, since nothing can un-send what was
already sent.

Not promised because it depends on the world outside the code: that Bluetooth works on a given phone,
that the radio reaches across a street, that an OEM's power management leaves the service alive, how
much battery it uses, and that the design survives an independent security review.

## 15. Reading the code, and where the precise material lives

| Path | What it holds |
| --- | --- |
| `src/main/java/com/sidle/protocol/core` | the portable core: values and rules |
| `src/test/java/com/sidle/protocol/test` | the core suite, 342 checks |
| `android/app/src/main/java/com/sidle/app` | the phone: adapters, orchestration, screens |
| `android/app/src/test/java/com/sidle/app` | the app suite, 122 JVM tests under Robolectric |
| `android/app/src/debug/java/com/sidle/app/SelfTest.java` | device-only scenarios behind `./selftest.sh` |
| `build.sh`, `apptest.sh`, `verify.sh` | the suites and the one command that runs them |
| `CONFORMANCE.md` | requirement register, defect register, and what each suite covers |
| `README.md` | what Sidle is, for a person deciding whether to use it |
| `android/README.md` | platform, dependencies, build details |

`./verify.sh` runs the core suite, the app suite and a clean offline release build. Each suite fails if
it reports no tests, because a green run that tested nothing is the failure mode worth guarding
against.
