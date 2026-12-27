# Sidle architecture

Sidle is a messaging app for phones that meet in the same place. Every line travels phone to phone
over Bluetooth and Wi-Fi, because there is no server, no account and no registry. The person you
talk to is a key, and nothing else in the system can speak for them.

This document is the root of the architecture. It states the model, the vocabulary and the rules
that the code, the Android app and the public site must all obey. It describes the system as it is
meant to be, not the system as it is today. Each rule is numbered so a test, a review comment or
another document can cite it.

Sub-documents specify one part in more detail and may not contradict this one.

## 1. The model

| Term | Meaning |
| --- | --- |
| **Person** | A key pair and a display name. Their id is the SHA-256 hash of their public key, 64 hex characters. |
| **Public message** | A message anyone in range may read: signed, not sealed. |
| **Private message** | A message sealed to exactly one person: signed and encrypted. |
| **Room** | A named place in which people post public messages. Plain text. |
| **Default room** | The room every phone has, unnamed, id `00000000-0000-0000-0000-000000000000`. |
| **Private chat** | The conversation between two people. Not an object, not a channel: the set of private messages that two ids have exchanged. |
| **Invitation** | A private message whose body is in a fixed format and, when tapped, adds something to the receiver's phone. |
| **Portrait** | A 64 × 64 JPEG that a person controls. |
| **First contact** | The first message this phone has received from an id. |

```mermaid
flowchart LR
    Person["Person<br/>id = SHA-256 of public key"]
    Public["Public message<br/>signed, unsealed"]
    Room["Room<br/>plain text, UUID id"]
    Default["Default room<br/>00000000-0000-0000-0000-000000000000"]
    Private["Private message<br/>sealed to one person"]
    Chat["Private chat<br/>the conversation with that person"]

    Person -->|"posts"| Public
    Public -->|"belongs to"| Room
    Room --- Default
    Person -->|"seals to one person"| Private
    Private -->|"is the whole of"| Chat
```

Two things a person owns: their key pair, which they never change, and their display name, which
they may change at any time. Everything else — rooms, chats, membership, delivery — is inferred from
messages that arrived.

## 2. How a message arrives

A phone accepts a line, checks that it is well formed and within its size limit, and then establishes
who wrote it. A private message carries its author's public key, so a stranger can write to this phone
and be verified on arrival. A public message carries no key, because a room is not a place to
introduce yourself: it is read only from authors this phone can already verify, and that is what makes
the membership of a room honest. A line that fails any check is dropped, never shown and never
carried, and the failure is logged once rather than per copy.

```mermaid
flowchart TD
    In["A line arrives"] --> Well{"Well formed, within its size limit"}
    Well -->|"no"| Drop1["Dropped, logged once"]
    Well -->|"yes"| Key{"Author's key established"}
    Key -->|"carried in the frame"| Sig{"Signature verifies"}
    Key -->|"neither held nor carried"| Drop2["Dropped: a public message from an unknown author"]
    Sig -->|"no"| Drop3["Dropped: never shown, never carried"]
    Sig -->|"yes"| Addr{"Addressed to this phone"}
    Addr -->|"yes"| Open["Opened, then shown and stored"]
    Addr -->|"no"| Member{"Posted in a room this phone holds"}
    Member -->|"yes"| Read["Shown and stored, author noted as here"]
    Member -->|"no"| Carry["Carried on, within hop, age and queue limits"]
```

**I1 · Verification comes before everything.** No message is stored, shown, acknowledged or carried
before its author's key, its signature and its addressee have been checked. Ordering is exactly the
diagram above; nothing may be reordered to make an early path faster.

**I2 · Every line is signed by its author** with the key that hashes to the author's id. Relaying
never rewrites a signature, so a carried message is still its author's message.

**I3 · Dropping is silent and cheap.** A rejected line produces no reply, no diagnostic frame and no
retry, and a repeated rejection of the same shape is logged once, not per copy.

## 3. Identity

**I4 · An id is the SHA-256 hash of the person's public key**, 64 hex characters, and the two are
interchangeable: anyone holding the key can check that the id is right, so an id needs no authority
and no directory. Shorter forms are display only; 8 characters is what a screen shows.

**I5 · A key pair is created once and kept.** It is never replaced, rotated or reissued, and no
protocol detects or announces a change of key. A reinstall is a new person with a new id: the new
conversation starts naturally, and the old one goes cold without being marked. There is no succession,
no recovery and no transfer.

