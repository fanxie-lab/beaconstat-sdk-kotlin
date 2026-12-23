# Beaconstat for Android

Usage analytics for Android apps. Lightweight, offline-first, no third-party dependencies beyond the
Kotlin standard library and `androidx.lifecycle:lifecycle-process`.

This is the Android counterpart of the Swift SDK. It speaks the same wire contract with the same defaults,
so an app that ships on both platforms reports into one BeaconStat project.

## Requirements

- Android 10 (API 29) or newer
- Kotlin or Java. The SDK compiles against API 36. Its Kotlin metadata and standard library dependency
  target Kotlin 2.0, so a Kotlin host needs Kotlin 2.0 or newer.
- `androidx.lifecycle:lifecycle-process` 2.1.0 or newer. The SDK declares that floor and nothing higher, so
  your app's own lifecycle version wins.
- The SDK runs in the app's main process only. A secondary process that calls it gets an inert instance and
  one warning line in Logcat.

## Installation

```kotlin
dependencies {
    implementation("com.fanxielab:beaconstat-android:1.0.0")
}
```

The SDK adds the `INTERNET` and `ACCESS_NETWORK_STATE` permissions to your manifest through manifest merging.
It needs no ProGuard or R8 rules of its own (it ships empty consumer rules, because it uses no reflection).

