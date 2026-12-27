# Sidle architecture

Sidle is a messaging app for phones that meet in the same place. Every line travels phone to phone over
Bluetooth and Wi-Fi: there is no server, no account and no registry. The person you talk to is a key.

This is the root document: the model, the vocabulary, and the rules the code, the Android app and the
public site obey. Rules are numbered so a test, a review or a sub-document can cite them.
Sub-documents specify one part more precisely and never contradict this one.

## 1. The model

| Term | Meaning |
| --- | --- |
| **Person** | A key pair. Their id is the SHA-256 hash of their public key, 64 hex characters; their name and picture are derived from it. |
| **Public message** | A message anyone in range may read: signed, not sealed. |
| **Private message** | A message sealed to exactly one person: signed and encrypted. |
| **Room** | The public conversation. One for everybody, plain text. |
| **Default room** | That room, unnamed, id `00000000-0000-0000-0000-000000000000`. |
| **Private chat** | The conversation between two people. Not an object, not a channel: the set of private messages that two ids have exchanged. |
| **First contact** | The first message this phone has received from an id. |

```mermaid
flowchart LR
    Person["Person<br/>id = SHA-256 of public key"]
    Public["Public message<br/>signed, unsealed"]
    Room["Room<br/>plain text, nil UUID"]
    Private["Private message<br/>sealed to one person"]
    Chat["Private chat<br/>the conversation with that person"]

    Person -->|"posts"| Public
    Public -->|"belongs to"| Room
    Person -->|"seals to one person"| Private
    Private -->|"is the whole of"| Chat
```

A person owns one thing: their key pair, created once. Everything else the system holds is either
computed from an id or inferred from messages that arrived.

## 2. Arrival

A private message carries its author's public key, so a stranger can write to this phone and be verified
on arrival. A public message carries none, and is read only from authors this phone can already verify,
which makes the room's membership a record of who actually wrote.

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
before its author's key, its signature and its addressee have been checked. The order is the diagram
above, without exception.

**I2 · Every line is signed by its author** with the key that hashes to the author's id, and relaying
never rewrites a signature.

**I3 · Attribution is unforgeable; words are not.** Anyone can retype a message and sign it as their
own, and nothing prevents that. What no one can do is appear to be another id: a re-signed copy carries
the copyist's id, an unsigned copy is dropped, and a sealed message cannot be republished by a phone
that carried it, because that phone never held the key that opens it.

**I4 · Dropping is silent.** A rejected line produces no reply, no diagnostic and no retry, and a
rejection repeated for the same reason is logged once.

## 3. Identity

**I5 · An id is the SHA-256 hash of the person's public key**, 64 hex characters, and the two are
interchangeable: anyone holding the key can check that the id is right. An id needs no authority and no
directory. Shorter forms are display only; 8 characters is what a screen shows.

**I6 · A key pair is created once and kept.** It is never replaced, rotated or reissued, and no protocol
detects or announces a change of key. A reinstall is a new person with a new id: the new conversation
starts naturally, and the old one goes cold without being marked. There is no succession, no recovery
and no transfer.

**I7 · A name is derived from the id and never sent.** Words are picked out of a fixed word list by the
bytes of the id, so every phone computes the same name without exchanging anything. There is no name to
claim, sign, sequence or reconcile, and no history to keep.

**I8 · A picture is derived from the id the same way, and drawn where it is shown.** No picture is
transmitted, requested, approved or cached from a peer, so a picture adds nothing to what a phone
already knows.

**I9 · Derivation is a pure function and it is pinned.** Name and picture depend on nothing but the id
and a fixed word list or drawing rule, so any phone, any version and any test produce identical output.
Both are pinned by fixed input-output pairs, because changing the rule would silently rename and redraw
every person on every phone.

**I10 · The first message from an id is recorded as first contact.** The record means this id had not
written to this phone before. It is decided by this phone from its own store and never announced.

## 4. The room

**I11 · The room is plain text.** Its messages are signed and not sealed, readable by anyone in range
and by any phone that carries them. Treating its content as private is a defect.

**I12 · There is one room and every phone has it.** Its id is
`00000000-0000-0000-0000-000000000000`, it has no name, and it is never created, joined or left.

**I13 · The room has no roster.** Its members on a phone are the ids whose messages that phone has read
there, plus itself. That list is local inference: it differs per phone, it is never announced, never
agreed and never authoritative, and it can never gate access to anything.