**I6 · A display name belongs to its person alone.** A name is signed by its owner against their id,
so nobody else can attach a name to that id, and the only possible source of truth is the person
themselves. A name reaches a phone as a signed name event from that person, carries the sequence in
which they issued it, and the newest one wins.

**I7 · Names are eventually consistent and no faster.** Two phones may hold different names for the
same id while events are in flight, and the disagreement ends when the next event arrives; no phone
ever needs to ask, negotiate or reconcile. That works because there is one source, not because the
phones agree.

**I8 · The history of names is kept.** Every name an id has used is stored with the point at which it
applied, so a transcript shows what a person was called when they wrote a message and a reader can
open the list of names that id has used.

**I9 · Names are sealed, never broadcast.** A name is private to the people who already hold that
person's key, so a stranger sees an id and no name, and a room shows names only for people this phone
already knows.

**I10 · The first message from an id is marked as first contact.** The mark means "this id has not
written to this phone before", so the receiver can tell a new correspondent from an established one
and can open the name history from that point. The mark is local: it is decided by this phone from its
own store, and no frame announces it.

## 4. Rooms

**I11 · A room is plain text.** Room messages are signed and not sealed, readable by anyone in range,
and readable by any phone that carries them. A room is never expected to keep a secret, and treating
its content as private is a defect.

**I12 · A room is identified by a UUID, and a room's id never changes.** The room every phone has is
the default room, unnamed, with the id `00000000-0000-0000-0000-000000000000`. Other rooms would carry
an id and a display name; named rooms are not built and this document does not specify them.

**I13 · A room has no roster.** The members of a room on a phone are the ids whose messages that phone
has read in that room, plus itself. That list is local inference: it differs per phone, it is never
announced, never agreed and never authoritative, and it can never gate access to anything.

**I14 · Joining is holding the id, and leaving is silent.** A phone that holds a room's id reads and
posts in that room; a phone that drops the id has left, and no one is told. A room's membership is
whatever its phones have inferred from traffic, not a fact anyone can be wrong about.

**I15 · Blocking a person removes them.** A blocked id's messages are dropped, and the id stops
appearing as a member of any room on this phone.

**I16 · A room invitation is a private message.** Its body is in a fixed format and carries the room's
id and its display name as at the time of inviting, so tapping it stores that room on the receiver's
phone. An invitation is a convenience, never a permission: a room is plain text, everyone who holds
its id can read it, and no one can be kept out of a room they hold.

## 5. Private chats

**I17 · A private chat is a pair, not an object.** It is the conversation between this phone and one
other id. It has no id of its own, no seats, no roster, no invitation, acceptance or revocation
frames, and nothing on the wire names it. The id of the other person is the whole identity of the chat.

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: private message, sealed to Bob, signed by Alice
    Note over B: verified from the carried key, so the first contact is marked<br/>and nothing is sent back
    Note over B: accepting means not dropping Alice from now on
    B->>A: reply, sealed to Alice
    Note over A: the reply is the only acknowledgement that exists
