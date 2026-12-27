# Sidle architecture

Sidle is messaging between phones in the same place, carried phone to phone over Bluetooth and Wi-Fi.
There is no server, no account and no registry. A correspondent is a key.

This is the root document. It fixes the vocabulary and the rules. Every rule is numbered and citable
from a test, a review or a sub-document. Sub-documents specify one part more precisely and never
contradict this one.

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

## 2. Arrival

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

**I1 · Every line carries its author's signature.**

**I2 · Relaying never rewrites a signature.**

**I3 · A private message also carries its author's public key.**

**I4 · A public message carries no key**, and is read only from an author whose public key this phone
holds; its id follows from that key. An author it holds no key for is dropped.

**I5 · Verification precedes storage, display, acknowledgement and relay:** form and size, author's key,
signature, addressee.

**I6 · A line that fails a check is dropped silently:** never shown, never carried, no reply, no
diagnostic, no retry.

**I7 · Identity is unforgeable, retyped words are not.** A re-signed copy is the copyist's message and
nothing prevents it.

## 3. Identity

**I8 · An id is the SHA-256 hash of the person's public key**, 64 hex characters; shorter forms are
display only.

**I9 · An id needs no authority and no directory:** anyone holding the key can check it.

**I10 · A key pair is created once and kept:** never replaced, rotated or reissued, and no protocol
detects or announces a change of key.

**I11 · A reinstall is a new person.** The old conversation goes cold unmarked; there is no succession,
recovery or transfer.

**I12 · A name is derived from the id and never sent:** words taken from a fixed word list by the bytes of
the id, with no name to claim, sign, sequence or keep a history of.

**I13 · A picture is derived from the id the same way and drawn where it is shown:** never transmitted,
requested, approved or cached.

**I14 · Derivation is a pure function pinned by fixed input-output pairs.** A change to the word list or
the drawing rule renames and redraws every person, and is not a change to make.

**I15 · The first message from an id is recorded as first contact**, decided by this phone from its own
store and never announced.

## 4. The room

**I16 · The room is plain text:** signed, not sealed, readable by anyone in range and by any carrying
phone.

**I17 · Treating its content as private is a defect.**

**I18 · There is one room and every phone has it**, id `00000000-0000-0000-0000-000000000000`, no name,
never created, joined or left. A room id is a label, not the hash of a key, and there is no room key:
nothing is sealed to a room and no key speaks for one.

**I19 · The room has no roster.** Its members on a phone are the ids whose messages that phone has read
there, plus itself.

**I20 · That list is local inference:** per phone, never announced, never agreed, never authoritative,
never gating.

**I21 · Presence is silence.** A phone that stops hearing an id stops listing it, and nothing is said
either way.

**I22 · Nobody can remove another person from the room, and nobody can be kept out of it.**

**I23 · Blocking a person drops their messages and removes them from every list on this phone.**

## 5. Private chats

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: private message, sealed to Bob, signed by Alice
    Note over B: verified from the carried key, first contact marked, nothing sent back
    Note over B: accepting means not dropping Alice from now on
    B->>A: reply, sealed to Alice
    Note over A: the reply is the only acknowledgement that exists
```

**I24 · A private chat is a pair, not an object:** the conversation between this phone and one other id,
whose id is the whole identity of the chat.

**I25 · It has no id, no seats, no roster, no invitation, acceptance or revocation, and nothing on the
wire names it.**

**I26 · Exactly two people, always.** A third can never join, be added, or read what the pair exchange;
no one can be invited in or pushed out.

**I27 · A private message is sealed to the addressee and signed by its author.** A message that is not
both is not a private message.

**I28 · A private chat begins with the first private message.**

**I29 · Accepting a correspondent means not dropping them; declining means dropping them**, locally and
silently.

**I30 · A reply is the only acknowledgement.** A message and a reply may cross, and each side keeps what
it received.

**I31 · Revoking means blocking:** nothing is torn down, the conversation stays as history, and no
notification is sent.

**I32 · There are no receipts anywhere.** No message causes a frame whose only content is that another
message was seen.

**I33 · After sending, the only evidence a sender has is seeing that person in range.**

**I34 · The room never becomes a private chat and a private chat never becomes the room.**

## 6. Confidentiality

**I35 · Bodies are sealed with hybrid key agreement:** an ephemeral P-256 exchange and an ML-KEM-768
encapsulation into AES-256-GCM. Recorded traffic does not become readable later.

**I36 · The sender signs the envelope.** Authenticity is held to the same standard as confidentiality;
the signature scheme is fixed in the crypto sub-document.

**I37 · The identity key signs and never decrypts:** nothing is sealed to it and no body is opened with
it.

**I38 · Bodies are sealed to a separate receive key that rotates.** The key that opens a message never
opened earlier traffic.

**I39 · A receive key is destroyed when the messages it can open can no longer arrive.** Generations are
minted on a fixed cadence, kept for the message lifetime, and erased on drop.

**I40 · Forward secrecy is bounded by the message lifetime.** A captured phone opens only the traffic
whose keys still exist on it.

**I41 · Sealing fails closed:** no clear-text fallback, and an unsealed message is never presented as
private.

**I42 · A carrying phone cannot open or republish a body it relays:** it never held the key that opens it.

```mermaid
flowchart LR
    Identity["Identity key pair<br/>signs everything, opens nothing"]
    Gen["Receive key, generation N<br/>minted on a fixed cadence"]
    Body["Message body<br/>sealed to generation N"]
    Keep["Kept for the message lifetime<br/>while its messages can still arrive"]
    Gone["Erased<br/>that traffic is unreadable forever"]

    Identity -->|"signs the announcement of"| Gen
    Gen -->|"seals and opens"| Body
    Gen -->|"retained"| Keep
    Keep -->|"generation expires"| Gone
```

## 7. Transit

**I43 · A phone carries lines it did not write**, within a fixed budget of hops, age and queue; past it
the line is dropped.

**I44 · Delivery is never promised, never confirmed, never retried on the sender's behalf.**

**I45 · There is no server, no account and no directory.** A phone holds everything it knows.

**I46 · Every collection is bounded and evicts by policy, never by growth.** Each size is fixed by the
sub-document that owns it.

## 8. Testability

**I47 · Nothing durable is written outside the vault:** keys live in the Android keystore behind one
vault interface.

**I48 · One stateful seam per capability:** storage, radio, clock, randomness and the vault.

**I49 · A rule is tested by substituting state and nothing else**, and every rule is checkable without
hardware.

**I50 · The build fails if a suite reports nothing.**
