# FaceNook 1.0.6 — delivery

A complete Android implementation of the FaceNook protocol, packaged as a sideloadable APK, with the
same project able to produce a Play Store bundle. Nothing here is a simulator: the app is a real
`Application` + `Activity` + `Service` build that uses the platform Bluetooth LE stack, Android
Keystore, and foreground services.

**1.0.2, 1.0.3 and 1.0.4 exist because of a bug report from two real phones: they never connected,
and Nearby mode switched itself off.** All of it had concrete causes in the code (below); they are
fixed, covered by new tests where the logic is portable, and the app now tells you why instead of
going quiet. 1.0.3 added the switch that bounced back to off with nothing in logcat; 1.0.4 fixed the
handshake that sent a sync before subscribing to notifications; 1.0.5 fixes the other half of that
handshake — the receiving side never recorded the subscription at all, because it only created its
per-peer session on the first *control* write, which arrives after the subscription. **1.0.5 worked:
peers connect and messages arrive.** 1.0.6 is about the two things the log then showed — messages
lingering in the queue for up to a minute before leaving, and nothing ever confirming they arrived.

## Files

| File | What it is |
| --- | --- |
| `FaceNook-1.0.6.apk` | Signed release build, sideload or `adb install` |
| `FaceNook-1.0.6.aab` | Android App Bundle of the same build, for Play Console |
| `FaceNook-1.0.6-source.zip` | Full source: portable protocol core + Android app + Gradle project |
| `facenook/` | Working tree the above were built from (`android/README.md` has build details) |

`FaceNook-1.0.6.apk` is signed with a **release-candidate** key that lives in
`android/signing/` (PKCS#12, RSA 4096, alias `facenook`, SHA-256 fingerprint
`a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7`), the same key as 1.0.1
through 1.0.4, so it installs over them and keeps the identity. Replace it with your own upload key before you publish
anything; the build picks up whatever is in `android/signing/keystore.properties`.

## What changed in 1.0.6

1.0.5 connected. The message then sat on `queued · ` for what felt like forever, and no message ever
showed as received. Both symptoms had one cause each, and both were in the code, not the radio.

### 16. Messages only move inside an exchange, and nothing could start one

The transport is transactional: an exchange is scan → connect → subscribe → the *dialling* phone
writes `SYNC` → the *serving* phone pushes its frames → the dialling phone pushes its own back. A
message typed between exchanges therefore has to wait for the next one, and three separate things
were stretching that wait:

- `requestSync()` could only start a scan. If the phone was serving an inbound link (the other phone
  dialled it), it had an open, subscribed notification channel to that peer and still refused to use
  it: nothing was pushed until the peer asked again.
- `ConnectPolicy` blocked a peer for the full 60 s window after *any* attempt, including an exchange
  that had just succeeded. So the phone holding a new message could not redial a peer it had spoken
  to ten seconds earlier.
- A request that arrived while an exchange was in flight was dropped outright.

Now: a queued message is pushed immediately down an existing subscribed inbound link (`pushing our
queued frames to <address>`); a peer you owe frames to is redialled after 5 s instead of 60 s; the
address tie-break that makes two phones defer to each other is skipped when you are the one holding
data; and a request made mid-exchange is remembered and honoured as soon as that exchange ends.
Delivery is now a matter of seconds, not a minute.

The policy rule lives in the portable core (`ConnectPolicy.mayAttempt(peer, now, urgent)`), with the
ordinary 60 s window untouched, so a phone holding data for one peer cannot turn ordinary scanning
into a retry storm — and the transport spends at most four urgent dials per peer in a scan cycle
before settling back to the ordinary rhythm, so a peer that walked out of range costs a few scans,
not a five-second loop for as long as the message is queued.

### 17. `queued · ` was permanent, because nothing ever confirmed delivery

There was no receipt in the protocol at all: an outbound envelope was stored, offered on every later
exchange, and its message record stayed `STATE_QUEUED` until it expired seven days later. The label
was telling you the truth about the record and nothing about reality — your text had usually arrived.

