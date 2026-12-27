# Sidle architecture

Sidle is a messaging system for nearby phones. Messages travel directly over Bluetooth and Wi-Fi, or through other phones, without a server, account, directory or shared membership. This document defines the entity model, component model, arrival flow and private-chat sequences; mechanisms and exact values belong to the protocol, cryptography and storage sub-documents.

## 1. Entity model

```mermaid
erDiagram
    PERSON ||--|| IDENTITY_KEY : has
    PERSON ||--|| PROFILE : derives
    PERSON ||--o{ CONTACT : holds
    PERSON ||--o{ FIRST_CONTACT : has
    PERSON ||--o{ BLOCK : places
    PERSON ||--o{ RECEIVE_KEY_BUNDLE : holds
    PERSON ||--o{ PUBLIC_MESSAGE : authors
    PERSON ||--o{ PRIVATE_MESSAGE : authors
    PERSON }o--o{ PRIVATE_CHAT : pairs
    ROOM ||--o{ PUBLIC_MESSAGE : contains
    PRIVATE_CHAT ||--o{ PRIVATE_MESSAGE : contains
    PRIVATE_MESSAGE ||--o{ RECEIVE_KEY_BUNDLE : names
    RELAY_CARRIER ||--o| PUBLIC_MESSAGE : carries
    RELAY_CARRIER ||--o| PRIVATE_MESSAGE : carries
```

| Entity | What it is | Identity |
| --- | --- | --- |
| Person | One installation | `id = SHA-256(identity public key)`, 64 lowercase hexadecimal characters |
| Identity key | Signing key | One per Person; created once; never rotated, replaced, transferred or recovered |
| Profile | Name and picture | Derived locally from the Person id; never transmitted or stored |
| Contact | Known Person key and bundles | Person id; key learned by direct exchange or a verified private message |
| First contact | Local marker for the first accepted message | Person id; local only; grants no trust |
| Block | Local inbound flag | Person id; suppresses new messages; keeps the key and existing history |
| Room | The public conversation | Nil UUID `00000000-0000-0000-0000-000000000000` |
| Public message | Signed message in the Room | Message id; author id, signed time, body and signature; no author key |
| Private message | Signed message between two People | Message id; author key, author bundle, addressee id, bundle id, signed time, ciphertext and signature |
| Private chat | Unordered pair of two distinct People | No id, roster, seats, invitation, acceptance or control frame |
| Receive key bundle | Signed bundle of a Person's receive-key public material | Recipient id, bundle id, P-256 point, ML-KEM-768 public key, counter and validity window; signed by the recipient's identity key |
| Relay carrier | Transport wrapper around a signed message | Unsigned hop, received time and queue position; message id and time come from the signed message |

| From | Relation | To | Cardinality |
| --- | --- | --- | --- |
| Person | holds | Identity key | 1 to 1 |
| Person | derives | Profile | 1 to 1 |
| Person | holds | Contact | 1 to n |
| Person | has | First contact | 1 to n |
| Person | places | Block | 1 to n |
| Person | holds | Receive key bundle | 1 to n |
| Person | authors | Public message | 1 to n |
| Person | authors | Private message | 1 to n |
| Room | contains | Public message | 1 to n |
| Private chat | contains | Private message | 1 to n |
| Private chat | pairs | Person and Person | exactly 2 distinct |
| Private message | names | Receive key bundle | n to 1 |
| Relay carrier | carries | Public or private message | 1 to 1 |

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

| Component | Kind | Owns | Contract |
| --- | --- | --- | --- |
| Rules and UI | Pure | Protocol decisions and view projection | Rules map a snapshot and inputs to decisions and effects; UI renders the view model without protocol decisions |
| Radio | Stateful | Inbound and outbound bytes | Moves opaque bytes; no parsing or protocol decision |
| Discovery | Stateful | Direct key and bundle exchange | Sends the full public key and every usable receive key bundle for the peer; refreshes bundles on every encounter; only bootstrap; not a directory |
| Vault | Stateful | Identity private key and receive-key private halves | Signs, decrypts and erases key material; never stores a plaintext transcript |
| Contact store | Stateful | Keys, bundles, first contact and block flags | Bounded; evicts nonblocked contacts; retains blocked contacts and keys; never clears a block |
| Transcript | Stateful | Messages and seen message ids | Stores bodies in plaintext; bounded; a block never deletes existing history |
| Relay queue | Stateful | Relay carriers | Bounded; owns admission and eviction; reads signed time and unsigned hop |
| Clock and randomness | Stateful | Time and random bytes | Time with bounded skew; bytes for keys, message ids and ephemeral secrets |
| Stateful seams | Contract | Radio, Discovery, Clock, randomness, Vault, Contact store, Transcript, Relay queue | One substitutable interface per capability; rules depend on interfaces |
| Build | Invariant | Test substitution | Every seam substituted; every observable rule behavior tested without hardware; a zero-test suite fails the build |

