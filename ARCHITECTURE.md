# Sidle architecture

Sidle is messaging between nearby phones, carried directly and through other phones over Bluetooth and
Wi-Fi.

This document fixes the system-wide model and decisions. Each rule is numbered for citation.
Sub-documents define mechanisms and exact values without contradicting this document.

## 1. The model

| Term | Meaning |
| --- | --- |
| **Person** | A key pair. Their name and picture are derived locally from their id. |
| **Public message** | A signed, unencrypted message in the room. |
| **Private message** | A signed message encrypted for exactly one person. |
| **Room** | The single public conversation. |
| **Private chat** | The private messages exchanged between two ids. It has no separate identity. |
| **First contact** | The local record of the first verified message received from an id. |

```mermaid
flowchart LR
    Person["Person<br/>id = SHA-256 of public key"]
    Public["Public message<br/>signed, unencrypted"]
    Room["Room<br/>public, nil UUID"]
    Private["Private message<br/>encrypted for one person"]
    Chat["Private chat<br/>messages between two ids"]

    Person -->|"posts"| Public
    Public -->|"belongs to"| Room
    Person -->|"encrypts for one person"| Private
    Private -->|"forms"| Chat
```

## 2. Arrival

```mermaid
flowchart TD
    In["A message arrives"] --> Well{"Well formed, within its size limit"}
    Well -->|"no"| Drop1["Dropped silently"]
    Well -->|"yes"| Key{"Author's public key available"}
    Key -->|"private, carried in message"| Sig{"Signature verifies"}
    Key -->|"public, held locally"| Sig
    Key -->|"not available"| Drop2["Dropped silently: unknown public author"]
    Sig -->|"no"| Drop3["Dropped silently"]
    Sig -->|"yes"| Type{"Private or public"}
    Type -->|"private"| Addr{"Addressed to this phone"}
    Addr -->|"yes"| Open["Opened, stored and shown"]
    Addr -->|"no"| Carry["Relayed within fixed bounds"]
    Type -->|"public"| Read["Stored and shown, author noted as present"]
    Read --> Carry
```

**I1 · Every message is signed with the private key whose public key hashes to the author's id.**

**I2 · Relaying never alters signed content or a signature.**

**I3 · A private message carries its author's public key.**

**I4 · A public message carries no public key.** It is accepted only from an author whose public key this
phone already holds; the author's id follows from that key. Otherwise the message is dropped.

**I5 · Verification precedes storage, display, acknowledgement and relay:** validate form and size,
establish the author's public key, verify the signature, then apply message-type and addressee checks.

**I6 · A message that fails a check is dropped silently:** no storage, display, relay, reply, diagnostic
or automatic retry.

**I7 · Authorship cannot be forged without the author's private key.** Anyone can retype and sign another
person's words; that copy is attributed to the copyist.

## 3. Identity

**I8 · A person's id is the SHA-256 hash of their public key**, encoded as 64 hexadecimal characters.
Anyone holding the public key can verify the id without an authority or directory. Shortened forms are
display only.

**I9 · An identity key pair is created once and never replaced, rotated or reissued.** No protocol
detects or announces a change of identity key.

**I10 · A reinstall creates a new person.** The old conversation remains unmarked; there is no
succession, recovery or transfer.

**I11 · A name is derived locally from the id using a fixed word list.** Names are never transmitted,
claimed, signed, sequenced or retained as history.

**I12 · A picture is derived locally from the id and drawn where it is shown.** Pictures are never
transmitted, requested, approved or cached.

**I13 · Name and picture derivation are pure functions pinned by fixed input-output vectors.** Changing
either function changes the corresponding presentation of every person.

**I14 · The first verified message received from an id is recorded locally as first contact.** No
message announces it.

## 4. The room

**I15 · The room is public plain text:** signed, unencrypted and readable by anyone in range and by any
phone carrying its messages.

**I16 · There is one room and every phone has it.** Its id is
`00000000-0000-0000-0000-000000000000`; it has no name and is never created, joined or left.

**I17 · A room id is a label, not the hash of a key.** There is no room key: nothing is encrypted to a
room and no key speaks for one.

**I18 · The room has no roster.** A phone's local member list contains itself and the ids whose public
messages it has accepted. The list is inferred per phone and is never announced, agreed, authoritative
or used to gate access.

