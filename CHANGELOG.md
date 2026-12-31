# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses
[Semantic Versioning](https://semver.org/).

## [0.13.0] - 2026-12-31

### Added
- the session request says which library version records

## [0.12.1] - 2026-12-31

### Fixed
- pull to refresh is recorded while it is pulled, and zoomed content keeps its zoomed size
- an icon's stated key counts below cleared semantics and on a Canvas

## [0.12.0] - 2026-12-30

### Added
- swipes, drags, pinches and holds in session replays

## [0.11.0] - 2026-12-30

### Added
- presses and long presses of the device's buttons, crown turns and app_left

## [0.10.0] - 2026-12-30

### Added
- Wear OS sessions with watch form factor and round or square screen

## [0.9.1] - 2026-12-28

### Fixed
- keep icons, backgrounds and dimming in apps minified by R8

## [0.9.0] - 2026-12-18

### Added
- unmaskedIdentifiers records the text of listed fields unmasked

## [0.8.2] - 2026-12-17

### Fixed
- capture Compose changes that run no layout pass; indeterminate progress is a spinner icon

## [0.8.1] - 2026-12-17

### Fixed
- Material 3 backgrounds, scrims, decorative icons and draw order in Compose wireframes

## [0.8.0] - 2026-12-17

### Changed
- element ids are masked unless the app allow-lists them (breaking)

### Added
- capture Compose background colours in wireframes
- telemetryReplayIcon, vector icon names and vector placeholders

## [0.7.0] - 2026-12-15

### Added
- record the app's light or dark theme in every wireframe snapshot
- follow draw order and capture occluding layers in wireframes
- capture snapshots once the UI settles

## [0.6.0] - 2026-12-13

### Added
- add generic wireframe session replay with rrweb v2 encoding

### Fixed
- prevent single-line Android wireframe titles from wrapping or clipping

## [0.5.0] - 2026-11-14

### Added
- opt-in AndroidX companion telemetrykit-androidx with automatic instrumentation

## [0.4.0] - 2026-11-13

### Added
- a new user records user_identified, so a session names its signed-in user

## [0.3.0] - 2026-11-09

### Added
- a session starts when the app becomes active, not only with the first recorded item

## [0.2.0] - 2026-11-09

### Added
- configurable scrubbing (policy per field, presets, per-call override)

### Fixed
- the library's log category cannot be overridden by caller context

## [0.1.0] - 2026-11-09

### Added
- First release: a minimal Faro receiver client for Kotlin/JVM and Android with no OpenTelemetry dependency.
- `Telemetry` facade: events, throttled events, measurements, handled errors, warning/error logs, user and view,
  consent, a tri-state remote gate and `onStart()`/`onStop()` lifecycle hooks.
- `TelemetryClient` queue: batching, one drain at a time, grouping by meta, backoff with `Retry-After`, a pending file
  that survives restarts, and sessions with an inactivity timeout and no maximum length.
- `TelemetryTransport` interface and an OkHttp implementation with its own client (no pinning, interceptors, cookies,
  cache or redirects).
- `TelemetryScrub`: secret query parameters, e-mail addresses, bearer tokens and `scheme://user:pass@`, fail closed,
  with extra parameter names and regexes through `Configuration`.
- `TelemetryStore` interface and `InMemoryTelemetryStore`.