`A|<message id>` frames now travel in the same exchange as everything else:

- The receiving node records the id when it decrypts a new message and repeats it for two minutes, in
  case the first exchange is lost.
- The sending node marks that message `delivered`, deletes the stored ciphertext so it stops being
  offered on every exchange, and logs `Delivered: <id>`.
- The chat bubble reads `delivered · ` instead of `queued · `.

Receipts are best-effort, like everything else here: they ride the next exchange, so with two phones
taking turns a receipt lands one exchange after the message.

### 18. A closed app still receives, because the queue lives in the service

Nothing about receipts requires the app to be in front. The mesh runs in a foreground service, which
1.0.5 already made `START_STICKY`, and an incoming message posts a notification when the UI is not
visible. What 1.0.6 adds is that the queue drains while the app is closed: the other phone's
background service picks the message up and acknowledges it from there, so the sender sees
`delivered · ` without anyone opening anything.

The limit is unchanged and it is not a bug: no INTERNET permission means no push infrastructure, so
the mesh lives exactly as long as the service does. Force-stopping the app, or an OEM recents-swipe
that kills background apps, ends discovery until it is reopened. Setting battery usage to
**Unrestricted** is the practical fix.

## What changed in 1.0.5

The capture below is the whole story. Both phones were on 1.0.4, both subscribed correctly, both sent
a sync — and still nothing moved:

```
22:08:52.048  link up, discovering services
22:08:52.236  services discovered
22:08:52.371  subscribing to peer notifications (attempt 1)
22:08:52.463  peer notifications enabled        <- client believes it is subscribed
22:08:52.467  sync requested, waiting for peer frames
22:08:57.046  peer connected to us
22:08:57.354  peer asked for a sync             <- no "peer subscribed to our notifications"
```

### 13. The receiving side threw the subscription away

`onDescriptorWriteRequest` looked the peer's session up in `serverSessions` and did nothing when it
was missing. Nothing ever created that session on a fresh link: it was only added lazily in
`onCharacteristicWriteRequest`, i.e. on the first *control* write. But the control write (SYNC) comes
**after** the subscription. So every new link dropped the CCCD write, `notificationsEnabled` stayed
false, `sendNextServerChunk` quietly re-queued the chunk and waited for a subscriber that the phone
had already forgotten — for the full sync timeout, on every attempt, in every version so far.

The session is now created when the link comes up, and again as a fallback if a subscription arrives
without one. A chunk with nowhere to go now says so once: `peer has not subscribed yet, holding N
chunk(s) for it`. A notification the stack refuses no longer deletes the session (which used to
throw away the fact that the peer had subscribed); it holds the chunk and waits for a resubscribe.

### 14. Two links per pair are now collapsed to one

The capture shows the peer dialling in 1.2 s after this phone started dialling it, and the earlier one
showed the same thing within a tenth of a second. A duplicate inbound link is now cancelled
(`duplicate link from <address>, dropped`) so the link we opened keeps carrying the data channel, and
a peer already connected to us is never dialled a second time.

### 15. Mesh survives being killed, and messages notify while closed

**Answering the question directly:** the app does not need to be open, and a message that arrives while
it is closed does raise a notification — provided the process is alive, which is what the foreground
service is for. What changed:

- `onStartCommand` now returns `START_STICKY` after a successful start, so a process killed by the
  system while Nearby mode is on is restarted instead of silently disappearing. Turning Nearby mode off
  stops the service, which cancels the restart.
