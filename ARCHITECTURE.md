# Sidle architecture

Sidle passes messages between nearby phones. Phones reach each other directly over Bluetooth and Wi-Fi, and carry messages for each other when they cannot reach each other directly. There is no server, no account and no directory to look anyone up in.

Every decision below follows from that physical fact: something either happens between two phones that are close, or one phone passes on what another phone wrote. This document fixes what exists, how the software is split, what the design promises, how an arriving message is handled, and how a private conversation begins and continues. Exact formats, sizes and timings belong to the protocol, cryptography and storage documents, which never contradict this one.

## 1. What exists

Three kinds of thing exist, and they are kept apart because each is named, held and lost in its own way: the objects the protocol names, the key material those objects rest on, and the local records a phone keeps about people.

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

| Object | What it is | How it is known |
| --- | --- | --- |
| Person | one phone running Sidle, so a person with two phones is two People | by a hash of its signing key, which is the only identity it exposes |
| Room | the one conversation every phone shares | by a fixed identity every phone agrees on |
| Private chat | a conversation of exactly two people | by the two people in it, and by nothing else |
| Public message | a signed message anyone may read | by an id its author chooses |
| Private message | a signed message only its addressee may read | by an id its author chooses |
| Carrier | one message in transit | by the message it carries |

A message names its author and the time it was signed. A private message also names its addressee and carries its author's public key, so a first message can arrive through a phone the addressee has never met. A carrier adds only forwarding fields, and none of them is signed.

| From | Relation | To | Cardinality |
| --- | --- | --- | --- |
| Person | authors | Public message | 1 to n |
| Person | authors | Private message | 1 to n |
| Room | contains | Public message | 1 to n |
| Private chat | joins | Person | exactly 2 |
| Private chat | contains | Private message | 1 to n |
| Carrier | carries | Public or private message | 1 to 1 |

The Room has no roster. Who is present is whoever has a fresh public message, so joining is speaking and leaving is falling silent.

### 1.2 Keys

A phone never uses one key for two jobs. The signing key says who a phone is; the receiving key lets other phones seal a message to it. Keeping them apart means a signing key can never be turned into a way of reading a body.

Keys are material, not objects: they have no identity of their own, so they are listed here as halves instead of appearing in the chart above.

| Key | Held by | Job |
| --- | --- | --- |
| Signing, private | its owner | signs everything that phone sends |
| Signing, public | anyone who holds it | proves a message came from that person |
| Receiving, public | people who have exchanged keys with the owner | lets them seal a private body to it |
| Receiving, private | its owner alone | opens a body sealed to it |

A phone hands its receiving key to the phones it meets and retires it on a fixed cadence, erasing the private half once no carrier sealed to it can still be fresh. That erasure is what makes an old carrier useless to a later thief; the cadence and the freshness window belong to the cryptography and protocol documents.

### 1.3 What a phone keeps about a person

| Record | What it is | What it does |
| --- | --- | --- |
| Contact | the keys learned for one person | nothing from that person is shown until it exists |
| Block | the owner's refusal of a person | their carriers are dropped without being stored, shown, relayed or acknowledged |
| Hide | the owner's wish not to read a person in a room | their messages are stored as normal but left out of what is shown |

A person becomes a contact the first time a key is learned, and the phone marks that first moment once. Blocking and hiding are decisions the owner makes; neither one travels on the wire, so neither can be read by the person it concerns.

## 2. Parts

```mermaid
flowchart LR
    Radio["Radio"] --> Rules["Rules"]
    Discovery["Discovery"] --> Rules
    Clock["Clock and chance"] --> Rules
    Rules --> Radio
    Rules --> Discovery
    Rules --> Vault["Vault"]
    Rules --> Contacts["Contacts"]
    Rules --> Transcript["Transcript"]
    Rules --> Queue["Queue"]
    Rules --> Screen["Screen"]
```

