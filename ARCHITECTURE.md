# Message passing: required behaviour

This document states what the message-passing system must do, independent of how it is
implemented. It is the reference for the code, the Android app and the public site: all three
must agree with it, and a claim that contradicts a requirement here is a bug in the copy or in
the code, not a matter of interpretation.

Requirements are numbered so changes, tests and review comments can cite them.

## R1. Authenticity

Every message is signed by its author. A receiver verifies the signature and the author's
identity before storing or showing it, and refuses anything that fails.

## R2. Identity

A phone's identity is the hash of its public key. Nothing else can claim it, and a new key
pair is a new identity, not a rotation of the old one.

## R3. One copy per room message

A room message is sent once and addressed to the room, not copied once per member.

## R4. Unencrypted rooms

Room traffic is readable by anyone who can hear it. No room has a key, at any size.

## R5. Encrypted person-to-person

Direct messages and photo transfer are readable only by the two participants.

## R6. Forwarding duty

Any phone that hears a message it is not the recipient of forwards it, whether or not it
belongs to the room the message is for.

## R7. Forward once

A phone forwards a given message at most once. Every send carries a fresh unique id, so a
repeat is always detectable, and the forwarding rule is decided by that id rather than by any
per-phone bookkeeping about who was told what.

## R8. Distance limiter

A message may travel a bounded number of forwards — three — and is dropped beyond that. The
count is carried in the frame and decremented by each relay.

## R9. Age limiter

A message expires by age even if it is still being offered. Nothing lives indefinitely in a
queue.

## R10. Store and forward

Sending never requires the recipient to be present.

A sender with no reachable recipient keeps the message and offers it again on later
opportunities. A phone holding someone else's message does the same: it keeps a copy and
offers it whenever a neighbour connects, until a receipt for it arrives or the message
expires under R9. This is what makes R11 meaningful — a message can cross a gap where no two
phones that care about it ever share a room at the same time.

Three consequences follow, and all three are requirements rather than implementation notes:

- **Delivery is not presence.** A message may arrive hours after the sender walked away, from
  a phone the sender has never been near. The interface reports delivery, never "sent while
  they were here".
- **The queue is bounded.** Held messages are capped by count and by bytes, oldest and
  already-expired first to go. A phone cannot be made to store an unbounded archive by a
  stranger's traffic.
- **Holding is not agreeing.** A phone that carries a message for someone else cannot read it
  when it is encrypted (R5), and forwarding it carries no claim that the phone endorses it.
  Under R1 the signature is the author's, and no relay can alter or replace it.

## R11. Reachability, not distance

Range means "reachable through the mesh", not "close by". A phone two intermediaries away is
in range.

## R12. Signed receipts

A recipient confirms delivery with a signed receipt. The sender learns the message arrived and
from whom.

## R13. Blocking

Blocking a person drops all their messages to you and ends the direct message conversation
with them, if one exists.

## R14. Open membership

An invitation is a notification, not a permission. Anyone in range may join a public room.

## R15. Post-quantum direct messages

Direct-message confidentiality targets a hybrid key exchange, so traffic recorded today
resists a future quantum machine. This is a confidentiality requirement only; authenticity
stays on the current signature scheme, because a forgery is judged when it is checked, not
when it is recorded.

## R16. No infrastructure

Delivery never depends on a server. Every exchange happens over the local radio, and the
application holds no network permission.

## The forwarding rule as a whole

R6, R7, R8 and R9 together are one rule, and it is a known one: managed flooding with
duplicate suppression. For each message a phone considers four questions — has this id been
seen, how many forwards remain, how old is it, and what delay should this phone wait before
offering it — and forwards only when the answers allow. The pattern is the same one Bluetooth
Mesh specifies (a message TTL plus a duplicate cache) and the one Meshtastic runs in the
field, which uses a default hop limit of three.

Implementations may change; these requirements may not be changed quietly. A copy or a
behaviour that disagrees with a requirement above is wrong by definition.