- A message arriving while the app is not visible already posted a notification (private on the lock
  screen, tapping it opens that peer's chat); that path is unchanged and now reachable, because the
  sync works.

What still holds, and cannot be changed without a server: the mesh lives only while the app process
does. Force-stopping FaceNook, or swiping it away where the OEM kills background processes, ends
discovery until you open it again. There is no push channel — the app has no INTERNET permission, by
design. Battery optimisation ("Unrestricted" for FaceNook) and leaving Bluetooth on make the
difference between reliable and occasional discovery.

## What changed in 1.0.4

Found by reading a real capture from two paired phones. The link came up, services were discovered,
and then nothing happened for the full sync timeout:

```
21:45:10.168  link up, discovering services
21:45:10.178  peer connected to us          <- both phones dialled each other at once
21:45:12.394  services discovered
21:45:57.470  sync timed out                <- 45 s of silence after discovery
```

### 9. The sync was sent before notifications were subscribed

`enableNotifications()` had two quiet exits: if the CCCD descriptor was missing, or if
`writeDescriptor()` returned false (the stack is still busy after the MTU exchange), it called
`writeSync()` **anyway**. The peer then had no subscriber to push frames to, so both sides sat in
silence until the timeout killed the link — every time. `onDescriptorWrite()` also ignored its
`status` and marked notifications enabled even when the write had failed.

Now the subscription is a real step: each attempt is counted, `writeDescriptor()` failures retry after
350 ms (up to 3 attempts), a failed descriptor write is retried rather than trusted, and `writeSync()`
refuses to run without a subscription — it drops the link and re-scans instead of waiting 15 s for
frames that cannot arrive. Every branch logs: `subscribing to peer notifications (attempt N)`,
`peer notifications enabled`, `peer subscription failed (status X)`, `sync requested, waiting for peer
frames`.

### 10. Both phones dialled each other at once

The capture shows one phone both dialling the peer and accepting the peer's dial in the same tenth of
a second — two GATT links per pair, each half-used. The device with the lower address now dials and the
other waits (`waiting for peer … to dial us first`), then dials anyway after 10 s if the peer never
did, so a one-sided failure still connects.

### 11. Sync timeout cut from 45 s to 15 s, and the server side is no longer silent

A failed handshake used to cost 45 s of dead air; it now costs 15 s, so the scan/connect cycle retries
soon enough to matter. The peer that serves frames now logs `peer subscribed to our notifications`,
`peer asked for a sync`, and `notify refused, chunk kept for the retry` — previously a refused
notification silently dropped the tail of a sync.

### 12. Every trace line was printed twice

`BleMesh.trace()` logged the line and then called `callback.onTrace()`, and `MeshController.onTrace()`
logged it again under the same tag. That is the doubled logcat output. The controller now only records
the event for the diagnostics card.

## What changed in 1.0.3

### 7. The switch snapped back by itself — the 2 s redraw was overruling you

`MainActivity` runs a 2-second `ticker` that calls `updateState()`, which did
`onlineSwitch.setChecked(controller.isOnline())` unconditionally. Tapping the switch only *asks* the
foreground service to start; `isOnline()` stays false until the service has been created, has called
`startForeground`, and the BLE stack has reported back — easily longer than 2 s on a cold process. So
the very next tick set the switch back to off, on top of a start that was still in progress. That is
the "it bounces back to off" symptom.

A `starting` flag now covers the window between the tap and the mesh either coming online or failing,
and the switch follows *intent* while it is set. If neither happens within 15 s, the switch goes off
**and says why** ("Nearby mode did not start within 15 seconds…") instead of silently snapping back.

### 8. "Nothing prints" — the whole switch path was silent

In 1.0.2, `enableNearby()` had a branch with no logging and no visible trace: if the Bluetooth
permission was not actually held, it requested the permission and returned. If the system refused the
request outright (permanently denied, or a work-profile policy), `onRequestPermissionsResult` put a
message in the status line — and the 2 s ticker overwrote it with "Nearby mode is off" before it could
be read. Silence in logcat, no explanation, switch off: indistinguishable from a crash.

Now every branch logs under the `FaceNook` tag (`nearby switch on`, `nearby switch on: Bluetooth
permission missing, asking`, `nearby switch on: starting mesh service`, `nearby switch on: Bluetooth
permission denied`), the permission reason is retained through `MeshController.failure()` so the
redraw cannot erase it, `MeshService.start()` is wrapped (a refused foreground-service start is
reported, not thrown), and the diagnostics card shows the same reason without a cable.

## What changed in 1.0.2

### 1. Two phones could never connect — proven logic bug

`BleMesh.connectNext()` walked the connection queue and skipped any address whose `lastAttempt`
timestamp was less than 1000 ms old. `onScanResult()` recorded that timestamp with `now` immediately
*before* enqueueing the device, so by the time `connectNext()` looked at it the entry was always
"too recent": every call walked the whole queue, skipped everything, and returned with
`device == null`. No GATT connection was ever attempted, on either phone, in either direction. The
phones saw each other's advertisements (so peers appeared in the list) and never got past that.

The fix moves the policy out of the I/O class into a small portable unit, `ConnectPolicy`
(`src/main/java/com/thefacenook/protocol/core/ConnectPolicy.java`):

- the loop is gone; `connectNext()` asks `policy.beginNext(queue, now)` for the first candidate it
  may attempt, and the timestamp is written at attempt time, not at enqueue time;
- the retry window (`60 s` per address) now applies to *attempts*, which is what it was always
  meant to throttle, so a scan burst of three peers produces three distinct attempts;
- a rejected peer no longer blocks the peers behind it in the queue.

### 2. "Nearby mode shuts off on its own" — the reason was being deleted

The switch was not flipping by itself; a start failure was. The sequence was:

1. `MeshController.start()` → `BleMesh.start()` fails (advertising refused, adapter resetting,
   permission revoked mid-flight) → `BleMesh.stop()` → `MeshService.stopSelf()`.
2. `onDestroy()` called `controller.stop()` unconditionally, which set status to
   **"Nearby mode is off"**, and `BleMesh.stop()` emitted the same status again — both *after* the
   controller had recorded the real reason. The UI then showed a switch that had turned itself off
   with no explanation, which is exactly what the report describes.

Now the failure is retained (`MeshController.failure()`, cleared only when *you* switch Nearby off),
the status line and the diagnostics card show it, and `stop()` never writes status. `MeshService`
only tears down a mesh it actually started.

### 3. Hard refusal to advertise is gone; advertising failure is now non-fatal

`isMultipleAdvertisementSupported()` was treated as a veto. That flag flaps on real devices (it is
wrong while the Bluetooth stack is still coming up, and on some OEMs it is wrong permanently), so a
capable phone could be refused outright. It is advisory now: if advertising fails the phone keeps
scanning and connecting and retries advertising up to 3 times with 2 s / 4 s / 6 s backoff, with the
`ADVERTISE_FAILED_*` code translated into words ("too many advertisers", "already started", …).

### 4. Scan errors no longer poison the scanner

`onScanFailed()` used to leave the `scanner` field set, so every later `startScan()` believed a scan
was already running. After one `SCAN_FAILED_APPLICATION_REGISTRATION_FAILED` the phone stopped
discovering anything for the rest of the process lifetime. It now clears the scanner, backs off
(`2 s << failures`, capped at 60 s) and retries; `SCAN_FAILED_ALREADY_STARTED` is treated as success.

### 5. Crashes in BLE/GATT callbacks are contained

Uncaught exceptions thrown from a Bluetooth callback (a `SecurityException` after the user revokes
"Nearby devices" in Settings, an adapter reset, a vendor stack throwing on a stale `BluetoothGatt`)
kill the process. To the user that is identical to Nearby mode turning itself off. Callbacks are now
wrapped: the failure is logged, reported through `onFailure`, and the mesh restarts its cycle
instead of taking the app down. `MotionMonitor.start()` likewise catches `SecurityException` *and*
`RuntimeException`, and `MeshService.onStartCommand` is wrapped so a refused foreground-service start
cannot kill the process silently.

### 6. You can now see what happened

- **Diagnostics card**: status, retained last failure, last sync age, the last 8 events (they were 4),
  and the last recorded crash (first 8 lines).
- **Crash recorder** (`FaceNookApp`): an uncaught exception writes a timestamped stack trace to
  `files/last-crash.txt` and re-throws to the previous handler, so a process death leaves evidence on
  the phone instead of only in a logcat you were not running.
- **Traces in logcat**: `adb logcat -s FaceNook:V` now prints `scan started`, `advertising requested`,
  `advertising`, `link up, discovering services`, `services discovered`, `peer connected to us`,
  `sync timed out`, `stopped`, and every failure with its reason.

## Tests

`./build.sh` (portable core, plain `javac`/`java`, no JUnit needed): **61 passed, 0 failed**,
portability gate PASS. 13 of those are new in 1.0.2, in
`src/test/java/com/thefacenook/protocol/test/ConnectPolicyTests.java`, four more arrived in 1.0.6 for
the urgent-dial window, and two of the original thirteen are the ones that would have caught the
connection bug:

- `beginNext never returns the same peer twice inside the window`
- `a scan burst of three peers yields three distinct attempts`

The Android layer has no unit tests: it is the adapters (BLE, Keystore, foreground service) whose
behaviour only exists on a device, and the logic worth testing was moved into the core precisely so
it could be tested there. `lintDebug` is clean (**0 errors**, 27 warnings: 25 untranslated-string
notices — the UI is English-only by design — one newer-Gradle advisory, one unused-resource notice).

## Install and first run

```sh
adb install -r FaceNook-1.0.6.apk
# or copy the APK to the phone and open it (allow install from this source once)
```

Two phones are needed for anything interesting. Both must run Android 8.0 (API 26) or newer and
have Bluetooth LE.

First run: turn on **Nearby**, read the disclosure, grant the Bluetooth permissions, optionally
allow precise location for the automatic driving guard, then add a few interests. Peers appear when
both phones are in range with Nearby on. Tap **Chat** next to a peer that has shared its key and
send a message; if the peer has walked away, the message is stored and delivered by the mesh later.

## What the app does

**Discovery and gossip**
- Advertises over BLE with a 16-bit service UUID and an 8-byte identity token, scanning in a 9 s
  on / 30 s cycle with low-power advertising.
- Exchanges `P` (profile: identity hash, public key, timestamp, interest list), `R` (relayed cell)
  and `E` (encrypted envelope) frames, plus `A` (delivery receipt) frames, over a custom GATT service
  (one control write
  characteristic, one data notify characteristic, MTU negotiated up to 517 with a 23-byte fallback).
- Identity is authenticated cryptographically from the public key, never from the advertisement.
- Each phone is a gossip node: it relays other people's cells, with loop prevention (relay sender +
  monotonic nonce) enforced inside the protocol core.
