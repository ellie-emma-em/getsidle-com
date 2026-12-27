# Conformance: requirements, defects and what proves them

`ARCHITECTURE.md` describes how Sidle is built. This document holds the precise record: what each
requirement means, where the previously documented defects stand, and which test covers what. It is a
sub-document, so it can be more granular than the architecture it supports.

## Requirements

Ids are kept so older discussions still refer to something. Each row states the requirement in plain
terms and how the current code meets it.

| Id | Requirement | Status |
| --- | --- | --- |
| **R1** | Every message is signed by its author, and the signature is checked before the message is stored or shown. | Met. Forgeries from a known author are refused and not forwarded; traffic from an unknown author is neither read nor carried, and an unverified envelope is never stored. |
| **R2** | A phone's identity is the hash of its public key; another value cannot claim it. A new key pair is a new phone, not a rotated one. | Met. No rotation protocol exists. |
| **R3** | A room message is one logical message for the room, not one copy per member. | Met. |
| **R4** | Open and named rooms are readable by anyone who can hear them, at any size. | Met, by design. |
| **R5** | Direct messages, private-chat messages and approved portrait transfers are confidential to the two participants, with authenticated sender and recipient. | Met. Every person-to-person payload is sealed in a hybrid envelope; membership gates reading and acknowledging. |
| **R6** | A phone that hears traffic for somebody else forwards it, within the stated limits. | Met. Limits are hops, age, duplicates, blocking, driving, radio availability and queue capacity. |
| **R7** | Every send has a unique id, and a phone forwards a given id at most once while it remembers it. | Met, bounded: the remembered-id set is finite, so this is not global exactly-once for ever. |
| **R8** | A message travels at most three forwards, counted in the frame. | Met. Zero-hop traffic is still readable by a final reader but never retained or re-offered. |
| **R9** | Traffic expires by age, and clocks that disagree are bounded. | Met. Three days, five minutes of tolerated skew, overflow-safe comparisons, applied on every path. |
| **R10** | Sending does not require the recipient to be present; queues are bounded and delivery is not guaranteed. | Met. |
| **R11** | Range means reachable through the mesh, not physically close. | Met. Discovery, presence and message readiness agree on that meaning. |
| **R12** | A recipient confirms delivery with a signed receipt, which never proves more than it says. | Met. A receipt answers for the bytes accepted under an id; direct receipts come from the addressed phone; room receipts require membership, or reachability in the rosterless open room. |
| **R13** | Blocking drops a person's incoming messages and ends the conversation with them. | Met, scoped: local, unannounced, and not a claim about what others hold. |
| **R14** | An invitation to a public room is a notification, not permission. | Met. |
| **R15** | Direct-message confidentiality should survive a future quantum adversary. | Met as specified: hybrid P-256 + ML-KEM-768 confidentiality. Authenticity stays classical, and this is not a claim that the whole protocol is post-quantum. |
| **R16** | Delivery does not depend on a server. | Met. No account, no network permission, Bluetooth only. |

## Defects that were found and closed

Each was documented, then fixed, and each is now held by a test. A closed row is history, not a
schedule.

| Id | What was wrong | What it is now |
| --- | --- | --- |
| **G-01** | Private-chat bodies went out as signed plaintext room broadcasts, and receivers did not require membership. | Bodies are sealed per recipient in hybrid envelopes; membership gates send, read and receipt; leaving purges queued bodies. Held by the private-chat tests in both suites. |
| **G-02** | Opaque envelopes and unknown-author room lines could be stored for relay before authentication. | Nothing is queued or read until its signature and timestamps check out; an unknown author's line is neither carried nor read. |
| **G-03** | The direct and room paths disagreed at zero hops. | One rule for both: kept and readable, never retained, never re-offered. |
| **G-04** | Clock and future-skew checks differed between relay admission, final read and queue scans, with overflow hazards. | One policy, applied everywhere, with overflow-safe arithmetic. |
| **G-05** | Relayed discovery, profile recency, presence and message readiness told different stories. | Reachability, keyed readiness and profile recency are separate facts with one meaning each, and a replayed observation cannot refresh presence. |
| **G-06** | A room receipt could retire a broadcast without proving room membership. | Room receipts require membership, or reachability in the open room, which has no roster. |
| **G-07** | Discovery, replay, presence and relay bookkeeping could grow without limit. | Every collection has a documented bound and an eviction rule; relay and presence tables fail closed when full. |

## What the core suite covers

`./build.sh` compiles the portable core with a plain JDK, runs 342 checks and then enforces four
portability gates: the Java 8 API and language level, no device imports in the core, no framework
`Frame` type in the core, and no send call from the engine. The checks cover identity and signatures,
envelope parsing and tampering, forwarding policy including clock and overflow edges, room membership
and its refusals, transcripts, every documented bound, and a simulated mesh.

## What the app suite covers

`./apptest.sh` runs 122 JUnit tests on the JVM under Robolectric: real Android classes, no phone. They
cover the vault and its sealed state, hybrid sealing against fixed vectors, private-chat membership and
the dropping of legacy plaintext queues, receipts and the bytes they answer for, delivery state,
reachability, portrait consent and files, queue bounds, room kinds and roster copy, and eight two-phone
scenarios:

1. a name crossing to another phone and being acknowledged;
2. a portrait waiting for consent before it moves;
3. a room being announced and joined;
4. a name and a photo published in the same instant;
5. a private chat whose words are proved not to appear in any emitted frame;
6. a removal reaching the person removed;
7. a join assertion that cannot stand in for the invitee's acceptance;
8. an acceptance that is refused when it cannot be queued.

## What the device test adds

`./selftest.sh` runs seven scenarios on a handset over adb: the real Keystore signing and unwrapping,
the camera-to-portrait path with its size and format refusals, a store round trip, and the two-phone
name, photo and room flows. Its value is exactly what a JVM cannot supply — the real Keystore, real
camera and JPEG decoding, and real Bluetooth. Protocol flows also have loopback coverage in the app
suite; those tests are not evidence of device behaviour, and no CI or device run is claimed here.