### 2.1 Cryptographic contracts

| Contract | Requirement |
| --- | --- |
| Hybrid seal | Ephemeral P-256 ECDH and ML-KEM-768 encapsulation feed HKDF-SHA256, which keys AES-256-GCM; breaking either component alone must not expose a body |
| Signature | The author signs the complete signed envelope; signatures resist a quantum adversary; the cryptography sub-document fixes the scheme |
| Identity key | Signs; never decrypts; no message body is encrypted to or opened with it |
| Bundle selection | Usable when its signature verifies and local time, within the clock-skew bound, lies in its validity window; sender uses the usable bundle with the highest counter held for the addressee; without one it sends nothing |
| Bundle lifecycle | One bundle at first run, then rotation on the cryptography cadence; private halves erased after validity, maximum message age and clock skew; concurrent bundles bounded; no early erase by count |
| Forward secrecy | After a bundle is erased, ciphertext recorded away from the phone is no longer decryptable from that phone; a captured phone and its plaintext transcript are outside the claim |
| Metadata | Author ids are clear; private addressee ids are clear for routing; private bodies are encrypted and public bodies are plaintext; no metadata anonymity |
| Relay opacity | A relay never opens or replaces a private body |

## 3. Arrival flow

```mermaid
flowchart TD
    In["Carrier received"] --> Form{"form and size valid"}
    Form -->|"no"| Drop["silent drop"]
    Form -->|"yes"| Kind{"message kind"}
    Kind -->|"unknown"| Drop
    Kind -->|"private"| Carried{"carried key hashes to author id"}
    Kind -->|"public"| Held{"author key held"}
    Carried -->|"no"| Drop
    Held -->|"no"| Drop
    Carried -->|"yes"| Sig{"signature verifies"}
    Held -->|"yes"| Sig
    Sig -->|"no"| Drop
    Sig -->|"yes"| Fresh{"time within lifetime and skew"}
    Fresh -->|"no"| Drop
    Fresh -->|"yes"| Seen{"message id unseen"}
    Seen -->|"no"| Drop
    Seen -->|"yes"| Classify{"kind and addressee"}
    Classify -->|"public"| PubRelay{"relay and hop allowed"}
    PubRelay -->|"no"| PubBlock{"author blocked"}
    PubRelay -->|"yes"| PubQueue{"queue accepts"}
    PubQueue -->|"no"| PubBlock
    PubQueue -->|"yes"| PubEnqueue["increment hop and enqueue"]
    PubEnqueue --> PubBlock
    PubBlock -->|"yes"| Quiet["no store or display"]
    PubBlock -->|"no"| Show["record first contact, store and show"]
    Classify -->|"private, this phone"| Self{"author is another person"}
    Self -->|"no"| Drop
    Self -->|"yes"| CarriedBundle{"carried bundle verifies"}
    CarriedBundle -->|"no"| Drop
    CarriedBundle -->|"yes"| PrivateBlocked{"addressee blocked"}
    PrivateBlocked -->|"yes"| Drop
    PrivateBlocked -->|"no"| Gen{"named bundle key held"}
    Gen -->|"no"| Drop
    Gen -->|"yes"| Decrypt{"decryption succeeds"}
    Decrypt -->|"no"| Drop
    Decrypt -->|"yes"| Open["learn key and bundle, record first contact, store and show"]
    Classify -->|"private, other phone"| OtherRelay{"relay and hop allowed"}
    OtherRelay -->|"no"| Carrier["no local store or display"]
    OtherRelay -->|"yes"| OtherQueue{"queue accepts"}
    OtherQueue -->|"no"| Carrier
    OtherQueue -->|"yes"| OtherEnqueue["increment hop and enqueue"]
    OtherEnqueue --> Carrier
```