| Part | Pure | Responsibility |
| --- | --- | --- |
| Rules | yes | runs every check a carrier must pass, decides what to keep, show, seal, relay or drop, and produces the view |
| Screen | yes | renders the view and decides nothing |
| Radio | no | moves bytes without parsing them or choosing what they mean |
| Discovery | no | exchanges keys with a phone in range |
| Vault | no | signs, opens and erases, and never holds a readable transcript |
| Contacts | no | remembers people, their keys and the owner's decisions about them |
| Transcript | no | remembers messages and what was shown |
| Queue | no | holds carriers waiting to be passed on |
| Clock and chance | no | the only source of time and randomness |

Every part that is not pure sits behind a substitutable interface, so the rules can run and be tested with no radio, no clock and no key material.

## 3. Guarantees

| Property | Guaranteed | Not claimed |
| --- | --- | --- |
| Authorship | a stored message is signed by the person it names | that the author tells the truth |
| Confidentiality | only the addressee can open a private body | that anything protects the author's own copy |
| Forward secrecy | once retired keys are erased, a recorded carrier cannot be reopened from that phone | anything about a phone taken while its keys are live |
| Metadata | an author, a signing time and, on a private message, an addressee stay readable so a carrier can be routed | anonymity of who speaks to whom |
| Relaying | a relay can neither read nor alter a private body | that a relay must pass anything on, since it can always drop |
| Membership | a private chat is exactly the two phones that wrote to each other | moderation, removal, a roster, or any way to add a third phone |

## 4. Receiving a carrier

```mermaid
flowchart TD
    A["carrier arrives"] --> B{"one whole carrier of a known kind"}
    B -- "no" --> X["discard silently"]
    B -- "yes" --> C{"signature verifies under the author's key"}
    C -- "no" --> X
    C -- "yes" --> D{"signing time is inside its life and near this clock"}
    D -- "no" --> X
    D -- "yes" --> E{"message id is new to this phone"}
    E -- "no" --> X
    E -- "yes" --> F{"names another phone"}
    F -- "yes" --> G{"forwarding budget and queue room"}
    G -- "yes" --> H["queue to pass on"]
    G -- "no" --> Z["nothing more to do"]
    F -- "no" --> I{"author blocked"}
    I -- "yes" --> X
    I -- "no" --> J["store and show"]
    J --> K{"public message"}
    K -- "yes" --> G
    K -- "no" --> Z
```

| Check | Question | If it fails |
| --- | --- | --- |
| Form | is this one whole carrier of a known kind? | discard |
| Authorship | does the signature verify under the author's key, held or carried? | discard |
| Freshness | is the signing time inside its life and near this phone's clock? | discard |
| Repetition | is this message id new to this phone? | discard |
| Block | has the owner refused the author? | discard, keeping the contact and the past |

What survives every check is shown when it is public or when it names this phone, and passed on when it is public or when it names another phone, so a public message is both. Passing one on is bounded by a forwarding budget and by queue room, and changes only the forwarding fields, so the author's signature still covers everything a reader relies on. A phone that discards a carrier says nothing to anyone: no error, no retry and no report.

## 5. Private conversations

### 5.1 First contact

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    A->>B: discovery: signing key and receiving key
    B->>A: discovery: signing key and receiving key
    Note over A: learns Bob's receiving key
    A->>B: private message: author, addressee, time, signature, body sealed to Bob
    Note over B: checks the author key, the signature, the time and the id, then opens the body
    B->>A: reply: same shape, sealed to Alice
    Note over A: the reply is the only sign that the first message arrived
```

### 5.2 An established chat

```mermaid
sequenceDiagram
    participant A as Alice
    participant B as Bob
    Note over A,B: each already holds the other's receiving key
    A->>B: message sealed to Bob
    B->>A: message sealed to Alice, sent before Alice's has arrived
    Note over A: opens it, stores it and shows it
    Note over B: opens Alice's, stores it and shows it
    A->>B: reply
    B->>A: reply
    Note over A,B: the two replies cross; each phone keeps what arrived and orders nothing
```

| Situation | What happens |
| --- | --- |
| First message | sealed to the receiving key the sender holds, learned by discovery or from a message that carried it; with no such key the sender cannot write at all |
| Reply | sealed to the receiving key the replier holds; the reply itself is the only acknowledgement |
| Messages crossing | each phone stores what arrived and answers it; neither waits, reconciles nor reorders |