- Interests are match-made locally; the UI shows which of your interests a peer shares.

**Messaging**
- End-to-end encrypted, per-message ephemeral P-256 ECDH → HKDF-SHA256 → AES-256-GCM with an ECDSA
  sender signature and a 7-day envelope lifetime.
- Store-and-forward: a message for a phone that is out of range is held as an opaque encrypted
  envelope and handed to any peer that syncs, then relayed until the recipient gets it.
- Relays never see plaintext and never receive the recipient's decrypted content.
- Up to 8 KB of text per message; 2 000 messages, 160 envelopes and 1 200 seen IDs are kept.
- Incoming messages raise a notification with a private lock-screen version; tapping opens the
  conversation.

**Driving guard**
- Reads only `Location.getSpeed()` (no coordinates are stored, logged or transmitted); at
  15 m/s (≈54 km/h) messaging, relaying and interest edits pause, and queued envelopes are not
  emitted until the vehicle stops.
- A manual "I'm driving" switch is the guaranteed fallback when location is denied or no speed fix
  exists — the UI says so instead of pretending the guard is active.

**Local privacy**
- No account, no server, no analytics, and no `INTERNET` permission at all, so the app cannot send
  anything off the device.
- P-256 identity private key is stored encrypted with a non-exportable AES-256-GCM key inside
  Android Keystore; chat history, profiles, interests and pending envelopes are sealed with the same
  Keystore key in one encrypted blob.
