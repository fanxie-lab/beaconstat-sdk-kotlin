# How the SDK works

A one-page tour of the internals: what happens to an event, where things are stored, and when data leaves
the device. For the public API and options, see [README.md](README.md). This is a port of the Swift SDK, whose
`ARCHITECTURE.md` is the reference; this page names the Kotlin files and notes where Android differs.

## The mental model

A **mailbox with a courier**. Your app drops letters in the mailbox: cheap, non-blocking, never throws. A
courier collects them in batches on a schedule, and a letter is only crossed off the list once the server
says "got it."

The mailbox is on disk, so it survives a crash, and nothing is deleted until it is acknowledged, so an
interrupted send replays instead of disappearing.

## Data flow

```
Beaconstat.track("feature_used")        callable from any thread
   |
   +- post onto the core thread         BeaconstatCore.kt, one confined thread
   +- validate and normalise            name and key rules, values up to 1024 chars, up to 49 property keys
   +- attach _bcs.session.id            starting a session first if one is due
   |
   +- EventQueue.enqueue                writes queue.json to disk immediately
   |
   +- if count >= batchSize, flush
          +- select a batch             up to 100 events and 80 KB encoded
          +- JSON-encode once
          +- HMAC-sign those bytes      never re-encoded before transmission
          +- checkout                   mark in flight; deletes nothing
          +- POST /v1/events            (/v1/debug/events when the run routes to test)
          +- 202: acknowledge           the file finally shortens
             fail: release              selectable again, retried with backoff
```

`BeaconstatCore` is a plain class whose work runs on one confined single-thread executor, not on coroutines
that can suspend (the SDK does not depend on kotlinx-coroutines). That is deliberate: a suspension point inside `select, encode, sign, checkout` would break
the atomicity that prevents a double send, and public calls must stay synchronous so a `FirebaseMessagingService`
callback can use them. The core thread is the isolation domain. `Beaconstat.track` and the other public
calls only read a volatile reference and post a block. Even the storage paths are resolved lazily on the core
thread, because `Context.filesDir` creates its directory: the first `configure` does no disk I/O on the
caller's thread.

## Storage: three separate places

| What | Where | Why there |
|---|---|---|
| Install id, install-detected marker, last-seen version, previous session time, opt-out flag | `filesDir/beaconstat/identity.json`, atomic writes | Backed up when the app's rules include it, so identity follows the user to a new phone. One file, so the pieces cannot arrive without each other |
| Queued events | `noBackupFilesDir/beaconstat/queue.json`, atomic writes | Survives a crash and a process kill. Never backed up, so a restore does not replay stale telemetry |
| Site token | `noBackupFilesDir/beaconstat/token` | A bearer credential that costs one handshake to replace, so it never rides a backup |

Every write goes to a fixed `<name>.tmp` file in the same directory, is fsynced, and is renamed over the
target, so a kill mid-write leaves the old file or the new one, never half of each. The temp path is the same
every time and overwritten by the next write, so killed writes cannot pile up orphans. A file that is still truncated (an older build, a
full disk) is handled as data: the queue loads empty with one log line (or, when only some events are
malformed, keeps the rest and logs how many were discarded), and an unreadable identity makes the run silent.
An identity that merely failed to save (a full disk) silences the run only until a later save succeeds.

There is no Android Keystore. The install id is not secret, and Keystore keys do not survive a restore,
which would defeat carrying identity over. The id never leaves the device raw, only as
`SHA256(packageName|installId)`, which is why one device looks different to every app that embeds the SDK.

## Sessions

An inactivity window, default 300 s. `startSessionIfNeeded` refreshes last-activity while the window is open,
otherwise mints a new UUID and emits `_bcs.session_started`. A cold start always begins a new session. A
foreground transition calls it too, so returning after five minutes starts a new session and returning after
five seconds does not.

## When it flushes

1. **The queue reaches `batchSize`**, default 50.
2. **The periodic timer**, 30 s in a debuggable build and 4 hours otherwise. It runs only while the process
   lives.
3. **The app backgrounds** (`flushOnBackground`, default on). `ProcessLifecycleOwner` reports `ON_STOP`, which
   emits `_bcs.android.app_backgrounded` and flushes.
4. **The network becomes available**, from `ConnectivityManager.registerDefaultNetworkCallback`. The replayed
   callback for an already-connected network is ignored.
5. **The retry backoff fires.**
6. **Immediately, for high-value events**: `_bcs.install_detected` and `_bcs.android.app_updated`.

A successful batch immediately triggers the next while anything is pending, and `flush()` forces one by hand.

## Retries and backoff

Exponential with equal jitter (half the backoff plus a random half), capped at 30 s, `maxRetries` 3 per round.
A server `Retry-After` wins over the local schedule, clamped to 15 minutes and still jittered. When a round's
budget is spent, the next round is scheduled in about 5 minutes. `maxRetries = 0` leaves the work to the
periodic flush, the next event and reconnect.