**I19 · Presence expires through silence.** A phone that stops accepting messages from an id stops
listing it; no departure message is sent.

**I20 · No protocol lets one person remove or exclude another person from the room for other phones.**

**I21 · Blocking is local:** it drops the blocked person's messages and removes their id from this
phone's lists without affecting other phones.

## 5. Private chats

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: Private message, Alice's key, encrypted body, signature
    Note over B: Verify and record first contact locally
    Note over B: Accept or decline locally, send nothing
    B->>A: Reply, encrypted to Alice and signed by Bob
    Note over A: The reply is the only acknowledgement
```

**I22 · A private chat is defined by exactly two ids.** It has no chat id, seats, roster, invitation,
acceptance, revocation or other control frames; nothing on the wire names it. There is no group form.

**I23 · A private message is encrypted to its addressee and signed by its author.** Both are required.

**I24 · A private chat begins with the first private message.**

**I25 · Accepting a correspondent means not dropping their messages; declining means dropping them.**
Both decisions are local and silent.

**I26 · A reply is the only acknowledgement.** A first message and a reply may cross; each side stores
what it received without reconciliation.

**I27 · Revoking a private chat means blocking the correspondent.** No protocol state is torn down, the
conversation remains as history and no notification is sent.

**I28 · There are no delivery or read receipts in private chats or in the room.** No message causes a
frame whose only content is that another message was received or seen.

**I29 · Apart from a reply, seeing the person in range is the sender's only signal.** It proves neither
delivery nor reading.

**I30 · The room never becomes a private chat and a private chat never becomes the room.**

## 6. Confidentiality

**I31 · Private message bodies use hybrid key establishment:** ephemeral P-256 ECDH and ML-KEM-768
encapsulation feed AES-256-GCM. Breaking either component alone must not expose a body.

**I32 · The sender signs the complete envelope.** Signatures must resist a quantum adversary; the crypto
sub-document fixes the signature scheme.

**I33 · The identity key signs and never decrypts.** No message body is encrypted to or opened with it.

**I34 · Receive keys rotate by generation.** Each generation is signed by the recipient's identity key,
and each body is encrypted to one of those generations.

**I35 · A receive-key generation is retired and its private half erased as soon as messages encrypted to
it can no longer arrive.** The crypto sub-document fixes its cadence and retention window.

**I36 · Forward secrecy is bounded by the message lifetime.** Capturing a phone exposes previously
recorded ciphertext only where the corresponding receive key remains on it; erasing a generation
prevents later decryption of its recorded ciphertext on that phone.

**I37 · Encryption fails closed.** Without an authenticated receive-key generation, no clear-text or
unauthenticated fallback is sent and no unencrypted message is presented as private.

**I38 · A private message body is opaque to relays.** Relaying neither opens nor replaces it.

```mermaid
flowchart LR
    Identity["Identity key pair<br/>signs everything, opens nothing"]
    Gen["Receive key, generation N<br/>minted on a fixed cadence"]
    Body["Message body<br/>encrypted to generation N"]
    Keep["Retained while its messages<br/>can still arrive"]
    Gone["Private half erased<br/>this phone cannot decrypt that generation's recorded ciphertext"]

    Identity -->|"signs the announcement of"| Gen
    Gen -->|"encrypts and opens"| Body
    Gen -->|"retained"| Keep
    Keep -->|"generation expires"| Gone
```

## 7. Transit

**I39 · A phone relays messages it did not write within fixed hop, age and queue bounds.** A message
past those bounds is dropped.

**I40 · Delivery is best effort:** the protocol does not promise or confirm delivery and does not
automatically retry on the sender's behalf.

**I41 · There is no server, account or identity directory.** Every phone holds all the state it uses.

**I42 · Every retained collection has a fixed bound and an explicit eviction policy.** The sub-document
that owns the collection fixes both.

## 8. Testability

**I43 · Private key material is persisted only through one vault interface backed by Android Keystore.**

**I44 · Storage, radio, clock, randomness and the vault each sit behind one stateful interface consumed
by stateless rules.**

**I45 · Tests substitute those stateful implementations.** Every rule is testable at build time without
hardware.

**I46 · The build fails if a test suite runs no tests.**