**I14 · Presence is silence.** A phone that stops hearing an id stops listing it, and nothing is said in
either direction. Nobody can be removed from the room by anyone else, and nobody can be kept out of it.

**I15 · Blocking a person removes them.** A blocked id's messages are dropped and the id stops appearing
as a member of the room on this phone.

## 5. Private chats

**I16 · A private chat is a pair, not an object.** It is the conversation between this phone and one
other id. It has no id, no seats, no roster, no invitation, acceptance or revocation, and nothing on the
wire names it. The id of the other person is the whole identity of the chat.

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

**I17 · Exactly two people are in it, always.** A third person can never join, be added, or read what
the pair exchange. No one can be invited into a private chat, and no one can be pushed out of one.

**I18 · A private message is sealed and signed:** sealed so only the addressee can read it, signed so
the addressee knows who wrote it. A message that is not both is not a private message.

**I19 · A private chat begins with the first private message.** Accepting a correspondent means not
dropping them; declining means dropping them, and is local and silent.

**I20 · A reply is the only acknowledgement that exists.** The sender learns that a message arrived when
the other person writes back, and in no other way. A message and a reply may cross, and each side keeps
what it received.

**I21 · Revoking a private chat means blocking the person.** There is nothing to tear down, because the
chat is not an object: blocking stops the messages and the conversation stays as history. No
notification is sent either way.

**I22 · There are no receipts, in private chats or in the room.** No message causes a frame whose only
content is that another message was seen. After sending, the only evidence a sender has is seeing that
person in range.

**I23 · The room never becomes a private chat and a private chat never becomes the room.**

## 6. Confidentiality

A body is sealed with an ephemeral P-256 ECDH exchange and an ML-KEM-768 encapsulation feeding
AES-256-GCM, and the sender signs the whole envelope. Both halves hold: confidentiality and
authenticity are required against a quantum adversary, so a break of either algorithm alone is not
enough to read a body or to forge a line.

The identity key signs and lives as long as the id. Bodies are sealed to a separate receive key that is
minted daily and erased when it can no longer open anything, which is what makes past traffic
unreadable after a phone is taken.

**I24 · The identity key signs and never decrypts.** It is kept out of the path that opens bodies:
nothing is ever sealed to it, and no body can be opened with it.

**I25 · Bodies are sealed to a receive key that rotates.** Each person publishes signed receive keys, one
generation at a time, so the key that opens today's traffic is not the key that opened last week's.

**I26 · A receive key is destroyed when the messages it can open can no longer arrive.** A generation is
minted once a day and kept for the message lifetime of three days plus clock skew, so four generations
exist at any moment and no more. Dropping a generation erases its private half.

**I27 · Forward secrecy is bounded by the message lifetime.** A phone captured today opens the last
three days and nothing older, because the keys for anything older no longer exist anywhere.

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

**I28 · Sealing fails closed.** If a receive key cannot be established, the body is not sent in the
clear and the message is not downgraded. An unsealed message is never presented as a private one.

## 7. Transit and bounds

A phone carries lines it did not write for a hop or two, so a message can cross a room whose sender is
out of range of the recipient. Delivery is never promised, never confirmed and never retried on the
sender's behalf.

**I29 · Store-and-forward is bounded.** A carried line is relayed only within the hop, age and queue
limits below, and is dropped past them.

**I30 · There is no server, no account and no directory.** A phone holds everything it knows, and a
reinstall begins empty.

**I31 · Every collection a phone keeps is bounded and evicts by policy**, never by growth.

| Bound | Value |
| --- | --- |
| Hops a line may travel | 3 |
| Age a line may reach | 3 days |
| Message body | 3 KB |
| Lines retained | 500 |
| Private messages retained | 2000 per correspondent |
| Receive key generations held | 4 (daily, 3 days plus skew) |
| Blocked ids | 500 |

## 8. Testability

**I32 · Nothing durable is written outside the vault.** Keys live in the Android keystore behind one
vault interface.

**I33 · One stateful seam per capability.** Storage, radio, clock, randomness and the vault each sit
behind an interface the stateless rules depend on, so a rule is tested by substituting state and
nothing else. Every rule above is checkable without hardware, and the build fails if a suite reports
nothing.