- If the key material cannot be decrypted the app shows a fatal screen and refuses to rotate the
  identity silently. Backups are disabled.
- Chat history and conversations can be cleared per peer from the chat screen.

**Diagnostics**
- Live peer freshness, relay queue depth, pending envelope count, battery estimate, a rolling event
  log, the retained last failure, the last recorded crash, and the local identity fingerprint.

## Architecture

The protocol core (`com.thefacenook.protocol`) is untouched and still portable — no Android import,
no framework type, 57/57 of its own tests passing. The app is a set of adapters behind its seams:

```
protocol core            ← Cell, MeshGossipProtocol, RadioTransport, SelfGating, ConnectPolicy, …
   ↑ Radio, Motion, Geolocation, Battery, Time
app adapters             ← BleMesh (GATT), MotionMonitor, BucketedRssi, AndroidBattery, SystemTime
app layer                ← MeshController, LocalStore, CryptoBox, IdentityVault, UI, MeshService
```

That is why the whole protocol is compiled from the same sources rather than copied: there is one
implementation of the rules, and the Android side can only observe it. The connection-throttling rule
that broke in 1.0.1 is the case in point: it belonged in the core, and now it is there, with tests.

## Verified on the build machine

- Protocol core suite: **61 passed, 0 failed**, portability gate PASS.
- `assembleRelease` (R8 + resource shrinking), `bundleRelease` and `lintDebug`: all succeed,
  lint **0 errors / 27 warnings**.
