# Sidle architecture

| Field | Decision |
| --- | --- |
| System | Messaging between nearby phones, carried directly and through other phones over Bluetooth and Wi-Fi. |
| Root document | States the entity model, component model, arrival flow and private-chat sequences. |
| Sub-documents | Define mechanisms and exact values without contradicting this document. |
| Rule labels | `I1`–`I51`; stable citations. |
| Diagrams | Entity table, component chart, arrival flow, first private-chat sequence, second private-chat sequence. |

| Area | Owner |
| --- | --- |
| Wire grammar, hops, sizes, counts, cadences, windows | protocol sub-document |
| Signature scheme, key derivation, generation lifecycle values | cryptography sub-document |
| Collection bounds and eviction policies | storage sub-document |

## 1. Entity model

| Rule | Entity | Identity | Relations and constraints |
| --- | --- | --- | --- |
| **I1** | Person | `id = SHA-256(identity public key)`, 64 lowercase hexadecimal characters | Holds exactly one identity key pair; name and picture are derived from the id; no authority or directory. |
| **I2** | Identity key pair | Person id | Created once per installation; never rotated, replaced, transferred or recovered; a reinstall is a new Person with no succession. |
| **I3** | Contact | Person id | Public key learned by direct exchange or from a verified private message addressed to this phone; the id is recomputed from the key. |
| **I4** | Name and picture | Person id | Derived by pinned pure functions; never transmitted, claimed, stored, requested, approved or used as identity. |
| **I5** | First contact | Person id | First accepted message, where accepted means verified, fresh, unseen, not blocked and, for private, decrypted; a local transcript marker; grants no trust; never announced. |
| **I6** | Block | Person id | Local inbound flag; suppresses display and storage of new messages; blocking deletes neither the held key nor existing history; normal bound eviction may remove history but never a blocked contact's key; never changes relay queue admission, ordering, hop, age or eviction, and never changes another phone's state. |
| **I7** | Message | Message id | Author id, signed creation time, body and signature; unique id; no total order. |
| **I8** | Public message | Message id | Author id, creation time, body and signature; carries no author key; belongs to the room. |
| **I9** | Private message | Message id | Author id, author public key, author receive-key offer for the addressee, addressee id different from author id, generation id, creation time, ciphertext and signature. |
| **I10** | Room | Nil UUID `00000000-0000-0000-0000-000000000000` | One plaintext conversation; the id is a label; a phone displays or relays a public message only when it holds the author's key, so reach is a local rule and the body is unencrypted; no room key, name, authoritative roster, shared membership, join or leave. |
| **I11** | Private chat | Unordered pair of person ids | No chat id, seats, roster, invitation frame, acceptance frame, revocation frame or control frame; exactly two distinct persons; a third person cannot join. |
| **I12** | Receive-key generation | Recipient id and generation id | Offer containing the recipient id, generation id, P-256 public point, ML-KEM-768 encapsulation key, issue counter and validity window, all covered by the recipient identity signature; verified before storage; private halves held only in the vault and erased at the I29 deadline. |
| **I13** | Relay carrier | Carrier instance | Unsigned hop count, received time and queue position around an immutable signed message; message id and creation time are read only from the signed message. |

| From | Relation | To | Cardinality |
| --- | --- | --- | --- |
| Person | holds | Identity key pair | 1 to 1 |
| Person | derives | Name and picture | 1 to 1 |
| Person | holds | Contact | 1 to n |
| Person | has | First contact | 1 to n |
| Person | blocks | Person | 1 to n |
| Person | authors | Message | 1 to n |
| Public message | belongs to | Room | n to 1 |
| Private message | belongs to | Private chat | n to 1 |
| Private chat | pairs | Person and Person | exactly 2 distinct |
| Person | publishes | Receive-key generation | 1 to n |
| Private message | names | Receive-key generation | n to 1 |
| Relay carrier | carries | Message | 1 to 1 |

## 2. Component model