```

**I18 · Exactly two people are in it, always.** A third person can never join, be added, or read what
the pair exchange. No one can be invited into a private chat, and no one can be pushed out of one.

**I19 · A private message is sealed and signed:** sealed so only the addressee can read it, signed so
the addressee knows who wrote it. A message that cannot be both is not a private message.

**I20 · A private chat begins with the first private message.** The sender writes to an id, and the
message arrives as any other does. Accepting a correspondent means not dropping them; declining means
dropping them, and is local and silent. Nothing about the decision is sent.

**I21 · A reply is the only acknowledgement that exists.** The sender learns that a message arrived
when the other person writes back, and in no other way. A first message and a reply may cross, in
which case each side simply stores what it received: there is nothing to reconcile and no id to
contest.

**I22 · Revoking a private chat means blocking the person.** There is nothing to tear down, because
the chat is not an object: blocking stops the messages, and the conversation stays as history. The
same holds in reverse, and no notification is sent either way.

**I23 · There are no receipts, in private chats or in rooms.** No message ever causes a frame whose
only content is that another message was seen. After sending, the only evidence a sender has is
seeing that person in range, and presence pings are unaffected by this rule.

**I24 · A room never becomes a private chat and a private chat never becomes a room.** Moving a
conversation between them is copying by hand, which is what it looks like.

## 6. Portraits

**I25 · A portrait is 64 × 64 pixels, JPEG, and nothing larger is produced or accepted.** The size is
fixed so a portrait costs the same on every phone and in every transfer.

**I26 · A portrait is hidden until its owner approves the viewer.** A phone may request a portrait from
an id it knows, and the owner decides, one person at a time. Holding someone's key is not holding their
portrait.

## 7. Confidentiality, and what a later compromise can open

Confidentiality is hybrid: an ephemeral P-256 ECDH exchange and an ML-KEM-768 encapsulation derive one
AES-256-GCM key for the message body, and the sender signs the whole envelope with their identity key.
A future quantum computer breaks the ECDH and the KEM together, which is why both are used.

Authenticity is classical: signatures are ECDSA on P-256. A message is confidential against a quantum
adversary today; it is not yet authentic against one, and no amount of encapsulation changes that.

**I27 · The identity key signs and never decrypts.** It is the one key that must live for the life of
the id, so it is kept out of the path that opens message bodies: nothing is ever sealed to it, and a
message body can never be opened with it.

**I28 · Message bodies are sealed to a receive key that rotates, not to the identity key.** Each person
publishes signed receive keys, one generation at a time, so the key that opens today's traffic is not
the key that opened last week's.

**I29 · A receive key is destroyed when the messages it can open can no longer arrive.** A generation
is minted once a day and is kept only for the message lifetime of three days plus clock skew, so four
generations exist at any moment and no more. When a generation is dropped, its private half is erased,
and nothing on that phone can ever open that traffic again.

**I30 · Forward secrecy means exactly that, and it is bounded by the message lifetime.** A phone
captured today opens messages from the last three days and nothing older, because the keys for
anything older no longer exist anywhere. Confidentiality of past traffic does not depend on the phone
staying out of an adversary's hands.

```mermaid
flowchart LR
    Identity["Identity key pair<br/>signs everything, opens nothing"]
    Gen["Receive key, generation N<br/>minted once a day"]
    Body["Message body<br/>sealed to generation N"]
    Keep["Kept 3 days plus skew<br/>while its messages can still arrive"]
    Gone["Erased<br/>that traffic is unreadable forever"]

    Identity -->|"signs the announcement of"| Gen
    Gen -->|"seals and opens"| Body
    Gen -->|"retained"| Keep
    Keep -->|"generation expires"| Gone
```

**I31 · Sealing fails closed.** If a receive key cannot be established, the body is not sent in the
clear and the message is not silently downgraded. An unsealed message is never presented as a private
one.

**I32 · Nothing durable is written outside the vault.** Keys live in the Android keystore through one
vault interface, and the sealing, ratchet and derivation steps are pure functions over the bytes they
are given, so the same inputs are testable without a device.

## 8. Getting a line across

Messages travel phone to phone over Bluetooth and Wi-Fi. A phone carries a line it did not write for a
hop or two, so a message can cross a room where the sender is out of range of the recipient. That is a
convenience, not a guarantee: a line is carried within fixed limits on hops, age and queue, and then
dropped. Delivery is never promised, never confirmed and never retried on the sender's behalf.

**I33 · Store-and-forward, bounded.** A carried line is relayed only within the hop, age and queue
limits in the table below, and is dropped past them. No queue on any phone grows without a bound.

**I34 · There is no server, no account and no directory.** A phone holds everything it knows; a
reinstall begins empty.

**I35 · Every collection a phone keeps is bounded and evicts by policy**, never by growth. A limit that
is reached evicts, because an evicting store degrades and an unbounded one dies.

**I36 · One stateful seam per capability.** Storage, radio, clock, randomness and the vault each sit
behind an interface that the stateless rules depend on, so a rule can be tested by substituting the
state and nothing else.

| Bound | Value |
| --- | --- |
| Hops a line may travel | 3 |
| Age a line may reach | 3 days |
| Message body | 3 KB |
| Portrait | 64 × 64 JPEG, under 8 KB |
| Room lines retained | 500 per room |
| Private messages retained | 2000 per correspondent |
| Receive key generations held | 4 (daily, 3 days plus skew) |
| Name events retained | 32 per id |
| Blocked ids | 500 |

## 9. What is deliberately not promised

- **Anonymity of metadata.** Radios reveal who is nearby and roughly how far, and a carrier sees the
  lines it carries. Only content is protected.
- **Delivery.** A line may never arrive, and no one is told when it does not.
- **Authenticity against a quantum adversary.** Signatures are classical today.
- **A room's privacy.** Rooms are plain text by design.
- **Recovery of an id.** A lost phone is a lost id, permanently.

## 10. How this is kept true

Every rule above is checkable without hardware: the stateless rules are functions over bytes, and the
stateful seams are interfaces that tests substitute. The build runs the core suite, the app suite and a
clean offline release build, and fails if any of them reports nothing, so a rule cannot pass by being
untested. A rule that a test cannot express is either stated more precisely or removed.