## Failure handling: nothing wedges the queue

Every outcome either acknowledges a batch (gone for good) or releases it (selectable again). Leaving a batch
in flight would block everything behind it.

| Response | What happens |
|---|---|
| `202` (or any 2xx) | Acknowledged and deleted. A non-202 2xx, such as a captive portal's `200 text/html`, is accepted with a warning so it cannot loop |
| `400`, `403`, `404`, `422`, `451` and similar | Dropped. Resending cannot help, and keeping it would block every event behind it |
| `413` | Halve the byte budget and retry the same events in smaller pieces. Dropped only once it cannot shrink further |
| `401` | Requeued, then the SDK halts until `configure()` runs again. A `401` for a batch sent under a previous configuration (a reconfigure came in while it was in flight) is requeued without halting |
| `408`, `429`, `5xx`, offline | Requeued and retried on backoff |

An event over 64 KB is refused at the door rather than parked at the head of the queue forever.

## Eviction is value-aware

At the `maxQueuedEvents` cap (default 500), ordinary events go first, oldest first. `_bcs.install_detected`,
`_bcs.session_started` and `_bcs.android.app_updated` are sacrificed only when nothing cheaper is left. In-flight
events are never eviction candidates. A reconfigure that lowers `maxQueuedEvents` applies to the existing
queue at once.

## Idempotency

Every event gets a UUID at creation, carried through the queue file unchanged, so a retry presents the same
ids. The batch's `x-idempotency-key` is a hash of its member event ids in order, stable across retries and
different the moment the composition changes. A process killed after checkout but before the `202` therefore
resends the same ids with the same key on the next launch. The per-event `id` stays off the wire by default
(`sendEventIds`), because the server rejects a whole batch over an undeclared field.

## The handshake

`configure()` posts the fingerprint to `/v1/handshake` and gets a site token plus server time. The server time
becomes a clock skew applied to event timestamps, so a device clock that is hours off does not get its events
dropped as out of range. The request goes out first and the launch events are enqueued while it is in flight,
not in its success branch, so an offline cold launch still records them. No batch is sent while a handshake
is in flight; its success sends what waited, so a launch batch is never signed with an unsynced clock (which
the server would `401`). The handshake is retried from every flush trigger, and a token persisted by an
earlier run is read back at `configure()`; if the handshake fails, that token is used to send. A token belongs
to the public key it was issued for: a reconfigure with a different key deletes it.

## Signing

`HMAC-SHA256` over `"{timestamp}.{publicKey}.{sha256hex(body)}"`, keyed with the UTF-8 bytes of the
`hmacSecret` string (not hex-decoded). The body is encoded once by the SDK's own small JSON writer (sorted keys,
`/` not escaped, non-ASCII written raw, the same bytes the Swift encoder produces), and those exact bytes are
both signed and sent. `org.json` is used only to parse responses.

## Test routing

`TestModeResolver` decides per run: debuggable or emulator means test (`/v1/debug/events`, environment type
`development`), unless `testMode` forces either side. There is no TestFlight equivalent.

## Consent

`optOut()` records the decision on the caller's thread before the hop to the core thread, so
`optOut(); isOptedOut` cannot race. It purges the queue and local identity, stops the timers, the network
callback and the lifecycle observer. The opt-out flag is kept in `identity.json` as the consent record. Before
`configure`, a held choice is applied the moment the core exists, before it becomes visible to other threads.

## Where to look in the source

All files are under `beaconstat/src/main/kotlin/com/fanxielab/beaconstat/`.

| Concern | File |
|---|---|
| Public entry points, pre-configure consent | `Beaconstat.kt`, `BeaconstatOptions.kt`, `EntryType.kt` |
| Orchestration, sessions, lifecycle, consent | `BeaconstatCore.kt`, `CoreDeps.kt` |
| Session handling | `SessionManager.kt` |
| Flush, handshake, retry scheduling | `Courier.kt` |
| Batching, checkout/ack/release, eviction | `EventQueue.kt` |
| On-disk queue file, atomic writes | `QueueFile.kt`, `AtomicFile.kt` |
| Install identity, site token | `IdentityStore.kt`, `TokenStore.kt` |
| HTTP, status classification, `Retry-After` | `Transport.kt` |
| Backoff schedule | `RetryPolicy.kt` |
| Event model, JSON writing, idempotency key | `Event.kt`, `JsonWriter.kt` |
| Name and key normalisation | `EventValidation.kt` |
| HMAC and SHA-256 | `Signer.kt`, `Fingerprint.kt` |
| Ingest report decoding and logging | `IngestReport.kt`, `IngestReportLog.kt` |
| Environment snapshot | `EnvironmentCollector.kt` |
| Test vs production routing | `TestModeResolver.kt` |
| Process lifecycle and connectivity | `LifecycleObserver.kt`, `Reachability.kt` |
| Logcat output | `Logger.kt` |
