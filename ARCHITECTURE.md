# Sidle architecture

Sidle is an offline messenger for nearby phones. Phones communicate directly over Bluetooth and Wi-Fi and can forward messages through other phones. There is no server, account system, identity directory or central membership service.

This document defines the intended information model, security decisions, component boundaries and message behavior. Wire formats, cryptographic algorithm selections, numeric limits and storage schemas belong to lower-level design specifications.

## 1. Information model

### 1.1 Concepts

```mermaid
flowchart LR
    Person["Person"]
    Room["Room"]
    Chat["Private conversation"]
    Public["Public message"]
    Private["Private message"]
    Carrier["Carrier"]

    Person -->|"authors"| Public
    Person -->|"authors"| Private
    Person -->|"one of exactly two participants"| Chat
    Room -->|"contains"| Public
    Chat -->|"contains"| Private
    Carrier -->|"transports"| Public
    Carrier -->|"transports"| Private
```

| Concept | Definition | Identification |
| --- | --- | --- |
| Person | The long-lived identity created by one installation of Sidle. | A cryptographic hash of the public identity key. |
| Room | The single public conversation present on every phone. | A well-known identifier shared by every phone. |
| Private conversation | The private messages exchanged by exactly two People. | No independent identifier; each phone associates it with the other Person. |
| Public message | A signed, unencrypted message in the Room. | A unique identifier assigned by its author. |
| Private message | A signed message encrypted for exactly one addressee. | A unique identifier assigned by its author. |
| Carrier | A message together with its unsigned forwarding metadata while in transit. | The identifier of the message being carried. |

Every message identifies its author and signing time and carries a signature over its signed content. A Private message also identifies its addressee. Honest relaying changes only a Carrier's unsigned forwarding metadata. Any alteration of signed content fails verification.

### 1.2 Local records

| Record | Content | Purpose |
| --- | --- | --- |
| Known Person | A verified public identity key and the Person's usable receiving-key announcements. | Authenticates messages and enables private sending. |
| First contact | The Person identifier and the first accepted message received from that Person. | Distinguishes a new correspondent from an established one. |
| Block | The owner's local refusal of a Person. | Suppresses new local content and presence from that Person. |

A Known Person is created from a verified direct key exchange or a verified Private message. First contact and Block are derived or set locally and are never announced on the wire. Blocking retains the Known Person and existing conversation history. Unblocking affects only future arrivals; messages discarded while blocked are not recovered.

## 2. Identity and key material

### 2.1 Identity and presentation

A Person's identifier is derived from its public identity key, so anyone holding that key can verify the identifier without an authority or directory. Shortened identifiers are presentation only.

The identity key pair is created once for an installation. It is not rotated, recovered, transferred or replaced. Reinstalling Sidle creates a new Person with a new identifier; no succession or recovery protocol connects it to the previous Person.

A Person's display name and picture are deterministic functions of the Person identifier. Every phone derives them locally using fixed functions with pinned test vectors. Names and pictures are never transmitted, requested, approved or fetched from peers, and no name or picture history is exchanged.

Direct encounters exchange public identity keys and signed receiving-key announcements. A Private message also carries its author's public identity key and receiving-key announcement so that the recipient can authenticate the author and reply. A Public message carries no author public key; it can be accepted only when the phone already holds that key.

### 2.2 Key use

| Key pair | Lifetime | Function |
| --- | --- | --- |
| Identity | Long-lived; one pair for the life of a Person. | Signs messages and receiving-key announcements; never opens message bodies. |
| Receiving | Rotating generations; the private half is erased when messages sealed to it can no longer arrive. | The public half seals Private message bodies; the private half opens them. |

Each receiving-key announcement is signed by the owner's identity key. A sender uses an authenticated, currently usable announcement for the addressee. If none is available, private sending fails closed: no plaintext or unauthenticated fallback is sent.

Private messages use hybrid classical and post-quantum key establishment. Message signatures and receiving-key announcements require post-quantum authenticity. The cryptographic specification defines the mechanisms that satisfy these requirements.

## 3. Public room

There is one Room on every phone. It has no name or room key and is never created, joined or left. Its identifier is a shared label, not a key or the hash of a key. The architecture defines no additional rooms, room invitations or membership-control messages.

Public messages are signed plaintext. One message serves the Room rather than a separate encrypted copy being created for each recipient. Any phone that carries a Public message can read its body.