Foreground and background events come from `ProcessLifecycleOwner`, which is started by a manifest-merged
provider (androidx.startup's `InitializationProvider` in lifecycle 2.4 and newer). If your manifest removes
that provider, or the `ProcessLifecycleInitializer` entry under it, the SDK still tracks, but it sees no
lifecycle: no `_bcs.android.app_backgrounded`, no flush on background, and no new session when the app comes
back to the foreground after `sessionTimeout`.

## Quick start

```kotlin
class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Beaconstat.configure(
            context = this,
            publicKey = "bcs_pub_…",
            hmacSecret = "…64-char-hex…", // the hmacSecret, NOT the bcs_sec_ key
        )
    }
}

// Anywhere, on any thread:
Beaconstat.track("feature_used", mapOf("feature" to "export", "format" to "pdf"))
```

From Java:

```java
Beaconstat.configure(this, "bcs_pub_…", "…64-char-hex…");
Beaconstat.track("feature_used", Map.of("feature", "export"));
```

The SDK emits `_bcs.install_detected`, `_bcs.session_started`, `_bcs.android.app_updated` and
`_bcs.android.app_backgrounded` on its own.

## API

| Call | Purpose |
|---|---|
| `configure(context, publicKey, hmacSecret, options)` | Initialise. Keeps only `context.applicationContext`. Callable from any thread. |
| `track(name, properties)` | Custom event. Property values are strings; `null` values are skipped. |
| `flush()` | Send queued events now (best effort, asynchronous). |
| `shutdown()` | Stop timers and observers. Queued events stay on disk. `configure` brings the SDK back. |
| `optOut()` / `optIn()` / `isOptedOut` | Host-controlled kill switch. See [Consent](#consent). |
| `optOut(context)` / `optIn(context)` | The same, and the choice is written to disk immediately, even before `configure`. |
| `opened(uri, entryType)` / `opened(intent)` | App opened from a link. Scheme and host only. |
| `openedFromShortcut(id)` | App opened from a launcher shortcut. |
| `openedFromWidget(kind)` | App opened from a home-screen widget. |
| `pushReceived(category, wasSilent)` / `pushOpened(category, actionId)` | Opt-in notification events. Never records the body or title. |

Every call is safe from any thread, returns immediately, never throws and never does disk or network I/O on
your thread. Calls to `track`, `opened` and the other event calls before `configure`, or while opted out, are
dropped without a log line, as in Swift 1.3.

`opened(uri)` picks the entry type itself when you do not pass one: `AppLink` for `http` and `https`,
`DeepLink` for any other scheme. `opened(intent)` reads `intent.data` and does nothing when it is null.
The host is sent as-is, lowercased, for custom schemes too (`myapp://reset-password` sends
`reset-password`), so do not put tokens or other secrets in the host part of your links.

The values you pass to `openedFromShortcut`, `openedFromWidget`, `pushReceived` (category) and
`pushOpened` (category and action id) must be short labels. Each one is cut at the first `:`, `/`, `?` or
`#`, trimmed, and kept only if what is left is 1 to 64 characters of `A-Z a-z 0-9 . _ -`. So
`openChat:user@example.com` is sent as `openChat`. A value that fails the check is dropped (the event is
still sent without it) and logged by key only, with reason `unsafe_reserved_value`.

Curious what happens after `track()` returns? [ARCHITECTURE.md](ARCHITECTURE.md) walks the data flow,
storage and flush triggers in a page.

## Options

```kotlin
val options = BeaconstatOptions().apply {
    flushInterval = 60
    debugLogging = true
}
Beaconstat.configure(this, "bcs_pub_…", "…", options)
```

| Option | Default | Accepted range |
|---|---|---|
| `batchSize` | `50` | `1 … 10_000`, and never above `maxQueuedEvents` |
| `flushInterval` | 30 s debuggable / 4 h otherwise | `5 … 86_400` s |
| `flushOnBackground` | `true` | n/a |
| `sessionTimeout` | `300` s | `1 … 86_400` s |
| `maxQueuedEvents` | `500` | `1 … 10_000` |
| `maxRetries` | `3` | `0 … 10` (`0` disables the backoff timer) |
| `testMode` | `Automatic` | `Automatic` / `ForceProduction` / `ForceTest` |
| `debugLogging` | `false` | n/a |
| `collectAccessibility` | `false` | n/a |
| `endpoint` | production | must be `https` unless `allowInsecureEndpoint` |
| `allowInsecureEndpoint` | `false` | n/a |
| `productVersion` | the app's `versionName`, else `0.0.0` | n/a |
| `sendEventIds` | `false` | leave off unless ingest declares the field |

Numeric options are clamped, never rejected, and every clamp is logged at debug level. The ranges are
published as `BeaconstatOptions.Limits`. The SDK reads a snapshot of the options at `configure`, so changing
the object afterwards has no effect. An `endpoint` that is not `https` (without `allowInsecureEndpoint`),
or that does not parse, is rejected: the SDK logs one warning and stays inert.

## Backup rules and install identity

The install id lives in `filesDir/beaconstat/identity.json`, together with the install-detected marker, the
last-seen app version and the opt-out flag. They are kept in one file so a restored device is either the
same install in every respect or a new one. Whether the file is restored depends on your app's backup
rules.

- **Default backup** (`android:allowBackup="true"` and no backup rules of your own): `filesDir` is already
  backed up. Identity carries over to a new phone with no work from you.
- **Explicit backup rules**: add the SDK's folder to each section, or identity stays on the old device.

`res/xml/data_extraction_rules.xml` (Android 12 and newer):

```xml
<data-extraction-rules>
    <cloud-backup>
        <include domain="file" path="beaconstat/" />
    </cloud-backup>
    <device-transfer>
        <include domain="file" path="beaconstat/" />
    </device-transfer>
</data-extraction-rules>
```

`res/xml/full_backup_content.xml` (Android 10 and 11):

```xml
<full-backup-content>
    <include domain="file" path="beaconstat/" />
</full-backup-content>
```

The queue (`noBackupFilesDir/beaconstat/queue.json`) and the site token
(`noBackupFilesDir/beaconstat/token`) are never backed up. Restoring onto a second device does not replay
stale telemetry, and the bearer token does not travel; one handshake replaces it.

A restored device with the same app version emits neither `install_detected` nor `app_updated`. It does
start a new session. A restored older identity file is read as data: an older last-seen version fires
`app_updated`, and a restored opt-out still holds.

If `identity.json` exists but cannot be read, the SDK stays silent for that run rather than register a
fingerprint that would change on the next launch. If it cannot be written (a full disk, say), the SDK stays
silent until a later `configure()` or `optIn()` manages to save it.

### Reinstall differs from iOS

On iOS the Keychain outlives the app, so a reinstall on the same device keeps its identity. On Android an
uninstall wipes `filesDir`. The id comes back only when Android restores the app's backup on reinstall,
which it does when the user has backup turned on and a backup exists. Otherwise the reinstall counts as a new
install. Android install counts can therefore run higher than iOS ones.

The SDK does not read `Settings.Secure.ANDROID_ID` to close that gap. It is a device-level identifier, and
Play's guidance advises against using it for analytics.

## Consent

```kotlin
Beaconstat.optOut()   // before or after configure
// …the user grants consent…
Beaconstat.optIn()
```

`optOut()` is a real kill switch: nothing is collected or sent, timers and observers stop, queued events are
deleted, and the local install id is purged, so it doubles as the device half of a "delete my data" request.
The opt-out flag itself is kept, because it is the consent record, and it travels with a backup restore:
someone who opted out is not tracked again on their new phone. A later `optIn()` starts a fresh anonymous
install.

- `optOut()` and `optIn()` before `configure` are held in memory and applied when `configure` runs.
  `isOptedOut` reflects them at once. They are not written to disk until then. To persist a choice
  immediately, pass a context: `optOut(context)` and `optIn(context)`.
- A pre-configure `optIn()` is an explicit decision, so it overrides an opt-out stored by an earlier run.
- `isOptedOut` can read `false` for a few milliseconds after `configure` on a run where an opt-out is
  stored. Public calls never block on disk, so the stored choice is loaded on the SDK's own thread. Nothing
  is collected in that window.

To pause collection without destroying identity, use `shutdown()` and `configure()` instead.

## Privacy

No PII by default, no advertising id, no `ANDROID_ID`, no contacts, location or clipboard. The install id is
a locally generated UUID, and it leaves the device only as `SHA256(packageName|installId)`. One device
therefore presents a different value to every app that embeds the SDK, so the SDK cannot link a person
across apps.

- **The install id lasts as long as the backup chain, not the device.** It moves to a new phone with a
  backup restore or a device transfer (when your backup rules include it), and it can come back after a
  reinstall if Android restores the app's backup. State this in your own privacy policy.
- **Link entry points record scheme and host only**, never the path, query or fragment. The host is not
  filtered, so keep secrets out of it.
- **Shortcut, widget and notification labels are sanitised** to a short ASCII label, so an id that encodes a
  target (`openChat:user@example.com`) cannot put personal data on a reserved dimension.
- **Push events** record only a category, an action id and a was-silent flag, never the body, title or
  extras. The API accepts none of them.
- **`collectAccessibility` is off by default.** Turned on, it collects `accessibility.reduce_motion`,
  `accessibility.bold_text` (Android 12 and newer) and `accessibility.preferred_content_size`. These are
  disability-adjacent settings, so make sure your privacy disclosures cover them.
- **Logs never contain property values**, credentials or the site token.

Consent is developer-managed: gate `configure()` behind your own consent UI, or use `optOut()`.

## Test mode

A debuggable build or an emulator routes events to the test pipeline (`/v1/debug/events`, environment type
`development`) automatically. Everything else is production.

There is no TestFlight equivalent: the device cannot tell a Play internal or closed testing track from
production. To route such a build to test, set `testMode = TestMode.ForceTest` in it. `ForceProduction`
counts debuggable builds and emulators as production.

## Reliability

- **Offline-first.** Events are written to disk before any send is attempted, and a batch stays on disk until
  the server acknowledges it, so a crash or a process kill replays it.
- **The queue survives a failed launch handshake.** A cold launch with no signal still records
  `session_started`, `install_detected` and `app_updated`; the handshake is retried on reconnect, on every
  flush and on backoff.
- **Retries are jittered** and honour `Retry-After`.
- **Nothing wedges the queue.** A permanently rejected batch is dropped, and an oversized one is split.
- **Every batch carries a stable idempotency key**, so a lost `202` does not duplicate data on the server.
- **A truncated or unreadable `queue.json` or `identity.json`** never crashes the app. The queue loads empty
  with one log line, and an unreadable identity makes the run silent.
- Delivery after the process dies waits for the next launch. The SDK does not use WorkManager.

## Debugging

```kotlin
options.debugLogging = true
```

```
adb logcat -s Beaconstat
```

Logs carry event names, property keys, error cases and clamp notices. Warnings are logged even without
`debugLogging`.

## License

See [LICENSE](LICENSE).
