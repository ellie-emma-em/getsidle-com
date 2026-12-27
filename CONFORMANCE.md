# Conformance: defects, tests and what proves what

`ARCHITECTURE.md` is the source of truth: its §2 holds the twenty hard requirements and where each one
is enforced. This sub-document is the more granular record — which defects were found and closed, what
each suite covers line by line, and what only a handset can show. It restates no requirement, so the
two documents cannot drift.

The historical ids `R1`–`R16` now map onto §2 as: R1→H1, R2→H2, R3→H3, R4→H4, R5→H5, R6→H6, R7→H7,
R8→H8, R9→H9, R10→H10, R11→H11, R12→H12, R13→H13, R14→H14, R15→H15, R16→H16.

## Defects found and closed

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
| **G-08** | A receipt could be earned by an id alone, so a sender could re-sign its own id over different bytes and still be told the message arrived. | A receipt answers for the digest of the accepted envelope; an id inherited from a build that recorded only ids stays unbound and earns nothing; a repeated offer renews the two-minute life instead of restarting it. |
| **G-09** | A membership frame was acknowledged before it was applied, so a refused invitation or a stranger's join earned a receipt. | A frame is acknowledged only after the controller applies it. A refused frame earns no receipt and is judged again if it is offered again. |
| **G-10** | Owed receipts died with the process, so a sender kept re-offering traffic that had already arrived. | Owed receipts survive a restart, live two minutes, and are excluded from export. |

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