```mermaid
flowchart LR
    Radio["Radio<br/>stateful"]
    Discovery["Discovery<br/>stateful"]
    Rules["Rules<br/>pure"]
    Crypto["Crypto<br/>pure"]
    Vault["Vault<br/>stateful"]
    Contacts["Contact store<br/>stateful"]
    Transcript["Transcript<br/>stateful"]
    Queue["Relay queue<br/>stateful"]
    Clock["Clock<br/>stateful"]
    Random["Randomness<br/>stateful"]
    UI["UI<br/>projection"]

    Radio --> Rules
    Rules --> Discovery
    Discovery --> Radio
    Discovery --> Contacts
    Discovery --> Crypto
    Rules --> Vault
    Vault --> Crypto
    Rules --> Contacts
    Rules --> Transcript
    Rules --> Queue
    Rules --> Crypto
    Rules --> Clock
    Rules --> Random
    Random --> Vault
    Rules --> Radio
    Rules --> UI
```

| Rule | Component | Kind | Owns | Contract |
| --- | --- | --- | --- | --- |
| **I14** | Rules and UI | Pure | Protocol decisions and view projection | Rules map a snapshot and inputs to decisions and effects; UI renders the view model and makes no protocol decision. |
| **I15** | Radio | Stateful | Inbound and outbound bytes | Moves opaque bytes; performs no parsing or protocol decision. |
| **I16** | Discovery | Stateful | Direct key and offer exchange | Exchanges one bundle of full public key and every usable offer for the peer (I28) over the radio; a fresh offer is minted before the bundle when the stored one is not usable; is the only out-of-band bootstrap; every direct encounter refreshes stored offers; is not a directory. |
| **I17** | Vault | Stateful | Identity private key and generation private halves | Signs, decrypts and erases key material; never stores a plaintext transcript. |
| **I18** | Contact store | Stateful | Keys, offers, first-contact records and block flags | Bounded by the storage sub-document; eviction removes nonblocked contacts; a blocked contact and its key are retained outside the contact bound; the block set is bounded and a new block is refused when full; key provenance follows I3; contact eviction never clears a block. |
| **I19** | Transcript | Stateful | Messages and seen message ids | Stores bodies in plaintext; bounded and evicted by the storage sub-document; a block never deletes existing history. |
| **I20** | Relay queue | Stateful | Relay carriers | Bounded; owns queue admission and eviction; reads signed creation time and unsigned hop; eviction policy in the storage sub-document. |
| **I21** | Clock and randomness | Stateful | Time and random bytes | Supplies time with a bounded skew and bytes for keys, message ids and ephemeral secrets. |
| **I22** | Stateful seams | Contract | Radio, Discovery, Clock, randomness, Vault, Contact store, Transcript and Relay queue | Exactly one substitutable interface per capability; rules depend on interfaces, not implementations. |
| **I23** | Server, account and directory | Absent | No shared state | Every phone holds and evaluates the state it uses; no server endpoint or shared store exists. |
| **I24** | Build | Invariant | Test substitution | Every seam is substituted in tests; every observable rule behavior has a build-time test without hardware; a suite that runs no tests fails the build. |

### 2.1 Cryptographic contracts

| Rule | Contract | Requirement |
| --- | --- | --- |
| **I25** | Hybrid seal | Ephemeral P-256 ECDH and ML-KEM-768 encapsulation feed HKDF-SHA256, which keys AES-256-GCM; breaking either component alone must not expose a body. |
| **I26** | Signature | The author signs the complete signed envelope; signatures resist a quantum adversary; the cryptography sub-document fixes the scheme. |
| **I27** | Identity key | Signs; never decrypts; no message body is encrypted to or opened with it. |
| **I28** | Generation selection | An offer is usable when its signature verifies and the local clock, within the I21 skew bound, lies in its validity window; issue counters increase strictly per recipient at each mint. A sender encrypts to the usable offer with the highest counter held for the addressee; without one it fails closed, sends no plaintext or unauthenticated fallback, and waits for a direct encounter or a received private message addressed to this phone carrying a usable offer. |
| **I29** | Generation lifecycle | The recipient mints one generation at first run and more on the cryptography sub-document's cadence; minting precedes expiry so a running phone holds at least one in-window offer; it offers each until validity ends and erases its private halves after validity plus maximum message age plus maximum clock skew; maximum message age is at least the I35 lifetime; later ciphertext is dropped; concurrent generations are bounded and private halves are never erased early by count. |
| **I30** | Forward secrecy | After a generation is erased, ciphertext recorded away from the phone is no longer decryptable from that phone; a captured phone exposes every private half still present and its stored plaintext transcript, which are outside the claim. |
| **I31** | Metadata | Author ids are clear; private addressee ids are clear for routing; private bodies are encrypted and public bodies are plaintext; no metadata anonymity is claimed. |
| **I32** | Relay opacity | A relay never opens or replaces a private body. |