| Step | Pass | Fail |
| --- | --- | --- |
| Form and kind | Parse form and size, then public or private kind | Silent drop |
| Author key | Private uses the carried key; public uses the held key; recompute the id | Silent drop; an unknown public author is not displayed or relayed |
| Signature and age | The complete signed envelope verifies; signed time is within lifetime and clock skew | Silent drop |
| Drop | No storage, display, relay, reply or diagnostic | Not applicable |
| Public delivery | Held key and valid signature allow storage, display and relay; body is plaintext; reach is a local rule | Silent drop |
| Private delivery | From another Person, addressed to this phone, decrypts with the named bundle | Silent drop for self, absent bundle or failed decryption; no plaintext fallback |
| Relay and block | Public and not-addressed private messages relay regardless of block; blocked addressed private messages drop after signature | Silent drop |
| Carrier | Author emits hop 0; a phone increments once when enqueueing for relay, tests the bound first, and changes only unsigned metadata; age is signed time to now | Discard the carrier; local delivery still follows the delivery rules |
| Queue | A bounded queue accepts a carrier; a full queue discards that carrier only | Public local delivery continues; a not-addressed private carrier ends |
| Duplicate | An unseen id is recorded before delivery or relay; own ids are recorded at send; seen ids are transport metadata | No repeat display or relay |
| Delivery | Best effort | No confirmation, automatic retry or order guarantee |

## 4. Private-chat sequences

### 4.1 First private contact

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: direct exchange: full public key and signed usable receive key bundles
    B->>A: direct exchange: full public key and signed usable receive key bundles
    Note over A: verifies Bob's key and bundle, then holds the newest usable bundle
    A->>B: private message: author id, addressee id, creation time, author key, author bundle, bundle id, ciphertext, signature
    Note over B: verifies key hash, bundle signature, signature, age and id, then decrypts and records first contact
    B->>A: reply: author id, addressee id, creation time, author key, author bundle, bundle id, ciphertext, signature
    Note over A: verifies and stores the reply, which is the only acknowledgement
```

### 4.2 Two-way private chat

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    Note over A,B: after the 4.1 direct exchange, each holds the other's key and newest usable bundle
    A->>B: private message: author id, addressee id, creation time, author key, author bundle, bundle id, ciphertext, signature
    B->>A: private message before receiving Alice's: author id, addressee id, creation time, author key, author bundle, bundle id, ciphertext, signature
    Note over A: verifies, applies block, then if not blocked decrypts, learns key and bundle, stores and shows
    Note over B: verifies, applies block, then if not blocked decrypts, learns key and bundle, stores and shows
    A->>B: reply encrypted to the newest usable bundle held
    B->>A: reply encrypted to the newest usable bundle held
    Note over A,B: messages cross, each stores what arrived, no ordering or reconciliation
```

| Exchange | Sender | Receiver |
| --- | --- | --- |
| Direct exchange | Sends the full public key and every usable receive key bundle for the peer; each bundle is verified against that key; proximity is the only authentication, so a substituted key yields a different Person | A carried bundle whose recipient id does not hash to the carried key creates no Contact; otherwise stores the Contact subject to the contact bound and discards bundles failing verification; no usable bundle means no send |
| Private message | Carries the author key and newest receive key bundle for the addressee; the first message also needs the addressee's newest bundle | Verifies key hash, bundle signature, signature and age; applies block; a blocked message drops; otherwise decrypts, stores the key and bundle, and records first contact on the first accepted message |
| Chat start | Creates the private chat on a successful first send; no handshake or acceptance frame | Creates the private chat once from the first accepted private message received from that Person |
| Reply | Encrypts to the newest bundle held for the addressee, including the carried bundle when it is newest; the reply is the only acknowledgement | Stores the reply; without a usable bundle there is no message or reply until a direct exchange or a received addressed private message carries one |
| Crossed messages | Both send before receiving; each stores what arrived and replies; no reconciliation, ordering or turn-taking | Replies may cross |
| Local decision | Not blocking leaves the chat open; declining or revoking is blocking after receipt; outbound is unchanged | No control frame; history and keys remain; messages dropped while blocked are lost; clearing the flag affects only future messages |
| Separation | The Room and a private chat never convert; no invitation, room membership frame or group form exists | A third Person never joins a private chat |
| Presence | The local Room member list is the phone plus ids whose public messages it accepted, minus blocked ids | Silence expiry, with its window in the protocol sub-document; no announcement, authoritative roster or access gate |