The Room has no roster. A phone's local presence view contains itself and the authors of recently accepted, unblocked Public messages. Presence expires through silence and is recomputed locally; it is never announced, authoritative or used to control access.

Blocking removes a Person from the local presence view and suppresses that Person's new Public messages locally. It does not remove the Person from the Room or affect any other phone's view.

## 4. Private conversations

A Private conversation contains exactly two distinct People. It has no independent wire identifier, roster, invitations, acceptance or revocation frames, or group form. The protocol provides no way to add a third Person or grant it access.

A Private conversation begins with the first Private message. Accepting a correspondent means continuing to accept that Person's messages; declining or revoking a conversation means blocking the Person. These decisions are local and silent, and existing history is retained.

There are no delivery or read receipts. A reply is the only acknowledgement. Messages may cross in transit; each phone stores accepted messages independently and applies no global ordering or reconciliation protocol. The Room and a Private conversation never convert into one another.

### 4.1 First contact

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: Direct exchange: public identity key and signed receiving-key announcements
    B->>A: Direct exchange: public identity key and signed receiving-key announcements
    Note over A: Verify Bob's key material and select a usable receiving key
    A->>B: Private message sealed to Bob and signed by Alice, including Alice's key material
    Note over B: Verify the author, signature, freshness and identifier; apply local policy and decrypt
    Note over B: Store and display the accepted message; record first contact locally
    B->>A: Reply sealed to Alice and signed by Bob
    Note over A: The reply is the only acknowledgement
```

### 4.2 Established conversation

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    Note over A,B: Each phone holds the other's public identity key and usable receiving-key announcements
    A->>B: Message sealed to Bob and signed by Alice
    B->>A: Independent message sealed to Alice and signed by Bob, sent before Alice's message arrives
    Note over A,B: Verify, decrypt and store each accepted message independently
    A->>B: Reply sealed to Bob's latest usable receiving key held by Alice
    B->>A: Reply sealed to Alice's latest usable receiving key held by Bob
    Note over A,B: Replies may cross; no receipt, global ordering or reconciliation is introduced
```

| Situation | Behavior |
| --- | --- |
| First send | Requires the addressee's verified public identity key and an authenticated, usable receiving-key announcement. No handshake or acceptance frame precedes the message. |
| First receipt | Creates the local conversation only after validation, local policy and decryption succeed. First contact is recorded locally. |
| Reply | Uses an authenticated, usable receiving key for the addressee and is the only acknowledgement. |
| Missing receiving key | Sends nothing and never downgrades to plaintext. |
| Decline or revoke | Blocks the Person locally without a notification; existing keys and history remain. |
| Crossed messages | Stores each accepted message independently; no ordering or reconciliation is applied. |

## 5. Carrier handling

### 5.1 Validation and routing

```mermaid
flowchart TD
    Receive["Carrier received"] --> Valid{"Form, author key, signature, freshness and uniqueness checks pass"}
    Valid -->|"no"| Drop["Discard silently"]
    Valid -->|"yes"| Route{"Message destination"}
    Route -->|"Room"| Public["Apply local visibility; store, display and update presence when accepted"]
    Route -->|"this phone"| Private{"Local policy and decryption succeed"}
    Route -->|"another phone"| Other["No message-history storage; retain only in the relay queue when admitted"]
    Public --> Relay{"Forwarding bounds and queue admission permit relay"}
    Other --> Relay
    Private -->|"no"| Drop
    Private -->|"yes"| Store["Learn verified author key material; store and display"]
    Store --> End["Done"]
    Relay -->|"yes"| Forward["Update only unsigned forwarding metadata and forward"]
    Relay -->|"no"| End
    Forward --> End
```

| Check | Requirement | Result if not met |
| --- | --- | --- |
| Form | The Carrier is complete, within its limits and of a known message kind. | Discard silently. |
| Author key | A Public message uses a key already held locally; a Private message carries a key that hashes to the claimed author identifier. | Discard silently. |
| Signature | The signature verifies under the author's public identity key and covers the complete signed message. | Discard silently. |
| Freshness | The signing time is within the message lifetime and permitted clock-skew window. | Discard silently. |
| Repetition | The message identifier is not in the retained processed-identifier set. | No repeated storage, display or forwarding while that identifier remains recorded. |

