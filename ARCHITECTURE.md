# Sidle architecture

Sidle is a messaging system for nearby phones. Devices communicate directly over Bluetooth and Wi-Fi and forward messages for each other. There is no server, no account system and no directory service.

Message formats, key sizes, intervals and cryptographic primitives are specified in the protocol, cryptography and storage documents.

## 1. Data model

### 1.1 Objects

```mermaid
erDiagram
    PERSON ||--o{ PUBLIC_MESSAGE : authors
    PERSON ||--o{ PRIVATE_MESSAGE : authors
    PERSON }o--o{ PRIVATE_CHAT : joins
    ROOM ||--o{ PUBLIC_MESSAGE : contains
    PRIVATE_CHAT ||--o{ PRIVATE_MESSAGE : contains
    CARRIER ||--o| PUBLIC_MESSAGE : carries
    CARRIER ||--o| PRIVATE_MESSAGE : carries
```

| Object | Definition | Identifier |
| --- | --- | --- |
| Person | An installation of Sidle on one phone. | A hash of its signing key. |
| Room | The single public conversation shared by all phones. | A fixed identifier common to every phone. |
| Private chat | A conversation between exactly two People. | The two participants. |
| Public message | A signed message readable by any phone. | An identifier chosen by its author. |
| Private message | A signed message readable only by its addressee. | An identifier chosen by its author. |
| Carrier | A message in transit. | The message it carries. |

| From | Relation | To | Cardinality |
| --- | --- | --- | --- |
| Person | authors | Public message | 1 to n |
| Person | authors | Private message | 1 to n |
| Room | contains | Public message | 1 to n |
| Private chat | joins | Person | exactly 2 |
| Private chat | contains | Private message | 1 to n |
| Carrier | carries | Public or private message | 1 to 1 |

A message carries its author, its signing time and a signature. A private message also carries its addressee and its author's public key. A carrier adds forwarding fields, which are not signed.

The Room has no roster. Presence is derived from unexpired public messages.

### 1.2 Key material

| Key | Holder | Function |
| --- | --- | --- |
| Signing key, private | Owner | Signs outgoing messages. |
| Signing key, public | Any phone that holds it | Verifies the author of a message. |
| Receiving key, public | Phones that have exchanged keys with the owner | Seals private bodies to the owner. |
| Receiving key, private | Owner | Opens bodies sealed to the owner. |

The signing key identifies a Person and is not used for key agreement. A receiving key is published to phones that exchange keys with its owner and is replaced at a fixed interval. The retired private half is erased once no carrier sealed to it can still be valid.

### 1.3 Local records

| Record | Content | Effect |
| --- | --- | --- |
| Contact | Keys learned for one Person. | Nothing from that Person is displayed until a Contact exists. |
| Block | The owner's refusal of a Person. | Carriers from that Person are discarded without storage, display, forwarding or acknowledgement. |
| Hide | The owner's decision not to display a Person in a room. | Messages are stored normally and omitted from the view. |

A Contact is created when a key is first learned. Block and Hide are local records; neither is transmitted.

## 2. Components

```mermaid
flowchart LR
    Radio["Radio"] --> Rules["Rules"]
    Discovery["Discovery"] --> Rules
    Clock["Clock"] --> Rules
    Random["Randomness"] --> Rules
    Rules --> Radio
    Rules --> Discovery
    Rules --> Vault["Vault"]
    Rules --> Contacts["Contacts"]
    Rules --> Transcript["Transcript"]
    Rules --> Queue["Queue"]
    Rules --> Screen["Screen"]
```

| Component | Pure | Responsibility |
| --- | --- | --- |
| Rules | yes | Evaluates carriers, applies policy and produces the view. |
| Screen | yes | Renders the view. |
| Radio | no | Transfers bytes. |
| Discovery | no | Exchanges keys with phones in range. |
| Vault | no | Signs, opens and erases key material. |
| Contacts | no | Stores People, their keys and the owner's decisions. |
| Transcript | no | Stores messages and display state. |
| Queue | no | Stores carriers awaiting forwarding. |
| Clock | no | Supplies time. |
| Randomness | no | Supplies random values. |