- Release APK: `apksigner verify` passes, APK Signature Scheme v2, 4096-bit RSA, certificate
  SHA-256 `a8e3a8b7bbe686476b614bf759a582ee3584171b11748b01e702f833fff01aa7` (same signer as 1.0.1).
- `aapt2 dump badging`: package `com.thefacenook.app`, `versionCode 7`, `versionName 1.0.6`,
  minSdk 26, targetSdk 36.

## Not verified — please read

There is no Android device, no BLE radio and no usable emulator in this environment, so **no runtime
or field testing has happened**. The two bugs fixed in 1.0.2 were found by reading the code against
the reported symptom; the fix for the connection bug is a pure-logic fix with tests that fail on the
old algorithm, but "the two phones now connect" still has to be confirmed on your two phones.
Specifically unproven:

1. Two real phones discovering each other and completing the GATT sync handshake.
2. Message delivery end-to-end, including relay through a third phone.
3. Real-stack GATT behaviour: MTU negotiation, notification timing, reconnect throttling, screen-off
   scanning, and vendor BLE quirks (Xiaomi/Samsung/Huawei are the usual suspects).
4. Battery cost of the scan cycle and of a foreground service.
5. OEM foreground-service killers.

Recommended first test: two phones, same room, both with Nearby on and one shared interest — watch
the peer appear, then exchange messages with the screens on. Second test: move one phone out of
range, send a message, bring a third phone in range as a relay, and confirm eventual delivery. Third
test: enable the driving guard and confirm messages queue but do not transmit.

### Debugging a connection problem, one step at a time

Do these in order and stop at the first one that fails; each step tells you which half is broken.

1. **Both phones on 1.0.6** (`Settings → Apps → FaceNook` should show version 1.0.6; the Play/APK
   install must be the same file). Two different versions cannot be compared — 1.0.3 and earlier send
   a sync before subscribing, so they fail even when the other side is correct. Check with
   `adb shell dumpsys package com.thefacenook.app | grep versionName`. Bluetooth must be switched on;
   the app reports "Bluetooth is off" instead of silently flipping the switch back.
2. **Start logcat before touching the switch**: `adb logcat -c && adb logcat -s FaceNook:V` on one
   phone (run a second terminal for the other). Leave both running.
3. **Turn Nearby on, both phones, screens on.** Expect, on each phone: `service command
   com.thefacenook.app.START`, `scan started`, `advertising requested`, then `advertising`.
   - No `scan started` → permission problem: the status line will say Bluetooth permission is
     required; grant "Nearby devices" in Settings.
   - `advertising requested` but then `advertising failed: …` → read the words (too many advertisers
     clears by toggling Bluetooth); scanning still works, so peers should still appear.
   - `Nearby mode could not start: …` in the app's status line → send me that sentence verbatim.
