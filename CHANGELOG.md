# Changelog

## [Unreleased]

## [1.0.0] - 2026-12-23

First release. A Kotlin port of the Swift SDK 1.3: same wire contract, same numbers, same behaviour,
for Android apps (minSdk 29).

### Added

- `Beaconstat.configure`, `track`, `flush`, `shutdown`, `optOut`, `optIn` and `isOptedOut`. Every call is
  safe from any thread, returns immediately and never throws. `@JvmStatic` and `@JvmOverloads` make them
  usable from Java.
- Entry-point events: `opened(uri)` (scheme and host only; `app_link` for `http`/`https`, `deep_link`
  otherwise), `opened(intent)`, `openedFromShortcut`, `openedFromWidget`, and the opt-in `pushReceived` and
  `pushOpened`. Shortcut ids, widget kinds, notification categories and action ids are sanitised to a
  1-64 character label, as in Swift 1.3; an unsafe value is dropped with reason `unsafe_reserved_value`.
- Automatic events: `_bcs.install_detected`, `_bcs.session_started`, `_bcs.android.app_updated` and
  `_bcs.android.app_backgrounded`.
- `BeaconstatOptions` with Swift's defaults and ranges. Numeric options are clamped, never rejected, and
  each clamp is logged. Swift's `keychainAccessGroup` and `routeTestFlightToTest` have no Android
  equivalent and are not present.
- A durable on-disk queue (atomic writes, checkout and acknowledge, value-aware eviction), signed batches,
  retry with equal-jitter backoff and `Retry-After`, a handshake that survives being offline, and
  idempotency keys.
- Event names and property keys are normalised before they are queued, with the same results as the Swift
  SDK on the shared fixture. The server's drop and rename report is read and logged, and every drop log
  carries a reason code.
- Install identity that survives backup, restore and device transfer, kept in
  `filesDir/beaconstat/identity.json`. The queue and the site token live in `noBackupFilesDir` and are never
  backed up.
- Test routing: debuggable builds and emulators send to the test pipeline. `testMode = ForceTest` covers
  a Play testing track.
- Consumer ProGuard/R8 rules (none are needed: the SDK uses no reflection). A minified `sample` app checks
  this in CI.
- Maven Central publishing as `com.fanxielab:beaconstat-android`. The only runtime dependencies are the
  Kotlin standard library (2.0.21, with API and language level 2.0, for hosts on Kotlin 2.0+) and
  `androidx.lifecycle:lifecycle-process` 2.1.0 or newer.