Each component is accessed through an interface that can be replaced. The core runs and is tested without radio, clock or key material.

## 3. Guarantees

| Property | Provided | Not provided |
| --- | --- | --- |
| Authorship | Every stored message is signed by the Person named as its author. | That the author's statements are true. |
| Confidentiality | A private body can be opened only by its addressee. | Protection of the author's own copy. |
| Forward secrecy | A recorded carrier cannot be reopened from a phone once the keys it was sealed to have been erased. | Protection of a phone captured while its keys are in use. |
| Metadata | Author, signing time and, for a private message, addressee are readable so that carriers can be routed. | Anonymity of communication partners. |
| Relaying | A relay cannot read or alter a private body. | Delivery, since a relay may discard a carrier. |
| Membership | A private chat contains exactly the two People that exchanged keys. | Moderation, removal, rosters, or the addition of a third participant. |

## 4. Carrier handling

```mermaid
flowchart TD
    A["Carrier received"] --> B{"Complete and of a known kind"}
    B -- "no" --> X["Discard"]
    B -- "yes" --> C{"Signature verifies under the author's key"}
    C -- "no" --> X
    C -- "yes" --> D{"Signing time is valid"}
    D -- "no" --> X
    D -- "yes" --> E{"Identifier is new"}
    E -- "no" --> X
    E -- "yes" --> F{"Addressed to another phone"}
    F -- "yes" --> G{"Forwarding budget and queue space"}
    G -- "yes" --> H["Queue for forwarding"]
    G -- "no" --> Z["No further action"]
    F -- "no" --> I{"Author blocked"}
    I -- "yes" --> X
    I -- "no" --> J["Store and display"]
    J --> K{"Public message"}
    K -- "yes" --> G
    K -- "no" --> Z
```

| Check | Condition | Result if not met |
| --- | --- | --- |
| Form | The carrier is complete and of a known kind. | Discard. |
| Authorship | The signature verifies under the author's key, held or carried. | Discard. |
| Freshness | The signing time is within its validity period and near the local clock. | Discard. |
| Repetition | The identifier has not been processed. | Discard. |
| Block | The author is not blocked. | Discard; the Contact and existing history are retained. |

A carrier that passes all checks is delivered if it is public or addressed to this phone, and forwarded if it is public or addressed to another phone. A public message is both delivered and forwarded. Forwarding modifies only forwarding fields, which the author's signature does not cover. A discarded carrier produces no response, retry or diagnostic.

## 5. Private conversations

### 5.1 First contact

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: discovery: signing key and receiving key
    B->>A: discovery: signing key and receiving key
    Note over A: stores Bob's receiving key
    A->>B: private message: author, addressee, signing time, signature, body sealed to Bob
    Note over B: verifies author key, signature, time and identifier, then opens the body
    B->>A: reply: same fields, sealed to Alice
    Note over A: the reply is the only acknowledgement
```

### 5.2 Established chat

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    Note over A,B: both phones hold each other's receiving key
    A->>B: message sealed to Bob
    B->>A: message sealed to Alice, sent before Alice's message arrives
    Note over A: opens, stores and displays
    Note over B: opens, stores and displays
    A->>B: reply
    B->>A: reply
    Note over A,B: replies cross; each phone stores what it receives and imposes no order
```

| Situation | Behaviour |
| --- | --- |
| First message | Sealed to a receiving key held by the sender, learned through discovery or carried by an earlier message. A sender without a receiving key cannot send. |
| Reply | Sealed to a receiving key held by the replier. The reply is the only acknowledgement. |
| Crossed messages | Each phone stores and answers what it receives. No ordering or reconciliation is applied. |