## 3. Arrival flow

```mermaid
flowchart TD
    In["Carrier received"] --> Form{"I33 form and size valid"}
    Form -->|"no"| Drop["I36 silent drop"]
    Form -->|"yes"| Kind{"I33 message kind"}
    Kind -->|"unknown"| Drop
    Kind -->|"private"| Carried{"I34 carried key hashes to author id"}
    Kind -->|"public"| Held{"I34 author key held"}
    Carried -->|"no"| Drop
    Held -->|"no"| Drop
    Carried -->|"yes"| Sig{"I35 signature verifies"}
    Held -->|"yes"| Sig
    Sig -->|"no"| Drop
    Sig -->|"yes"| Fresh{"I35 creation time in lifetime and skew"}
    Fresh -->|"no"| Drop
    Fresh -->|"yes"| Seen{"I42 message id unseen"}
    Seen -->|"no"| Drop
    Seen -->|"yes"| Classify{"I37 and I38 addressee"}
    Classify -->|"public"| PubRelay{"I39 relay and I40 hop"}
    PubRelay -->|"no"| PubBlock{"I39 author blocked"}
    PubRelay -->|"yes"| PubQueue{"I41 queue accepts"}
    PubQueue -->|"no"| PubBlock
    PubQueue -->|"yes"| PubEnqueue["Increment hop and enqueue carrier"]
    PubEnqueue --> PubBlock
    PubBlock -->|"yes"| Quiet["No store or display"]
    PubBlock -->|"no"| Show["Record first contact, store and show"]
    Classify -->|"private, this phone"| Self{"I38 author is another person"}
    Self -->|"no"| Drop
    Self -->|"yes"| CarriedOffer{"I12 and I45 carried offer verifies"}
    CarriedOffer -->|"no"| Drop
    CarriedOffer -->|"yes"| PrivateBlocked{"I39 addressee blocked"}
    PrivateBlocked -->|"yes"| Drop
    PrivateBlocked -->|"no"| Gen{"I38 generation private half held"}
    Gen -->|"no"| Drop
    Gen -->|"yes"| Decrypt{"I38 decryption succeeds"}
    Decrypt -->|"no"| Drop
    Decrypt -->|"yes"| Open["Learn key and offer, record first contact, store and show"]
    Classify -->|"private, other phone"| OtherRelay{"I39 relay and I40 hop"}
    OtherRelay -->|"no"| Carrier["No local store or display"]
    OtherRelay -->|"yes"| OtherQueue{"I41 queue accepts"}
    OtherQueue -->|"no"| Carrier
    OtherQueue -->|"yes"| OtherEnqueue["Increment hop and enqueue carrier"]
    OtherEnqueue --> Carrier
```

| Rule | Step | Pass | Fail |
| --- | --- | --- | --- |
| **I33** | Form and kind | Parse form and size, then read public or private kind; unknown kinds fail. | Silent drop. |
| **I34** | Author key | Private uses the carried key; public uses the held key; recompute the id from the key. | Silent drop; a carried key that does not hash to the author id fails, and an unknown public author is not displayed or relayed. |
| **I35** | Signature and age | The complete signed envelope verifies; the signed creation time is within the lifetime and clock-skew bound. | Silent drop; a relay outside the skew bound drops without diagnostic. |
| **I36** | Drop | No storage, display, relay, reply or diagnostic. | Not applicable. |
| **I37** | Public delivery | A held author key and valid signature allow storage, display and relay; the body is unencrypted, so reach is a local rule, not a cryptographic exclusion. | Silent drop. |
| **I38** | Private delivery | From another person and addressed to this phone, decrypts with the named generation's private half; not addressed relays only. | Silent drop when the author is this phone, the generation is absent or decryption fails; no plaintext fallback. |
| **I39** | Relay and block | Public and not-addressed private messages relay regardless of any local block; a blocked private message addressed to this phone is dropped after signature verification; blocking deletes neither history nor the held key. | Silent drop. |
| **I40** | Carrier | The author emits hop 0; a phone increments the hop once when it enqueues the carrier for relay, never on receipt alone or local delivery, and tests the bound before increment; it may change only unsigned carrier metadata and never signed content or the signature; age is now minus signed creation time. | Discard the carrier; local delivery proceeds per I37 and I41; the finite maximum in the protocol sub-document is local loop dampening, not a security boundary. |
| **I41** | Queue | A bounded queue accepts a carrier; a full queue discards that carrier only. | Public local delivery continues; a not-addressed private carrier ends with no local store or display. |
| **I42** | Duplicate | An unseen message id is recorded before delivery or relay; a phone records its own ids at send; seen ids are transport metadata, not stored messages. | No repeat display or relay; the dedupe window covers the maximum message age. |
| **I43** | Delivery | Best effort; no delivery confirmation, automatic retry or order guarantee. | Not applicable. |