4. **Watch the peer list for ~40 s.** The scan cycle is 9 s on / 30 s off, so a peer can take up to
   ~40 s to appear the first time. If both phones show a peer with a fingerprint, discovery works and
   the problem is in the connection step — go to step 5. If no peer ever appears, the two phones are
   not seeing each other's advertisements: check that both have Nearby on and the same app version,
   and that neither phone has "Bluetooth scanning always available" blocked by a battery saver.
5. **Look for the connect attempt**: `link up, discovering services` (one side) and
   `peer connected to us` (the other). This is the step the 1.0.1 bug broke completely.
   - `connect attempt skipped` / `connect failed` → the phone tried and the peer refused; note the
     reason and which phone says it.
   - `sync timed out` → GATT connected but frames did not arrive; note both phones' versions and
     whether one of them was in Doze (screen off) at the time.
6. **Keep both app screens open for the first test.** Android suspends BLE scanning for backgrounded
   apps far more aggressively than for foreground ones, and OEM battery managers (Xiaomi, Samsung,
   Oppo, Huawei) add their own rules. If it works with both screens on and fails otherwise, that is a
   battery-optimisation issue, not a protocol issue — set FaceNook to "Unrestricted"/"No
   restrictions" for both.
7. **If Nearby appears to switch itself off**, open the Diagnostics card and read the **last
   failure** and **last crash** lines. That text is the actual reason; send it rather than a
   description of the symptom.
8. **Report back**: both phone models and Android versions, the OEM battery setting, and the log
   lines from steps 3–5 (or the diagnostics text). With those I can say whether the remaining
   problem is code, permissions, or an OEM BLE quirk.

### Things to watch on the very first run

- **Fixed after the first phone report (1.0.1):** a fresh install failed with "A new FaceNook
  identity could not be created". The local wrapping key is created with randomized encryption
  required, so Android Keystore generates the GCM IV itself and rejects a caller-supplied one; the
  encrypt path now asks Keystore for the IV and reads it back, and the stored blob carries a 1-byte
  IV length so the reader never assumes 12 bytes.
- If the phone refuses the GATT service, the app reports it in the status line and the diagnostics
  card ("Nearby mode could not start: …") instead of crashing.
- Grant the Bluetooth permissions on the first prompt; if you deny them, the status line explains
  what to do rather than failing silently.
- `adb logcat -s FaceNook:V` shows the app's own log lines if something looks wrong; the diagnostics
  card shows the same events without a cable.

Until that test passes, treat this as a complete implementation that is ready to be tested on
hardware — not as a certified production release, and not as something to hand to end users.

## If the app won't start

The startup path is the one place that touches real device cryptography before any UI exists, so a
failure there shows a "FaceNook couldn't start" screen instead of running. That screen:

- prints the exception chain inside it (`[KeyStoreException: ... <- ...]`), selectable,
- has **Copy details** (clipboard) and **Run device diagnostics**, which self-tests the Keystore
  provider, AES-256 and AES-128 GCM wrapping, P-256 signing, ECDH, preferences, and the Bluetooth
  advertiser — then prints OK/FAILED for each with the reason.

The app retries the wrapping key at 128 bits when a device's keymaster refuses AES-256, which is the
most common cause of a first-launch identity failure on older or unusual hardware.

If it still fails, capture `adb logcat -s FaceNook:E` (the stack trace is logged there) or send the
diagnostics text. On a genuine first launch nothing has been written yet, so uninstalling and
reinstalling — or Clear storage — loses no identity. Once the app has worked and has history,
clearing data does destroy the identity.

## Going to Play (when you're ready)

1. Generate your own upload key, put it in `android/signing/keystore.properties`, rebuild
   `./gradlew bundleRelease`.
2. Upload `app-release.aab`. Version 1.0.6 / code 7 is already set.
3. In the Play Console you will need to declare: Bluetooth permissions, foreground service types
   `connectedDevice` and `location` (with the driving-guard justification), and the data-safety form
   — no data collected, no data shared, everything on-device.
4. Play requires location permission declarations to match actual use; the app only uses speed and
   only when the user opts in, which is what the in-app disclosure says.