| Destination | Local handling | Relay handling |
| --- | --- | --- |
| Room | If the author is not blocked, store and display the message and update local presence. A blocked author produces no new local content or presence. | Valid messages remain eligible within forwarding bounds, including when the author is blocked locally. |
| This phone | If the author is not blocked, open the body with the named receiving-key generation, learn the author's verified key material, and store and display the message. Failure at any step discards the message. | Not eligible. |
| Another phone | Do not decrypt, display or add the body to message history. The sealed Carrier may be retained only in the bounded relay queue. | Eligible within forwarding bounds; local blocking does not censor traffic for the addressee. |

Duplicate suppression lasts only while an identifier remains in the bounded processed set. Verification precedes content storage, display, acknowledgement and relaying. A rejected Carrier produces no reply, receipt, diagnostic frame or automatic retry.

### 5.2 Forwarding and retention

Forwarding is best effort and bounded by hop count, message age and queue capacity. A relay without the corresponding private receiving key cannot decrypt a Private message body. Honest relaying changes only unsigned forwarding metadata; altered signed content fails verification. A Carrier that exceeds a forwarding bound or is not admitted to the queue is discarded.

Every retained collection, including contact state, message history, seen identifiers and relay queues, has a fixed bound and an explicit eviction policy. No collection grows without a limit.

## 6. Components

```mermaid
flowchart LR
    UI["User interface"] --> Rules["Protocol rules"]
    Radio["Radio"] --> Rules
    Discovery["Discovery"] --> Rules
    Clock["Clock"] --> Rules
    Randomness["Randomness"] --> Rules
    Rules --> Radio
    Rules --> Discovery
    Rules --> Crypto["Cryptographic functions"]
    Rules --> Vault["Vault"]
    Rules --> Contacts["Contact state"]
    Rules --> Messages["Message state"]
    Rules --> Queue["Relay queue"]
    Rules --> View["View projection"]
    Vault --> Crypto
    Randomness --> Vault
    View --> UI
```

| Component | Responsibility | Boundary |
| --- | --- | --- |
| Protocol rules | Validate messages, apply local policy, select destinations and produce effects. | Pure |
| Cryptographic functions | Hash identifiers, sign and verify, derive message keys, and seal and open bodies. | Pure |
| View projection | Derive names and pictures and project messages and presence into a display model. | Pure |
| Radio | Send and receive opaque Carriers over available local transports. | Adapter |
| Discovery | Exchange public identity keys and receiving-key announcements during direct encounters. | Adapter |
| Vault | Retain private key material, perform private-key operations and erase retired receiving keys. | Adapter |
| Contact state | Retain Known People, receiving-key announcements, first-contact markers and Blocks. | Adapter |
| Message state | Retain accepted messages and processed message identifiers. | Adapter |
| Relay queue | Admit, retain, evict and release Carriers awaiting forwarding. | Adapter |
| Clock | Supply current time for freshness, presence and key-retention decisions. | Adapter |
| Randomness | Supply random values for identifiers, keys and ephemeral secrets. | Adapter |
| User interface | Render the display model and submit user intent without making protocol decisions. | Adapter |

Pure components have no dependency on Android, physical radios or persistent storage. Every external or persistent capability is accessed through a replaceable interface. Protocol behavior is testable without hardware by substituting radio, storage, clock, randomness and vault implementations.

## 7. Guarantees and limits

| Property | Guarantee | Limit |
| --- | --- | --- |
| Authorship and integrity | A message accepted for storage, display or forwarding has a valid signature under the public identity key that hashes to the claimed author identifier. Altered signed content fails verification. | A signature proves control of that key, not a real-world identity or who originally composed copied words. |
| Public readability | Public messages are authentic and readable by recipients and relays. | The Room provides no confidentiality. |
| Private confidentiality | A sealed body requires the addressee's corresponding private receiving key; a relay without that key cannot decrypt it. | Author, addressee, timing and forwarding metadata remain visible. |
| Forward secrecy | Erasing a receiving-key generation prevents later decryption of its recorded ciphertext using that phone's key material. | Capture still exposes retained plaintext history and ciphertext whose receiving keys remain available. |
| Delivery | Phones make bounded direct and store-and-forward attempts. | Delivery, ordering and receipt are not guaranteed or reported by protocol frames. |
| Presence | Each phone derives a local, expiring view from accepted Public messages. | Presence is not an authoritative roster or proof of delivery, reading or continued availability. |
| Recovery | The installation retains its identity while its identity key remains available. | Loss of the installation or identity key permanently loses that Person; there is no recovery or succession. |
| Resource use | Retained collections and forwarding work are bounded and evict by policy. | Bounds permit degradation and eviction rather than unlimited retention or delivery effort. |