## 4. Private-chat sequences

### 4.1 First private contact

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: direct exchange: full public key and signed usable offers
    B->>A: direct exchange: full public key and signed usable offers
    Note over A: verifies Bob's key and offer, then holds the newest usable offer
    A->>B: private message: author id, addressee id, creation time, author key, author offer, generation id, ciphertext, signature
    Note over B: verifies key hash, offer signature, signature, age and id, then decrypts and records first contact
    B->>A: reply: author id, addressee id, creation time, author key, author offer, generation id, ciphertext, signature
    Note over A: verifies and stores the reply, which is the only acknowledgement
```

### 4.2 Two-way private chat

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    Note over A,B: after the 4.1 direct exchange, each holds the other's key and newest usable offer (I28)
    A->>B: private message: author id, addressee id, creation time, author key, author offer, generation id, ciphertext, signature
    B->>A: private message before receiving Alice's: author id, addressee id, creation time, author key, author offer, generation id, ciphertext, signature
    Note over A: verifies, applies block, then if not blocked decrypts, learns key and offer, stores and shows
    Note over B: verifies, applies block, then if not blocked decrypts, learns key and offer, stores and shows
    A->>B: reply encrypted to the newest usable offer held
    B->>A: reply encrypted to the newest usable offer held
    Note over A,B: messages cross, each stores what arrived, no ordering or reconciliation
```

| Rule | Exchange | Sender | Receiver |
| --- | --- | --- | --- |
| **I44** | Direct exchange | Sends one bundle of full public key and every usable offer for the peer (I28); each offer is verified against that key; proximity is the only authentication, so a substituted key yields a different Person, not impersonation. | A carried offer whose recipient id does not hash to the carried key fails and creates no Contact; otherwise stores the Contact subject to I18 and discards offers failing I12; a Contact without a usable offer cannot be sent to. |
| **I45** | Private message | Carries the author's key and newest offer for the addressee (I28) in every private message; the first additionally requires the addressee's newest offer. | An addressed receiver verifies key hash, offer signature, signature and age on every message; applies block; a blocked message is dropped; otherwise decrypts, stores the key and offer subject to I18, and records first contact only on the first accepted message. |
| **I46** | Chat start | On a successful first send, creates the private chat locally; no handshake or acceptance frame. | Creates the private chat once from the first accepted private message received from that person; later messages are ordinary. |
| **I47** | Reply | Encrypts to the newest offer (I28) held for the addressee, including the carried offer when it is still newest; the reply is the only acknowledgement. | Stores the reply; with no usable offer there is no message or reply until a direct encounter or a received private message addressed to this phone carries a usable offer. |
| **I48** | Crossed messages | Both send before receiving; each stores what arrived and replies. | No reconciliation, ordering or turn-taking; replies may cross. |
| **I49** | Local decision | Accepting means not blocking; declining is blocking after receipt; revoking means blocking; outbound is unchanged. | No control frame is sent; history and keys remain; messages dropped while blocked are lost; clearing the flag affects only future messages. |
| **I50** | Separation | The room and a private chat never convert; no invitation, room membership frame or group form exists. | A third person never joins a private chat. |
| **I51** | Presence | The local room member list is the phone itself plus ids whose public messages it accepted, minus blocked ids. | Silence expiry, with its window in the protocol sub-document; no announcement, authoritative roster or access gate. |
